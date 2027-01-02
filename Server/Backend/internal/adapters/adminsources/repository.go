package adminsourcesadapter

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/libraryroot"
)

type Repository struct {
	database repositoryDatabase
}

type repositoryDatabase interface {
	Query(context.Context, string, ...any) (pgx.Rows, error)
	QueryRow(context.Context, string, ...any) pgx.Row
	Exec(context.Context, string, ...any) (pgconn.CommandTag, error)
	Begin(context.Context) (pgx.Tx, error)
}

var (
	_ adminsources.Store       = (*Repository)(nil)
	_ adminsources.WorkerStore = (*Repository)(nil)
)

func NewRepository(pool *pgxpool.Pool) *Repository { return &Repository{database: pool} }

func (repository *Repository) ListRootViews(ctx context.Context, query adminsources.RootQuery) ([]adminsources.RootView, int, error) {
	roots, total, err := listRoots(ctx, repository.database, query)
	if err != nil {
		return nil, 0, err
	}
	rootIDs := make([]string, 0, len(roots))
	for _, root := range roots {
		rootIDs = append(rootIDs, root.ID)
	}
	counts, err := repository.rootCounts(ctx, rootIDs)
	if err != nil {
		return nil, 0, err
	}
	runs, err := repository.latestRuns(ctx, rootIDs)
	if err != nil {
		return nil, 0, err
	}
	activeRoots, err := repository.activeScanRoots(ctx, rootIDs)
	if err != nil {
		return nil, 0, err
	}
	views := make([]adminsources.RootView, 0, len(roots))
	for _, root := range roots {
		view := adminsources.RootView{Root: root, Counts: counts[root.ID], ScanActive: activeRoots[root.ID]}
		if run, exists := runs[root.ID]; exists {
			copy := run
			view.LatestRun = &copy
		}
		views = append(views, view)
	}
	return views, total, nil
}

func (repository *Repository) FindRootView(ctx context.Context, rootID string) (adminsources.RootView, error) {
	root, err := repository.FindRoot(ctx, rootID)
	if err != nil {
		return adminsources.RootView{}, err
	}
	counts, err := rootCount(ctx, repository.database, rootID)
	if err != nil {
		return adminsources.RootView{}, err
	}
	view := adminsources.RootView{Root: root, Counts: counts}
	run, err := scanRun(repository.database.QueryRow(ctx, `
		SELECT `+scanRunColumns+` FROM library_scan_runs
		WHERE root_id=$1 ORDER BY created_at DESC, id DESC LIMIT 1`, rootID))
	if err == nil {
		view.LatestRun = &run
	} else if !errors.Is(err, pgx.ErrNoRows) {
		return adminsources.RootView{}, fmt.Errorf("find latest library scan: %w", err)
	}
	if err := repository.database.QueryRow(ctx, `SELECT EXISTS(
		SELECT 1 FROM library_scan_runs
		WHERE root_id=$1 AND (status='PENDING' OR (status='RUNNING' AND locked_until > now())))`, rootID).Scan(&view.ScanActive); err != nil {
		return adminsources.RootView{}, fmt.Errorf("find active library scan: %w", err)
	}
	return view, nil
}

func (repository *Repository) FindRoot(ctx context.Context, rootID string) (adminsources.Root, error) {
	root, err := scanRoot(repository.database.QueryRow(ctx,
		`SELECT `+rootColumns+` FROM library_roots WHERE id=$1`, rootID))
	if errors.Is(err, pgx.ErrNoRows) {
		return adminsources.Root{}, apperror.NotFound("Music source was not found")
	}
	if err != nil {
		return adminsources.Root{}, fmt.Errorf("find music source: %w", err)
	}
	return root, nil
}

func (repository *Repository) CreateRoot(
	ctx context.Context,
	mutation libraryroot.Spec,
) (adminsources.RootView, error) {
	includePatterns, excludePatterns, err := encodePatterns(mutation)
	if err != nil {
		return adminsources.RootView{}, err
	}
	transaction, err := repository.database.Begin(ctx)
	if err != nil {
		return adminsources.RootView{}, fmt.Errorf("begin music source creation: %w", err)
	}
	defer transaction.Rollback(ctx)
	root, err := scanRoot(transaction.QueryRow(ctx, `
		INSERT INTO library_roots (
			name,path,normalized_path,mode,configuration_managed,enabled,scan_on_startup,
			scan_interval_minutes,include_patterns,exclude_patterns,status
		) VALUES ($1,$2,$3,$4,false,$5,$6,$7,$8::jsonb,$9::jsonb,$10)
		RETURNING `+rootColumns,
		mutation.Name, mutation.Path, mutation.NormalizedPath, mutation.Mode,
		mutation.Enabled, mutation.ScanOnStartup, mutation.ScanIntervalMinutes,
		includePatterns, excludePatterns, mutation.Status,
	))
	if err != nil {
		if isUniqueViolation(err) {
			return adminsources.RootView{}, apperror.Conflict(apperror.CodeResourceConflict, "Music source path already exists", nil)
		}
		return adminsources.RootView{}, fmt.Errorf("create music source: %w", err)
	}
	if err := transaction.Commit(ctx); err != nil {
		return adminsources.RootView{}, fmt.Errorf("commit music source creation: %w", err)
	}
	return repository.FindRootView(ctx, root.ID)
}

func (repository *Repository) UpdateRoot(ctx context.Context, command adminsources.UpdateRootCommand) (adminsources.RootView, error) {
	includePatterns, excludePatterns, err := encodePatterns(command.Mutation)
	if err != nil {
		return adminsources.RootView{}, err
	}
	transaction, err := repository.database.Begin(ctx)
	if err != nil {
		return adminsources.RootView{}, fmt.Errorf("begin music source update: %w", err)
	}
	defer transaction.Rollback(ctx)
	locked, err := scanRoot(transaction.QueryRow(ctx,
		`SELECT `+rootColumns+` FROM library_roots WHERE id=$1 FOR UPDATE`, command.RootID))
	if errors.Is(err, pgx.ErrNoRows) {
		return adminsources.RootView{}, apperror.NotFound("Music source was not found")
	}
	if err != nil {
		return adminsources.RootView{}, fmt.Errorf("lock music source update: %w", err)
	}
	if locked.Version != command.ExpectedVersion {
		return adminsources.RootView{}, adminsources.VersionConflict(command.ExpectedVersion, locked.Version)
	}
	if locked.NormalizedPath != command.Mutation.NormalizedPath {
		var writeback bool
		if err := transaction.QueryRow(ctx, `SELECT EXISTS(
			SELECT 1 FROM metadata_writeback_jobs job
			JOIN local_music_sources source ON source.id=job.source_id
			WHERE source.root_id=$1
			  AND job.status IN ('PENDING','PROCESSING')
		)`, command.RootID).Scan(&writeback); err != nil {
			return adminsources.RootView{}, fmt.Errorf("check music source writeback before path update: %w", err)
		}
		if writeback {
			return adminsources.RootView{}, apperror.Conflict(
				apperror.CodeInvalidStateTransition,
				"Complete or cancel active Tag writeback before changing this source path", nil,
			)
		}
	}
	var activeID, activeStatus string
	err = transaction.QueryRow(ctx, `
		SELECT id,status::text FROM library_scan_runs
		WHERE root_id=$1 AND status IN ('PENDING','RUNNING') LIMIT 1 FOR UPDATE`, command.RootID,
	).Scan(&activeID, &activeStatus)
	if err != nil && !errors.Is(err, pgx.ErrNoRows) {
		return adminsources.RootView{}, fmt.Errorf("check active music source scan: %w", err)
	}
	active := err == nil
	if active && command.Mutation.Enabled {
		return adminsources.RootView{}, apperror.Conflict(
			apperror.CodeInvalidStateTransition,
			"Cancel the active scan before modifying this source", nil,
		)
	}
	now := time.Now().UTC()
	if active {
		if activeStatus == string(adminsources.ScanStatusPending) {
			_, err = transaction.Exec(ctx, `UPDATE library_scan_runs SET
				cancel_requested=true,status='CANCELLED',completed_at=$2,
				locked_by=NULL,locked_until=NULL,heartbeat_at=NULL,updated_at=$2 WHERE id=$1`, activeID, now)
		} else {
			_, err = transaction.Exec(ctx,
				`UPDATE library_scan_runs SET cancel_requested=true,updated_at=$2 WHERE id=$1`, activeID, now)
		}
		if err != nil {
			return adminsources.RootView{}, fmt.Errorf("cancel active music source scan for update: %w", err)
		}
	}
	status := locked.Status
	if !command.Mutation.Enabled {
		status = libraryroot.StatusDisabled
	} else if locked.Status == libraryroot.StatusDisabled {
		status = libraryroot.StatusUnknown
	}
	root, err := scanRoot(transaction.QueryRow(ctx, `
		UPDATE library_roots SET
			name=$2,path=$3,normalized_path=$4,mode=$5,configuration_managed=false,
			enabled=$6,scan_on_startup=$7,scan_interval_minutes=$8,
			include_patterns=$9::jsonb,exclude_patterns=$10::jsonb,status=$11,
			version=version+1,updated_at=$12
		WHERE id=$1 AND version=$13 RETURNING `+rootColumns,
		command.RootID, command.Mutation.Name, command.Mutation.Path, command.Mutation.NormalizedPath,
		command.Mutation.Mode, command.Mutation.Enabled, command.Mutation.ScanOnStartup,
		command.Mutation.ScanIntervalMinutes, includePatterns, excludePatterns, status, now,
		command.ExpectedVersion,
	))
	if errors.Is(err, pgx.ErrNoRows) {
		return adminsources.RootView{}, adminsources.VersionConflict(command.ExpectedVersion, locked.Version)
	}
	if err != nil {
		if isUniqueViolation(err) {
			return adminsources.RootView{}, apperror.Conflict(apperror.CodeResourceConflict, "Music source path already exists", nil)
		}
		return adminsources.RootView{}, fmt.Errorf("update music source: %w", err)
	}
	if locked.ConfigurationManaged && locked.NormalizedPath != command.Mutation.NormalizedPath {
		if err := dismissDefaultRootPath(ctx, transaction, locked.NormalizedPath); err != nil {
			return adminsources.RootView{}, fmt.Errorf("dismiss replaced default music source path: %w", err)
		}
	}
	if err := transaction.Commit(ctx); err != nil {
		return adminsources.RootView{}, fmt.Errorf("commit music source update: %w", err)
	}
	return repository.FindRootView(ctx, root.ID)
}

func (repository *Repository) DeleteRoot(ctx context.Context, command adminsources.DeleteRootCommand) error {
	transaction, err := repository.database.Begin(ctx)
	if err != nil {
		return fmt.Errorf("begin music source deletion: %w", err)
	}
	defer transaction.Rollback(ctx)
	root, err := scanRoot(transaction.QueryRow(ctx,
		`SELECT `+rootColumns+` FROM library_roots WHERE id=$1 FOR UPDATE`, command.RootID))
	if errors.Is(err, pgx.ErrNoRows) {
		return apperror.NotFound("Music source was not found")
	}
	if err != nil {
		return fmt.Errorf("lock music source deletion: %w", err)
	}
	if root.Version != command.ExpectedVersion {
		return adminsources.VersionConflict(command.ExpectedVersion, root.Version)
	}
	var active bool
	if err := transaction.QueryRow(ctx, `SELECT EXISTS(
		SELECT 1 FROM library_scan_runs WHERE root_id=$1 AND status IN ('PENDING','RUNNING'))`, command.RootID).Scan(&active); err != nil {
		return fmt.Errorf("check active music source scan for deletion: %w", err)
	}
	if active {
		return apperror.Conflict(apperror.CodeInvalidStateTransition, "Cancel the active scan before deleting this source", nil)
	}
	var writeback bool
	if err := transaction.QueryRow(ctx, `SELECT EXISTS(
		SELECT 1 FROM metadata_writeback_jobs job
		JOIN local_music_sources source ON source.id=job.source_id
		WHERE source.root_id=$1 AND job.status IN ('PENDING','PROCESSING')
	)`, command.RootID).Scan(&writeback); err != nil {
		return fmt.Errorf("check active music source writeback: %w", err)
	}
	if writeback {
		return apperror.Conflict(apperror.CodeInvalidStateTransition,
			"Complete or cancel active Tag writeback before deleting this source", nil)
	}
	// Collect the catalog rows before deleting the root. The root cascade
	// removes local_music_sources and their mappings, after which only tracks
	// that are no longer backed by another source can be deleted.
	rootTrackIDs, err := queryRootTrackIDs(ctx, transaction, command.RootID)
	if err != nil {
		return err
	}
	if _, err := transaction.Exec(ctx, `DELETE FROM library_roots WHERE id=$1`, command.RootID); err != nil {
		return fmt.Errorf("delete music source: %w", err)
	}
	if _, err := deleteOrphanedTracks(ctx, transaction, rootTrackIDs); err != nil {
		return fmt.Errorf("delete music source catalog: %w", err)
	}
	if err := dismissDefaultRootPath(ctx, transaction, root.NormalizedPath); err != nil {
		return fmt.Errorf("record dismissed music source path: %w", err)
	}
	if err := transaction.Commit(ctx); err != nil {
		return fmt.Errorf("commit music source deletion: %w", err)
	}
	return nil
}

func (repository *Repository) ListFiles(
	ctx context.Context,
	rootID string,
	query adminsources.FileQuery,
) ([]adminsources.SourceFile, int, error) {
	if _, err := repository.FindRoot(ctx, rootID); err != nil {
		return nil, 0, err
	}
	limit := query.Limit
	if limit <= 0 {
		limit = 25
	}
	conditions := []string{"source.root_id=$1"}
	arguments := []any{rootID}
	if strings.TrimSpace(query.Query) != "" {
		arguments = append(arguments, "%"+strings.TrimSpace(query.Query)+"%")
		conditions = append(conditions, fmt.Sprintf("source.source_path ILIKE $%d", len(arguments)))
	}
	if query.Status != "" {
		arguments = append(arguments, query.Status)
		conditions = append(conditions, fmt.Sprintf("source.status=$%d", len(arguments)))
	}
	baseWhere := strings.Join(conditions, " AND ")
	countArguments := append([]any(nil), arguments...)
	where := baseWhere
	if query.After != nil {
		pathPosition := len(arguments) + 1
		idPosition := len(arguments) + 2
		arguments = append(arguments, query.After.Path, query.After.ID)
		where += fmt.Sprintf(" AND (source.source_path, source.id) > ($%d, $%d)", pathPosition, idPosition)
	}
	var total int
	if query.TotalHint != nil {
		if *query.TotalHint < 0 {
			return nil, 0, fmt.Errorf("pagination total hint is invalid")
		}
		total = *query.TotalHint
	} else if err := repository.database.QueryRow(ctx,
		`SELECT count(*)::int FROM local_music_sources source WHERE `+baseWhere, countArguments...).Scan(&total); err != nil {
		return nil, 0, fmt.Errorf("count music source files: %w", err)
	}
	limitPosition := len(arguments) + 1
	arguments = append(arguments, limit)
	statement := `
		SELECT source.id,source.source_path,source.status,source.last_error,
			source.size_bytes,source.modified_at,COALESCE(track.id::text, ''),
			COALESCE(track.title, ''),COALESCE(track.status::text, ''),
			(SELECT count(*)::int FROM local_music_source_tracks count_mapping
			 WHERE count_mapping.source_id=source.id) AS track_count
		FROM local_music_sources source
		LEFT JOIN LATERAL (
			SELECT mapping.track_id FROM local_music_source_tracks mapping
			WHERE mapping.source_id=source.id ORDER BY mapping.track_id LIMIT 1
		) mapping ON true
		LEFT JOIN tracks track ON track.id=mapping.track_id
		WHERE ` + where + `
		ORDER BY source.source_path ASC, source.id ASC LIMIT $` + fmt.Sprint(limitPosition)
	rows, err := repository.database.Query(ctx, statement, arguments...)
	if err != nil {
		return nil, 0, fmt.Errorf("list music source files: %w", err)
	}
	defer rows.Close()
	files := make([]adminsources.SourceFile, 0)
	for rows.Next() {
		var file adminsources.SourceFile
		if err := rows.Scan(
			&file.ID, &file.Path, &file.Status, &file.LastError, &file.SizeBytes, &file.ModifiedAt,
			&file.TrackID, &file.TrackTitle, &file.TrackStatus, &file.TrackCount,
		); err != nil {
			return nil, 0, fmt.Errorf("scan music source file: %w", err)
		}
		files = append(files, file)
	}
	if err := rows.Err(); err != nil {
		return nil, 0, fmt.Errorf("iterate music source files: %w", err)
	}
	return files, total, nil
}

func (repository *Repository) ProcessingSummary(ctx context.Context, rootID string) (adminsources.ProcessingSummary, error) {
	if _, err := repository.FindRoot(ctx, rootID); err != nil {
		return adminsources.ProcessingSummary{}, err
	}
	return adminsources.ProcessingSummary{Jobs: []adminsources.ProcessingJob{}}, nil
}

func (repository *Repository) ListRuns(
	ctx context.Context,
	rootID string,
	query adminsources.PageQuery,
) ([]adminsources.ScanRun, int, error) {
	if _, err := repository.FindRoot(ctx, rootID); err != nil {
		return nil, 0, err
	}
	limit := query.Limit
	if limit <= 0 {
		limit = 25
	}
	var total int
	if query.TotalHint != nil {
		if *query.TotalHint < 0 {
			return nil, 0, fmt.Errorf("pagination total hint is invalid")
		}
		total = *query.TotalHint
	} else if err := repository.database.QueryRow(ctx,
		`SELECT count(*)::int FROM library_scan_runs WHERE root_id=$1`, rootID).Scan(&total); err != nil {
		return nil, 0, fmt.Errorf("count music source scans: %w", err)
	}
	arguments := []any{rootID}
	where := "root_id=$1"
	if query.After != nil {
		createdAtPosition := len(arguments) + 1
		idPosition := len(arguments) + 2
		arguments = append(arguments, query.After.CreatedAt, query.After.ID)
		where += fmt.Sprintf(" AND (created_at < $%d::timestamptz OR (created_at = $%d::timestamptz AND id < $%d))", createdAtPosition, createdAtPosition, idPosition)
	}
	limitPosition := len(arguments) + 1
	arguments = append(arguments, limit)
	statement := `SELECT ` + scanRunColumns + `
		FROM library_scan_runs WHERE ` + where + ` ORDER BY created_at DESC,id DESC LIMIT $` + fmt.Sprint(limitPosition)
	rows, err := repository.database.Query(ctx, statement, arguments...)
	if err != nil {
		return nil, 0, fmt.Errorf("list music source scans: %w", err)
	}
	defer rows.Close()
	runs := make([]adminsources.ScanRun, 0)
	for rows.Next() {
		run, err := scanRun(rows)
		if err != nil {
			return nil, 0, fmt.Errorf("scan music source scan: %w", err)
		}
		runs = append(runs, run)
	}
	if err := rows.Err(); err != nil {
		return nil, 0, fmt.Errorf("iterate music source scans: %w", err)
	}
	return runs, total, nil
}

func (repository *Repository) FindRun(ctx context.Context, rootID, runID string) (adminsources.ScanRun, error) {
	if _, err := repository.FindRoot(ctx, rootID); err != nil {
		return adminsources.ScanRun{}, err
	}
	run, err := scanRun(repository.database.QueryRow(ctx, `SELECT `+scanRunColumns+`
		FROM library_scan_runs WHERE id=$1 AND root_id=$2`, runID, rootID))
	if errors.Is(err, pgx.ErrNoRows) {
		return adminsources.ScanRun{}, apperror.NotFound("Library scan was not found")
	}
	if err != nil {
		return adminsources.ScanRun{}, fmt.Errorf("find music source scan: %w", err)
	}
	return run, nil
}

func (repository *Repository) EnqueueScan(ctx context.Context, command adminsources.EnqueueScanCommand) (adminsources.ScanRun, error) {
	transaction, err := repository.database.Begin(ctx)
	if err != nil {
		return adminsources.ScanRun{}, fmt.Errorf("begin music source scan enqueue: %w", err)
	}
	defer transaction.Rollback(ctx)
	root, err := scanRoot(transaction.QueryRow(ctx,
		`SELECT `+rootColumns+` FROM library_roots WHERE id=$1 FOR UPDATE`, command.RootID))
	if errors.Is(err, pgx.ErrNoRows) {
		return adminsources.ScanRun{}, apperror.NotFound("Music source was not found")
	}
	if err != nil {
		return adminsources.ScanRun{}, fmt.Errorf("lock music source scan enqueue: %w", err)
	}
	if !root.Enabled {
		return adminsources.ScanRun{}, apperror.Conflict(apperror.CodeInvalidStateTransition, "Disabled sources cannot be scanned", nil)
	}
	confirmEmpty := command.ConfirmEmptyCleanupRunID != ""
	if confirmEmpty {
		if command.ActorID == nil || command.Deduplicate {
			return adminsources.ScanRun{}, apperror.Validation("需要管理员明确确认清理缺失曲目。")
		}
		var valid bool
		if err := transaction.QueryRow(ctx, `SELECT COALESCE((
			SELECT id = $2 AND root_version = $3 AND status = 'FAILED' AND last_error_code = $4
			FROM library_scan_runs WHERE root_id = $1
			ORDER BY created_at DESC, id DESC LIMIT 1
		), false)`, command.RootID, command.ConfirmEmptyCleanupRunID, root.Version, adminsources.ScanEmptyCleanupRequiredCode).Scan(&valid); err != nil {
			return adminsources.ScanRun{}, fmt.Errorf("check empty scan cleanup confirmation: %w", err)
		}
		if !valid {
			return adminsources.ScanRun{}, apperror.Conflict(apperror.CodeResourceConflict, "扫描记录或音源配置已变化，请刷新后重新确认清理。", nil)
		}
	}
	run, err := scanRun(transaction.QueryRow(ctx, `INSERT INTO library_scan_runs(root_id,root_version,triggered_by,confirm_empty_cleanup,created_at,updated_at)
		SELECT $1,$2,$3,$4,stamp.at,stamp.at FROM (SELECT clock_timestamp() AS at) stamp
		ON CONFLICT DO NOTHING RETURNING `+scanRunColumns,
		command.RootID, root.Version, command.ActorID, confirmEmpty))
	if errors.Is(err, pgx.ErrNoRows) {
		if command.Deduplicate {
			active, lookupErr := scanRun(transaction.QueryRow(ctx, `SELECT `+scanRunColumns+`
				FROM library_scan_runs WHERE root_id=$1 AND status IN ('PENDING','RUNNING') LIMIT 1`, command.RootID))
			if lookupErr == nil {
				if err := reconcileRootScanState(ctx, transaction, command.RootID, active.RootVersion, active.Status, nil, time.Now().UTC()); err != nil {
					return adminsources.ScanRun{}, err
				}
				if err := transaction.Commit(ctx); err != nil {
					return adminsources.ScanRun{}, fmt.Errorf("commit deduplicated music source scan enqueue: %w", err)
				}
				return active, nil
			}
			if !errors.Is(lookupErr, pgx.ErrNoRows) {
				return adminsources.ScanRun{}, fmt.Errorf("find deduplicated music source scan: %w", lookupErr)
			}
		}
		return adminsources.ScanRun{}, apperror.Conflict(apperror.CodeResourceConflict, "A scan is already queued for this source", nil)
	}
	if err != nil {
		return adminsources.ScanRun{}, fmt.Errorf("enqueue music source scan: %w", err)
	}
	if err := reconcileRootScanState(ctx, transaction, command.RootID, run.RootVersion, run.Status, nil, time.Now().UTC()); err != nil {
		return adminsources.ScanRun{}, err
	}
	if err := transaction.Commit(ctx); err != nil {
		return adminsources.ScanRun{}, fmt.Errorf("commit music source scan enqueue: %w", err)
	}
	return run, nil
}

func (repository *Repository) CancelScan(ctx context.Context, command adminsources.CancelScanCommand) error {
	transaction, err := repository.database.Begin(ctx)
	if err != nil {
		return fmt.Errorf("begin music source scan cancellation: %w", err)
	}
	defer transaction.Rollback(ctx)
	run, err := scanRun(transaction.QueryRow(ctx, `SELECT `+scanRunColumns+`
		FROM library_scan_runs WHERE id=$1 AND root_id=$2 FOR UPDATE`, command.RunID, command.RootID))
	if errors.Is(err, pgx.ErrNoRows) || (err == nil && run.Status != adminsources.ScanStatusPending && run.Status != adminsources.ScanStatusRunning) {
		return apperror.NotFound("Active library scan was not found")
	}
	if err != nil {
		return fmt.Errorf("lock music source scan cancellation: %w", err)
	}
	now := time.Now().UTC()
	if run.Status == adminsources.ScanStatusPending {
		if _, err := transaction.Exec(ctx, `UPDATE library_scan_runs SET
			cancel_requested=true,status='CANCELLED',completed_at=$2,locked_by=NULL,
			locked_until=NULL,heartbeat_at=NULL,updated_at=$2 WHERE id=$1`, run.ID, now); err != nil {
			return fmt.Errorf("cancel pending music source scan: %w", err)
		}
		if err := reconcileRootScanState(ctx, transaction, command.RootID, run.RootVersion, adminsources.ScanStatusCancelled, nil, now); err != nil {
			return err
		}
	} else if _, err := transaction.Exec(ctx,
		`UPDATE library_scan_runs SET cancel_requested=true,updated_at=$2 WHERE id=$1`, run.ID, now); err != nil {
		return fmt.Errorf("request running music source scan cancellation: %w", err)
	} else if err := reconcileRootScanState(ctx, transaction, command.RootID, run.RootVersion, adminsources.ScanStatusRunning, nil, now); err != nil {
		return err
	}
	if err := transaction.Commit(ctx); err != nil {
		return fmt.Errorf("commit music source scan cancellation: %w", err)
	}
	return nil
}

func (repository *Repository) InitializeScans(ctx context.Context, now time.Time) error {
	if _, err := repository.database.Exec(ctx, `UPDATE library_scan_runs SET
		status='FAILED',completed_at=$1,locked_by=NULL,locked_until=NULL,heartbeat_at=NULL,
		last_error='The scan worker lease expired before completion',last_error_code='WORKER_LEASE_EXPIRED',updated_at=$1
		WHERE status='RUNNING' AND (locked_until IS NULL OR locked_until<$1)`, now); err != nil {
		return fmt.Errorf("recover expired music source scans: %w", err)
	}
	if _, err := repository.database.Exec(ctx, `WITH latest AS (
		SELECT DISTINCT ON (root_id) root_id,status,root_version,completed_at,last_error,updated_at
		FROM library_scan_runs
		ORDER BY root_id,updated_at DESC,created_at DESC,id DESC
	)
	UPDATE library_roots AS root SET
		status = CASE
			WHEN NOT root.enabled THEN 'DISABLED'::library_root_status
			WHEN EXISTS (SELECT 1 FROM library_scan_runs active WHERE active.root_id=root.id AND active.status IN ('PENDING','RUNNING'))
				THEN 'SCANNING'::library_root_status
			WHEN latest.root_version <> root.version THEN 'UNKNOWN'::library_root_status
			WHEN latest.status='COMPLETED' THEN 'READY'::library_root_status
			WHEN latest.status='FAILED' THEN 'ERROR'::library_root_status
			WHEN root.last_error IS NOT NULL THEN 'ERROR'::library_root_status
			WHEN root.last_scan_at IS NOT NULL THEN 'READY'::library_root_status
			ELSE 'UNKNOWN'::library_root_status
		END,
		last_scan_at = CASE
			WHEN latest.status IN ('COMPLETED','FAILED') AND latest.root_version=root.version
				THEN coalesce(latest.completed_at,latest.updated_at,root.last_scan_at)
			-- A stale worker must not make a root look ready, but its terminal
			-- attempt still needs to seed an empty timestamp. Otherwise a root
			-- whose version changed during a scan can be scheduled forever.
			WHEN latest.status IN ('COMPLETED','FAILED')
				THEN coalesce(root.last_scan_at,coalesce(latest.completed_at,latest.updated_at))
			ELSE root.last_scan_at
		END,
		last_error = CASE
			WHEN latest.root_version <> root.version THEN NULL
			WHEN latest.status='COMPLETED' THEN NULL
			WHEN latest.status='FAILED' THEN latest.last_error
			ELSE root.last_error
		END,
		updated_at = GREATEST(root.updated_at,latest.updated_at)
	FROM latest
	WHERE root.id=latest.root_id`); err != nil {
		return fmt.Errorf("reconcile music source scan states after recovery: %w", err)
	}
	return nil
}

func (repository *Repository) IsDefaultRootDismissed(ctx context.Context, normalizedPath string) (bool, error) {
	return isDefaultRootPathDismissed(ctx, repository.database, normalizedPath)
}

func (repository *Repository) EnsureDefaultRoot(ctx context.Context, mutation libraryroot.Spec) (adminsources.Root, error) {
	includePatterns, excludePatterns, err := encodePatterns(mutation)
	if err != nil {
		return adminsources.Root{}, err
	}
	transaction, err := repository.database.Begin(ctx)
	if err != nil {
		return adminsources.Root{}, fmt.Errorf("begin default music source initialization: %w", err)
	}
	defer transaction.Rollback(ctx)
	if _, err := transaction.Exec(ctx, `SELECT pg_advisory_xact_lock(hashtextextended($1,0))`,
		"library-default-root"); err != nil {
		return adminsources.Root{}, fmt.Errorf("lock default music source initialization: %w", err)
	}
	// The local-library settings describe the configured default root. Match by
	// path instead of reusing an unrelated first root when more roots exist.
	root, err := scanRoot(transaction.QueryRow(ctx,
		`SELECT `+rootColumns+` FROM library_roots WHERE normalized_path=$1 FOR UPDATE`, mutation.NormalizedPath))
	if err != nil && !errors.Is(err, pgx.ErrNoRows) {
		return adminsources.Root{}, fmt.Errorf("find existing default music source: %w", err)
	}
	if errors.Is(err, pgx.ErrNoRows) {
		dismissed, dismissedErr := isDefaultRootPathDismissed(ctx, transaction, mutation.NormalizedPath)
		if dismissedErr != nil {
			return adminsources.Root{}, dismissedErr
		}
		if dismissed {
			return adminsources.Root{}, adminsources.ErrDefaultRootDismissed
		}
		root, err = scanRoot(transaction.QueryRow(ctx, `INSERT INTO library_roots(
			name,path,normalized_path,mode,configuration_managed,enabled,scan_on_startup,
			scan_interval_minutes,include_patterns,exclude_patterns,status
		) VALUES($1,$2,$3,$4,true,$5,$6,$7,$8::jsonb,$9::jsonb,$10)
		ON CONFLICT(normalized_path) DO UPDATE SET normalized_path=EXCLUDED.normalized_path
		RETURNING `+rootColumns,
			mutation.Name, mutation.Path, mutation.NormalizedPath, mutation.Mode,
			mutation.Enabled, mutation.ScanOnStartup, mutation.ScanIntervalMinutes,
			includePatterns, excludePatterns, mutation.Status,
		))
		if err != nil {
			return adminsources.Root{}, fmt.Errorf("create default music source: %w", err)
		}
	} else if root.ConfigurationManaged {
		// Only the configuration-owned default root follows LOCAL_MUSIC_* values.
		// Admin-created/edited roots retain their database state across runtime reloads.
		// Compare the decoded values in Go first: pgx binds a nil interval as an
		// untyped NULL, and relying solely on SQL IS DISTINCT FROM made a no-op
		// worker startup bump the root version and invalidate a queued scan.
		if !defaultRootMatches(root, mutation) {
			updated, updateErr := scanRoot(transaction.QueryRow(ctx, `
				UPDATE library_roots SET
					name=$2,path=$3,mode=$4,enabled=$5,scan_on_startup=$6,
					scan_interval_minutes=$7,include_patterns=$8::jsonb,exclude_patterns=$9::jsonb,
					status=CASE
						WHEN NOT $5 THEN 'DISABLED'::library_root_status
						WHEN enabled=false AND $5 THEN 'UNKNOWN'::library_root_status
						ELSE status
					END,
					version=version+1,updated_at=now()
				WHERE id=$1 AND (
					name IS DISTINCT FROM $2 OR path IS DISTINCT FROM $3 OR mode IS DISTINCT FROM $4::library_root_mode OR
					enabled IS DISTINCT FROM $5 OR scan_on_startup IS DISTINCT FROM $6 OR
					scan_interval_minutes IS DISTINCT FROM $7 OR include_patterns IS DISTINCT FROM $8::jsonb OR
					exclude_patterns IS DISTINCT FROM $9::jsonb
				)
				RETURNING `+rootColumns,
				root.ID, mutation.Name, mutation.Path, mutation.Mode, mutation.Enabled, mutation.ScanOnStartup,
				mutation.ScanIntervalMinutes, includePatterns, excludePatterns,
			))
			if updateErr == nil {
				root = updated
			} else if !errors.Is(updateErr, pgx.ErrNoRows) {
				return adminsources.Root{}, fmt.Errorf("synchronize configured default music source: %w", updateErr)
			}
		}
	}
	if err := transaction.Commit(ctx); err != nil {
		return adminsources.Root{}, fmt.Errorf("commit default music source initialization: %w", err)
	}
	return root, nil
}

func defaultRootMatches(root adminsources.Root, mutation libraryroot.Spec) bool {
	return root.Name == mutation.Name &&
		root.Path == mutation.Path &&
		root.NormalizedPath == mutation.NormalizedPath &&
		root.Mode == mutation.Mode &&
		root.Enabled == mutation.Enabled &&
		root.ScanOnStartup == mutation.ScanOnStartup &&
		optionalIntsEqual(root.ScanIntervalMinutes, mutation.ScanIntervalMinutes) &&
		stringSlicesEqual(root.IncludePatterns, mutation.IncludePatterns) &&
		stringSlicesEqual(root.ExcludePatterns, mutation.ExcludePatterns)
}

func optionalIntsEqual(left, right *int) bool {
	if left == nil || right == nil {
		return left == nil && right == nil
	}
	return *left == *right
}

func stringSlicesEqual(left, right []string) bool {
	if len(left) != len(right) {
		return false
	}
	for index := range left {
		if left[index] != right[index] {
			return false
		}
	}
	return true
}

func (repository *Repository) StartupRootIDs(ctx context.Context) ([]string, error) {
	rows, err := repository.database.Query(ctx,
		`SELECT id FROM library_roots WHERE enabled=true AND scan_on_startup=true ORDER BY name,id`)
	if err != nil {
		return nil, fmt.Errorf("list startup music sources: %w", err)
	}
	defer rows.Close()
	ids := make([]string, 0)
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			return nil, fmt.Errorf("scan startup music source: %w", err)
		}
		ids = append(ids, id)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate startup music sources: %w", err)
	}
	return ids, nil
}

func (repository *Repository) EnqueueScheduledScans(ctx context.Context, now time.Time) error {
	_, err := repository.database.Exec(ctx, `WITH inserted AS (
		INSERT INTO library_scan_runs(root_id,root_version)
		SELECT root.id,root.version FROM library_roots root
		LEFT JOIN LATERAL (
			SELECT completed_at
			FROM library_scan_runs completed
			WHERE completed.root_id=root.id AND completed.root_version=root.version AND completed.status='COMPLETED'
			ORDER BY completed_at DESC NULLS LAST,updated_at DESC,id DESC
			LIMIT 1
		) latest_completed ON true
		WHERE root.enabled=true AND root.scan_interval_minutes IS NOT NULL
		AND (
			COALESCE(root.last_scan_at,latest_completed.completed_at) IS NULL
			OR COALESCE(root.last_scan_at,latest_completed.completed_at) + make_interval(mins=>root.scan_interval_minutes) <= $1
		)
		AND NOT EXISTS(SELECT 1 FROM library_scan_runs active
			WHERE active.root_id=root.id AND active.status IN ('PENDING','RUNNING'))
		ON CONFLICT DO NOTHING
		RETURNING root_id, updated_at
	)
	UPDATE library_roots AS root
	SET status = 'SCANNING'::library_root_status,
		last_error = NULL,
		updated_at = GREATEST(root.updated_at, inserted.updated_at)
	FROM inserted
	WHERE root.id = inserted.root_id AND root.enabled = true`, now)
	if err != nil {
		return fmt.Errorf("enqueue scheduled music source scans: %w", err)
	}
	return nil
}

func (repository *Repository) ClaimNextScan(
	ctx context.Context,
	workerID string,
	now time.Time,
	lease time.Duration,
) (*adminsources.ClaimedScan, error) {
	transaction, err := repository.database.Begin(ctx)
	if err != nil {
		return nil, fmt.Errorf("begin music source scan claim: %w", err)
	}
	defer transaction.Rollback(ctx)
	run, err := scanRun(transaction.QueryRow(ctx, `SELECT `+scanRunColumns+`
		FROM library_scan_runs run
		WHERE (run.status='PENDING' OR (run.status='RUNNING' AND run.locked_until<$1))
		AND NOT EXISTS (
			SELECT 1 FROM metadata_writeback_jobs writeback
			JOIN local_music_sources source ON source.id=writeback.source_id
			WHERE source.root_id=run.root_id AND writeback.status IN ('PENDING','PROCESSING')
		)
		ORDER BY run.created_at ASC,run.id ASC FOR UPDATE OF run SKIP LOCKED LIMIT 1`, now))
	if errors.Is(err, pgx.ErrNoRows) {
		if err := transaction.Commit(ctx); err != nil {
			return nil, fmt.Errorf("commit empty music source scan claim: %w", err)
		}
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("select music source scan claim: %w", err)
	}
	root, err := scanRoot(transaction.QueryRow(ctx,
		`SELECT `+rootColumns+` FROM library_roots WHERE id=$1 FOR UPDATE`, run.RootID))
	if err != nil && !errors.Is(err, pgx.ErrNoRows) {
		return nil, fmt.Errorf("lock claimed music source: %w", err)
	}
	invalid := errors.Is(err, pgx.ErrNoRows) || !root.Enabled || root.Version != run.RootVersion || run.CancelRequested
	if !invalid {
		var writebackActive bool
		if err := transaction.QueryRow(ctx, `SELECT EXISTS(
			SELECT 1 FROM metadata_writeback_jobs writeback
			JOIN local_music_sources source ON source.id=writeback.source_id
			WHERE source.root_id=$1 AND writeback.status IN ('PENDING','PROCESSING')
		)`, root.ID).Scan(&writebackActive); err != nil {
			return nil, fmt.Errorf("check claimed music source writeback: %w", err)
		}
		if writebackActive {
			if err := transaction.Commit(ctx); err != nil {
				return nil, fmt.Errorf("commit deferred music source scan claim: %w", err)
			}
			return nil, nil
		}
	}
	if invalid {
		var lastError *string
		if err == nil && !root.Enabled {
			value := "Music source was disabled"
			lastError = &value
		}
		run, err = scanRun(transaction.QueryRow(ctx, `UPDATE library_scan_runs SET
			status='CANCELLED',cancel_requested=true,completed_at=$2,locked_by=NULL,
			locked_until=NULL,heartbeat_at=NULL,last_error=$3,updated_at=$2 WHERE id=$1
			RETURNING `+scanRunColumns, run.ID, now, lastError))
		if err != nil {
			return nil, fmt.Errorf("cancel invalid music source scan claim: %w", err)
		}
		if err := reconcileRootScanState(ctx, transaction, run.RootID, run.RootVersion, adminsources.ScanStatusCancelled, lastError, now); err != nil {
			return nil, err
		}
		if err := transaction.Commit(ctx); err != nil {
			return nil, fmt.Errorf("commit invalid music source scan claim: %w", err)
		}
		return &adminsources.ClaimedScan{Run: run, Root: root}, nil
	}
	attemptID := uuid.NewString()
	lockedUntil := now.Add(lease)
	run, err = scanRun(transaction.QueryRow(ctx, `UPDATE library_scan_runs SET
		status='RUNNING',attempt_id=$2,locked_by=$3,locked_until=$4,heartbeat_at=$5,
		discovered_files=0,processed_files=0,failed_files=0,
		started_at=COALESCE(started_at,$5),completed_at=NULL,last_error=NULL,last_error_code=NULL,updated_at=$5
		WHERE id=$1 RETURNING `+scanRunColumns, run.ID, attemptID, workerID, lockedUntil, now))
	if err != nil {
		return nil, fmt.Errorf("claim music source scan: %w", err)
	}
	if err := reconcileRootScanState(ctx, transaction, root.ID, run.RootVersion, adminsources.ScanStatusRunning, nil, now); err != nil {
		return nil, err
	}
	if err := transaction.Commit(ctx); err != nil {
		return nil, fmt.Errorf("commit music source scan claim: %w", err)
	}
	return &adminsources.ClaimedScan{Run: run, Root: root}, nil
}

func (repository *Repository) HeartbeatScan(
	ctx context.Context,
	runID, attemptID, workerID string,
	now time.Time,
	lease time.Duration,
) (bool, error) {
	command, err := repository.database.Exec(ctx, `UPDATE library_scan_runs SET
		heartbeat_at=$4,locked_until=$5
		WHERE id=$1 AND status='RUNNING' AND attempt_id=$2 AND locked_by=$3`,
		runID, attemptID, workerID, now, now.Add(lease))
	if err != nil {
		return false, fmt.Errorf("heartbeat music source scan: %w", err)
	}
	return command.RowsAffected() == 1, nil
}

func (repository *Repository) ScanControl(
	ctx context.Context,
	runID, attemptID, workerID string,
) (bool, bool, error) {
	var status adminsources.ScanStatus
	var lockedBy *string
	var cancelRequested bool
	err := repository.database.QueryRow(ctx, `SELECT status,locked_by,cancel_requested
		FROM library_scan_runs WHERE id=$1 AND attempt_id=$2`, runID, attemptID).Scan(&status, &lockedBy, &cancelRequested)
	if errors.Is(err, pgx.ErrNoRows) {
		return true, false, nil
	}
	if err != nil {
		return false, false, fmt.Errorf("read music source scan control: %w", err)
	}
	owned := status == adminsources.ScanStatusRunning && lockedBy != nil && *lockedBy == workerID
	return cancelRequested || !owned, owned, nil
}

func (repository *Repository) SaveScanUpdate(
	ctx context.Context, lease adminsources.ScanLease, update adminsources.ScanUpdate, now time.Time,
) (bool, error) {
	switch update.Status {
	case adminsources.ScanStatusRunning, adminsources.ScanStatusCompleted, adminsources.ScanStatusFailed,
		adminsources.ScanStatusPending, adminsources.ScanStatusCancelled:
	default:
		return false, errors.New("invalid scan update status")
	}
	progress := update.Progress
	if progress.FailedFiles < len(update.FileFailures) || progress.ProcessedFiles < progress.FailedFiles ||
		progress.DiscoveredFiles < progress.ProcessedFiles {
		return false, errors.New("invalid scan update counters")
	}
	var lastError, lastErrorCode *string
	if update.Failure != nil {
		lastError, lastErrorCode = &update.Failure.Detail, &update.Failure.Code
	}
	paths := make([]string, len(update.FileFailures))
	stages := make([]string, len(update.FileFailures))
	codes := make([]string, len(update.FileFailures))
	for i, failure := range update.FileFailures {
		paths[i], stages[i], codes[i] = failure.Path, string(failure.Stage), string(failure.Code)
	}

	// Running updates are one statement. A terminal update also reconciles
	// the root, so it holds the same transaction through both statements.
	db := repository.database
	var tx pgx.Tx
	if update.Status != adminsources.ScanStatusRunning {
		var err error
		tx, err = db.Begin(ctx)
		if err != nil {
			return false, fmt.Errorf("begin music source scan finalization: %w", err)
		}
		defer tx.Rollback(ctx)
		db = tx
	}
	var rootID string
	var rootVersion int
	err := db.QueryRow(ctx, `
		WITH owned AS (
			UPDATE library_scan_runs SET
				discovered_files=$4,processed_files=$5,failed_files=$6,updated_at=$7::timestamptz,
				status=$11::library_scan_status,last_error=$12,last_error_code=$13,
				completed_at=CASE WHEN $11::library_scan_status NOT IN ('PENDING','RUNNING') THEN $7::timestamptz END,
				locked_by=CASE WHEN $11::library_scan_status='RUNNING' THEN locked_by END,
				locked_until=CASE WHEN $11::library_scan_status='RUNNING' THEN locked_until END,
				heartbeat_at=CASE WHEN $11::library_scan_status='RUNNING' THEN heartbeat_at END
			WHERE id=$1 AND status='RUNNING' AND attempt_id=$2 AND locked_by=$3
			  AND failed_files=$6::integer-cardinality($8::text[])
			  AND processed_files<=$5 AND discovered_files<=$4
			RETURNING id,attempt_id,failed_files,root_id,root_version
		), recorded AS (
			INSERT INTO library_scan_file_failures(run_id,attempt_id,ordinal,source_path,stage,error_code)
			SELECT owned.id,owned.attempt_id,owned.failed_files-cardinality($8::text[])+item.n,
			       item.path,item.stage,item.code
			FROM owned CROSS JOIN unnest($8::text[],$9::text[],$10::text[])
				WITH ORDINALITY AS item(path,stage,code,n)
		)
		SELECT root_id,root_version FROM owned`,
		lease.RunID, lease.AttemptID, lease.WorkerID, progress.DiscoveredFiles, progress.ProcessedFiles,
		progress.FailedFiles, now, paths, stages, codes, update.Status, lastError, lastErrorCode,
	).Scan(&rootID, &rootVersion)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, fmt.Errorf("save music source scan update: %w", err)
	}
	if tx == nil {
		return true, nil
	}
	if err := reconcileRootScanState(ctx, tx, rootID, rootVersion, update.Status, lastError, now); err != nil {
		return false, err
	}
	if err := tx.Commit(ctx); err != nil {
		return false, fmt.Errorf("commit music source scan finalization: %w", err)
	}
	return true, nil
}

func (repository *Repository) ListScanFailures(
	ctx context.Context, query adminsources.ScanFailureQuery,
) ([]adminsources.ScanFileFailure, error) {
	rows, err := repository.database.Query(ctx, `
		SELECT source_path,stage,error_code FROM library_scan_file_failures
		WHERE run_id=$1 AND attempt_id=$2 AND ordinal>$3 AND ordinal<=$4
		ORDER BY ordinal LIMIT $5`, query.RunID, query.AttemptID, query.After, query.Through, query.Limit)
	if err != nil {
		return nil, fmt.Errorf("list scan file failures: %w", err)
	}
	files, err := pgx.CollectRows(rows, pgx.RowToStructByPos[adminsources.ScanFileFailure])
	if err != nil {
		return nil, fmt.Errorf("read scan file failures: %w", err)
	}
	return files, nil
}

type scanStateExecutor interface {
	Exec(context.Context, string, ...any) (pgconn.CommandTag, error)
}

func reconcileRootScanState(
	ctx context.Context,
	executor scanStateExecutor,
	rootID string,
	rootVersion int,
	scanStatus adminsources.ScanStatus,
	lastError *string,
	now time.Time,
) error {
	_, err := executor.Exec(ctx, `UPDATE library_roots AS root SET
		status = CASE
			WHEN NOT root.enabled THEN 'DISABLED'::library_root_status
			WHEN EXISTS (
				SELECT 1 FROM library_scan_runs active
				WHERE active.root_id=root.id AND active.status IN ('PENDING','RUNNING')
			) THEN 'SCANNING'::library_root_status
			WHEN root.version <> $2 THEN 'UNKNOWN'::library_root_status
			WHEN $3::text = 'COMPLETED' THEN 'READY'::library_root_status
			WHEN $3::text = 'FAILED' THEN 'ERROR'::library_root_status
			WHEN root.last_error IS NOT NULL THEN 'ERROR'::library_root_status
			WHEN root.last_scan_at IS NOT NULL THEN 'READY'::library_root_status
			ELSE 'UNKNOWN'::library_root_status
		END,
		last_scan_at = CASE
			WHEN root.version=$2 AND $3::text IN ('COMPLETED','FAILED') THEN $4
			WHEN $3::text IN ('COMPLETED','FAILED') THEN coalesce(root.last_scan_at,$4)
			ELSE root.last_scan_at
		END,
		last_error = CASE
			WHEN root.version <> $2 THEN NULL
			WHEN $3::text IN ('PENDING','RUNNING','COMPLETED','CANCELLED') THEN NULL
			WHEN $3::text = 'FAILED' THEN $5
			ELSE root.last_error
		END,
		updated_at = GREATEST(root.updated_at,$4)
		WHERE root.id=$1`, rootID, rootVersion, string(scanStatus), now, lastError)
	if err != nil {
		return fmt.Errorf("reconcile music source scan state: %w", err)
	}
	return nil
}

func listRoots(ctx context.Context, database repositoryDatabase, query adminsources.RootQuery) ([]adminsources.Root, int, error) {
	limit := query.Limit
	if limit <= 0 {
		limit = 25
	}
	arguments := make([]any, 0, 4)
	where := ""
	if query.After != nil {
		namePosition := len(arguments) + 1
		idPosition := len(arguments) + 2
		arguments = append(arguments, query.After.Name, query.After.ID)
		where = fmt.Sprintf(" WHERE (name, id) > ($%d, $%d)", namePosition, idPosition)
	}
	limitPosition := len(arguments) + 1
	arguments = append(arguments, limit)
	statement := `SELECT ` + rootColumns + ` FROM library_roots` + where + ` ORDER BY name ASC,id ASC LIMIT $` + fmt.Sprint(limitPosition)
	rows, err := database.Query(ctx, statement, arguments...)
	if err != nil {
		return nil, 0, fmt.Errorf("list music sources: %w", err)
	}
	roots := make([]adminsources.Root, 0)
	for rows.Next() {
		root, err := scanRoot(rows)
		if err != nil {
			rows.Close()
			return nil, 0, fmt.Errorf("scan music source: %w", err)
		}
		roots = append(roots, root)
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return nil, 0, fmt.Errorf("iterate music sources: %w", err)
	}
	rows.Close()
	var total int
	if query.TotalHint != nil {
		if *query.TotalHint < 0 {
			return nil, 0, fmt.Errorf("pagination total hint is invalid")
		}
		total = *query.TotalHint
	} else if err := database.QueryRow(ctx, `SELECT count(*)::int FROM library_roots`).Scan(&total); err != nil {
		return nil, 0, fmt.Errorf("count music sources: %w", err)
	}
	return roots, total, nil
}

func (repository *Repository) rootCounts(ctx context.Context, rootIDs []string) (map[string]adminsources.RootCounts, error) {
	result := make(map[string]adminsources.RootCounts)
	if len(rootIDs) == 0 {
		return result, nil
	}
	rows, err := repository.database.Query(ctx, `SELECT root_id,
		count(*)::int,count(*) FILTER(WHERE status='FAILED')::int
		FROM local_music_sources WHERE root_id = ANY($1::uuid[]) GROUP BY root_id`, rootIDs)
	if err != nil {
		return nil, fmt.Errorf("count music source files: %w", err)
	}
	for rows.Next() {
		var rootID string
		var counts adminsources.RootCounts
		if err := rows.Scan(&rootID, &counts.FileCount, &counts.FailedFileCount); err != nil {
			rows.Close()
			return nil, fmt.Errorf("scan music source file counts: %w", err)
		}
		result[rootID] = counts
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return nil, fmt.Errorf("iterate music source file counts: %w", err)
	}
	rows.Close()
	rows, err = repository.database.Query(ctx, `SELECT source.root_id,
		count(*)::int
		FROM local_music_source_tracks mapping JOIN local_music_sources source ON source.id=mapping.source_id
		WHERE source.root_id = ANY($1::uuid[]) GROUP BY source.root_id`, rootIDs)
	if err != nil {
		return nil, fmt.Errorf("count music source mappings: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var rootID string
		var tracks int
		if err := rows.Scan(&rootID, &tracks); err != nil {
			return nil, fmt.Errorf("scan music source mapping counts: %w", err)
		}
		counts := result[rootID]
		counts.TrackCount = tracks
		result[rootID] = counts
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate music source mapping counts: %w", err)
	}

	return result, nil
}

func rootCount(ctx context.Context, database repositoryDatabase, rootID string) (adminsources.RootCounts, error) {
	var counts adminsources.RootCounts
	err := database.QueryRow(ctx, `SELECT
		(SELECT count(*)::int FROM local_music_sources WHERE root_id=$1),
		(SELECT count(*)::int FROM local_music_sources WHERE root_id=$1 AND status='FAILED'),
		(SELECT count(*)::int FROM local_music_source_tracks mapping
			 JOIN local_music_sources source ON source.id=mapping.source_id WHERE source.root_id=$1)`, rootID).Scan(
		&counts.FileCount, &counts.FailedFileCount, &counts.TrackCount,
	)
	if err != nil {
		return adminsources.RootCounts{}, fmt.Errorf("count music source contents: %w", err)
	}
	return counts, nil
}

func (repository *Repository) activeScanRoots(ctx context.Context, rootIDs []string) (map[string]bool, error) {
	result := make(map[string]bool)
	if len(rootIDs) == 0 {
		return result, nil
	}
	rows, err := repository.database.Query(ctx, `SELECT DISTINCT root_id::text
		FROM library_scan_runs
		WHERE root_id = ANY($1::uuid[]) AND (status='PENDING' OR (status='RUNNING' AND locked_until > now()))`, rootIDs)
	if err != nil {
		return nil, fmt.Errorf("list active music source scans: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		var rootID string
		if err := rows.Scan(&rootID); err != nil {
			return nil, fmt.Errorf("scan active music source scan: %w", err)
		}
		result[rootID] = true
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate active music source scans: %w", err)
	}
	return result, nil
}

func (repository *Repository) latestRuns(ctx context.Context, rootIDs []string) (map[string]adminsources.ScanRun, error) {
	result := make(map[string]adminsources.ScanRun)
	if len(rootIDs) == 0 {
		return result, nil
	}
	rows, err := repository.database.Query(ctx, `SELECT DISTINCT ON(root_id) `+scanRunColumns+`
		FROM library_scan_runs WHERE root_id = ANY($1::uuid[])
		ORDER BY root_id,created_at DESC,id DESC`, rootIDs)
	if err != nil {
		return nil, fmt.Errorf("list latest music source scans: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		run, err := scanRun(rows)
		if err != nil {
			return nil, fmt.Errorf("scan latest music source scan: %w", err)
		}
		result[run.RootID] = run
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate latest music source scans: %w", err)
	}
	return result, nil
}

type rowScanner interface{ Scan(...any) error }

func scanRoot(scanner rowScanner) (adminsources.Root, error) {
	var root adminsources.Root
	var includePatterns, excludePatterns []byte
	err := scanner.Scan(
		&root.ID, &root.Name, &root.Path, &root.NormalizedPath, &root.Mode,
		&root.ConfigurationManaged, &root.Enabled, &root.ScanOnStartup,
		&root.ScanIntervalMinutes, &includePatterns, &excludePatterns, &root.Status,
		&root.LastScanAt, &root.LastError, &root.Version, &root.CreatedAt, &root.UpdatedAt,
	)
	if err != nil {
		return adminsources.Root{}, err
	}
	if err := json.Unmarshal(includePatterns, &root.IncludePatterns); err != nil {
		return adminsources.Root{}, fmt.Errorf("decode music source include patterns: %w", err)
	}
	if err := json.Unmarshal(excludePatterns, &root.ExcludePatterns); err != nil {
		return adminsources.Root{}, fmt.Errorf("decode music source exclude patterns: %w", err)
	}
	return root, nil
}

func scanRun(scanner rowScanner) (adminsources.ScanRun, error) {
	var run adminsources.ScanRun
	err := scanner.Scan(
		&run.ID, &run.RootID, &run.RootVersion, &run.TriggeredBy, &run.Status,
		&run.DiscoveredFiles, &run.ProcessedFiles, &run.FailedFiles,
		&run.CancelRequested, &run.AttemptID, &run.LockedBy, &run.LockedUntil,
		&run.HeartbeatAt, &run.StartedAt, &run.CompletedAt, &run.LastError,
		&run.CreatedAt, &run.UpdatedAt, &run.ConfirmEmptyCleanup, &run.LastErrorCode,
	)
	return run, err
}

func encodePatterns(mutation libraryroot.Spec) (string, string, error) {
	includePatterns, err := json.Marshal(adminsources.NonNilStrings(mutation.IncludePatterns))
	if err != nil {
		return "", "", fmt.Errorf("encode music source include patterns: %w", err)
	}
	excludePatterns, err := json.Marshal(adminsources.NonNilStrings(mutation.ExcludePatterns))
	if err != nil {
		return "", "", fmt.Errorf("encode music source exclude patterns: %w", err)
	}
	return string(includePatterns), string(excludePatterns), nil
}

func isUniqueViolation(err error) bool {
	var databaseError *pgconn.PgError
	return errors.As(err, &databaseError) && databaseError.Code == "23505"
}

func dismissDefaultRootPath(ctx context.Context, transaction pgx.Tx, normalizedPath string) error {
	_, err := transaction.Exec(ctx, `
		INSERT INTO dismissed_default_library_roots (normalized_path)
		VALUES ($1)
		ON CONFLICT (normalized_path) DO NOTHING`, normalizedPath)
	return err
}

func isDefaultRootPathDismissed(
	ctx context.Context,
	querier interface {
		QueryRow(context.Context, string, ...any) pgx.Row
	},
	normalizedPath string,
) (bool, error) {
	var dismissed bool
	if err := querier.QueryRow(ctx,
		`SELECT EXISTS(SELECT 1 FROM dismissed_default_library_roots WHERE normalized_path=$1)`,
		normalizedPath,
	).Scan(&dismissed); err != nil {
		return false, fmt.Errorf("check dismissed default music source: %w", err)
	}
	return dismissed, nil
}

const rootColumns = `
	id,name,path,normalized_path,mode,configuration_managed,enabled,scan_on_startup,
	scan_interval_minutes,include_patterns,exclude_patterns,status,last_scan_at,last_error,
	version,created_at,updated_at`

const scanRunColumns = `
	id,root_id,root_version,triggered_by,status,discovered_files,processed_files,failed_files,
	cancel_requested,attempt_id,locked_by,locked_until,heartbeat_at,started_at,completed_at,
	last_error,created_at,updated_at,confirm_empty_cleanup,last_error_code`
