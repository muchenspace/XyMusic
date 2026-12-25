package library

import (
	"errors"
	"time"
)

type FavoriteSort string

const (
	FavoriteSortFavoritedDesc FavoriteSort = "FAVORITED_DESC"
	FavoriteSortTitleAsc      FavoriteSort = "TITLE_ASC"
)

type PlaybackEvent string

const (
	PlaybackEventStarted   PlaybackEvent = "STARTED"
	PlaybackEventProgress  PlaybackEvent = "PROGRESS"
	PlaybackEventPaused    PlaybackEvent = "PAUSED"
	PlaybackEventCompleted PlaybackEvent = "COMPLETED"
)

type FavoriteCursor struct {
	CreatedAt *time.Time
	Title     *string
	TrackID   string
}

type HistoryCursor struct {
	LastPlayedAt time.Time
	TrackID      string
}

type FavoriteRecord struct {
	TrackID         string
	FavoritedAt     time.Time
	NormalizedTitle string
}

type HistoryRecord struct {
	TrackID               string
	LastPositionMS        int64
	PlayCount             int64
	LastPlayedAt          time.Time
	Completed             bool
	LastPlaybackSessionID string
	UpdatedAt             time.Time
}

type ListFavoritesQuery struct {
	UserID string
	Sort   FavoriteSort
	After  *FavoriteCursor
	Limit  int
}

type ListHistoryQuery struct {
	UserID string
	After  *HistoryCursor
	Limit  int
}

type PlaybackWrite struct {
	ListenedMS        int64
	UserID            string
	TrackID           string
	PlaybackSessionID string
	PositionMS        int64
	OccurredAt        time.Time
	Event             PlaybackEvent
	UpdatedAt         time.Time
}

// PlaybackDevice is resolved from the authenticated session, never from the
// snapshot payload. Different logins on one installation are the same device.
type PlaybackDevice struct {
	UserID         string
	InstallationID string
	Platform       string
}

type SnapshotState string

const (
	SnapshotPlaying   SnapshotState = "PLAYING"
	SnapshotPaused    SnapshotState = "PAUSED"
	SnapshotCompleted SnapshotState = "COMPLETED"
	SnapshotInactive  SnapshotState = "INACTIVE"
)

func (state SnapshotState) Valid(pauseID string) bool {
	switch state {
	case SnapshotPaused:
		return ValidLibraryUUID(pauseID)
	case SnapshotPlaying, SnapshotCompleted, SnapshotInactive:
		return pauseID == ""
	default:
		return false
	}
}

type PlaybackSnapshotWrite struct {
	Device       PlaybackDevice
	QueueID      string
	TrackIDs     []string // nil updates only the position in the identified queue.
	CurrentIndex int
	PositionMS   int64
	OccurredAt   time.Time
	State        SnapshotState
	PauseID      string
}

type PlaybackSnapshotRecord struct {
	PlaybackSnapshotWrite
	Revision int64
	Claimed  bool
}

type PlaybackSnapshotFilter struct {
	AfterRevision   int64
	AfterOccurredAt time.Time
	ExcludePauseID  string
}

var (
	ErrSnapshotQueueMismatch = errors.New("playback snapshot queue does not match")
	ErrSnapshotIndex         = errors.New("playback snapshot index is out of range")
)
