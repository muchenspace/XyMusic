package adminmedia

import (
	"context"
	"io"
	"time"

	"xymusic/server/internal/modules/adminauth"
	"xymusic/server/internal/shared/artworkcompletion"
	"xymusic/server/internal/shared/idempotencyport"
)

type Identity = adminauth.Identity

type CompletionFence = artworkcompletion.Fence

type AssetStore interface {
	ResolveAssetPath(string) (string, error)
	WriteUploadStream(context.Context, io.Reader, int64, string, string) (int64, string, error)
	CommitUpload(context.Context, string, string) (string, error)
	DeleteAsset(string) error
	AssetDirectory() string
}

type Store interface {
	CreateUpload(context.Context, UploadReservation) error
	FindUpload(context.Context, string) (UploadReservation, error)
	AttachUploadContent(context.Context, string, string, string, time.Time) (string, bool, error)
	ClaimUploadCompletion(context.Context, string, string, time.Time, time.Duration) (CompletionClaim, error)
	UploadCompletionStatus(context.Context, string) (string, error)
	FinalizeUpload(context.Context, FinalizeUploadParams) error
	FailUploadCompletion(context.Context, string, string, bool, string, time.Time) error
	AbandonUpload(context.Context, string, string) error
}

type MediaInspector interface {
	Inspect(context.Context, UploadReservation) (InspectedMedia, error)
}

type IdempotencyInput = idempotencyport.Input

type Idempotency interface {
	ExecuteReservation(
		context.Context,
		IdempotencyInput,
		func() (UploadReservationDTO, error),
	) (UploadReservationDTO, bool, error)
	ExecuteCompletion(
		context.Context,
		IdempotencyInput,
		func() (UploadCompletionDTO, error),
	) (UploadCompletionDTO, bool, error)
}

type Clock interface {
	Now() time.Time
}

type Sleeper interface {
	Sleep(context.Context, time.Duration) error
}
