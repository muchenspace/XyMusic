package library

import (
	"context"
	"errors"
	"fmt"
	"math"
	"time"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/mediadto"
	"xymusic/server/internal/shared/mutationresult"
	"xymusic/server/internal/shared/pagination"
)

const (
	defaultPageLimit       = 20
	MaximumPageLimit       = 100
	MaximumSafeJSONInteger = int64(9_007_199_254_740_991)
)

type ServiceDependencies struct {
	LocateZone  func(string) (*time.Location, error)
	Repository  Store
	Cursors     *pagination.CursorCodec
	Catalog     CatalogPresenter
	Idempotency Idempotency
	Clock       Clock
}

type Service struct {
	locateZone  func(string) (*time.Location, error)
	repository  Store
	cursors     *pagination.CursorCodec
	catalog     CatalogPresenter
	idempotency Idempotency
	clock       Clock
}

func NewService(dependencies ServiceDependencies) (*Service, error) {
	if dependencies.Repository == nil {
		return nil, errors.New("library repository is required")
	}
	if dependencies.Cursors == nil {
		return nil, errors.New("library cursor codec is required")
	}
	if dependencies.Catalog == nil {
		return nil, errors.New("library catalog presenter is required")
	}
	if dependencies.Idempotency == nil {
		return nil, errors.New("library idempotency service is required")
	}
	if dependencies.Clock == nil || dependencies.LocateZone == nil {
		return nil, errors.New("clock and time zone resolver are required")
	}
	return &Service{
		locateZone:  dependencies.LocateZone,
		repository:  dependencies.Repository,
		cursors:     dependencies.Cursors,
		catalog:     dependencies.Catalog,
		idempotency: dependencies.Idempotency,
		clock:       dependencies.Clock,
	}, nil
}

func (service *Service) ListFavorites(
	ctx context.Context,
	userID string,
	input ListFavoritesInput,
) (FavoritePageDTO, error) {
	if !ValidFavoriteSort(input.Sort) {
		return FavoritePageDTO{}, apperror.Validation("sort is invalid")
	}
	limit, err := libraryPageLimit(input.Limit)
	if err != nil {
		return FavoritePageDTO{}, err
	}
	scope := fmt.Sprintf("favorites:%s:%s", userID, input.Sort)
	after, err := service.decodeFavoriteCursor(scope, input.Sort, input.Cursor)
	if err != nil {
		return FavoritePageDTO{}, err
	}
	rows, err := service.repository.ListFavorites(ctx, ListFavoritesQuery{
		UserID: userID,
		Sort:   input.Sort,
		After:  after,
		Limit:  limit + 1,
	})
	if err != nil {
		return FavoritePageDTO{}, err
	}
	pageRows, hasNext := libraryPage(rows, limit)
	tracks, err := service.catalog.TrackSummaries(ctx, userID, favoriteTrackIDs(pageRows))
	if err != nil {
		return FavoritePageDTO{}, fmt.Errorf("present favorite tracks: %w", err)
	}
	byID := trackDTOsByID(tracks)
	items := make([]FavoriteItemDTO, 0, len(pageRows))
	for _, row := range pageRows {
		track, found := byID[row.TrackID]
		if !found {
			continue
		}
		items = append(items, FavoriteItemDTO{
			Track:       track,
			FavoritedAt: formatLibraryTimestamp(row.FavoritedAt),
		})
	}
	result := FavoritePageDTO{Items: items}
	if hasNext && len(pageRows) > 0 {
		encoded, err := service.encodeFavoriteCursor(scope, input.Sort, pageRows[len(pageRows)-1])
		if err != nil {
			return FavoritePageDTO{}, fmt.Errorf("encode favorite cursor: %w", err)
		}
		result.NextCursor = &encoded
	}
	return result, nil
}

func (service *Service) AddFavorite(
	ctx context.Context,
	userID, trackID string,
) (FavoriteItemDTO, error) {
	exists, err := service.repository.PlayableTrackExists(ctx, trackID)
	if err != nil {
		return FavoriteItemDTO{}, err
	}
	if !exists {
		return FavoriteItemDTO{}, apperror.NotFound("Track was not found")
	}
	favoritedAt, err := service.repository.AddFavorite(ctx, userID, trackID)
	if err != nil {
		return FavoriteItemDTO{}, err
	}
	track, err := service.requirePresentedTrack(ctx, userID, trackID)
	if err != nil {
		return FavoriteItemDTO{}, err
	}
	return FavoriteItemDTO{Track: track, FavoritedAt: formatLibraryTimestamp(favoritedAt)}, nil
}

func (service *Service) RemoveFavorite(ctx context.Context, userID, trackID string) error {
	exists, err := service.repository.TrackExists(ctx, trackID)
	if err != nil {
		return err
	}
	if !exists {
		return apperror.NotFound("Track was not found")
	}
	return service.repository.RemoveFavorite(ctx, userID, trackID)
}

func (service *Service) ListHistory(
	ctx context.Context,
	userID string,
	input ListHistoryInput,
) (HistoryPageDTO, error) {
	limit, err := libraryPageLimit(input.Limit)
	if err != nil {
		return HistoryPageDTO{}, err
	}
	scope := fmt.Sprintf("history:%s", userID)
	after, err := service.decodeHistoryCursor(scope, input.Cursor)
	if err != nil {
		return HistoryPageDTO{}, err
	}
	rows, err := service.repository.ListHistory(ctx, ListHistoryQuery{
		UserID: userID,
		After:  after,
		Limit:  limit + 1,
	})
	if err != nil {
		return HistoryPageDTO{}, err
	}
	pageRows, hasNext := libraryPage(rows, limit)
	tracks, err := service.catalog.TrackSummaries(ctx, userID, historyTrackIDs(pageRows))
	if err != nil {
		return HistoryPageDTO{}, fmt.Errorf("present play history tracks: %w", err)
	}
	byID := trackDTOsByID(tracks)
	items := make([]HistoryItemDTO, 0, len(pageRows))
	for _, row := range pageRows {
		track, found := byID[row.TrackID]
		if !found {
			continue
		}
		items = append(items, presentHistory(row, track))
	}
	result := HistoryPageDTO{Items: items}
	if hasNext && len(pageRows) > 0 {
		last := pageRows[len(pageRows)-1]
		encoded, err := pagination.EncodeCursor(service.cursors, scope, historyCursorValue{
			LastPlayedAt: last.LastPlayedAt.UTC().Format(time.RFC3339Nano),
			TrackID:      last.TrackID,
		})
		if err != nil {
			return HistoryPageDTO{}, fmt.Errorf("encode play history cursor: %w", err)
		}
		result.NextCursor = &encoded
	}
	return result, nil
}

func (service *Service) RecordPlayback(
	ctx context.Context,
	userID, trackID, idempotencyKey string,
	input RecordPlaybackInput,
) (mutationresult.Result[HistoryItemDTO], error) {
	return service.idempotency.ExecutePlayback(ctx, IdempotencyInput{
		ActorID: userID,
		Scope:   "library.history:" + trackID,
		Key:     idempotencyKey,
		Payload: input,
	}, func() (HistoryItemDTO, error) {
		return service.recordPlayback(ctx, userID, trackID, input)
	})
}

func (service *Service) recordPlayback(
	ctx context.Context,
	userID, trackID string,
	input RecordPlaybackInput,
) (HistoryItemDTO, error) {
	if !ValidLibraryUUID(input.PlaybackSessionID) {
		return HistoryItemDTO{}, apperror.Validation("playbackSessionId must be a UUID")
	}
	if input.PositionMS < 0 || input.PositionMS > MaximumSafeJSONInteger {
		return HistoryItemDTO{}, apperror.Validation("positionMs must be a non-negative integer")
	}
	if input.ListenedMS < 0 || input.ListenedMS > (7*24*time.Hour).Milliseconds() {
		return HistoryItemDTO{}, apperror.Validation("listenedMs is outside the playback session range")
	}
	if !ValidPlaybackEvent(input.Event) {
		return HistoryItemDTO{}, apperror.Validation("event is invalid")
	}
	occurredAt, err := time.Parse(time.RFC3339Nano, input.OccurredAt)
	if err != nil {
		return HistoryItemDTO{}, apperror.Validation("occurredAt must be an ISO date-time")
	}
	if occurredAt.After(service.clock.Now().Add(5 * time.Minute)) {
		return HistoryItemDTO{}, apperror.Validation("occurredAt is too far in the future")
	}
	track, err := service.requirePresentedTrack(ctx, userID, trackID)
	if err != nil {
		return HistoryItemDTO{}, err
	}
	history, err := service.repository.UpsertPlayback(ctx, PlaybackWrite{
		ListenedMS:        input.ListenedMS,
		UserID:            userID,
		TrackID:           trackID,
		PlaybackSessionID: input.PlaybackSessionID,
		PositionMS:        input.PositionMS,
		OccurredAt:        occurredAt,
		Event:             input.Event,
		UpdatedAt:         service.clock.Now(),
	})
	if err != nil {
		return HistoryItemDTO{}, err
	}
	return presentHistory(history, track), nil
}

func (service *Service) SavePlaybackSnapshot(
	ctx context.Context,
	device PlaybackDevice,
	input SavePlaybackSnapshotInput,
) error {
	if !input.State.Valid(input.PauseID) {
		return apperror.Validation("only a paused snapshot must include a valid pauseId")
	}
	if !ValidLibraryUUID(input.QueueID) {
		return apperror.Validation("queueId must be a UUID")
	}
	if input.CurrentIndex < 0 || input.CurrentIndex > math.MaxInt32 ||
		(input.TrackIDs != nil && input.CurrentIndex >= len(input.TrackIDs)) {
		return apperror.Validation("currentIndex is outside the playback queue")
	}
	for _, id := range input.TrackIDs {
		if !ValidLibraryUUID(id) {
			return apperror.Validation("trackIds must contain UUIDs")
		}
	}
	if input.PositionMS < 0 || input.PositionMS > MaximumSafeJSONInteger {
		return apperror.Validation("positionMs must be a non-negative integer")
	}
	occurredAt, err := time.Parse(time.RFC3339Nano, input.OccurredAt)
	if err != nil || occurredAt.After(service.clock.Now().Add(5*time.Minute)) {
		return apperror.Validation("occurredAt must be a valid playback time")
	}
	err = service.repository.UpsertPlaybackSnapshot(ctx, PlaybackSnapshotWrite{
		Device:       device,
		QueueID:      input.QueueID,
		TrackIDs:     input.TrackIDs,
		CurrentIndex: input.CurrentIndex,
		PositionMS:   input.PositionMS,
		OccurredAt:   occurredAt,
		State:        input.State,
		PauseID:      input.PauseID,
	})
	switch {
	case errors.Is(err, ErrSnapshotQueueMismatch):
		return apperror.Conflict(apperror.CodeVersionConflict, "Upload the current playback queue", nil)
	case errors.Is(err, ErrSnapshotIndex):
		return apperror.Validation("currentIndex is outside the playback queue")
	default:
		return err
	}
}

func (service *Service) GetPlaybackSnapshot(
	ctx context.Context,
	device PlaybackDevice,
	filter PlaybackSnapshotFilter,
) (PlaybackSnapshotResponse, error) {
	row, err := service.repository.GetPlaybackSnapshot(ctx, device, filter)
	if err != nil {
		return PlaybackSnapshotResponse{}, err
	}
	if row == nil || row.State != SnapshotPaused || row.Claimed || !row.State.Valid(row.PauseID) ||
		row.Device.InstallationID == device.InstallationID ||
		row.CurrentIndex < 0 || row.CurrentIndex >= len(row.TrackIDs) {
		return PlaybackSnapshotResponse{}, nil
	}
	tracks, err := service.catalog.TrackSummaries(ctx, device.UserID, row.TrackIDs)
	if err != nil {
		return PlaybackSnapshotResponse{}, fmt.Errorf("present playback snapshot tracks: %w", err)
	}
	byID := trackDTOsByID(tracks)
	if _, playable := byID[row.TrackIDs[row.CurrentIndex]]; !playable {
		return PlaybackSnapshotResponse{}, nil
	}
	// Project by queue slot, since the same song may occur more than once and
	// other songs may have become unavailable since this queue was saved.
	snapshot := &PlaybackSnapshotDTO{
		Revision:       row.Revision,
		SourcePlatform: row.Device.Platform,
		QueueID:        row.QueueID,
		Tracks:         make([]mediadto.TrackSummaryDTO, 0, len(row.TrackIDs)),
		PositionMS:     row.PositionMS,
		OccurredAt:     formatLibraryTimestamp(row.OccurredAt),
		State:          row.State,
		PauseID:        row.PauseID,
	}
	for index, id := range row.TrackIDs {
		if index == row.CurrentIndex {
			snapshot.CurrentIndex = len(snapshot.Tracks)
		}
		if track, ok := byID[id]; ok {
			snapshot.Tracks = append(snapshot.Tracks, track)
		}
	}
	// Resolving a large queue may outlive the pause that triggered this read.
	valid, err := service.ConfirmPlayback(ctx, device, ConfirmPlaybackInput{
		PauseID: row.PauseID, Revision: row.Revision,
	})
	if err != nil || !valid {
		return PlaybackSnapshotResponse{}, err
	}
	return PlaybackSnapshotResponse{Snapshot: snapshot}, nil
}

func (service *Service) ConfirmPlayback(ctx context.Context, device PlaybackDevice, input ConfirmPlaybackInput) (bool, error) {
	if !ValidLibraryUUID(input.PauseID) || input.Revision < 1 || input.Revision > MaximumSafeJSONInteger {
		return false, apperror.Validation("invalid playback pause or revision")
	}
	return service.repository.ConfirmPlayback(ctx, device, input)
}

func (service *Service) requirePresentedTrack(
	ctx context.Context,
	userID, trackID string,
) (mediadto.TrackSummaryDTO, error) {
	tracks, err := service.catalog.TrackSummaries(ctx, userID, []string{trackID})
	if err != nil {
		return mediadto.TrackSummaryDTO{}, fmt.Errorf("present library track: %w", err)
	}
	if len(tracks) == 0 {
		return mediadto.TrackSummaryDTO{}, apperror.NotFound("Track was not found")
	}
	for _, track := range tracks {
		if track.ID == trackID {
			return track, nil
		}
	}
	return mediadto.TrackSummaryDTO{}, apperror.NotFound("Track was not found")
}

type favoriteCursorValue struct {
	CreatedAt *string `json:"createdAt,omitempty"`
	Title     *string `json:"title,omitempty"`
	TrackID   string  `json:"trackId"`
}

type historyCursorValue struct {
	LastPlayedAt string `json:"lastPlayedAt"`
	TrackID      string `json:"trackId"`
}

func (service *Service) decodeFavoriteCursor(
	scope string,
	sort FavoriteSort,
	encoded string,
) (*FavoriteCursor, error) {
	value, err := pagination.DecodeCursor[favoriteCursorValue](service.cursors, scope, encoded)
	if err != nil || value == nil {
		return nil, err
	}
	if value.TrackID == "" {
		return nil, invalidLibraryCursor()
	}
	result := &FavoriteCursor{TrackID: value.TrackID}
	switch sort {
	case FavoriteSortFavoritedDesc:
		if value.CreatedAt == nil {
			return nil, invalidLibraryCursor()
		}
		createdAt, err := time.Parse(time.RFC3339Nano, *value.CreatedAt)
		if err != nil {
			return nil, invalidLibraryCursor()
		}
		result.CreatedAt = &createdAt
	case FavoriteSortTitleAsc:
		if value.Title == nil {
			return nil, invalidLibraryCursor()
		}
		result.Title = value.Title
	default:
		return nil, invalidLibraryCursor()
	}
	return result, nil
}

func (service *Service) encodeFavoriteCursor(
	scope string,
	sort FavoriteSort,
	record FavoriteRecord,
) (string, error) {
	value := favoriteCursorValue{TrackID: record.TrackID}
	switch sort {
	case FavoriteSortFavoritedDesc:
		createdAt := record.FavoritedAt.UTC().Format(time.RFC3339Nano)
		value.CreatedAt = &createdAt
	case FavoriteSortTitleAsc:
		title := record.NormalizedTitle
		value.Title = &title
	default:
		return "", invalidLibraryCursor()
	}
	return pagination.EncodeCursor(service.cursors, scope, value)
}

func (service *Service) decodeHistoryCursor(scope, encoded string) (*HistoryCursor, error) {
	value, err := pagination.DecodeCursor[historyCursorValue](service.cursors, scope, encoded)
	if err != nil || value == nil {
		return nil, err
	}
	if value.TrackID == "" || value.LastPlayedAt == "" {
		return nil, invalidLibraryCursor()
	}
	lastPlayedAt, err := time.Parse(time.RFC3339Nano, value.LastPlayedAt)
	if err != nil {
		return nil, invalidLibraryCursor()
	}
	return &HistoryCursor{LastPlayedAt: lastPlayedAt, TrackID: value.TrackID}, nil
}

func ValidFavoriteSort(value FavoriteSort) bool {
	return value == FavoriteSortFavoritedDesc || value == FavoriteSortTitleAsc
}

func ValidPlaybackEvent(value PlaybackEvent) bool {
	switch value {
	case PlaybackEventStarted, PlaybackEventProgress, PlaybackEventPaused, PlaybackEventCompleted:
		return true
	default:
		return false
	}
}

func libraryPageLimit(value *int) (int, error) {
	if value == nil {
		return defaultPageLimit, nil
	}
	if *value < 1 || *value > MaximumPageLimit {
		return 0, apperror.Validation("limit must be from 1 to 100")
	}
	return *value, nil
}

func libraryPage[T any](rows []T, limit int) ([]T, bool) {
	if len(rows) <= limit {
		return rows, false
	}
	return rows[:limit], true
}

func favoriteTrackIDs(rows []FavoriteRecord) []string {
	result := make([]string, 0, len(rows))
	for _, row := range rows {
		result = append(result, row.TrackID)
	}
	return result
}

func historyTrackIDs(rows []HistoryRecord) []string {
	result := make([]string, 0, len(rows))
	for _, row := range rows {
		result = append(result, row.TrackID)
	}
	return result
}

func trackDTOsByID(tracks []mediadto.TrackSummaryDTO) map[string]mediadto.TrackSummaryDTO {
	result := make(map[string]mediadto.TrackSummaryDTO, len(tracks))
	for _, track := range tracks {
		result[track.ID] = track
	}
	return result
}

func presentHistory(record HistoryRecord, track mediadto.TrackSummaryDTO) HistoryItemDTO {
	return HistoryItemDTO{
		Track:          track,
		LastPositionMS: record.LastPositionMS,
		PlayCount:      record.PlayCount,
		LastPlayedAt:   formatLibraryTimestamp(record.LastPlayedAt),
		Completed:      record.Completed,
		UpdatedAt:      formatLibraryTimestamp(record.UpdatedAt),
	}
}

func invalidLibraryCursor() error {
	return apperror.InvalidCursor("Cursor is invalid")
}

func formatLibraryTimestamp(value time.Time) string {
	return value.UTC().Truncate(time.Millisecond).Format("2006-01-02T15:04:05.000Z")
}
