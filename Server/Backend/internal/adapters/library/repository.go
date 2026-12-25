package libraryadapter

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"xymusic/server/internal/modules/library"
)

type Repository struct {
	pool *pgxpool.Pool
}

func NewRepository(pool *pgxpool.Pool) *Repository {
	return &Repository{pool: pool}
}

func (repository *Repository) ListFavorites(
	ctx context.Context,
	input library.ListFavoritesQuery,
) ([]library.FavoriteRecord, error) {
	conditions := []string{
		"favorite.user_id = $1",
		"track.status = 'READY'",
		"track.published_at IS NOT NULL",
	}
	arguments := []any{input.UserID}
	order := "favorite.created_at DESC, favorite.track_id DESC"
	if input.After != nil {
		switch input.Sort {
		case library.FavoriteSortFavoritedDesc:
			if input.After.CreatedAt == nil {
				return nil, errors.New("favorite time cursor is incomplete")
			}
			timePosition := appendRepositoryArgument(&arguments, *input.After.CreatedAt)
			idPosition := appendRepositoryArgument(&arguments, input.After.TrackID)
			conditions = append(conditions, fmt.Sprintf(
				"(favorite.created_at, favorite.track_id) < ($%d, $%d)", timePosition, idPosition,
			))
		case library.FavoriteSortTitleAsc:
			if input.After.Title == nil {
				return nil, errors.New("favorite title cursor is incomplete")
			}
			titlePosition := appendRepositoryArgument(&arguments, *input.After.Title)
			idPosition := appendRepositoryArgument(&arguments, input.After.TrackID)
			conditions = append(conditions, fmt.Sprintf(
				"(track.normalized_title, track.id) > ($%d, $%d)", titlePosition, idPosition,
			))
			order = "track.normalized_title ASC, track.id ASC"
		default:
			return nil, fmt.Errorf("unsupported favorite sort %q", input.Sort)
		}
	} else if input.Sort == library.FavoriteSortTitleAsc {
		order = "track.normalized_title ASC, track.id ASC"
	} else if input.Sort != library.FavoriteSortFavoritedDesc {
		return nil, fmt.Errorf("unsupported favorite sort %q", input.Sort)
	}
	limitPosition := appendRepositoryArgument(&arguments, input.Limit)
	rows, err := repository.pool.Query(ctx, `
		SELECT favorite.track_id, favorite.created_at, track.normalized_title
		FROM favorite_tracks favorite
		JOIN tracks track ON track.id = favorite.track_id
		WHERE `+strings.Join(conditions, " AND ")+`
		ORDER BY `+order+`
		LIMIT $`+fmt.Sprintf("%d", limitPosition), arguments...)
	if err != nil {
		return nil, fmt.Errorf("list favorite tracks: %w", err)
	}
	defer rows.Close()
	result := make([]library.FavoriteRecord, 0)
	for rows.Next() {
		var item library.FavoriteRecord
		if err := rows.Scan(&item.TrackID, &item.FavoritedAt, &item.NormalizedTitle); err != nil {
			return nil, fmt.Errorf("scan favorite track: %w", err)
		}
		result = append(result, item)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate favorite tracks: %w", err)
	}
	return result, nil
}

func (repository *Repository) PlayableTrackExists(ctx context.Context, trackID string) (bool, error) {
	var exists bool
	err := repository.pool.QueryRow(ctx, `
		SELECT EXISTS (
			SELECT 1 FROM tracks
			WHERE id = $1 AND status = 'READY' AND published_at IS NOT NULL
		)`, trackID).Scan(&exists)
	if err != nil {
		return false, fmt.Errorf("check playable track: %w", err)
	}
	return exists, nil
}

func (repository *Repository) TrackExists(ctx context.Context, trackID string) (bool, error) {
	var exists bool
	err := repository.pool.QueryRow(ctx, "SELECT EXISTS (SELECT 1 FROM tracks WHERE id = $1)", trackID).Scan(&exists)
	if err != nil {
		return false, fmt.Errorf("check track existence: %w", err)
	}
	return exists, nil
}

func (repository *Repository) AddFavorite(ctx context.Context, userID, trackID string) (time.Time, error) {
	var createdAt time.Time
	err := repository.pool.QueryRow(ctx, `
		INSERT INTO favorite_tracks (user_id, track_id)
		VALUES ($1, $2)
		ON CONFLICT (user_id, track_id) DO NOTHING
		RETURNING created_at`, userID, trackID).Scan(&createdAt)
	if err == nil {
		return createdAt, nil
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return time.Time{}, fmt.Errorf("add favorite track: %w", err)
	}
	err = repository.pool.QueryRow(ctx, `
		SELECT created_at
		FROM favorite_tracks
		WHERE user_id = $1 AND track_id = $2`, userID, trackID).Scan(&createdAt)
	if err != nil {
		return time.Time{}, fmt.Errorf("read favorite track after insert: %w", err)
	}
	return createdAt, nil
}

func (repository *Repository) RemoveFavorite(ctx context.Context, userID, trackID string) error {
	if _, err := repository.pool.Exec(ctx, `
		DELETE FROM favorite_tracks
		WHERE user_id = $1 AND track_id = $2`, userID, trackID); err != nil {
		return fmt.Errorf("remove favorite track: %w", err)
	}
	return nil
}

func (repository *Repository) ListHistory(
	ctx context.Context,
	input library.ListHistoryQuery,
) ([]library.HistoryRecord, error) {
	conditions := []string{"user_id = $1"}
	arguments := []any{input.UserID}
	if input.After != nil {
		timePosition := appendRepositoryArgument(&arguments, input.After.LastPlayedAt)
		idPosition := appendRepositoryArgument(&arguments, input.After.TrackID)
		conditions = append(conditions, fmt.Sprintf(
			"(last_played_at, track_id) < ($%d, $%d)", timePosition, idPosition,
		))
	}
	limitPosition := appendRepositoryArgument(&arguments, input.Limit)
	rows, err := repository.pool.Query(ctx, `
		SELECT track_id, last_position_ms, play_count, last_played_at,
		       completed, last_playback_session_id, updated_at
		FROM play_history
		WHERE `+strings.Join(conditions, " AND ")+`
		ORDER BY last_played_at DESC, track_id DESC
		LIMIT $`+fmt.Sprintf("%d", limitPosition), arguments...)
	if err != nil {
		return nil, fmt.Errorf("list play history: %w", err)
	}
	defer rows.Close()
	result := make([]library.HistoryRecord, 0)
	for rows.Next() {
		item, err := scanHistory(rows)
		if err != nil {
			return nil, fmt.Errorf("scan play history: %w", err)
		}
		result = append(result, item)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate play history: %w", err)
	}
	return result, nil
}

func (repository *Repository) UpsertPlayback(ctx context.Context, input library.PlaybackWrite) (library.HistoryRecord, error) {
	tx, err := repository.pool.Begin(ctx)
	if err != nil {
		return library.HistoryRecord{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	started, err := recordListeningSession(ctx, tx, input)
	if err != nil {
		return library.HistoryRecord{}, err
	}
	completed := input.Event == library.PlaybackEventCompleted
	row := tx.QueryRow(ctx, `
		INSERT INTO play_history (
			user_id, track_id, last_position_ms, play_count, last_played_at,
			completed, last_playback_session_id, updated_at
		) VALUES ($1, $2, $3, CASE WHEN $6 THEN 1 ELSE 0 END, $4, $7, $5, $8)
		ON CONFLICT (user_id, track_id) DO UPDATE SET
			play_count = play_history.play_count + excluded.play_count,
			last_position_ms = CASE WHEN play_history.last_played_at <= excluded.last_played_at THEN excluded.last_position_ms ELSE play_history.last_position_ms END,
			last_played_at = greatest(play_history.last_played_at, excluded.last_played_at),
			completed = CASE WHEN play_history.last_played_at <= excluded.last_played_at THEN excluded.completed ELSE play_history.completed END,
			last_playback_session_id = CASE WHEN play_history.last_played_at <= excluded.last_played_at THEN excluded.last_playback_session_id ELSE play_history.last_playback_session_id END,
			updated_at = CASE WHEN play_history.last_played_at <= excluded.last_played_at OR $6 THEN excluded.updated_at ELSE play_history.updated_at END
		RETURNING track_id, last_position_ms, play_count, last_played_at,
		          completed, last_playback_session_id, updated_at`,
		input.UserID,
		input.TrackID,
		input.PositionMS,
		input.OccurredAt,
		input.PlaybackSessionID,
		started,
		completed,
		input.UpdatedAt,
	)
	result, err := scanHistory(row)
	if err != nil {
		return library.HistoryRecord{}, fmt.Errorf("upsert play history: %w", err)
	}
	return result, tx.Commit(ctx)
}

// Only the increase in the player's monotonic session total counts. Android can
// coalesce offline checkpoints, and a retry can arrive after a more recent sample.
func recordListeningSession(ctx context.Context, tx pgx.Tx, p library.PlaybackWrite) (bool, error) {
	_, err := tx.Exec(ctx, `INSERT INTO listening_sessions(user_id,track_id,session_id,last_event_at)
		VALUES ($1,$2,$3,$4) ON CONFLICT DO NOTHING`, p.UserID, p.TrackID, p.PlaybackSessionID, p.OccurredAt)
	if err != nil {
		return false, err
	}
	var previous int64
	var hasStart bool
	err = tx.QueryRow(ctx, `SELECT listened_ms, started_at IS NOT NULL FROM listening_sessions
		WHERE user_id=$1 AND track_id=$2 AND session_id=$3 FOR UPDATE`, p.UserID, p.TrackID, p.PlaybackSessionID).Scan(&previous, &hasStart)
	if err != nil {
		return false, err
	}
	start := p.Event == library.PlaybackEventStarted
	delta := max(int64(0), p.ListenedMS-previous)
	_, err = tx.Exec(ctx, `UPDATE listening_sessions SET
		started_at = CASE WHEN $5 THEN least(started_at,$4::timestamptz) ELSE started_at END,
		last_event_at = greatest(last_event_at,$4), listened_ms = greatest(listened_ms,$6),
		played = played + tstzmultirange(tstzrange($7,$4,'[)'))
		WHERE user_id=$1 AND track_id=$2 AND session_id=$3`, p.UserID, p.TrackID, p.PlaybackSessionID,
		p.OccurredAt, start, p.ListenedMS, p.OccurredAt.Add(-time.Duration(delta)*time.Millisecond))
	return start && !hasStart, err
}

const playbackSnapshotColumns = `installation_id, source_platform, queue_id, track_ids::text[],
	current_index, position_ms, occurred_at, playback_state, COALESCE(pause_id::text, ''), revision, claimed`

func (repository *Repository) GetPlaybackSnapshot(ctx context.Context, device library.PlaybackDevice, filter library.PlaybackSnapshotFilter) (*library.PlaybackSnapshotRecord, error) {
	var after *time.Time
	if !filter.AfterOccurredAt.IsZero() {
		after = &filter.AfterOccurredAt
	}
	row := repository.pool.QueryRow(ctx, `
		SELECT `+playbackSnapshotColumns+`
		FROM playback_snapshots
		WHERE user_id = $1 AND installation_id <> $2
		  AND playback_state = 'PAUSED' AND NOT claimed
		  AND revision > $3 AND ($4::timestamptz IS NULL OR occurred_at > $4)
		  AND pause_id IS DISTINCT FROM NULLIF($5::text, '')::uuid`,
		device.UserID, device.InstallationID, filter.AfterRevision, after, filter.ExcludePauseID)
	return scanPlaybackSnapshot(row, device.UserID)
}

func scanPlaybackSnapshot(row pgx.Row, userID string) (*library.PlaybackSnapshotRecord, error) {
	var record library.PlaybackSnapshotRecord
	record.Device.UserID = userID
	err := row.Scan(
		&record.Device.InstallationID, &record.Device.Platform, &record.QueueID, &record.TrackIDs,
		&record.CurrentIndex, &record.PositionMS, &record.OccurredAt, &record.State, &record.PauseID, &record.Revision, &record.Claimed,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("read playback snapshot: %w", err)
	}
	return &record, nil
}

func (repository *Repository) UpsertPlaybackSnapshot(ctx context.Context, input library.PlaybackSnapshotWrite) error {
	if input.TrackIDs == nil {
		return repository.updateSnapshotProgress(ctx, input)
	}
	_, err := repository.pool.Exec(ctx, `
		INSERT INTO playback_snapshots (
			user_id, installation_id, source_platform, queue_id, track_ids,
			current_index, position_ms, occurred_at, playback_state, pause_id
		) VALUES ($1, $2, $3, $4, $5::text[]::uuid[], $6, $7, $8, $9, NULLIF($10::text, '')::uuid)
		ON CONFLICT (user_id) DO UPDATE SET
			installation_id = excluded.installation_id,
			source_platform = excluded.source_platform,
			queue_id = excluded.queue_id,
			track_ids = excluded.track_ids,
			current_index = excluded.current_index,
			position_ms = excluded.position_ms,
			occurred_at = excluded.occurred_at,
			playback_state = excluded.playback_state,
			pause_id = excluded.pause_id,
			claimed = playback_snapshots.claimed AND playback_snapshots.pause_id IS NOT DISTINCT FROM excluded.pause_id,
			revision = playback_snapshots.revision + 1
		WHERE playback_snapshots.occurred_at < excluded.occurred_at`,
		input.Device.UserID, input.Device.InstallationID, input.Device.Platform, input.QueueID, input.TrackIDs,
		input.CurrentIndex, input.PositionMS, input.OccurredAt, input.State, input.PauseID,
	)
	if err != nil {
		return fmt.Errorf("save playback snapshot: %w", err)
	}
	return nil
}

func (repository *Repository) updateSnapshotProgress(ctx context.Context, input library.PlaybackSnapshotWrite) error {
	// The common case writes a small checkpoint without reloading or rewriting
	// the track array. A concurrent full replacement invalidates its queue ID.
	result, err := repository.pool.Exec(ctx, `
		UPDATE playback_snapshots SET
			current_index = $4, position_ms = $5, occurred_at = $6, playback_state = $7,
			pause_id = NULLIF($8::text, '')::uuid,
			claimed = claimed AND pause_id IS NOT DISTINCT FROM NULLIF($8::text, '')::uuid,
			revision = revision + 1
		WHERE user_id = $1 AND installation_id = $2 AND queue_id = $3
		  AND $4 >= 0 AND $4 < cardinality(track_ids) AND occurred_at < $6`,
		input.Device.UserID, input.Device.InstallationID, input.QueueID,
		input.CurrentIndex, input.PositionMS, input.OccurredAt, input.State, input.PauseID,
	)
	if err != nil {
		return fmt.Errorf("update playback snapshot progress: %w", err)
	}
	if result.RowsAffected() > 0 {
		return nil
	}
	var stale, invalidIndex bool
	err = repository.pool.QueryRow(ctx, `
		SELECT occurred_at >= $2,
		       installation_id = $3 AND queue_id = $4 AND ($5 < 0 OR $5 >= cardinality(track_ids))
		FROM playback_snapshots WHERE user_id = $1`,
		input.Device.UserID, input.OccurredAt, input.Device.InstallationID, input.QueueID, input.CurrentIndex,
	).Scan(&stale, &invalidIndex)
	switch {
	case errors.Is(err, pgx.ErrNoRows):
		return library.ErrSnapshotQueueMismatch
	case err != nil:
		return fmt.Errorf("check playback snapshot version: %w", err)
	case stale:
		return nil
	case invalidIndex:
		return library.ErrSnapshotIndex
	default:
		return library.ErrSnapshotQueueMismatch
	}
}

// Silent restores and visible prompts only check the pause. A manual resume
// consumes it in a single conditional write, even if two clients tap at once.
func (repository *Repository) ConfirmPlayback(ctx context.Context, device library.PlaybackDevice, input library.ConfirmPlaybackInput) (bool, error) {
	const match = ` WHERE user_id = $1 AND installation_id <> $2
		AND playback_state = 'PAUSED' AND pause_id = $3 AND revision = $4 AND NOT claimed`
	args := []any{device.UserID, device.InstallationID, input.PauseID, input.Revision}
	if input.Claim {
		result, err := repository.pool.Exec(ctx, `UPDATE playback_snapshots SET claimed = true`+match, args...)
		if err != nil {
			return false, fmt.Errorf("claim playback pause: %w", err)
		}
		return result.RowsAffected() == 1, nil
	}
	var valid bool
	err := repository.pool.QueryRow(ctx, `SELECT EXISTS(SELECT 1 FROM playback_snapshots`+match+`)`, args...).Scan(&valid)
	if err != nil {
		return false, fmt.Errorf("check playback pause: %w", err)
	}
	return valid, nil
}

type historyScanner interface {
	Scan(...any) error
}

func scanHistory(scanner historyScanner) (library.HistoryRecord, error) {
	var result library.HistoryRecord
	err := scanner.Scan(
		&result.TrackID,
		&result.LastPositionMS,
		&result.PlayCount,
		&result.LastPlayedAt,
		&result.Completed,
		&result.LastPlaybackSessionID,
		&result.UpdatedAt,
	)
	return result, err
}

func appendRepositoryArgument(arguments *[]any, value any) int {
	*arguments = append(*arguments, value)
	return len(*arguments)
}
