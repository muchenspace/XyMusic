package library

import (
	"context"
	"time"

	"xymusic/server/internal/shared/mediadto"
	"xymusic/server/internal/shared/mutationresult"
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

// CatalogPresenter resolves the visible media referenced by library records.
// Tracks preserve playback order. Rankings supply their own order per period.
type CatalogPresenter interface {
	TrackSummaries(context.Context, string, []string) ([]mediadto.TrackSummaryDTO, error)
	ArtistSummaries(context.Context, []string) (map[string]mediadto.ArtistSummaryDTO, error)
	AlbumSummaries(context.Context, []string) (map[string]mediadto.AlbumSummaryDTO, error)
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
	) (mutationresult.Result[HistoryItemDTO], error)
}

type Clock interface {
	Now() time.Time
}
