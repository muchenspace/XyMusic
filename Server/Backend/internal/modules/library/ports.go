package library

import (
	"context"
	"time"

	"xymusic/server/internal/modules/catalog"
	"xymusic/server/internal/shared/clock"
)

type Store interface {
	MemoriesStore
	ListFavorites(context.Context, ListFavoritesQuery) ([]FavoriteRecord, error)
	PlayableTrackExists(context.Context, string) (bool, error)
	TrackExists(context.Context, string) (bool, error)
	AddFavorite(context.Context, string, string) (time.Time, error)
	RemoveFavorite(context.Context, string, string) error
	ListHistory(context.Context, ListHistoryQuery) ([]HistoryRecord, error)
	UpsertPlayback(context.Context, PlaybackWrite) (HistoryRecord, error)
	GetPlaybackSnapshot(context.Context, PlaybackDevice, PlaybackSnapshotFilter) (*PlaybackSnapshotRecord, error)
	UpsertPlaybackSnapshot(context.Context, PlaybackSnapshotWrite) error
	ConfirmPlayback(context.Context, PlaybackDevice, ConfirmPlaybackInput) (bool, error)
}

// TrackPresenter is the narrow catalog projection required by the library.
// It returns only playable/published tracks and preserves the requested ID order.
type TrackPresenter interface {
	TrackSummaries(context.Context, string, []string) ([]catalog.TrackSummaryDTO, error)
}

type IdempotencyInput struct {
	ActorID string
	Scope   string
	Key     string
	Payload RecordPlaybackInput
}

type Idempotency interface {
	ExecutePlayback(
		context.Context,
		IdempotencyInput,
		func() (HistoryItemDTO, error),
	) (MutationResult[HistoryItemDTO], error)
}

type Clock interface {
	Now() time.Time
}

type SystemClock = clock.System
