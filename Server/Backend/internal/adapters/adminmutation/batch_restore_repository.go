package adminmutationadapter

import (
	"context"
	"errors"
	"fmt"
	"sort"
	"time"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/modules/adminmutation"
	"xymusic/server/internal/shared/apperror"
)

func (repository *Repository) RestoreTracksBatch(
	ctx context.Context,
	input []adminmutation.BatchTrackItemInput,
) ([]adminmutation.BatchRestoreItemRecord, error) {
	tx, err := repository.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return nil, fmt.Errorf("begin batch track restore: %w", err)
	}
	defer tx.Rollback(ctx)

	items := append([]adminmutation.BatchTrackItemInput(nil), input...)
	sort.Slice(items, func(left, right int) bool { return items[left].TrackID < items[right].TrackID })
	type preparedRestore struct {
		item  adminmutation.BatchTrackItemInput
		state trackMutationState
	}
	prepared := make([]preparedRestore, 0, len(items))
	for _, item := range items {
		state, err := lockTrackMutationState(ctx, tx, item.TrackID)
		if err != nil {
			return nil, err
		}
		if err := adminmutation.CheckTrackVersion(item.ExpectedVersion, state.Version, item.TrackID); err != nil {
			return nil, err
		}
		if err := adminmutation.CanRestoreTrack(state.Status, item.TrackID); err != nil {
			return nil, err
		}
		if err := adminmutation.CheckTrackDuration(state.DurationMS, item.TrackID); err != nil {
			return nil, err
		}
		var playable bool
		if err := tx.QueryRow(ctx, `SELECT EXISTS(
			SELECT 1 FROM local_music_source_tracks mapped
			JOIN local_music_sources source ON source.id=mapped.source_id
			WHERE mapped.track_id=$1 AND source.status='READY'
			UNION
			SELECT 1 FROM media_uploads upload
			JOIN media_assets asset ON asset.id=upload.asset_id
			WHERE upload.track_id=$1 AND asset.status='READY'
		)`, item.TrackID).Scan(&playable); err != nil {
			return nil, fmt.Errorf("inspect batch restore playable source: %w", err)
		}
		if err := adminmutation.RequireReadyAudioSource(playable, item.TrackID); err != nil {
			return nil, err
		}
		prepared = append(prepared, preparedRestore{item: item, state: state})
	}

	now := time.Now().UTC()
	versions := make(map[string]int, len(prepared))
	for _, restore := range prepared {
		var version int
		err := tx.QueryRow(ctx, `UPDATE tracks SET status='READY',archived_manually=false,published_at=$3,
			version=version+1,updated_at=$3
			WHERE id=$1 AND version=$2 AND status='ARCHIVED' RETURNING version`,
			restore.item.TrackID, restore.item.ExpectedVersion, now).Scan(&version)
		if errors.Is(err, pgx.ErrNoRows) {
			return nil, apperror.Conflict(
				apperror.CodeVersionConflict,
				"Track changed during the batch restore operation",
				map[string]any{"trackId": restore.item.TrackID},
			)
		}
		if err != nil {
			return nil, fmt.Errorf("restore batch track: %w", err)
		}
		versions[restore.item.TrackID] = version
	}
	if err := tx.Commit(ctx); err != nil {
		return nil, fmt.Errorf("commit batch track restore: %w", err)
	}
	result := make([]adminmutation.BatchRestoreItemRecord, 0, len(input))
	for _, item := range input {
		result = append(result, adminmutation.BatchRestoreItemRecord{
			TrackID: item.TrackID, Status: "READY", Version: versions[item.TrackID],
		})
	}
	return result, nil
}
