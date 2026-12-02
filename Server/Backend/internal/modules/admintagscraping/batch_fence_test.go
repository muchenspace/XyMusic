package admintagscraping

import (
	"context"
	"errors"
	"slices"
	"strings"
	"testing"

	"xymusic/server/internal/shared/artworkcompletion"
)

func TestBatchMutationFenceLockUsesJobThenItemOrder(t *testing.T) {
	fence := &BatchMutationFence{
		JobID: "job-1", ItemID: "item-1", AttemptID: "attempt-1", WorkerID: "worker-1",
	}
	tx := &fenceTxStub{
		t: t, job: batchJobState(JobRunning, false), item: activeBatchItemState(),
	}
	if err := fence.Lock(context.Background(), tx); err != nil {
		t.Fatal(err)
	}
	tx.assertCalls("tag job job-1", "tag item job-1 item-1")
}

func TestBatchMutationFenceLockRejectsCancellationBeforeItemLock(t *testing.T) {
	fence := &BatchMutationFence{
		JobID: "job-1", ItemID: "item-1", AttemptID: "attempt-1", WorkerID: "worker-1",
	}
	// Cancellation takes precedence over the terminal job status.
	tx := &fenceTxStub{t: t, job: batchJobState(JobCancelled, true)}
	if err := fence.Lock(context.Background(), tx); !errors.Is(err, errBatchCancellationRequested) {
		t.Fatalf("Lock() error = %v, want cancellation", err)
	}
	tx.assertCalls("tag job job-1")
}

func TestBatchMutationFenceLockRejectsLostLease(t *testing.T) {
	tests := []struct {
		name      string
		job       *artworkcompletion.BatchJobState
		item      *artworkcompletion.BatchItemState
		locksItem bool
	}{
		{name: "missing job"},
		{name: "inactive job", job: batchJobState(JobCompleted, false)},
		{name: "missing item", job: batchJobState(JobRunning, false), locksItem: true},
		{
			name: "stale attempt", job: batchJobState(JobRunning, false), locksItem: true,
			item: batchItemState(ItemRunning, "attempt-2", "worker-1", true),
		},
		{
			name: "different worker", job: batchJobState(JobRunning, false), locksItem: true,
			item: batchItemState(ItemRunning, "attempt-1", "worker-2", true),
		},
		{
			name: "expired lease", job: batchJobState(JobRunning, false), locksItem: true,
			item: batchItemState(ItemRunning, "attempt-1", "worker-1", false),
		},
		{
			name: "inactive item", job: batchJobState(JobRunning, false), locksItem: true,
			item: batchItemState(ItemPending, "attempt-1", "worker-1", true),
		},
		{
			name: "cleared ownership", job: batchJobState(JobRunning, false), locksItem: true,
			item: &artworkcompletion.BatchItemState{Status: string(ItemRunning), LeaseActive: true},
		},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			fence := &BatchMutationFence{
				JobID: "job-1", ItemID: "item-1", AttemptID: "attempt-1", WorkerID: "worker-1",
			}
			tx := &fenceTxStub{t: t, job: test.job, item: test.item}
			if err := fence.Lock(context.Background(), tx); !errors.Is(err, ErrBatchLeaseLost) {
				t.Fatalf("Lock() error = %v, want ErrBatchLeaseLost", err)
			}
			wantCalls := []string{"tag job job-1"}
			if test.locksItem {
				wantCalls = append(wantCalls, "tag item job-1 item-1")
			}
			tx.assertCalls(wantCalls...)
		})
	}
}

func TestBatchMutationFenceLockRejectsMissingOwnershipFields(t *testing.T) {
	if err := (&BatchMutationFence{JobID: "job-1"}).Lock(context.Background(), nil); !errors.Is(err, ErrBatchLeaseLost) {
		t.Fatalf("Lock() error = %v, want ErrBatchLeaseLost", err)
	}
}

func batchJobState(status JobStatus, cancelled bool) *artworkcompletion.BatchJobState {
	return &artworkcompletion.BatchJobState{Status: string(status), CancelRequested: cancelled}
}

func batchItemState(status ItemStatus, attemptID, workerID string, leaseActive bool) *artworkcompletion.BatchItemState {
	return &artworkcompletion.BatchItemState{
		Status: string(status), AttemptID: &attemptID, WorkerID: &workerID, LeaseActive: leaseActive,
	}
}

func activeBatchItemState() *artworkcompletion.BatchItemState {
	return batchItemState(ItemRunning, "attempt-1", "worker-1", true)
}

type fenceTxStub struct {
	t        *testing.T
	calls    []string
	job      *artworkcompletion.BatchJobState
	item     *artworkcompletion.BatchItemState
	artist   *artworkcompletion.ArtistArtworkState
	complete func(artworkcompletion.BatchAttempt, artworkcompletion.ArtistCandidate) (bool, error)
}

func (tx *fenceTxStub) record(parts ...string) {
	tx.calls = append(tx.calls, strings.Join(parts, " "))
}

func (tx *fenceTxStub) assertCalls(want ...string) {
	tx.t.Helper()
	if !slices.Equal(tx.calls, want) {
		tx.t.Fatalf("fence calls = %q, want %q", tx.calls, want)
	}
}

func (tx *fenceTxStub) LockTagScrapingJob(_ context.Context, jobID string) (*artworkcompletion.BatchJobState, error) {
	tx.record("tag job", jobID)
	return tx.job, nil
}

func (tx *fenceTxStub) LockTagScrapingItem(_ context.Context, jobID, itemID string) (*artworkcompletion.BatchItemState, error) {
	tx.record("tag item", jobID, itemID)
	return tx.item, nil
}

func (tx *fenceTxStub) LockArtistArtworkBatchJob(_ context.Context, jobID string) (*artworkcompletion.BatchJobState, error) {
	tx.record("artist job", jobID)
	return tx.job, nil
}

func (tx *fenceTxStub) LockArtistArtworkBatchItem(_ context.Context, jobID, itemID string) (*artworkcompletion.BatchItemState, error) {
	tx.record("artist item", jobID, itemID)
	return tx.item, nil
}

func (tx *fenceTxStub) LockArtistArtworkTarget(_ context.Context, artistID string) (*artworkcompletion.ArtistArtworkState, error) {
	tx.record("artist target", artistID)
	return tx.artist, nil
}

func (tx *fenceTxStub) CompleteArtistArtworkBatchItem(
	_ context.Context,
	attempt artworkcompletion.BatchAttempt,
	candidate artworkcompletion.ArtistCandidate,
) (bool, error) {
	tx.record("artist completion", attempt.JobID, attempt.ItemID)
	if tx.complete == nil {
		tx.t.Fatal("unexpected artist batch completion")
	}
	return tx.complete(attempt, candidate)
}
