// Package artworkcompletionpg binds artwork completion operations to an existing
// PostgreSQL transaction. Repositories own the transaction's lifetime.
package artworkcompletionpg

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/shared/artworkcompletion"
)

func Bind(tx pgx.Tx) artworkcompletion.Transaction {
	return transaction{tx: tx}
}

type transaction struct {
	tx pgx.Tx
}

func (tx transaction) LockTagScrapingJob(ctx context.Context, jobID string) (*artworkcompletion.BatchJobState, error) {
	state, err := scanJob(tx.tx.QueryRow(ctx, `
		SELECT status::text, cancel_requested
		FROM tag_scraping_jobs
		WHERE id = $1
		FOR UPDATE`, jobID))
	if err != nil {
		return nil, fmt.Errorf("lock tag scraping batch mutation job: %w", err)
	}
	return state, nil
}

func (tx transaction) LockTagScrapingItem(ctx context.Context, jobID, itemID string) (*artworkcompletion.BatchItemState, error) {
	state, err := scanItem(tx.tx.QueryRow(ctx, `
		SELECT status::text, attempt_id::text, locked_by,
		       COALESCE(locked_until > clock_timestamp(), false)
		FROM tag_scraping_job_items
		WHERE id = $1 AND job_id = $2
		FOR UPDATE`, itemID, jobID))
	if err != nil {
		return nil, fmt.Errorf("lock tag scraping batch mutation item: %w", err)
	}
	return state, nil
}

func (tx transaction) LockArtistArtworkBatchJob(ctx context.Context, jobID string) (*artworkcompletion.BatchJobState, error) {
	state, err := scanJob(tx.tx.QueryRow(ctx, `
		SELECT status::text, cancel_requested
		FROM artist_artwork_scraping_jobs
		WHERE id = $1
		FOR UPDATE`, jobID))
	if err != nil {
		return nil, fmt.Errorf("lock artist artwork batch mutation job: %w", err)
	}
	return state, nil
}

func (tx transaction) LockArtistArtworkBatchItem(ctx context.Context, jobID, itemID string) (*artworkcompletion.BatchItemState, error) {
	state, err := scanItem(tx.tx.QueryRow(ctx, `
		SELECT status::text, attempt_id::text, locked_by,
		       COALESCE(locked_until > clock_timestamp(), false)
		FROM artist_artwork_scraping_job_items
		WHERE id = $1 AND job_id = $2
		FOR UPDATE`, itemID, jobID))
	if err != nil {
		return nil, fmt.Errorf("lock artist artwork batch mutation item: %w", err)
	}
	return state, nil
}

func (tx transaction) LockArtistArtworkTarget(ctx context.Context, artistID string) (*artworkcompletion.ArtistArtworkState, error) {
	var state artworkcompletion.ArtistArtworkState
	err := tx.tx.QueryRow(ctx, `
		SELECT version, artwork_asset_id IS NOT NULL
		FROM artists
		WHERE id = $1
		FOR UPDATE`, artistID).Scan(&state.Version, &state.HasArtwork)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("lock artist artwork target: %w", err)
	}
	return &state, nil
}

func (tx transaction) CompleteArtistArtworkBatchItem(
	ctx context.Context,
	attempt artworkcompletion.BatchAttempt,
	candidate artworkcompletion.ArtistCandidate,
) (bool, error) {
	candidateJSON, err := json.Marshal(candidate)
	if err != nil {
		return false, fmt.Errorf("encode artist artwork candidate: %w", err)
	}
	command, err := tx.tx.Exec(ctx, `
		UPDATE artist_artwork_scraping_job_items SET
			status = 'SUCCEEDED', attempt_id = NULL, locked_by = NULL, locked_until = NULL,
			candidate = $5::jsonb, source = $6,
			message = 'Artist artwork scraping completed',
			completed_at = clock_timestamp(), updated_at = clock_timestamp()
		WHERE id = $1 AND job_id = $2 AND attempt_id = $3 AND locked_by = $4
		  AND status = 'RUNNING'`,
		attempt.ItemID, attempt.JobID, attempt.AttemptID, attempt.WorkerID,
		candidateJSON, candidate.Source,
	)
	if err != nil {
		return false, fmt.Errorf("atomically complete artist artwork scraping item: %w", err)
	}
	if command.RowsAffected() != 1 {
		return false, nil
	}
	command, err = tx.tx.Exec(ctx, `
		UPDATE artist_artwork_scraping_jobs SET
			processed = processed + 1,
			succeeded = succeeded + 1,
			updated_at = clock_timestamp()
		WHERE id = $1 AND status IN ('PENDING', 'RUNNING')`, attempt.JobID)
	if err != nil {
		return false, fmt.Errorf("atomically update artist artwork batch counts: %w", err)
	}
	return command.RowsAffected() == 1, nil
}

func scanJob(row pgx.Row) (*artworkcompletion.BatchJobState, error) {
	var state artworkcompletion.BatchJobState
	if err := row.Scan(&state.Status, &state.CancelRequested); err != nil {
		if errors.Is(err, pgx.ErrNoRows) {
			return nil, nil
		}
		return nil, err
	}
	return &state, nil
}

func scanItem(row pgx.Row) (*artworkcompletion.BatchItemState, error) {
	var state artworkcompletion.BatchItemState
	if err := row.Scan(&state.Status, &state.AttemptID, &state.WorkerID, &state.LeaseActive); err != nil {
		if errors.Is(err, pgx.ErrNoRows) {
			return nil, nil
		}
		return nil, err
	}
	return &state, nil
}
