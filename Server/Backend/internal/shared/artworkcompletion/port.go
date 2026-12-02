// Package artworkcompletion defines the Go-only contract for fences that run
// inside the transaction attaching a scraped artwork upload.
package artworkcompletion

import "context"

// Fence checks whether the upload may be finalized and may record a batch
// result. Any error aborts both the fence's writes and the upload finalization.
type Fence interface {
	Lock(context.Context, Transaction) error
}

// Transaction provides the operations used by artwork completion fences. Locks
// and writes remain part of the caller's transaction. A lock returns a nil
// state when the requested row does not exist.
type Transaction interface {
	LockTagScrapingJob(ctx context.Context, jobID string) (*BatchJobState, error)
	LockTagScrapingItem(ctx context.Context, jobID string, itemID string) (*BatchItemState, error)
	LockArtistArtworkBatchJob(ctx context.Context, jobID string) (*BatchJobState, error)
	LockArtistArtworkBatchItem(ctx context.Context, jobID string, itemID string) (*BatchItemState, error)
	LockArtistArtworkTarget(ctx context.Context, artistID string) (*ArtistArtworkState, error)

	// CompleteArtistArtworkBatchItem records success and advances the job
	// counters after the fence has locked the job, item, and artist. If it
	// returns false or an error, the fence must abort the transaction.
	CompleteArtistArtworkBatchItem(context.Context, BatchAttempt, ArtistCandidate) (bool, error)
}

type BatchAttempt struct {
	JobID     string
	ItemID    string
	AttemptID string
	WorkerID  string
}

func (attempt BatchAttempt) Valid() bool {
	return attempt.JobID != "" && attempt.ItemID != "" && attempt.AttemptID != "" && attempt.WorkerID != ""
}

type BatchJobState struct {
	Status          string
	CancelRequested bool
}

type BatchItemState struct {
	Status      string
	AttemptID   *string
	WorkerID    *string
	LeaseActive bool
}

type ArtistArtworkState struct {
	Version    int
	HasArtwork bool
}

type ArtistCandidate struct {
	Source   string   `json:"source"`
	ID       string   `json:"id"`
	Name     string   `json:"name"`
	ImageURL string   `json:"imageUrl"`
	Aliases  []string `json:"aliases"`
	Score    float64  `json:"score"`
}
