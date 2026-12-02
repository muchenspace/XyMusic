package admintagscraping

import (
	"context"
	"errors"
	"reflect"
	"testing"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/artworkcompletion"
)

func TestArtistArtworkCompletionFenceLocksJobThenItemThenArtist(t *testing.T) {
	mutation := &ArtistArtworkBatchMutationFence{
		JobID: "job-1", ItemID: "item-1", AttemptID: "attempt-1", WorkerID: "worker-1",
	}
	candidate := ArtistCandidate{
		Source: SourceQMusic, ID: "qq-artist", Name: "Artist", ImageURL: "https://y.qq.com/avatar.jpg",
		Aliases: []string{"Alternate"}, Score: 2,
	}
	tx := &fenceTxStub{
		t: t, job: batchJobState(JobRunning, false), item: activeBatchItemState(),
		artist: &artworkcompletion.ArtistArtworkState{Version: 3, HasArtwork: true},
		complete: func(attempt artworkcompletion.BatchAttempt, got artworkcompletion.ArtistCandidate) (bool, error) {
			want := artworkcompletion.ArtistCandidate{
				Source: "qmusic", ID: "qq-artist", Name: "Artist", ImageURL: "https://y.qq.com/avatar.jpg",
				Aliases: []string{"Alternate"}, Score: 2,
			}
			if attempt != artworkcompletion.BatchAttempt(*mutation) || !reflect.DeepEqual(got, want) {
				t.Fatalf("completed attempt/candidate = %+v / %+v, want %+v / %+v", attempt, got, mutation, want)
			}
			return true, nil
		},
	}
	fence := &artistArtworkCompletionFence{
		mutationFence: mutation, artistID: "artist-1", expectedVersion: 3, overwrite: true,
		candidate: candidate,
	}
	if err := fence.Lock(context.Background(), tx); err != nil {
		t.Fatal(err)
	}
	tx.assertCalls("artist job job-1", "artist item job-1 item-1", "artist target artist-1", "artist completion job-1 item-1")
}

func TestArtistArtworkCompletionFenceRejectsInvalidTargetBeforeRecordingSuccess(t *testing.T) {
	mutation := &ArtistArtworkBatchMutationFence{
		JobID: "job-1", ItemID: "item-1", AttemptID: "attempt-1", WorkerID: "worker-1",
	}
	tests := []struct {
		name     string
		artist   *artworkcompletion.ArtistArtworkState
		expected apperror.Code
	}{
		{name: "missing artist", expected: apperror.CodeResourceNotFound},
		{name: "stale version", artist: &artworkcompletion.ArtistArtworkState{Version: 4}, expected: apperror.CodeVersionConflict},
		{name: "existing artwork", artist: &artworkcompletion.ArtistArtworkState{Version: 3, HasArtwork: true}, expected: apperror.CodeResourceConflict},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			tx := &fenceTxStub{
				t: t, job: batchJobState(JobRunning, false), item: activeBatchItemState(), artist: test.artist,
			}
			fence := &artistArtworkCompletionFence{
				mutationFence: mutation, artistID: "artist-1", expectedVersion: 3,
			}
			if err := fence.Lock(context.Background(), tx); !apperror.IsCode(err, test.expected) {
				t.Fatalf("Lock() error = %v, want %s", err, test.expected)
			}
			tx.assertCalls("artist job job-1", "artist item job-1 item-1", "artist target artist-1")
		})
	}
}

func TestArtistArtworkCompletionFenceStopsBeforeArtistLockWhenOwnershipIsLost(t *testing.T) {
	mutation := &ArtistArtworkBatchMutationFence{
		JobID: "job-1", ItemID: "item-1", AttemptID: "attempt-1", WorkerID: "worker-1",
	}
	fence := &artistArtworkCompletionFence{
		mutationFence: mutation, artistID: "artist-1", expectedVersion: 1,
	}
	tx := &fenceTxStub{t: t, job: batchJobState(JobRunning, false)}
	if err := fence.Lock(context.Background(), tx); !errors.Is(err, ErrArtistArtworkBatchLeaseLost) {
		t.Fatalf("Lock() error = %v, want ErrArtistArtworkBatchLeaseLost", err)
	}
	tx.assertCalls("artist job job-1", "artist item job-1 item-1")
}
