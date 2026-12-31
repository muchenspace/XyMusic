package adminmetadataadapter

import (
	"context"
	"errors"
	"fmt"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"

	"xymusic/server/internal/modules/adminmetadata"
	"xymusic/server/internal/platform/metadatapg"
	"xymusic/server/internal/shared/apperror"
	metatags "xymusic/server/internal/shared/metadata"
	"xymusic/server/internal/shared/requestdto"
	"xymusic/server/internal/shared/tagwriteback"
)

type Repository struct {
	pool *pgxpool.Pool
}

var _ adminmetadata.Store = (*Repository)(nil)

var _ adminmetadata.WorkerStore = (*Repository)(nil)

func NewRepository(pool *pgxpool.Pool) *Repository {
	return &Repository{pool: pool}
}

func (repository *Repository) EnsureMetadata(ctx context.Context, trackIDs []string) error {
	return metadatapg.Ensure(ctx, repository.pool, uniqueNonEmpty(trackIDs))
}

func (repository *Repository) FindMetadata(ctx context.Context, trackID string) (adminmetadata.MetadataRecord, error) {
	record, err := scanMetadata(repository.pool.QueryRow(ctx, `
		select `+metadataColumns+`,
			source.id::text, source.root_id::text, source.source_path,
			source.status, source.checksum_sha256, root.path, root.mode::text, root.enabled,
			EXISTS (
				SELECT 1 FROM library_scan_runs active_scan
				WHERE active_scan.root_id = root.id
				  AND active_scan.status = 'RUNNING' AND active_scan.locked_until > now()
			),
			track.status::text, coalesce(mapping_stats.mapping_count, 0)
		from track_metadata metadata
		left join local_music_sources source on source.id = metadata.source_id
		left join library_roots root on root.id = source.root_id
		left join tracks track on track.id = metadata.track_id
		left join lateral (
			select count(*)::int as mapping_count
			from local_music_source_tracks mapping where mapping.source_id = source.id
		) mapping_stats on true
		where metadata.track_id = $1`, trackID), true)
	if errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.MetadataRecord{}, apperror.NotFound("Track metadata was not found")
	}
	if err != nil {
		return adminmetadata.MetadataRecord{}, fmt.Errorf("find track metadata: %w", err)
	}
	return record, nil
}

func (repository *Repository) EnqueueWriteback(
	ctx context.Context,
	actorID, trackID string,
	input adminmetadata.VersionReasonInput,
) (adminmetadata.WritebackJob, error) {
	tx, err := repository.pool.Begin(ctx)
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("begin metadata writeback enqueue: %w", err)
	}
	defer tx.Rollback(ctx)
	var initialSourceID, rootID string
	err = tx.QueryRow(ctx, `
		select metadata.source_id::text, source.root_id::text
		from track_metadata metadata
		join local_music_sources source on source.id = metadata.source_id
		where metadata.track_id = $1`, trackID).Scan(&initialSourceID, &rootID)
	if errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("A writable local source for this track was not found")
	}
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("find metadata writeback lock order: %w", err)
	}
	var lockedRootID, lockedTrackID string
	if err := tx.QueryRow(ctx, `select id::text from library_roots where id = $1 for update`, rootID).Scan(&lockedRootID); errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("The music source for this track no longer exists")
	} else if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("lock metadata writeback root: %w", err)
	}
	if err := tx.QueryRow(ctx, `select id::text from tracks where id = $1 for update`, trackID).Scan(&lockedTrackID); errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("Track was not found")
	} else if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("lock metadata writeback track: %w", err)
	}

	var metadata adminmetadata.MetadataRecord
	var source adminmetadata.MetadataSourceRecord
	var rootPath, rootMode, trackStatus string
	var rootEnabled, scanActive bool
	err = tx.QueryRow(ctx, `
		select `+metadataColumns+`, source.id::text, source.root_id::text,
			source.source_path, source.status, source.checksum_sha256,
			root.path, root.mode::text, root.enabled,
			EXISTS (
				SELECT 1 FROM library_scan_runs active_scan
				WHERE active_scan.root_id = root.id
				  AND active_scan.status = 'RUNNING' AND active_scan.locked_until > now()
			),
			track.status::text
		from track_metadata metadata
		join tracks track on track.id = metadata.track_id
		join local_music_sources source on source.id = metadata.source_id
		join library_roots root on root.id = source.root_id
		where metadata.track_id = $1
		for update of metadata, source`, trackID).Scan(
		&metadata.TrackID, &metadata.SourceID, &metadata.Raw, &metadata.Overrides,
		&metadata.RawChecksum, &metadata.LastScannedAt, &metadata.UpdatedBy,
		&metadata.Version, &metadata.CreatedAt, &metadata.UpdatedAt,
		&source.ID, &source.RootID, &source.SourcePath, &source.Status,
		&source.ChecksumSHA256, &rootPath, &rootMode, &rootEnabled, &scanActive,
		&trackStatus,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("A writable local source for this track was not found")
	}
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("lock metadata writeback context: %w", err)
	}
	if source.ID != initialSourceID || source.RootID == nil || *source.RootID != rootID {
		return adminmetadata.WritebackJob{}, apperror.Conflict(
			apperror.CodeResourceConflict,
			"The local source changed while Tag writeback was being queued",
			nil,
		)
	}
	var mappingCount int
	if err := tx.QueryRow(ctx, `
		select count(*)::int
		from local_music_source_tracks where source_id = $1`, source.ID).Scan(&mappingCount); err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("inspect metadata source mappings: %w", err)
	}
	if metadata.Version != input.ExpectedVersion {
		return adminmetadata.WritebackJob{}, metadataVersionConflict(input.ExpectedVersion, metadata.Version, "")
	}
	if err := adminmetadata.EvaluateWritebackEligibility(tagwriteback.SourceContext{
		HasSource: true, TrackStatus: trackStatus, RootMode: rootMode,
		RootEnabled: rootEnabled, ScanActive: scanActive, SourceStatus: source.Status,
		SourcePath: source.SourcePath, MappingCount: mappingCount,
	}, trackID); err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	var conflictingWritebackID string
	err = tx.QueryRow(ctx, `
		select id::text from metadata_writeback_jobs
		where source_id = $1 and status in ('PENDING','PROCESSING')
		order by created_at desc limit 1`, source.ID).Scan(&conflictingWritebackID)
	if err == nil {
		return adminmetadata.WritebackJob{}, apperror.Conflict(
			apperror.CodeResourceConflict,
			"Complete or cancel the existing Tag writeback before starting another",
			map[string]any{"writebackJobId": conflictingWritebackID},
		)
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, fmt.Errorf("check conflicting metadata writeback: %w", err)
	}
	document, err := metatags.DecodeDocument(metadata.Raw, metadata.Overrides)
	if err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	snapshotJSON, err := metatags.EncodeJSON(document.Effective)
	if err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	job, err := scanWriteback(tx.QueryRow(ctx, `
		insert into metadata_writeback_jobs (
			track_id, root_id, source_id, target_path, original_checksum_sha256,
			requested_by, reason, metadata_snapshot, metadata_version,
			expected_source_checksum, root_path_snapshot, source_path_snapshot,
			idempotency_key, payload
		) values ($1, $2, $3, $4, $5, $6, $7, $8::jsonb, $9, $10, $11, $12,
			gen_random_uuid()::text, '{}'::jsonb)
		returning `+writebackColumns,
		trackID, rootID, source.ID, source.SourcePath, source.ChecksumSHA256,
		actorID, input.Reason, string(snapshotJSON), metadata.Version, source.ChecksumSHA256,
		rootPath, source.SourcePath,
	))
	if err != nil {
		if uniqueViolation(err) {
			return adminmetadata.WritebackJob{}, apperror.Conflict(
				apperror.CodeResourceConflict,
				"A metadata writeback is already active for this source",
				nil,
			)
		}
		return adminmetadata.WritebackJob{}, fmt.Errorf("enqueue metadata writeback: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("commit metadata writeback enqueue: %w", err)
	}
	return job, nil
}

func (repository *Repository) ListWritebacks(
	ctx context.Context,
	query adminmetadata.WritebackListQuery,
) ([]adminmetadata.WritebackJob, int, error) {
	where := "where true"
	arguments := make([]any, 0, 6)
	if query.Status != "" {
		arguments = append(arguments, string(query.Status))
		where += fmt.Sprintf(" and status = $%d::metadata_writeback_status", len(arguments))
	}
	if query.TrackID != "" {
		arguments = append(arguments, query.TrackID)
		where += fmt.Sprintf(" and track_id = $%d", len(arguments))
	}
	countWhere := where
	countArguments := append([]any(nil), arguments...)
	if query.After != nil {
		createdAtPosition := len(arguments) + 1
		idPosition := len(arguments) + 2
		arguments = append(arguments, query.After.CreatedAt, query.After.ID)
		where += fmt.Sprintf(" and (created_at < $%d::timestamptz or (created_at = $%d::timestamptz and id < $%d))", createdAtPosition, createdAtPosition, idPosition)
	}
	limitPosition := len(arguments) + 1
	arguments = append(arguments, query.Limit)
	statement := `
		select ` + writebackColumns + ` from metadata_writeback_jobs ` + where + `
		order by created_at desc, id desc
		limit $` + fmt.Sprint(limitPosition)
	rows, err := repository.pool.Query(ctx, statement, arguments...)
	if err != nil {
		return nil, 0, fmt.Errorf("list metadata writeback jobs: %w", err)
	}
	items := make([]adminmetadata.WritebackJob, 0, query.Limit)
	for rows.Next() {
		job, err := scanWriteback(rows)
		if err != nil {
			rows.Close()
			return nil, 0, fmt.Errorf("scan metadata writeback job: %w", err)
		}
		items = append(items, job)
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return nil, 0, fmt.Errorf("iterate metadata writeback jobs: %w", err)
	}
	rows.Close()
	var total int
	if query.TotalHint != nil {
		if *query.TotalHint < 0 {
			return nil, 0, fmt.Errorf("pagination total hint is invalid")
		}
		total = *query.TotalHint
	} else if err := repository.pool.QueryRow(ctx,
		`select count(*)::int from metadata_writeback_jobs `+countWhere,
		countArguments...,
	).Scan(&total); err != nil {
		return nil, 0, fmt.Errorf("count metadata writeback jobs: %w", err)
	}
	return items, total, nil
}

func (repository *Repository) FindWriteback(ctx context.Context, jobID string) (adminmetadata.WritebackJob, error) {
	job, err := scanWriteback(repository.pool.QueryRow(ctx, `
		select `+writebackColumns+` from metadata_writeback_jobs where id = $1`, jobID))
	if errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("Metadata writeback job was not found")
	}
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("find metadata writeback job: %w", err)
	}
	return job, nil
}

func (repository *Repository) CancelWriteback(
	ctx context.Context,
	jobID string,
	input requestdto.VersionInput,
) (adminmetadata.WritebackJob, error) {
	tx, err := repository.pool.Begin(ctx)
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("begin metadata writeback cancellation: %w", err)
	}
	defer tx.Rollback(ctx)
	job, err := lockedWriteback(ctx, tx, jobID)
	if err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	if job.Version != input.ExpectedVersion {
		return adminmetadata.WritebackJob{}, writebackVersionConflict(input.ExpectedVersion, job.Version)
	}
	if err := validateWritebackCancellation(job); err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	immediate := job.Status == adminmetadata.WritebackPending
	if _, err := tx.Exec(ctx, `
		update metadata_writeback_jobs set
			cancel_requested = true,
			status = case when $3 then 'CANCELLED'::metadata_writeback_status else status end,
			completed_at = case when $3 then now() else completed_at end,
			locked_by = case when $3 then null else locked_by end,
			locked_until = case when $3 then null else locked_until end,
			stage = case when $3 then 'QUEUED' else stage end,
			output_checksum_sha256 = case when $3 then null else output_checksum_sha256 end,
			version = version + 1, updated_at = now()
		where id = $1 and version = $2`, jobID, job.Version, immediate); err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("cancel metadata writeback job: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("commit metadata writeback cancellation: %w", err)
	}
	return repository.FindWriteback(ctx, jobID)
}

func (repository *Repository) RetryWriteback(
	ctx context.Context,
	actorID, jobID string,
	input adminmetadata.VersionReasonInput,
) (adminmetadata.WritebackJob, error) {
	tx, err := repository.pool.Begin(ctx)
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("begin metadata writeback retry: %w", err)
	}
	defer tx.Rollback(ctx)
	candidate, err := scanWriteback(tx.QueryRow(ctx, `
		select `+writebackColumns+` from metadata_writeback_jobs where id = $1`, jobID))
	if errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("Metadata writeback job was not found")
	}
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("find metadata writeback retry context: %w", err)
	}
	var rootID string
	if err := tx.QueryRow(ctx, `
		select root_id::text from local_music_sources where id = $1`, candidate.SourceID,
	).Scan(&rootID); errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("The local source for this writeback no longer exists")
	} else if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("find metadata writeback retry root: %w", err)
	}
	// Lock in root -> track -> job order. Root deletion already owns the root
	// first, while permanent track deletion owns the track before the job; this
	// ordering waits without holding the row needed by either operation.
	var lockedRootID string
	if err := tx.QueryRow(ctx, `select id::text from library_roots where id = $1 for update`, rootID).Scan(&lockedRootID); errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("The music source for this writeback no longer exists")
	} else if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("lock metadata writeback retry root: %w", err)
	}
	var lockedTrackID string
	if err := tx.QueryRow(ctx, `select id::text from tracks where id = $1 for update`, candidate.TrackID).Scan(&lockedTrackID); errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("The track for this writeback no longer exists")
	} else if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("lock metadata writeback retry track: %w", err)
	}
	job, err := lockedWriteback(ctx, tx, jobID)
	if err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	if job.Version != input.ExpectedVersion {
		return adminmetadata.WritebackJob{}, writebackVersionConflict(input.ExpectedVersion, job.Version)
	}
	if job.Status != adminmetadata.WritebackFailed && job.Status != adminmetadata.WritebackCancelled {
		return adminmetadata.WritebackJob{}, apperror.Conflict(
			apperror.CodeInvalidStateTransition,
			"Only a failed or cancelled writeback can be retried",
			nil,
		)
	}
	var metadata adminmetadata.MetadataRecord
	var source adminmetadata.MetadataSourceRecord
	var rootPath, rootMode, trackStatus string
	var rootEnabled, scanActive bool
	err = tx.QueryRow(ctx, `
		select `+metadataColumns+`, source.id::text, source.root_id::text,
			source.source_path, source.status, source.checksum_sha256,
			root.path, root.mode::text, root.enabled,
			EXISTS (
				SELECT 1 FROM library_scan_runs active_scan
				WHERE active_scan.root_id = root.id
				  AND active_scan.status = 'RUNNING' AND active_scan.locked_until > now()
			),
			track.status::text
		from track_metadata metadata
		join tracks track on track.id = metadata.track_id
		join local_music_sources source on source.id = metadata.source_id
		join library_roots root on root.id = source.root_id
		where metadata.track_id = $1
		for update of metadata, source`, job.TrackID).Scan(
		&metadata.TrackID, &metadata.SourceID, &metadata.Raw, &metadata.Overrides,
		&metadata.RawChecksum, &metadata.LastScannedAt, &metadata.UpdatedBy,
		&metadata.Version, &metadata.CreatedAt, &metadata.UpdatedAt,
		&source.ID, &source.RootID, &source.SourcePath, &source.Status,
		&source.ChecksumSHA256, &rootPath, &rootMode, &rootEnabled, &scanActive,
		&trackStatus,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("The local source for this writeback no longer exists")
	}
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("lock metadata writeback retry context: %w", err)
	}
	if source.RootID == nil || *source.RootID != rootID {
		return adminmetadata.WritebackJob{}, apperror.Conflict(
			apperror.CodeResourceConflict,
			"The writeback source moved to a different music root",
			nil,
		)
	}
	var mappingCount int
	if err := tx.QueryRow(ctx, `
		select count(*)::int
		from local_music_source_tracks where source_id = $1`, source.ID).Scan(&mappingCount); err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("inspect retried metadata source mappings: %w", err)
	}
	if err := adminmetadata.EvaluateWritebackEligibility(tagwriteback.SourceContext{
		HasSource: true, TrackStatus: trackStatus, RootMode: rootMode,
		RootEnabled: rootEnabled, ScanActive: scanActive, SourceStatus: source.Status,
		SourcePath: source.SourcePath, MappingCount: mappingCount,
	}, job.TrackID); err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	document, err := metatags.DecodeDocument(metadata.Raw, metadata.Overrides)
	if err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	snapshotJSON, err := metatags.EncodeJSON(document.Effective)
	if err != nil {
		return adminmetadata.WritebackJob{}, err
	}
	command, err := tx.Exec(ctx, `
		update metadata_writeback_jobs set
			source_id = $3, requested_by = $4, reason = $5,
			metadata_snapshot = $6::jsonb, metadata_version = $7,
			expected_source_checksum = $8,
			root_path_snapshot = $9, source_path_snapshot = $10,
			status = 'PENDING', attempts = 0,
			cancel_requested = false, attempt_id = null,
			stage = 'QUEUED',
			locked_by = null, locked_until = null, next_attempt_at = now(),
			started_at = null, completed_at = null,
			output_checksum_sha256 = null,
			last_error_code = null, last_error = null,
			version = version + 1, updated_at = now()
		where id = $1 and version = $2`, job.ID, job.Version, source.ID,
		actorID, input.Reason, string(snapshotJSON), metadata.Version,
		source.ChecksumSHA256, rootPath, source.SourcePath)
	if err != nil {
		if uniqueViolation(err) {
			return adminmetadata.WritebackJob{}, apperror.Conflict(
				apperror.CodeResourceConflict,
				"A metadata writeback is already active for this source",
				nil,
			)
		}
		return adminmetadata.WritebackJob{}, fmt.Errorf("retry metadata writeback job: %w", err)
	}
	if command.RowsAffected() != 1 {
		return adminmetadata.WritebackJob{}, writebackVersionConflict(input.ExpectedVersion, job.Version)
	}
	if err := tx.Commit(ctx); err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("commit metadata writeback retry: %w", err)
	}
	return repository.FindWriteback(ctx, jobID)
}

func lockedWriteback(ctx context.Context, tx pgx.Tx, jobID string) (adminmetadata.WritebackJob, error) {
	job, err := scanWriteback(tx.QueryRow(ctx, `
		select `+writebackColumns+` from metadata_writeback_jobs where id = $1 for update`, jobID))
	if errors.Is(err, pgx.ErrNoRows) {
		return adminmetadata.WritebackJob{}, apperror.NotFound("Metadata writeback job was not found")
	}
	if err != nil {
		return adminmetadata.WritebackJob{}, fmt.Errorf("lock metadata writeback job: %w", err)
	}
	return job, nil
}

func assertWritableSource(rootMode string, enabled, scanActive bool, sourceStatus string) error {
	return adminmetadata.TranslateMetadataError(adminmetadata.EvaluateWritebackEligibility(tagwriteback.SourceContext{
		HasSource: true, RootMode: rootMode, RootEnabled: enabled,
		ScanActive: scanActive, SourceStatus: sourceStatus,
	}, ""))
}

func metadataVersionConflict(expected, current int, trackID string) error {
	metadata := map[string]any{"expectedVersion": expected, "currentVersion": current}
	if trackID != "" {
		metadata["trackId"] = trackID
	}
	return apperror.Conflict(
		apperror.CodeVersionConflict,
		"Track metadata version is stale",
		metadata,
	)
}

func writebackVersionConflict(expected, current int) error {
	return apperror.Conflict(
		apperror.CodeVersionConflict,
		"Metadata writeback job version is stale",
		map[string]any{"expectedVersion": expected, "currentVersion": current},
	)
}

func validateWritebackCancellation(job adminmetadata.WritebackJob) error {
	if job.Status != adminmetadata.WritebackPending && job.Status != adminmetadata.WritebackProcessing {
		return apperror.Conflict(
			apperror.CodeInvalidStateTransition,
			"Only an active writeback can be cancelled",
			nil,
		)
	}
	if job.Stage == adminmetadata.StageCommitted {
		return apperror.Conflict(
			apperror.CodeInvalidStateTransition,
			"Tag writeback has already been committed and is completing temporary-file cleanup",
			nil,
		)
	}
	return nil
}

func SupportsMetadataWriteback(path string) bool {
	return tagwriteback.Supports(path)
}

func uniqueViolation(err error) bool {
	var databaseError *pgconn.PgError
	return errors.As(err, &databaseError) && databaseError.Code == "23505"
}

func uniqueNonEmpty(values []string) []string {
	seen := make(map[string]struct{}, len(values))
	result := make([]string, 0, len(values))
	for _, value := range values {
		if value == "" {
			continue
		}
		if _, duplicate := seen[value]; duplicate {
			continue
		}
		seen[value] = struct{}{}
		result = append(result, value)
	}
	return result
}

type scanRow interface{ Scan(...any) error }

type queryer interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

type executor interface {
	Exec(context.Context, string, ...any) (pgconn.CommandTag, error)
}

func scanMetadata(row scanRow, withSource bool) (adminmetadata.MetadataRecord, error) {
	var record adminmetadata.MetadataRecord
	destinations := []any{
		&record.TrackID, &record.SourceID, &record.Raw, &record.Overrides,
		&record.RawChecksum, &record.LastScannedAt, &record.UpdatedBy,
		&record.Version, &record.CreatedAt, &record.UpdatedAt,
	}
	var sourceID, rootID, sourcePath, sourceStatus, checksum *string
	var rootPath, rootMode, trackStatus *string
	var rootEnabled *bool
	var scanActive bool
	var mappingCount int
	if withSource {
		destinations = append(destinations,
			&sourceID, &rootID, &sourcePath, &sourceStatus, &checksum,
			&rootPath, &rootMode, &rootEnabled, &scanActive, &trackStatus,
			&mappingCount,
		)
	}
	if err := row.Scan(destinations...); err != nil {
		return adminmetadata.MetadataRecord{}, err
	}
	if withSource && sourceID != nil && sourcePath != nil && sourceStatus != nil && checksum != nil {
		record.Source = &adminmetadata.MetadataSourceRecord{
			ID: *sourceID, RootID: rootID, SourcePath: *sourcePath,
			Status:         *sourceStatus,
			ChecksumSHA256: *checksum, RootPath: rootPath, RootMode: rootMode,
			RootEnabled: rootEnabled, ScanActive: scanActive, TrackStatus: trackStatus,
			MappingCount: mappingCount,
		}
	}
	return record, nil
}

func scanWriteback(row scanRow) (adminmetadata.WritebackJob, error) {
	var job adminmetadata.WritebackJob
	err := row.Scan(
		&job.ID, &job.TrackID, &job.SourceID, &job.RequestedBy,
		&job.Reason, &job.MetadataSnapshot, &job.MetadataVersion,
		&job.ExpectedSourceChecksum, &job.RootPathSnapshot, &job.SourcePathSnapshot,
		&job.Status, &job.Attempts, &job.MaxAttempts,
		&job.Version, &job.CancelRequested, &job.AttemptID, &job.Stage,
		&job.LockedBy, &job.LockedUntil, &job.NextAttemptAt, &job.StartedAt,
		&job.CompletedAt,
		&job.OutputChecksumSHA256, &job.LastErrorCode, &job.LastError,
		&job.CreatedAt, &job.UpdatedAt,
	)
	return job, err
}

const metadataColumns = `
	metadata.track_id::text, metadata.source_id::text, metadata.raw_tags,
	metadata.overrides, metadata.raw_checksum_sha256, metadata.last_scanned_at,
	metadata.updated_by::text, metadata.version, metadata.created_at, metadata.updated_at`

const writebackColumns = `
	id::text, track_id::text, source_id::text, requested_by::text,
	reason, metadata_snapshot, metadata_version, expected_source_checksum,
	root_path_snapshot, source_path_snapshot,
	status::text, attempts, max_attempts, version, cancel_requested, attempt_id::text,
	stage, locked_by, locked_until, next_attempt_at, started_at, completed_at,
	output_checksum_sha256, last_error_code,
	last_error, created_at, updated_at`
