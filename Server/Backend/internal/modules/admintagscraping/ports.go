package admintagscraping

import (
	"context"
	"io"
	"time"

	"xymusic/server/internal/shared/artworkcompletion"
)

type MusicPlatform interface {
	Search(context.Context, Source, string) ([]Candidate, error)
	SearchArtists(context.Context, Source, string) ([]ArtistCandidate, error)
	Lyric(context.Context, Source, Candidate, bool) (LyricResult, error)
	DownloadArtwork(context.Context, string) (DownloadedArtwork, error)
}

type ArtworkApplier interface {
	ApplyAlbumArtwork(context.Context, string, string, DownloadedArtwork) error
	ApplyArtistArtwork(context.Context, string, string, int, bool, DownloadedArtwork) error
}

// MediaUploadPurpose mirrors the admin media purposes this module reserves.
type MediaUploadPurpose string

const (
	MediaPurposeArtistArtwork MediaUploadPurpose = "ARTIST_ARTWORK"
	MediaPurposeAlbumArtwork  MediaUploadPurpose = "ALBUM_ARTWORK"
)

type MediaCompletionFence = artworkcompletion.Fence

type MediaCreateUploadInput struct {
	Purpose        MediaUploadPurpose
	TargetID       string
	FileName       string
	ContentType    string
	SizeBytes      int64
	ChecksumSHA256 string
}

type MediaCompleteUploadInput struct {
	CompletionFence MediaCompletionFence
}

type MediaUploadReservation struct {
	ID string
}

type MediaUploadCompletion struct {
	UploadID string
	AssetID  string
}

type AdminMediaAPI interface {
	CreateUpload(context.Context, string, string, MediaCreateUploadInput) (MediaUploadReservation, bool, error)
	UploadDirect(context.Context, string, string, io.Reader, int64) error
	CompleteUpload(context.Context, string, string, string, MediaCompleteUploadInput) (MediaUploadCompletion, bool, error)
	AbandonUpload(context.Context, string, string) error
}

type Logger interface {
	Info(string, map[string]any)
	Warn(string, map[string]any)
	Error(string, map[string]any)
}

type Store interface {
	Metadata(context.Context, string) (TrackMetadata, error)
	MetadataBatch(context.Context, []string) (map[string]TrackMetadata, error)
	UpdateMetadata(context.Context, string, string, int, MetadataPatch, string) (TrackMetadata, error)
	TrackAlbumID(context.Context, string) (*string, error)
	EnqueueWriteback(context.Context, string, string, int, string) (WritebackJob, error)

	ValidateBatchWriteback(context.Context, []BatchItemInput) error
	CreateBatch(context.Context, string, CreateBatchInput) (string, error)
	Batch(context.Context, string, *time.Time) (BatchJobRecord, []BatchItemRecord, error)
	RequestBatchCancel(context.Context, string) error
	RetryBatch(context.Context, string) error
	RecoverExpiredBatchItems(context.Context, time.Time) error
	ClaimBatchItems(context.Context, string, time.Time, time.Duration, int) (BatchClaimResult, error)
	RenewBatchItemLease(context.Context, string, string, string, string, time.Time) (BatchLeaseControl, error)
	BatchCancelRequested(context.Context, string) (bool, error)
	// RetryBatchItem atomically releases the current lease and makes the item
	// claimable after nextAttemptAt. It preserves the consumed attempt count
	// so retries remain bounded by the durable item limit.
	RetryBatchItem(context.Context, string, string, string, string, *Candidate, string, time.Time, time.Time) (BatchLeaseControl, error)
	CompleteBatchItems(context.Context, string, string, []BatchItemCompletion, time.Time) ([]string, error)
	ReleaseBatchItem(context.Context, string, string, string, time.Time) error
	FinishBatch(context.Context, string, time.Time) (bool, error)
}

type Idempotency interface {
	Execute(context.Context, IdempotencyInput, func() (IdempotencyResponse, error)) (IdempotencyResult, error)
}
