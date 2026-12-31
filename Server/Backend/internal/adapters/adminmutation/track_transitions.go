package adminmutationadapter

import (
	"context"
	"fmt"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/modules/adminmutation"
	"xymusic/server/internal/shared/apperror"
)

type trackRule func(status, trackID string) error

// All operations take row locks in the same database order. Ordinality preserves
// the caller's order and original ID spelling without weakening version checks.
type trackBatch struct {
	ids      []string
	versions []int
}

func lockTracks(ctx context.Context, tx pgx.Tx, input []adminmutation.BatchTrackItemInput,
	rule trackRule, includeID, requireDuration bool,
) (trackBatch, error) {
	batch := trackBatch{ids: make([]string, len(input)), versions: make([]int, len(input))}
	for i, item := range input {
		batch.ids[i] = item.TrackID
		batch.versions[i] = item.ExpectedVersion
	}
	rows, err := tx.Query(ctx, `
        SELECT request.ordinality, t.status::text, t.version, t.duration_ms
        FROM unnest($1::uuid[]) WITH ORDINALITY AS request(id,ordinality)
        JOIN tracks t ON t.id=request.id
        ORDER BY t.id FOR UPDATE OF t`, batch.ids)
	if err != nil {
		return trackBatch{}, fmt.Errorf("lock tracks: %w", err)
	}
	defer rows.Close()
	count := 0
	for rows.Next() {
		var position, version int
		var status string
		var duration int64
		if err := rows.Scan(&position, &status, &version, &duration); err != nil {
			return trackBatch{}, fmt.Errorf("scan track state: %w", err)
		}
		item := input[position-1]
		id := ""
		if includeID {
			id = item.TrackID
		}
		if err := adminmutation.CheckTrackVersion(item.ExpectedVersion, version, id); err != nil {
			return trackBatch{}, err
		}
		if err := rule(status, id); err != nil {
			return trackBatch{}, err
		}
		if requireDuration {
			if err := adminmutation.CheckTrackDuration(duration, id); err != nil {
				return trackBatch{}, err
			}
		}
		count++
	}
	if err := rows.Err(); err != nil {
		return trackBatch{}, fmt.Errorf("read locked tracks: %w", err)
	}
	if count != len(input) {
		return trackBatch{}, apperror.NotFound("Track was not found")
	}
	return batch, nil
}

func (r *Repository) PublishTrack(ctx context.Context, id string, expectedVersion int) error {
	_, err := r.transition(ctx, []adminmutation.BatchTrackItemInput{{TrackID: id, ExpectedVersion: expectedVersion}}, publish, false)
	return err
}

func (r *Repository) ArchiveTrack(ctx context.Context, id string, expectedVersion int) error {
	_, err := r.transition(ctx, []adminmutation.BatchTrackItemInput{{TrackID: id, ExpectedVersion: expectedVersion}}, archive, false)
	return err
}

func (r *Repository) RestoreTrack(ctx context.Context, id string, expectedVersion int) error {
	_, err := r.transition(ctx, []adminmutation.BatchTrackItemInput{{TrackID: id, ExpectedVersion: expectedVersion}}, restore, false)
	return err
}

func (r *Repository) ArchiveTracksBatch(ctx context.Context, input []adminmutation.BatchTrackItemInput) ([]adminmutation.TrackTransition, error) {
	return r.transition(ctx, input, archive, true)
}

func (r *Repository) RestoreTracksBatch(ctx context.Context, input []adminmutation.BatchTrackItemInput) ([]adminmutation.TrackTransition, error) {
	return r.transition(ctx, input, restore, true)
}

type transitionKind uint8

const (
	archive transitionKind = iota
	restore
	publish
)

func (r *Repository) transition(ctx context.Context, input []adminmutation.BatchTrackItemInput, kind transitionKind, batchRequest bool) ([]adminmutation.TrackTransition, error) {
	var rule trackRule
	switch kind {
	case archive:
		rule = adminmutation.CanArchiveTrack
	case restore:
		rule = adminmutation.CanRestoreTrack
	case publish:
		rule = adminmutation.CanPublishTrack
	default:
		return nil, fmt.Errorf("unknown track transition %d", kind)
	}
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return nil, fmt.Errorf("begin track transition: %w", err)
	}
	defer tx.Rollback(ctx)
	batch, err := lockTracks(ctx, tx, input, rule, batchRequest, kind != archive)
	if err != nil {
		return nil, err
	}

	target := "READY"
	if kind == archive {
		target = "ARCHIVED"
		if err := cancelTrackWritebacksForArchive(ctx, tx, batch.ids); err != nil {
			return nil, err
		}
	} else if err := requirePlayable(ctx, tx, batch.ids, batchRequest); err != nil {
		return nil, err
	}

	command, err := tx.Exec(ctx, `
        UPDATE tracks t SET status=$3::catalog_status, archived_manually=$4,
            published_at=CASE WHEN $4 THEN t.published_at ELSE now() END,
            version=t.version+1,updated_at=now()
        FROM unnest($1::uuid[], $2::int[]) AS request(id,expected)
        WHERE t.id=request.id AND t.version=request.expected`, batch.ids, batch.versions, target, kind == archive)
	if err != nil {
		return nil, fmt.Errorf("update tracks to %s: %w", target, err)
	}
	if command.RowsAffected() != int64(len(input)) {
		return nil, apperror.Conflict(apperror.CodeVersionConflict, "Track changed during the operation", nil)
	}
	if err := tx.Commit(ctx); err != nil {
		return nil, fmt.Errorf("commit track transition: %w", err)
	}
	result := make([]adminmutation.TrackTransition, len(input))
	for i, item := range input {
		result[i] = adminmutation.TrackTransition{TrackID: item.TrackID, Status: target, Version: item.ExpectedVersion + 1}
	}
	return result, nil
}

func requirePlayable(ctx context.Context, tx pgx.Tx, ids []string, includeID bool) error {
	var missing *int
	err := tx.QueryRow(ctx, `
        SELECT (SELECT ordinality FROM unnest($1::uuid[]) WITH ORDINALITY AS request(id,ordinality)
        WHERE NOT EXISTS (
            SELECT 1 FROM local_music_source_tracks mapped
            JOIN local_music_sources source ON source.id=mapped.source_id
            WHERE mapped.track_id=request.id AND source.status='READY'
        ) AND NOT EXISTS (
            SELECT 1 FROM media_uploads upload JOIN media_assets asset ON asset.id=upload.asset_id
            WHERE upload.track_id=request.id AND asset.status='READY'
        ) ORDER BY request.id LIMIT 1)`, ids).Scan(&missing)
	if err != nil {
		return fmt.Errorf("inspect playable sources: %w", err)
	}
	if missing == nil {
		return nil
	}
	id := ""
	if includeID {
		id = ids[*missing-1]
	}
	return adminmutation.RequireReadyAudioSource(false, id)
}

func cancelTrackWritebacksForArchive(ctx context.Context, tx pgx.Tx, ids []string) error {
	if _, err := tx.Exec(ctx, `
		UPDATE metadata_writeback_jobs SET
			cancel_requested = true,
			status = CASE
				WHEN status = 'PENDING'
					THEN 'CANCELLED'::metadata_writeback_status
				ELSE status
			END,
			completed_at = CASE
				WHEN status = 'PENDING' THEN now()
				ELSE completed_at
			END,
			locked_by = CASE
				WHEN status = 'PENDING' THEN NULL
				ELSE locked_by
			END,
			locked_until = CASE
				WHEN status = 'PENDING' THEN NULL
				ELSE locked_until
			END,
			last_error_code = CASE
				WHEN status = 'PENDING' THEN NULL
				ELSE last_error_code
			END,
			last_error = CASE
				WHEN status = 'PENDING' THEN NULL
				ELSE last_error
			END,
			version = version + 1,
			updated_at = now()
		WHERE track_id = ANY($1::uuid[]) AND status IN ('PENDING', 'PROCESSING')`, ids); err != nil {
		return fmt.Errorf("cancel metadata writebacks while archiving track: %w", err)
	}
	return nil
}
