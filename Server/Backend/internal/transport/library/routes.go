package libraryhttp

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"math"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/library"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/mutationresult"
	"xymusic/server/internal/shared/textlength"
	"xymusic/server/internal/transport/httpserver"
)

type API interface {
	MemoriesAPI
	ListFavorites(context.Context, string, library.ListFavoritesInput) (library.FavoritePageDTO, error)
	AddFavorite(context.Context, string, string) (library.FavoriteItemDTO, error)
	RemoveFavorite(context.Context, string, string) error
	ListHistory(context.Context, string, library.ListHistoryInput) (library.HistoryPageDTO, error)
	RecordPlayback(context.Context, string, string, string, library.RecordPlaybackInput) (mutationresult.Result[library.HistoryItemDTO], error)
	GetPlaybackSnapshot(context.Context, library.PlaybackDevice, library.PlaybackSnapshotFilter) (library.PlaybackSnapshotResponse, error)
	SavePlaybackSnapshot(context.Context, library.PlaybackDevice, library.SavePlaybackSnapshotInput) error
	ConfirmPlayback(context.Context, library.PlaybackDevice, library.ConfirmPlaybackInput) (bool, error)
}

type Authenticator interface {
	Authenticate(context.Context, string) (library.PlaybackDevice, error)
}

type AuthenticateFunc func(context.Context, string) (library.PlaybackDevice, error)

func (function AuthenticateFunc) Authenticate(ctx context.Context, authorization string) (library.PlaybackDevice, error) {
	return function(ctx, authorization)
}

type Routes struct {
	service       API
	authenticator Authenticator
}

func NewRoutes(service API, authenticator Authenticator) (*Routes, error) {
	if service == nil {
		return nil, errors.New("library API service is required")
	}
	if authenticator == nil {
		return nil, errors.New("library authenticator is required")
	}
	return &Routes{service: service, authenticator: authenticator}, nil
}

func (routes *Routes) Register(router gin.IRouter) {
	library := router.Group("/api/v1/library")
	routes.registerMemories(library)
	library.GET("/favorites", httpserver.Handle(routes.listFavorites))
	library.PUT("/favorites/:trackId", httpserver.Handle(routes.addFavorite))
	library.DELETE("/favorites/:trackId", httpserver.Handle(routes.removeFavorite))
	library.GET("/history", httpserver.Handle(routes.listHistory))
	library.PUT("/history/:trackId", httpserver.Handle(routes.recordPlayback))
	library.GET("/playback-snapshot", httpserver.Handle(routes.getPlaybackSnapshot))
	library.PUT("/playback-snapshot", httpserver.Handle(routes.savePlaybackSnapshot))
	library.POST("/playback-snapshot/confirm", httpserver.Handle(routes.confirmPlayback))
}

func (routes *Routes) listFavorites(c *gin.Context) error {
	input, err := bindListFavorites(c)
	if err != nil {
		return err
	}
	device, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.service.ListFavorites(c.Request.Context(), device.UserID, input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) addFavorite(c *gin.Context) error {
	trackID, err := bindLibraryUUID(c.Param("trackId"), "trackId")
	if err != nil {
		return err
	}
	device, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.service.AddFavorite(c.Request.Context(), device.UserID, trackID)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) removeFavorite(c *gin.Context) error {
	trackID, err := bindLibraryUUID(c.Param("trackId"), "trackId")
	if err != nil {
		return err
	}
	device, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	if err := routes.service.RemoveFavorite(c.Request.Context(), device.UserID, trackID); err != nil {
		return err
	}
	c.Status(http.StatusNoContent)
	return nil
}

func (routes *Routes) listHistory(c *gin.Context) error {
	input, err := bindListHistory(c)
	if err != nil {
		return err
	}
	device, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.service.ListHistory(c.Request.Context(), device.UserID, input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) recordPlayback(c *gin.Context) error {
	trackID, err := bindLibraryUUID(c.Param("trackId"), "trackId")
	if err != nil {
		return err
	}
	input, err := decodePlaybackJSON(c)
	if err != nil {
		return err
	}
	device, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.service.RecordPlayback(
		c.Request.Context(),
		device.UserID,
		trackID,
		c.GetHeader("Idempotency-Key"),
		input,
	)
	if err != nil {
		return err
	}
	c.Header("X-Idempotent-Replay", strconv.FormatBool(result.Replayed))
	c.JSON(http.StatusOK, result.Body)
	return nil
}

func (routes *Routes) getPlaybackSnapshot(c *gin.Context) error {
	device, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	filter, err := parsePlaybackSnapshotFilter(c)
	if err != nil {
		return err
	}
	result, err := routes.service.GetPlaybackSnapshot(c.Request.Context(), device, filter)
	if err != nil {
		return err
	}
	c.Header("Cache-Control", "no-store")
	c.JSON(http.StatusOK, result)
	return nil
}

func parsePlaybackSnapshotFilter(c *gin.Context) (library.PlaybackSnapshotFilter, error) {
	var filter library.PlaybackSnapshotFilter
	var err error
	if value, supplied := c.GetQuery("afterRevision"); supplied {
		filter.AfterRevision, err = strconv.ParseInt(value, 10, 64)
		if err != nil || filter.AfterRevision <= 0 || filter.AfterRevision > library.MaximumSafeJSONInteger {
			return library.PlaybackSnapshotFilter{}, apperror.Validation("afterRevision must be a positive integer")
		}
	}
	if value, supplied := c.GetQuery("afterOccurredAt"); supplied {
		filter.AfterOccurredAt, err = time.Parse(time.RFC3339Nano, value)
		if err != nil {
			return library.PlaybackSnapshotFilter{}, apperror.Validation("afterOccurredAt must be a valid playback time")
		}
	}
	if value, supplied := c.GetQuery("excludePauseId"); supplied {
		if !library.ValidLibraryUUID(value) {
			return library.PlaybackSnapshotFilter{}, apperror.Validation("excludePauseId must be a UUID")
		}
		filter.ExcludePauseID = value
	}
	return filter, nil
}

func (routes *Routes) savePlaybackSnapshot(c *gin.Context) error {
	var body struct {
		QueueID      string                `json:"queueId"`
		TrackIDs     []string              `json:"trackIds"`
		CurrentIndex *int                  `json:"currentIndex"`
		PositionMS   *int64                `json:"positionMs"`
		OccurredAt   string                `json:"occurredAt"`
		State        library.SnapshotState `json:"state"`
		PauseID      string                `json:"pauseId"`
	}
	if err := httpserver.DecodeJSON(c, &body); err != nil {
		return err
	}
	if body.CurrentIndex == nil || body.PositionMS == nil || !body.State.Valid(body.PauseID) ||
		body.OccurredAt == "" || !library.ValidLibraryUUID(body.QueueID) {
		return routeLibraryValidationError()
	}
	device, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	if err := routes.service.SavePlaybackSnapshot(c.Request.Context(), device, library.SavePlaybackSnapshotInput{
		QueueID:      body.QueueID,
		TrackIDs:     body.TrackIDs,
		CurrentIndex: *body.CurrentIndex,
		PositionMS:   *body.PositionMS,
		OccurredAt:   body.OccurredAt,
		State:        body.State,
		PauseID:      body.PauseID,
	}); err != nil {
		return err
	}
	c.Status(http.StatusNoContent)
	return nil
}

func (routes *Routes) confirmPlayback(c *gin.Context) error {
	var input library.ConfirmPlaybackInput
	if err := httpserver.DecodeJSON(c, &input); err != nil {
		return err
	}
	device, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	valid, err := routes.service.ConfirmPlayback(c.Request.Context(), device, input)
	if err != nil {
		return err
	}
	c.Header("Cache-Control", "no-store")
	c.JSON(http.StatusOK, gin.H{"valid": valid})
	return nil
}

func (routes *Routes) authenticate(c *gin.Context) (library.PlaybackDevice, error) {
	return routes.authenticator.Authenticate(c.Request.Context(), c.GetHeader("Authorization"))
}

func bindListFavorites(c *gin.Context) (library.ListFavoritesInput, error) {
	rawSort, exists := httpserver.LastQueryValue(c, "sort")
	if !exists || !library.ValidFavoriteSort(library.FavoriteSort(rawSort)) {
		return library.ListFavoritesInput{}, routeLibraryValidationError()
	}
	cursor, err := optionalLibraryCursor(c)
	if err != nil {
		return library.ListFavoritesInput{}, err
	}
	limit, err := optionalLibraryLimit(c)
	if err != nil {
		return library.ListFavoritesInput{}, err
	}
	return library.ListFavoritesInput{Cursor: cursor, Limit: limit, Sort: library.FavoriteSort(rawSort)}, nil
}

func bindListHistory(c *gin.Context) (library.ListHistoryInput, error) {
	cursor, err := optionalLibraryCursor(c)
	if err != nil {
		return library.ListHistoryInput{}, err
	}
	limit, err := optionalLibraryLimit(c)
	if err != nil {
		return library.ListHistoryInput{}, err
	}
	return library.ListHistoryInput{Cursor: cursor, Limit: limit}, nil
}

func optionalLibraryCursor(c *gin.Context) (string, error) {
	value, exists := httpserver.LastQueryValue(c, "cursor")
	if !exists {
		return "", nil
	}
	length := textlength.UTF16(value)
	if length < 1 || length > 512 {
		return "", routeLibraryValidationError()
	}
	return value, nil
}

func optionalLibraryLimit(c *gin.Context) (*int, error) {
	raw, exists := httpserver.LastQueryValue(c, "limit")
	if !exists || raw == "" {
		return nil, nil
	}
	value, err := strconv.ParseFloat(strings.TrimSpace(raw), 64)
	if err != nil || math.IsNaN(value) || math.IsInf(value, 0) || math.Trunc(value) != value || value < 1 || value > library.MaximumPageLimit {
		return nil, routeLibraryValidationError()
	}
	converted := int(value)
	return &converted, nil
}

type playbackJSON struct {
	ListenedMS        int64                  `json:"listenedMs"`
	PlaybackSessionID *string                `json:"playbackSessionId"`
	PositionMS        *json.Number           `json:"positionMs"`
	OccurredAt        *string                `json:"occurredAt"`
	Event             *library.PlaybackEvent `json:"event"`
}

func decodePlaybackJSON(c *gin.Context) (library.RecordPlaybackInput, error) {
	if c == nil || c.Request == nil || c.Request.Body == nil || c.Request.Body == http.NoBody {
		return library.RecordPlaybackInput{}, routeLibraryValidationError()
	}
	raw, err := io.ReadAll(c.Request.Body)
	if err != nil {
		var maximumBytesError *http.MaxBytesError
		if errors.As(err, &maximumBytesError) {
			return library.RecordPlaybackInput{}, apperror.PayloadTooLarge("Request body exceeds the permitted size")
		}
		return library.RecordPlaybackInput{}, routeLibraryParseError()
	}
	if len(bytes.TrimSpace(raw)) == 0 {
		return library.RecordPlaybackInput{}, routeLibraryValidationError()
	}
	if !json.Valid(raw) {
		return library.RecordPlaybackInput{}, routeLibraryParseError()
	}
	var body playbackJSON
	decoder := json.NewDecoder(bytes.NewReader(raw))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&body); err != nil {
		return library.RecordPlaybackInput{}, routeLibraryValidationError()
	}
	if body.PlaybackSessionID == nil || body.PositionMS == nil || body.OccurredAt == nil || body.Event == nil {
		return library.RecordPlaybackInput{}, routeLibraryValidationError()
	}
	if _, err := bindLibraryUUID(*body.PlaybackSessionID, "playbackSessionId"); err != nil {
		return library.RecordPlaybackInput{}, err
	}
	positionMS, err := parsePlaybackPosition(*body.PositionMS)
	if err != nil || !library.ValidPlaybackEvent(*body.Event) {
		return library.RecordPlaybackInput{}, routeLibraryValidationError()
	}
	if _, err := time.Parse(time.RFC3339Nano, *body.OccurredAt); err != nil {
		return library.RecordPlaybackInput{}, routeLibraryValidationError()
	}
	return library.RecordPlaybackInput{
		ListenedMS:        body.ListenedMS,
		PlaybackSessionID: *body.PlaybackSessionID,
		PositionMS:        positionMS,
		OccurredAt:        *body.OccurredAt,
		Event:             *body.Event,
	}, nil
}

func bindLibraryUUID(value, _ string) (string, error) {
	if !library.ValidLibraryUUID(value) {
		return "", routeLibraryValidationError()
	}
	return value, nil
}

func routeLibraryValidationError() error {
	return apperror.Validation("请求参数不符合接口要求")
}

func routeLibraryParseError() error {
	return apperror.Validation("请求内容无法解析")
}

func parsePlaybackPosition(value json.Number) (int64, error) {
	parsed, err := strconv.ParseFloat(value.String(), 64)
	if err != nil || math.IsNaN(parsed) || math.IsInf(parsed, 0) || math.Trunc(parsed) != parsed || parsed < 0 || parsed > float64(library.MaximumSafeJSONInteger) {
		return 0, errors.New("positionMs is not a safe non-negative integer")
	}
	return int64(parsed), nil
}
