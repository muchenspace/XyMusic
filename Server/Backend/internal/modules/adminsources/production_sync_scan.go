package adminsources

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"time"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/platform/mediafile"
)

func (synchronizer *ProductionSynchronizer) FlushScan(
	ctx context.Context,
	rootID string,
	seenAt time.Time,
) error {
	snapshot := sourceScanSnapshotFromContext(ctx)
	if snapshot == nil {
		return nil
	}
	snapshot.seenSourcesMu.Lock()
	seenIDs := make([]string, 0, len(snapshot.seenSourceIDs))
	var verifiedIDs []string
	for id, verifyPath := range snapshot.seenSourceIDs {
		if verifyPath {
			verifiedIDs = append(verifiedIDs, id)
		} else {
			seenIDs = append(seenIDs, id)
		}
	}
	snapshot.seenSourcesMu.Unlock()

	if err := synchronizer.flushSeenSources(ctx, rootID, seenIDs, seenAt, false); err != nil {
		return err
	}
	return synchronizer.flushSeenSources(ctx, rootID, verifiedIDs, seenAt, true)
}

func (synchronizer *ProductionSynchronizer) flushSeenSources(ctx context.Context, rootID string, ids []string, seenAt time.Time, verifyPath bool) error {
	if len(ids) == 0 {
		return nil
	}
	now := synchronizer.now()
	const batchSize = 10_000
	for start := 0; start < len(ids); start += batchSize {
		chunk := ids[start:min(start+batchSize, len(ids))]
		if _, err := synchronizer.database.Exec(ctx, `
			UPDATE local_music_sources
			SET last_seen_at=GREATEST(last_seen_at,$2),updated_at=$3,
				source_path_exact=source_path_exact OR $4
			WHERE id=ANY($1::uuid[]) AND root_id=$5
			  AND (last_seen_at < $2 OR ($4 AND NOT source_path_exact))`, chunk, seenAt, now, verifyPath, rootID); err != nil {
			return fmt.Errorf("flush local library seen sources: %w", err)
		}
	}
	return nil
}

// DeleteMissing removes records for files missed by a completed discovery.
// An empty directory can be an offline mount, so a populated source requires
// an explicit confirmation before its records can be removed.
func (synchronizer *ProductionSynchronizer) DeleteMissing(ctx context.Context, cleanup MissingSourceCleanup) (int, error) {
	if cleanup.VerifyRoot != nil {
		if err := cleanup.VerifyRoot(); err != nil {
			return 0, err
		}
	}
	transaction, err := synchronizer.database.Begin(ctx)
	if err != nil {
		return 0, fmt.Errorf("begin delete missing sources: %w", err)
	}
	defer transaction.Rollback(context.WithoutCancel(ctx))

	if cleanup.ConfirmEmptyCleanup && cleanup.Lease == nil {
		return 0, ErrScanLeaseLost
	}
	if cleanup.DiscoveredFiles == 0 && !cleanup.ConfirmEmptyCleanup {
		var hasSources bool
		if err := transaction.QueryRow(ctx, `SELECT EXISTS (
			SELECT 1 FROM local_music_sources WHERE root_id = $1
		)`, cleanup.RootID).Scan(&hasSources); err != nil {
			return 0, fmt.Errorf("check whether the empty source has catalog records: %w", err)
		}
		if hasSources {
			return 0, ErrEmptyScanCleanupRequiresConfirmation
		}
		// Nothing should be deleted by an unconfirmed empty scan, even if
		// a source row appears after the existence check.
		return 0, nil
	}

	// Never materialize every missing source from a large root. Deleting in
	// bounded chunks keeps both the Go heap and PostgreSQL array parameters
	// predictable when a library was moved or a mount temporarily disappeared.
	const batchSize = 5_000
	deletedTracks := 0
	for {
		rows, err := transaction.Query(ctx, `
			SELECT id::text
			FROM local_music_sources
			WHERE root_id = $1 AND last_seen_at < $2
			ORDER BY id
			LIMIT $3
			FOR UPDATE SKIP LOCKED`, cleanup.RootID, cleanup.SeenCutoff, batchSize)
		if err != nil {
			return 0, fmt.Errorf("list missing sources for deletion: %w", err)
		}
		sourceIDs := make([]string, 0, batchSize)
		for rows.Next() {
			var sourceID string
			if err := rows.Scan(&sourceID); err != nil {
				rows.Close()
				return 0, fmt.Errorf("scan missing source for deletion: %w", err)
			}
			sourceIDs = append(sourceIDs, sourceID)
		}
		if err := rows.Err(); err != nil {
			rows.Close()
			return 0, fmt.Errorf("iterate missing sources for deletion: %w", err)
		}
		rows.Close()
		if len(sourceIDs) == 0 {
			break
		}

		trackIDs, err := querySourceTrackIDs(ctx, transaction, sourceIDs)
		if err != nil {
			return 0, err
		}
		if _, err := transaction.Exec(ctx, `DELETE FROM local_music_sources WHERE id = ANY($1::uuid[])`, sourceIDs); err != nil {
			return 0, fmt.Errorf("delete missing source records: %w", err)
		}
		deleted, err := deleteOrphanedTracks(ctx, transaction, trackIDs)
		if err != nil {
			return 0, err
		}
		deletedTracks += deleted
	}

	if cleanup.Lease != nil {
		if err := lockScanCleanupLease(ctx, transaction, cleanup); err != nil {
			return 0, err
		}
	}
	if cleanup.VerifyRoot != nil {
		if err := cleanup.VerifyRoot(); err != nil {
			return 0, err
		}
	}
	if err := transaction.Commit(ctx); err != nil {
		return 0, fmt.Errorf("commit missing source deletion: %w", err)
	}
	return deletedTracks, nil
}

// Lock the run at the end of the transaction so cancellation and reclaim are
// serialized with the destructive commit, without blocking scan heartbeats
// while a large batch of source records is being removed.
func lockScanCleanupLease(ctx context.Context, transaction pgx.Tx, cleanup MissingSourceCleanup) error {
	lease := cleanup.Lease
	var cancelled, confirmed, active bool
	err := transaction.QueryRow(ctx, `
		SELECT run.cancel_requested, run.confirm_empty_cleanup,
		       COALESCE(run.locked_until > clock_timestamp(), false) AND root.enabled AND root.version = run.root_version
		FROM library_scan_runs run
		JOIN library_roots root ON root.id = run.root_id
		WHERE run.root_id = $1 AND run.id = $2 AND run.attempt_id = $3
		  AND run.locked_by = $4 AND run.root_version = $5 AND run.status = 'RUNNING'
		FOR UPDATE OF run`, cleanup.RootID, lease.RunID, lease.AttemptID, lease.WorkerID, lease.RootVersion,
	).Scan(&cancelled, &confirmed, &active)
	if errors.Is(err, pgx.ErrNoRows) {
		return ErrScanLeaseLost
	}
	if err != nil {
		return fmt.Errorf("lock scan cleanup lease: %w", err)
	}
	if cancelled {
		return ErrScanCancelled
	}
	if !active || confirmed != cleanup.ConfirmEmptyCleanup {
		return ErrScanLeaseLost
	}
	return nil
}

func (synchronizer *ProductionSynchronizer) ProcessFile(
	ctx context.Context,
	rootID string,
	scanRunID string,
	file DiscoveredFile,
	seenAt time.Time,
) error {
	if file.ScanError != nil {
		return synchronizer.finishPreparedFileError(ctx, rootID, file, seenAt, file.ScanError)
	}
	_, err := synchronizer.syncStandardFile(ctx, rootID, scanRunID, file, seenAt)
	return synchronizer.finishPreparedFileError(ctx, rootID, file, seenAt, err)
}

func (synchronizer *ProductionSynchronizer) syncStandardFile(
	ctx context.Context,
	rootID string,
	scanRunID string,
	file DiscoveredFile,
	seenAt time.Time,
) (localSourceRecord, error) {
	return synchronizer.syncStandardFileWithOptions(ctx, rootID, scanRunID, file, seenAt, standardSyncOptions{})
}

type standardSyncOptions struct {
	Metadata      os.FileInfo
	Probed        *mediafile.ProbedMetadataFile
	Checksum      string
	Sidecars      []scannedLyric
	SidecarsReady bool
}

func (synchronizer *ProductionSynchronizer) syncStandardFileWithOptions(
	ctx context.Context,
	rootID string,
	scanRunID string,
	file DiscoveredFile,
	seenAt time.Time,
	options standardSyncOptions,
) (_ localSourceRecord, resultErr error) {
	snapshot := sourceScanSnapshotFromContext(ctx)
	var relocatingSource localSourceRecord
	defer func() {
		if relocatingSource.ID != "" && resultErr != nil {
			resultErr = preserveSourceAnalysisFailure(ctx, relocatingSource, file.RelativePath, resultErr)
			snapshot.releaseRenameCandidate(relocatingSource.ID)
		}
	}()
	metadata := options.Metadata
	if metadata == nil {
		var err error
		metadata, err = os.Stat(file.AudioPath)
		if err != nil {
			return localSourceRecord{}, err
		}
	}
	existing, found, err := synchronizer.findDiscoveredSource(ctx, rootID, file.RelativePath)
	if err != nil {
		return localSourceRecord{}, err
	}
	if found && !existing.PathExact {
		relocatingSource = existing
	}
	needsArtwork, err := synchronizer.needsArtworkForTrack(ctx, existing.TrackID)
	if err != nil {
		return localSourceRecord{}, err
	}
	if found && existing.Status == SourceFileReady && existing.TrackID != nil &&
		!needsArtwork && existing.matchesDiscoveredFile(file, metadata) {
		snapshot.markSourceSeen(existing.ID, false)
		sidecars, needsLyricSync, err := synchronizer.prepareReusedLyrics(ctx, existing.ID, file.AudioPath)
		if err != nil {
			return localSourceRecord{}, err
		}
		if needsLyricSync || snapshot == nil {
			if err := synchronizer.syncUnchangedSidecars(ctx, existing, sidecars, needsLyricSync, seenAt); err != nil {
				return localSourceRecord{}, err
			}
		} else {
			snapshot.markSourceSeen(existing.ID, !existing.PathExact)
		}
		existing.LastSeenAt = seenAt
		existing.PathExact = true
		return existing, nil
	}

	checksum := options.Checksum
	if checksum == "" {
		checksum, err = fileSHA256(file.AudioPath)
		if err != nil {
			return localSourceRecord{}, err
		}
	}
	if !found {
		candidate, matched, err := synchronizer.findRenameCandidate(ctx, rootID, file.RelativePath, checksum, seenAt)
		if err != nil {
			return localSourceRecord{}, err
		}
		if matched && snapshot.claimRenameCandidate(candidate.ID) {
			existing, found = candidate, true
			relocatingSource = candidate
			needsArtwork, err = synchronizer.needsArtworkForTrack(ctx, candidate.TrackID)
			if err != nil {
				return localSourceRecord{}, err
			}
		}
	}
	if options.Probed == nil && found && existing.Checksum == checksum && existing.Status == SourceFileReady &&
		existing.TrackID != nil && !needsArtwork {
		return synchronizer.reuseSourceAtPath(ctx, existing, file, metadata, seenAt)
	}

	probed := options.Probed
	if probed == nil {
		value, err := synchronizer.probeFile(ctx, file.AudioPath)
		if err != nil {
			return localSourceRecord{}, err
		}
		probed = &value
	}
	sidecars := options.Sidecars
	if !options.SidecarsReady {
		var err error
		sidecars, err = readSidecarLyricsCached(snapshot, file.AudioPath)
		if err != nil {
			return localSourceRecord{}, err
		}
	}

	artwork, err := synchronizer.stageArtwork(ctx, file.AudioPath, probed.Metadata.HasArtwork, checksum)
	if err != nil {
		return localSourceRecord{}, err
	}
	catalogCache := newScanCatalogCache()
	source, artworkUsed, err := synchronizer.storeStandardFile(ctx, standardFileMutation{
		RootID: rootID, ScanRunID: scanRunID, File: file, Metadata: metadata,
		Raw: probed.Metadata, Probed: probed, Checksum: checksum,
		Existing: existing, ExistingFound: found,
		Lyrics:  mergeLyrics(sidecars, probed.Metadata.Lyrics),
		Artwork: artwork, CatalogCache: catalogCache,
		SeenAt: seenAt,
	})
	if err != nil {
		synchronizer.cleanupUnreferencedArtwork(ctx, artwork)
		return localSourceRecord{}, err
	}
	if artwork != nil && !artworkUsed {
		synchronizer.cleanupUnreferencedArtwork(ctx, artwork)
	}
	if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil {
		if batchCache := scanBatchCatalogFromContext(ctx); batchCache != nil {
			batchCache.merge(catalogCache)
		} else {
			// storeStandardFile commits before returning in the normal path; the
			// batch path publishes this cache only after its outer transaction
			// commits.
			snapshot.rememberCatalog(catalogCache)
		}
	}
	return source, nil
}

func (synchronizer *ProductionSynchronizer) reuseSourceAtPath(
	ctx context.Context,
	source localSourceRecord,
	file DiscoveredFile,
	info os.FileInfo,
	seenAt time.Time,
) (localSourceRecord, error) {
	sidecars, needsLyricSync, err := synchronizer.prepareReusedLyrics(ctx, source.ID, file.AudioPath)
	if err != nil {
		return localSourceRecord{}, err
	}
	tx, err := synchronizer.database.Begin(ctx)
	if err != nil {
		return localSourceRecord{}, fmt.Errorf("begin music source relocation: %w", err)
	}
	defer tx.Rollback(context.WithoutCancel(ctx))
	if needsLyricSync && source.TrackID != nil {
		if err := lockScanTrack(ctx, tx, *source.TrackID); err != nil {
			return localSourceRecord{}, err
		}
	}

	locked, err := scanLocalSource(tx.QueryRow(ctx, `SELECT `+localSourceColumns+`
		FROM local_music_sources WHERE id=$1 FOR UPDATE`, source.ID))
	if err != nil {
		return localSourceRecord{}, fmt.Errorf("lock music source for relocation: %w", err)
	}
	if locked.Checksum != source.Checksum || locked.Status != SourceFileReady ||
		locked.RootID != source.RootID || locked.SourcePath != source.SourcePath {
		return localSourceRecord{}, errors.New("local library source changed during relocation")
	}
	if err := ensureSourcePathCanChange(ctx, tx, locked, file.RelativePath); err != nil {
		return localSourceRecord{}, preserveSourceRelocationFailure(ctx, locked, file.RelativePath, err)
	}
	updated, err := scanLocalSource(tx.QueryRow(ctx, `UPDATE local_music_sources SET
		source_path=$2,normalized_source_path=$3,size_bytes=$4,modified_at=$5,source_path_exact=true,
		last_seen_at=$6,updated_at=$7,last_error=NULL WHERE id=$1 RETURNING `+localSourceColumns,
		locked.ID, file.RelativePath, sourcePathKey(file.RelativePath), info.Size(), info.ModTime(), seenAt, synchronizer.now()))
	if err != nil {
		return localSourceRecord{}, fmt.Errorf("update music source path: %w", err)
	}
	updated.TrackID = source.TrackID
	if needsLyricSync {
		if err := syncStoredScanLyrics(ctx, tx, updated, sidecars); err != nil {
			return localSourceRecord{}, err
		}
	}
	if err := tx.Commit(ctx); err != nil {
		return localSourceRecord{}, fmt.Errorf("commit music source relocation: %w", err)
	}
	return updated, nil
}

func (synchronizer *ProductionSynchronizer) syncUnchangedSidecars(
	ctx context.Context,
	source localSourceRecord,
	sidecars []scannedLyric,
	needsLyricSync bool,
	seenAt time.Time,
) error {
	const touchSource = `UPDATE local_music_sources
		SET last_seen_at=GREATEST(last_seen_at,$2),updated_at=$3,source_path_exact=true
		WHERE id=$1 AND source_path=$4 AND normalized_source_path=$5
		  AND (last_seen_at < $2 OR NOT source_path_exact)`
	args := []any{source.ID, seenAt, synchronizer.now(), source.SourcePath, source.NormalizedPath}
	if !needsLyricSync {
		_, err := synchronizer.database.Exec(ctx, touchSource, args...)
		return err
	}
	tx, err := synchronizer.database.Begin(ctx)
	if err != nil {
		return fmt.Errorf("begin sidecar synchronization: %w", err)
	}
	defer tx.Rollback(context.WithoutCancel(ctx))
	if source.TrackID != nil {
		if err := lockScanTrack(ctx, tx, *source.TrackID); err != nil {
			return err
		}
	}
	if _, err := tx.Exec(ctx, touchSource, args...); err != nil {
		return fmt.Errorf("touch local music source seen time: %w", err)
	}
	if err := syncStoredScanLyrics(ctx, tx, source, sidecars); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func syncStoredScanLyrics(ctx context.Context, tx pgx.Tx, source localSourceRecord, sidecars []scannedLyric) error {
	if source.TrackID == nil {
		return nil
	}
	// Both callers lock the track before the source, serializing the default
	// lyric update with manual lyric edits and metadata mutations.
	trackID := *source.TrackID
	var overridesLyrics bool
	var encoded []byte
	err := tx.QueryRow(ctx, `SELECT (overrides ? 'lyrics'),raw_tags->'lyrics'
		FROM track_metadata WHERE track_id=$1 AND source_id=$2 FOR UPDATE`, trackID, source.ID).Scan(&overridesLyrics, &encoded)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil
	}
	if err != nil {
		return fmt.Errorf("read stored scan lyrics: %w", err)
	}
	if overridesLyrics {
		return nil
	}
	var embedded *mediafile.MetadataLyrics
	if len(encoded) != 0 {
		if err := json.Unmarshal(encoded, &embedded); err != nil {
			return fmt.Errorf("decode embedded scan lyrics: %w", err)
		}
	}
	return syncScannedLyrics(ctx, tx, trackID, mergeLyrics(sidecars, embedded))
}
