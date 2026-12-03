package adminsources

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/platform/mediafile"
)

func (synchronizer *ProductionSynchronizer) probeFile(
	ctx context.Context,
	path string,
) (mediafile.ProbedMetadataFile, error) {
	if synchronizer.probeBudget != nil {
		if err := synchronizer.probeBudget.Acquire(ctx, 1); err != nil {
			return mediafile.ProbedMetadataFile{}, err
		}
		defer synchronizer.probeBudget.Release(1)
	}
	if synchronizer.probeGate != nil {
		select {
		case <-ctx.Done():
			return mediafile.ProbedMetadataFile{}, ctx.Err()
		case synchronizer.probeGate <- struct{}{}:
			defer func() { <-synchronizer.probeGate }()
		}
	}
	return synchronizer.probe.Probe(ctx, path)
}

func (synchronizer *ProductionSynchronizer) rootPath(ctx context.Context, rootID string) (string, error) {
	if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil && snapshot.rootPath != "" {
		return snapshot.rootPath, nil
	}
	var path string
	err := synchronizer.database.QueryRow(ctx, `
		SELECT path FROM library_roots WHERE id = $1`, rootID).Scan(&path)
	if err != nil {
		return "", fmt.Errorf("resolve music root path: %w", err)
	}
	return path, nil
}

func (synchronizer *ProductionSynchronizer) findSource(
	ctx context.Context,
	rootID string,
	pathKey string,
	exact bool,
) (localSourceRecord, bool, error) {
	if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil {
		source, found := snapshot.findSource(pathKey, exact)
		return source, found, nil
	}
	row := synchronizer.database.QueryRow(ctx, `
		SELECT `+localSourceColumnsWithTrack+`
		FROM local_music_sources source
		LEFT JOIN LATERAL (
			SELECT track_id FROM local_music_source_tracks WHERE source_id = source.id ORDER BY track_id LIMIT 1
		) track_link ON true
		WHERE source.root_id = $1 AND source.normalized_source_path = $2 AND source.source_path_exact = $3`, rootID, pathKey, exact)
	source, err := scanLocalSourceWithTrack(row)
	if errors.Is(err, pgx.ErrNoRows) {
		return localSourceRecord{}, false, nil
	}
	if err != nil {
		return localSourceRecord{}, false, fmt.Errorf("find local music source: %w", err)
	}
	return source, true, nil
}

func (synchronizer *ProductionSynchronizer) findDiscoveredSource(ctx context.Context, rootID, relativePath string) (localSourceRecord, bool, error) {
	source, found, err := synchronizer.findSource(ctx, rootID, sourcePathKey(relativePath), true)
	if err != nil || found {
		return source, found, err
	}
	source, found, err = synchronizer.findLegacySource(ctx, rootID, relativePath)
	return source, found, preserveSourceRelocationFailure(ctx, source, relativePath, err)
}

type preservedFailureKind uint8

const (
	preservedFailureRelocation preservedFailureKind = iota + 1
	preservedFailureAnalysis
)

type preservedSourceFailureError struct {
	sourceID string
	kind     preservedFailureKind
	cause    error
}

func (err *preservedSourceFailureError) Error() string {
	if err.kind == preservedFailureAnalysis {
		return "could not inspect an existing music source file: " + err.cause.Error()
	}
	return "could not reconcile an existing music source path: " + err.cause.Error()
}

func (err *preservedSourceFailureError) Unwrap() error { return err.cause }

func preserveSourceRelocationFailure(ctx context.Context, source localSourceRecord, relativePath string, err error) error {
	return preserveSourceFailure(ctx, source, relativePath, preservedFailureRelocation, err)
}

func preserveSourceAnalysisFailure(ctx context.Context, source localSourceRecord, relativePath string, err error) error {
	return preserveSourceFailure(ctx, source, relativePath, preservedFailureAnalysis, err)
}

func preserveSourceFailure(
	ctx context.Context,
	source localSourceRecord,
	relativePath string,
	kind preservedFailureKind,
	err error,
) error {
	if err == nil || errors.Is(err, context.Canceled) || errors.Is(err, ErrScanCancelled) {
		return err
	}
	var existingPreserved *preservedSourceFailureError
	if errors.As(err, &existingPreserved) {
		return err
	}
	if source.ID == "" || (source.PathExact && source.SourcePath == relativePath) {
		return err
	}
	// Keep the existing record out of missing-file cleanup while reporting
	// the failure on that same record.
	sourceScanSnapshotFromContext(ctx).markSourceSeen(source.ID, false)
	return &preservedSourceFailureError{sourceID: source.ID, kind: kind, cause: err}
}

// A legacy row may still use the old normalized filename. Match it to a
// unique physical name, or to a unique byte-for-byte match when the old key
// was shared by several files.
func (synchronizer *ProductionSynchronizer) findLegacySource(ctx context.Context, rootID, relativePath string) (localSourceRecord, bool, error) {
	legacyKey := normalizePlatformPath(relativePath)
	source, found, err := synchronizer.findSource(ctx, rootID, legacyKey, false)
	if err != nil || !found {
		return localSourceRecord{}, false, err
	}
	root, err := synchronizer.rootPath(ctx, rootID)
	if err != nil {
		return source, false, err
	}
	snapshot := sourceScanSnapshotFromContext(ctx)
	var candidates []string
	if snapshot != nil {
		candidates, err = snapshot.legacyPathsFor(ctx, legacyKey)
	} else {
		paths, findErr := collectLegacyPaths(ctx, root, func(key string) bool { return key == legacyKey })
		candidates, err = paths[legacyKey], findErr
	}
	if err != nil {
		return source, false, fmt.Errorf("enumerate legacy source paths: %w", err)
	}
	matchedPath, err := matchLegacyPath(ctx, root, candidates, source.Checksum)
	if err != nil {
		return source, false, fmt.Errorf("verify legacy source path: %w", err)
	}
	if matchedPath == "" {
		return source, false, errors.New("could not identify a unique file for the old normalized source path")
	}
	if matchedPath != relativePath {
		return localSourceRecord{}, false, nil
	}
	return source, true, nil
}

func collectLegacyPaths(ctx context.Context, root string, keep func(string) bool) (map[string][]string, error) {
	resolved, err := filepath.EvalSymlinks(root)
	if err != nil {
		return nil, err
	}
	paths := make(map[string][]string)
	_, err = discoverLibraryFilesStream(ctx, resolved, nil, nil, func(file DiscoveredFile) error {
		key := normalizePlatformPath(file.RelativePath)
		if keep(key) {
			paths[key] = append(paths[key], file.RelativePath)
		}
		return nil
	})
	return paths, err
}

func matchLegacyPath(ctx context.Context, root string, candidates []string, checksum string) (string, error) {
	if len(candidates) == 1 {
		return candidates[0], nil
	}
	if checksum == "" {
		return "", nil
	}
	var matched string
	for _, candidate := range candidates {
		if err := ctx.Err(); err != nil {
			return "", err
		}
		value, err := fileSHA256(filepath.Join(root, filepath.FromSlash(candidate)))
		if err != nil {
			return "", err
		}
		if value == checksum {
			if matched != "" {
				return "", nil
			}
			matched = candidate
		}
	}
	return matched, nil
}

func (synchronizer *ProductionSynchronizer) findRenameCandidate(ctx context.Context, rootID, relativePath, checksum string, seenAt time.Time) (localSourceRecord, bool, error) {
	candidates, err := synchronizer.findRenameCandidates(ctx, rootID, checksum, seenAt)
	if err != nil || len(candidates) != 1 {
		return localSourceRecord{}, false, err
	}
	candidate := candidates[0]
	if !candidate.PathExact {
		// Resolve any legacy spellings before reusing a source by checksum.
		var names []string
		if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil {
			names, err = snapshot.legacyPathsFor(ctx, candidate.NormalizedPath)
		} else {
			root, rootErr := synchronizer.rootPath(ctx, rootID)
			if rootErr != nil {
				return localSourceRecord{}, false, rootErr
			}
			paths, findErr := collectLegacyPaths(ctx, root, func(key string) bool { return key == candidate.NormalizedPath })
			names, err = paths[candidate.NormalizedPath], findErr
		}
		if err != nil {
			return localSourceRecord{}, false, preserveSourceRelocationFailure(ctx, candidate, relativePath, err)
		}
		if len(names) != 0 {
			return localSourceRecord{}, false, nil
		}
	}
	return candidate, true, nil
}

func (synchronizer *ProductionSynchronizer) findRenameCandidates(
	ctx context.Context,
	rootID string,
	checksum string,
	seenAt time.Time,
) ([]localSourceRecord, error) {
	if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil {
		candidates := snapshot.renameCandidates[checksum]
		valid := make([]localSourceRecord, 0, len(candidates))
		for _, candidate := range candidates {
			if candidate == nil {
				continue
			}
			if candidate.LastSeenAt.Before(seenAt) && candidate.Status == SourceFileReady &&
				!snapshot.sourceSeen(candidate.ID) && sourcePathMissing(snapshot.rootPath, candidate.SourcePath) {
				valid = append(valid, *candidate)
			}
		}
		return valid, nil
	}
	rows, err := synchronizer.database.Query(ctx, `
		SELECT `+localSourceColumnsWithTrack+`
		FROM local_music_sources source
		LEFT JOIN LATERAL (
			SELECT track_id FROM local_music_source_tracks WHERE source_id = source.id ORDER BY track_id LIMIT 1
		) track_link ON true
		WHERE source.root_id = $1 AND source.checksum_sha256 = $2 AND source.last_seen_at < $3
		  AND source.status = 'READY'`, rootID, checksum, seenAt)
	if err != nil {
		return nil, fmt.Errorf("find rename candidate sources: %w", err)
	}
	defer rows.Close()
	var candidates []localSourceRecord
	for rows.Next() {
		source, err := scanLocalSourceWithTrack(rows)
		if err != nil {
			return nil, err
		}
		candidates = append(candidates, source)
	}
	if err := rows.Err(); err != nil || len(candidates) == 0 {
		return nil, err
	}
	rootPath, err := synchronizer.rootPath(ctx, rootID)
	if err != nil {
		return nil, err
	}
	var missing []localSourceRecord
	for _, candidate := range candidates {
		if sourcePathMissing(rootPath, candidate.SourcePath) {
			missing = append(missing, candidate)
		}
	}
	return missing, nil
}

// A matching checksum can identify a rename or a legacy path that was
// normalized on insert. It cannot identify a rename if the old file still
// exists. In particular, a second filename can hold an identical copy.
func sourcePathMissing(rootPath, sourcePath string) bool {
	if rootPath == "" || sourcePath == "" {
		return false
	}
	relativePath := filepath.FromSlash(sourcePath)
	if !filepath.IsLocal(relativePath) {
		return false
	}
	_, err := os.Lstat(filepath.Join(rootPath, relativePath))
	return errors.Is(err, os.ErrNotExist)
}

// A source may need reconciliation even without a sidecar on disk: the
// previous scan may have indexed a sidecar or dropped the embedded lyric row.
const sourceNeedsLyricSyncSQL = `EXISTS (
	SELECT 1 FROM local_music_source_tracks mapping
	JOIN track_metadata metadata ON metadata.track_id = mapping.track_id AND metadata.source_id = mapping.source_id
	WHERE mapping.source_id = source.id AND NOT (metadata.overrides ? 'lyrics') AND (
		EXISTS (SELECT 1 FROM lyrics WHERE track_id = metadata.track_id AND origin = 'EXTERNAL')
		OR (metadata.raw_tags->'lyrics'->>'language' IS NOT NULL AND NOT EXISTS (
			SELECT 1 FROM lyrics WHERE track_id = metadata.track_id
			AND language = metadata.raw_tags->'lyrics'->>'language'
		))
	)
)`

func (synchronizer *ProductionSynchronizer) sourceNeedsLyricSync(ctx context.Context, sourceID string) (bool, error) {
	if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil {
		_, exists := snapshot.lyricSyncSources[sourceID]
		return exists, nil
	}
	var needsSync bool
	err := synchronizer.database.QueryRow(ctx, `SELECT `+sourceNeedsLyricSyncSQL+`
		FROM local_music_sources source WHERE source.id = $1`, sourceID).Scan(&needsSync)
	if err != nil {
		return false, fmt.Errorf("check scanned lyrics: %w", err)
	}
	return needsSync, nil
}

func lockScanTrack(ctx context.Context, tx pgx.Tx, trackID string) error {
	var lockedID string
	if err := tx.QueryRow(ctx, `SELECT id FROM tracks WHERE id=$1 FOR NO KEY UPDATE`, trackID).Scan(&lockedID); err != nil {
		return fmt.Errorf("lock track for source synchronization: %w", err)
	}
	return nil
}

func ensureSourcePathCanChange(ctx context.Context, tx pgx.Tx, source localSourceRecord, path string) error {
	if source.SourcePath == path && source.NormalizedPath == sourcePathKey(path) {
		return nil
	}
	var blocked bool
	if err := tx.QueryRow(ctx, `SELECT EXISTS(
		SELECT 1 FROM metadata_writeback_jobs
		WHERE source_id=$1 AND status IN ('PENDING','PROCESSING')
	)`, source.ID).Scan(&blocked); err != nil {
		return fmt.Errorf("check Tag writeback path freeze: %w", err)
	}
	if blocked {
		return fmt.Errorf("Tag writeback keeps the local source path frozen")
	}
	return nil
}

func sourceFailurePath(file DiscoveredFile) string {
	if file.RelativePath != "" {
		return filepath.ToSlash(file.RelativePath)
	}
	return filepath.Base(file.AudioPath)
}

func (synchronizer *ProductionSynchronizer) recordPreservedSourceFailure(
	ctx context.Context,
	rootID string,
	file DiscoveredFile,
	failure *preservedSourceFailureError,
	seenAt time.Time,
) error {
	now := time.Now().UTC()
	if synchronizer.now != nil {
		now = synchronizer.now().UTC()
	}
	var message string
	if failure.kind == preservedFailureAnalysis {
		message = fmt.Sprintf("源文件 %q 分析失败：%s", sourceFailurePath(file), failure.cause)
	} else {
		message = fmt.Sprintf("源文件 %q 路径核对失败：%s", sourceFailurePath(file), failure.cause)
	}
	transaction, err := synchronizer.database.Begin(ctx)
	if err != nil {
		return fmt.Errorf("begin preserved local library source failure: %w", err)
	}
	defer transaction.Rollback(context.WithoutCancel(ctx))

	var previousUpdatedAt *time.Time
	if lookupErr := transaction.QueryRow(ctx, `
		SELECT updated_at FROM local_music_sources
		WHERE root_id=$1 AND id=$2 FOR UPDATE`, rootID, failure.sourceID).Scan(&previousUpdatedAt); lookupErr != nil && !errors.Is(lookupErr, pgx.ErrNoRows) {
		return fmt.Errorf("lock preserved local library source: %w", lookupErr)
	}
	var resultingStatus string
	if failure.kind == preservedFailureAnalysis {
		err = transaction.QueryRow(ctx, `UPDATE local_music_sources
			SET last_error=$3,last_seen_at=GREATEST(last_seen_at,$4),updated_at=$5,status='FAILED'::source_file_status
			WHERE root_id=$1 AND id=$2 RETURNING status::text`,
			rootID, failure.sourceID, message, seenAt, now).Scan(&resultingStatus)
	} else {
		err = transaction.QueryRow(ctx, `UPDATE local_music_sources
			SET last_error=$3,last_seen_at=GREATEST(last_seen_at,$4),updated_at=$5,
				status=CASE WHEN source_path_exact THEN status ELSE 'FAILED'::source_file_status END
			WHERE root_id=$1 AND id=$2 RETURNING status::text`,
			rootID, failure.sourceID, message, seenAt, now).Scan(&resultingStatus)
	}
	if errors.Is(err, pgx.ErrNoRows) {
		return nil
	}
	if err != nil {
		return fmt.Errorf("record preserved local library source failure: %w", err)
	}
	if resultingStatus == string(SourceFileFailed) {
		if err := markDependentTracksError(ctx, transaction, failure.sourceID, previousUpdatedAt, now); err != nil {
			return err
		}
	}
	if err := transaction.Commit(ctx); err != nil {
		return fmt.Errorf("commit preserved local library source failure: %w", err)
	}
	return nil
}

func (synchronizer *ProductionSynchronizer) markSourceFailed(
	ctx context.Context,
	rootID string,
	sourcePath string,
	failure error,
	seenAt time.Time,
) error {
	normalizedPath := sourcePathKey(sourcePath)
	now := time.Now().UTC()
	if synchronizer.now != nil {
		now = synchronizer.now().UTC()
	}
	errorMessage := "source synchronization failed"
	if failure != nil {
		errorMessage = failure.Error()
	}
	// Keep the failing source path in the persisted error. Per-file scan
	// failures are intentionally isolated so the overall scan can continue,
	// which means the generic scan error alone is otherwise not actionable in
	// the admin UI.
	if sourcePath != "" && !strings.Contains(errorMessage, sourcePath) {
		errorMessage = fmt.Sprintf("源文件 %q 分析失败：%s", sourcePath, errorMessage)
	}
	transaction, err := synchronizer.database.Begin(ctx)
	if err != nil {
		return fmt.Errorf("begin failed local library source synchronization: %w", err)
	}
	defer transaction.Rollback(ctx)
	var previousSourceUpdatedAt *time.Time
	if lookupErr := transaction.QueryRow(ctx, `
		SELECT updated_at FROM local_music_sources
		WHERE root_id IS NOT DISTINCT FROM $1 AND normalized_source_path = $2 AND source_path_exact`, rootID, normalizedPath).Scan(&previousSourceUpdatedAt); lookupErr != nil && !errors.Is(lookupErr, pgx.ErrNoRows) {
		return fmt.Errorf("inspect failed local library source: %w", lookupErr)
	}
	var sourceID string
	err = transaction.QueryRow(ctx, `
		INSERT INTO local_music_sources (
			root_id, source_path, normalized_source_path, checksum_sha256, size_bytes,
			modified_at, status, last_error, last_seen_at, updated_at
		) VALUES ($1, $2, $3, '', 0, $4, 'FAILED', $5, $6, $4)
		ON CONFLICT (root_id, normalized_source_path, source_path_exact) DO UPDATE SET
			status = 'FAILED', last_error = EXCLUDED.last_error,
			last_seen_at = EXCLUDED.last_seen_at, updated_at = EXCLUDED.updated_at
		RETURNING id::text`, rootID, sourcePath, normalizedPath, now, errorMessage, seenAt).Scan(&sourceID)
	if err != nil {
		return fmt.Errorf("record failed local library source: %w", err)
	}
	if err := markDependentTracksError(ctx, transaction, sourceID, previousSourceUpdatedAt, now); err != nil {
		return err
	}
	if err := transaction.Commit(ctx); err != nil {
		return fmt.Errorf("commit failed local library source synchronization: %w", err)
	}
	return nil
}

func markDependentTracksError(
	ctx context.Context,
	transaction pgx.Tx,
	sourceID string,
	previousSourceUpdatedAt *time.Time,
	now time.Time,
) error {
	if _, err := transaction.Exec(ctx, `
		UPDATE tracks
		SET status = 'ERROR', version = version + 1, updated_at = $3
		WHERE id IN (
			SELECT track_id FROM local_music_source_tracks WHERE source_id = $1
		)
		AND NOT EXISTS (
			SELECT 1 FROM local_music_source_tracks other_mapping
			JOIN local_music_sources other_source ON other_source.id = other_mapping.source_id
			WHERE other_mapping.track_id = tracks.id
			  AND other_source.id <> $1
			  AND other_source.status = 'READY'
		)
		AND (
			status <> 'ARCHIVED'
			OR (status = 'ARCHIVED' AND NOT archived_manually
				AND $2::timestamptz IS NOT NULL AND updated_at = $2::timestamptz)
		)`, sourceID, previousSourceUpdatedAt, now); err != nil {
		return fmt.Errorf("mark failed local library tracks: %w", err)
	}
	return nil
}
