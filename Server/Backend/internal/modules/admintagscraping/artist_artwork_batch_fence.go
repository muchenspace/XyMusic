package admintagscraping

import (
	"context"
	"errors"

	"xymusic/server/internal/shared/artworkcompletion"
)

var (
	errArtistArtworkBatchCancellationRequested = errors.New("artist artwork batch cancellation was requested")
	ErrArtistArtworkBatchLeaseLost             = errors.New("artist artwork batch item lease was lost")
)

type ArtistArtworkBatchMutationFence artworkcompletion.BatchAttempt

// Lock is called inside the final AdminMedia transaction. It prevents a
// cancelled, expired, or reclaimed batch attempt from committing artwork.
func (fence *ArtistArtworkBatchMutationFence) Lock(ctx context.Context, tx artworkcompletion.Transaction) error {
	if fence == nil {
		return nil
	}
	attempt := artworkcompletion.BatchAttempt(*fence)
	if !attempt.Valid() {
		return ErrArtistArtworkBatchLeaseLost
	}
	return lockBatchAttempt(ctx, attempt, tx.LockArtistArtworkBatchJob, tx.LockArtistArtworkBatchItem,
		errArtistArtworkBatchCancellationRequested, ErrArtistArtworkBatchLeaseLost)
}

// CommitSuccess records the item result before the surrounding AdminMedia
// transaction commits. Any later media or artist failure rolls this update
// back together with the artwork attachment.
func (fence *ArtistArtworkBatchMutationFence) CommitSuccess(
	ctx context.Context,
	tx artworkcompletion.Transaction,
	candidate ArtistCandidate,
) error {
	if fence == nil {
		return ErrArtistArtworkBatchLeaseLost
	}
	attempt := artworkcompletion.BatchAttempt(*fence)
	if !attempt.Valid() {
		return ErrArtistArtworkBatchLeaseLost
	}
	completed, err := tx.CompleteArtistArtworkBatchItem(ctx, attempt, artworkcompletion.ArtistCandidate{
		Source: string(candidate.Source), ID: candidate.ID, Name: candidate.Name,
		ImageURL: candidate.ImageURL, Aliases: candidate.Aliases, Score: candidate.Score,
	})
	if err != nil {
		return err
	}
	if !completed {
		return ErrArtistArtworkBatchLeaseLost
	}
	return nil
}

var _ artistArtworkSuccessFence = (*ArtistArtworkBatchMutationFence)(nil)
