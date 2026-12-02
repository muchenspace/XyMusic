package admintagscraping

import (
	"context"
	"errors"

	"xymusic/server/internal/shared/artworkcompletion"
)

var (
	errBatchCancellationRequested = errors.New("tag scraping batch cancellation was requested")
	ErrBatchLeaseLost             = errors.New("tag scraping batch item lease was lost")
)

type BatchMutationFence artworkcompletion.BatchAttempt

type batchMutationContextKey struct{}

func withBatchMutationFence(ctx context.Context, fence *BatchMutationFence) context.Context {
	if fence == nil {
		return ctx
	}
	return context.WithValue(ctx, batchMutationContextKey{}, fence)
}

func batchMutationFenceFromContext(ctx context.Context) *BatchMutationFence {
	if ctx == nil {
		return nil
	}
	fence, _ := ctx.Value(batchMutationContextKey{}).(*BatchMutationFence)
	return fence
}

// Lock serializes a batch mutation with cancellation, lease renewal, reclaim,
// and completion. Every caller locks the job before the item to keep the
// transaction order stable across workers.
func (fence *BatchMutationFence) Lock(ctx context.Context, tx artworkcompletion.Transaction) error {
	if fence == nil {
		return nil
	}
	attempt := artworkcompletion.BatchAttempt(*fence)
	if !attempt.Valid() {
		return ErrBatchLeaseLost
	}
	return lockBatchAttempt(ctx, attempt, tx.LockTagScrapingJob, tx.LockTagScrapingItem,
		errBatchCancellationRequested, ErrBatchLeaseLost)
}

func lockBatchAttempt(
	ctx context.Context,
	attempt artworkcompletion.BatchAttempt,
	lockJob func(context.Context, string) (*artworkcompletion.BatchJobState, error),
	lockItem func(context.Context, string, string) (*artworkcompletion.BatchItemState, error),
	cancelled, leaseLost error,
) error {
	job, err := lockJob(ctx, attempt.JobID)
	if err != nil {
		return err
	}
	if job == nil {
		return leaseLost
	}
	if job.CancelRequested {
		return cancelled
	}
	if status := JobStatus(job.Status); status != JobPending && status != JobRunning {
		return leaseLost
	}
	item, err := lockItem(ctx, attempt.JobID, attempt.ItemID)
	if err != nil {
		return err
	}
	if item == nil || ItemStatus(item.Status) != ItemRunning || item.AttemptID == nil || *item.AttemptID != attempt.AttemptID ||
		item.WorkerID == nil || *item.WorkerID != attempt.WorkerID || !item.LeaseActive {
		return leaseLost
	}
	return nil
}
