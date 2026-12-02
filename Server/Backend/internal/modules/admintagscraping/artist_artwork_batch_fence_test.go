package admintagscraping

import (
	"context"
	"errors"
	"testing"

	"xymusic/server/internal/shared/artworkcompletion"
)

func TestArtistArtworkBatchMutationFenceRejectsCancellationBeforeItemLock(t *testing.T) {
	fence := &ArtistArtworkBatchMutationFence{
		JobID: "job-1", ItemID: "item-1", AttemptID: "attempt-1", WorkerID: "worker-1",
	}
	tx := &fenceTxStub{t: t, job: batchJobState(JobRunning, true)}
	if err := fence.Lock(context.Background(), tx); !errors.Is(err, errArtistArtworkBatchCancellationRequested) {
		t.Fatalf("Lock() error = %v, want artist batch cancellation", err)
	}
	tx.assertCalls("artist job job-1")
}

func TestArtistArtworkBatchMutationFenceRejectsLostOwnershipWhileCommitting(t *testing.T) {
	fence := &ArtistArtworkBatchMutationFence{
		JobID: "job-1", ItemID: "item-1", AttemptID: "attempt-1", WorkerID: "worker-1",
	}
	tx := &fenceTxStub{
		t: t,
		complete: func(artworkcompletion.BatchAttempt, artworkcompletion.ArtistCandidate) (bool, error) {
			return false, nil
		},
	}
	if err := fence.CommitSuccess(context.Background(), tx, ArtistCandidate{}); !errors.Is(err, ErrArtistArtworkBatchLeaseLost) {
		t.Fatalf("CommitSuccess() error = %v, want ErrArtistArtworkBatchLeaseLost", err)
	}
	tx.assertCalls("artist completion job-1 item-1")
}
