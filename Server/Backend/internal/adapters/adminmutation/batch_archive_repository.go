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

func (repository *Repository) ArchiveTracksBatch(
	ctx context.Context,
	input []adminmutation.BatchTrackItemInput,
) ([]adminmutation.BatchArchiveItemRecord, error) {
	tx, err := repository.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return nil, fmt.Errorf("begin batch track archive: %w", err)
	}
	defer tx.Rollback(ctx)

	items := append([]adminmutation.BatchTrackItemInput(nil), input...)
	sort.Slice(items, func(left, right int) bool { return items[left].TrackID < items[right].TrackID })
	prepared := make([]adminmutation.BatchTrackItemInput, 0, len(items))
	for _, item := range items {
		state, err := lockTrackMutationState(ctx, tx, item.TrackID)
		if err != nil {
			return nil, err
		}
		if err := adminmutation.CheckTrackVersion(item.ExpectedVersion, state.Version, item.TrackID); err != nil {
			return nil, err
		}
		if err := adminmutation.CanArchiveTrack(state.Status, item.TrackID); err != nil {
			return nil, err
		}
		prepared = append(prepared, item)
	}

	for _, item := range prepared {
		if err := cancelTrackWritebacksForArchive(ctx, tx, item.TrackID); err != nil {
			return nil, err
		}
	}

	now := time.Now().UTC()
	versions := make(map[string]int, len(prepared))
	for _, item := range prepared {
		var version int
		err := tx.QueryRow(ctx, `UPDATE tracks
			SET status='ARCHIVED',archived_manually=true,version=version+1,updated_at=$3
			WHERE id=$1 AND version=$2 AND status<>'ARCHIVED'
			RETURNING version`, item.TrackID, item.ExpectedVersion, now).Scan(&version)
		if errors.Is(err, pgx.ErrNoRows) {
			return nil, apperror.Conflict(
				apperror.CodeVersionConflict,
				"Track changed during the batch archive operation",
				map[string]any{"trackId": item.TrackID},
			)
		}
		if err != nil {
			return nil, fmt.Errorf("archive batch track: %w", err)
		}
		versions[item.TrackID] = version
	}

	if err := tx.Commit(ctx); err != nil {
		return nil, fmt.Errorf("commit batch track archive: %w", err)
	}
	result := make([]adminmutation.BatchArchiveItemRecord, 0, len(input))
	for _, item := range input {
		result = append(result, adminmutation.BatchArchiveItemRecord{
			TrackID: item.TrackID, Status: "ARCHIVED", Version: versions[item.TrackID],
		})
	}
	return result, nil
}
