package library

import (
	"xymusic/server/internal/modules/catalog"
	"xymusic/server/internal/shared/mutationresult"
)

type ListFavoritesInput struct {
	Cursor string
	Limit  *int
	Sort   FavoriteSort
}

type FavoriteItemDTO struct {
	Track       catalog.TrackSummaryDTO `json:"track"`
	FavoritedAt string                  `json:"favoritedAt"`
}

type FavoritePageDTO struct {
	Items      []FavoriteItemDTO `json:"items"`
	NextCursor *string           `json:"nextCursor"`
}

type ListHistoryInput struct {
	Cursor string
	Limit  *int
}

type RecordPlaybackInput struct {
	ListenedMS        int64         `json:"listenedMs,omitempty"`
	PlaybackSessionID string        `json:"playbackSessionId"`
	PositionMS        int64         `json:"positionMs"`
	OccurredAt        string        `json:"occurredAt"`
	Event             PlaybackEvent `json:"event"`
}

type HistoryItemDTO struct {
	Track          catalog.TrackSummaryDTO `json:"track"`
	LastPositionMS int64                   `json:"lastPositionMs"`
	PlayCount      int64                   `json:"playCount"`
	LastPlayedAt   string                  `json:"lastPlayedAt"`
	Completed      bool                    `json:"completed"`
	UpdatedAt      string                  `json:"updatedAt"`
}

type HistoryPageDTO struct {
	Items      []HistoryItemDTO `json:"items"`
	NextCursor *string          `json:"nextCursor"`
}

type SavePlaybackSnapshotInput struct {
	QueueID      string        `json:"queueId"`
	TrackIDs     []string      `json:"trackIds,omitempty"`
	CurrentIndex int           `json:"currentIndex"`
	PositionMS   int64         `json:"positionMs"`
	OccurredAt   string        `json:"occurredAt"`
	State        SnapshotState `json:"state"`
	PauseID      string        `json:"pauseId,omitempty"`
}

type ConfirmPlaybackInput struct {
	PauseID  string `json:"pauseId"`
	Revision int64  `json:"revision"`
	Claim    bool   `json:"claim"`
}

type PlaybackSnapshotDTO struct {
	Revision       int64                     `json:"revision"`
	SourcePlatform string                    `json:"sourcePlatform"`
	QueueID        string                    `json:"queueId"`
	Tracks         []catalog.TrackSummaryDTO `json:"tracks"`
	CurrentIndex   int                       `json:"currentIndex"`
	PositionMS     int64                     `json:"positionMs"`
	OccurredAt     string                    `json:"occurredAt"`
	State          SnapshotState             `json:"state"`
	PauseID        string                    `json:"pauseId"`
}

type PlaybackSnapshotResponse struct {
	Snapshot *PlaybackSnapshotDTO `json:"snapshot"`
}

type MutationResult[T any] = mutationresult.Result[T]
