package playlisthttp

import (
	"context"
	"errors"
	"math"
	"net/http"
	"strconv"
	"strings"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/playlist"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/idempotencyport"
	"xymusic/server/internal/shared/identifiers"
	"xymusic/server/internal/shared/textlength"
	"xymusic/server/internal/transport/httpserver"
)

type API interface {
	ListOwned(ctx context.Context, ownerID string, input playlist.ListOwnedInput) (playlist.PageDTO, error)
	Create(ctx context.Context, ownerID string, input playlist.CreateInput) (playlist.SummaryDTO, error)
	Get(ctx context.Context, ownerID, playlistID string, input playlist.GetInput) (playlist.DetailDTO, error)
	Update(ctx context.Context, ownerID, playlistID string, input playlist.UpdateInput) (playlist.SummaryDTO, error)
	Delete(ctx context.Context, ownerID, playlistID string, expectedVersion int) error
	AddTrack(ctx context.Context, ownerID, playlistID string, input playlist.AddTrackInput) (playlist.AddTrackDTO, error)
	RemoveTrack(ctx context.Context, ownerID, playlistID, entryID string, expectedVersion int) (playlist.VersionDTO, error)
	Reorder(ctx context.Context, ownerID, playlistID string, input playlist.ReorderInput) (playlist.VersionDTO, error)
}

type Routes struct {
	service       API
	authenticator playlist.Authenticator
	idempotency   idempotencyport.Executor
}

func NewRoutes(service API, authenticator playlist.Authenticator, idempotency idempotencyport.Executor) (*Routes, error) {
	if service == nil {
		return nil, errors.New("playlist API service is required")
	}
	if authenticator == nil {
		return nil, errors.New("playlist authenticator is required")
	}
	if idempotency == nil {
		return nil, errors.New("playlist idempotency service is required")
	}
	return &Routes{service: service, authenticator: authenticator, idempotency: idempotency}, nil
}

func (routes *Routes) Register(router gin.IRouter) {
	playlists := router.Group("/api/v1/playlists")
	playlists.GET("", httpserver.Handle(routes.listOwned))
	playlists.POST("", httpserver.Handle(routes.create))
	playlists.GET("/:id", httpserver.Handle(routes.get))
	playlists.PATCH("/:id", httpserver.Handle(routes.update))
	playlists.DELETE("/:id", httpserver.Handle(routes.delete))
	playlists.POST("/:id/tracks", httpserver.Handle(routes.addTrack))
	playlists.DELETE("/:id/tracks/:entryId", httpserver.Handle(routes.removeTrack))
	playlists.PATCH("/:id/tracks/order", httpserver.Handle(routes.reorder))
}

func (routes *Routes) listOwned(c *gin.Context) error {
	input, err := bindListOwned(c)
	if err != nil {
		return err
	}
	ownerID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.service.ListOwned(c.Request.Context(), ownerID, input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) create(c *gin.Context) error {
	var input playlist.CreateInput
	if err := decodePlaylistJSON(c, &input); err != nil {
		return err
	}
	if err := validateCreateRoute(input); err != nil {
		return err
	}
	ownerID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	return routes.executeMutation(c, ownerID, "playlist.create", input.Payload(), http.StatusCreated, func() (any, error) {
		return routes.service.Create(c.Request.Context(), ownerID, input)
	})
}

func (routes *Routes) get(c *gin.Context) error {
	playlistID, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	input, err := bindPageQuery(c)
	if err != nil {
		return err
	}
	ownerID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.service.Get(c.Request.Context(), ownerID, playlistID, input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) update(c *gin.Context) error {
	playlistID, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	var input playlist.UpdateInput
	if err := decodePlaylistJSON(c, &input); err != nil {
		return err
	}
	if err := validateUpdateRoute(input); err != nil {
		return err
	}
	ownerID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	return routes.executeMutation(
		c,
		ownerID,
		"playlist.update:"+playlistID,
		input.Payload(),
		http.StatusOK,
		func() (any, error) { return routes.service.Update(c.Request.Context(), ownerID, playlistID, input) },
	)
}

func (routes *Routes) delete(c *gin.Context) error {
	playlistID, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	expectedVersion, err := bindExpectedVersion(c)
	if err != nil {
		return err
	}
	ownerID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	return routes.executeMutation(
		c,
		ownerID,
		"playlist.delete:"+playlistID,
		map[string]any{"expectedVersion": expectedVersion},
		http.StatusNoContent,
		func() (any, error) {
			if err := routes.service.Delete(c.Request.Context(), ownerID, playlistID, expectedVersion); err != nil {
				return nil, err
			}
			return struct{}{}, nil
		},
	)
}

func (routes *Routes) addTrack(c *gin.Context) error {
	playlistID, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	var input playlist.AddTrackInput
	if err := decodePlaylistJSON(c, &input); err != nil {
		return err
	}
	if input.ExpectedVersion < 1 {
		return routePlaylistValidationError()
	}
	if _, err := bindUUID(input.TrackID, "trackId"); err != nil {
		return err
	}
	if input.InsertAfterEntryID.Value != nil {
		if _, err := bindUUID(*input.InsertAfterEntryID.Value, "insertAfterEntryId"); err != nil {
			return err
		}
	}
	ownerID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	return routes.executeMutation(
		c,
		ownerID,
		"playlist.add-track:"+playlistID,
		input.Payload(),
		http.StatusCreated,
		func() (any, error) { return routes.service.AddTrack(c.Request.Context(), ownerID, playlistID, input) },
	)
}

func (routes *Routes) removeTrack(c *gin.Context) error {
	playlistID, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	entryID, err := bindUUID(c.Param("entryId"), "entryId")
	if err != nil {
		return err
	}
	expectedVersion, err := bindExpectedVersion(c)
	if err != nil {
		return err
	}
	ownerID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	return routes.executeMutation(
		c,
		ownerID,
		"playlist.remove-track:"+playlistID+":"+entryID,
		map[string]any{"expectedVersion": expectedVersion},
		http.StatusOK,
		func() (any, error) {
			return routes.service.RemoveTrack(c.Request.Context(), ownerID, playlistID, entryID, expectedVersion)
		},
	)
}

func (routes *Routes) reorder(c *gin.Context) error {
	playlistID, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	var input playlist.ReorderInput
	if err := decodePlaylistJSON(c, &input); err != nil {
		return err
	}
	if err := validateReorderRoute(input); err != nil {
		return err
	}
	for _, entryID := range input.OrderedEntryIDs.Values {
		if _, err := bindUUID(entryID, "orderedEntryIds"); err != nil {
			return err
		}
	}
	ownerID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	return routes.executeMutation(
		c,
		ownerID,
		"playlist.reorder:"+playlistID,
		input.Payload(),
		http.StatusOK,
		func() (any, error) { return routes.service.Reorder(c.Request.Context(), ownerID, playlistID, input) },
	)
}

func (routes *Routes) executeMutation(
	c *gin.Context,
	actorID, scope string,
	payload any,
	status int,
	operation func() (any, error),
) error {
	key := c.GetHeader("Idempotency-Key")
	if !identifiers.IsIdempotencyKey(key) {
		return apperror.Validation("Idempotency-Key is invalid")
	}
	result, err := routes.idempotency.Execute(c.Request.Context(), idempotencyport.Input{
		ActorID: actorID,
		Scope:   scope,
		Key:     key,
		Payload: payload,
	}, func() (idempotencyport.Response, error) {
		body, err := operation()
		if err != nil {
			return idempotencyport.Response{}, err
		}
		encoded, err := playlist.MarshalBody(body)
		return idempotencyport.Response{Status: status, Body: encoded}, err
	})
	if err != nil {
		return err
	}
	c.Header("X-Idempotent-Replay", strconv.FormatBool(result.Replayed))
	if status == http.StatusNoContent {
		c.Status(http.StatusNoContent)
		return nil
	}
	c.Data(status, "application/json; charset=utf-8", result.Body)
	return nil
}

func (routes *Routes) authenticate(c *gin.Context) (string, error) {
	return routes.authenticator.Authenticate(c.Request.Context(), c.GetHeader("Authorization"))
}

func bindListOwned(c *gin.Context) (playlist.ListOwnedInput, error) {
	rawSort, exists := httpserver.LastQueryValue(c, "sort")
	if !exists || !playlist.ValidSort(playlist.Sort(rawSort)) {
		return playlist.ListOwnedInput{}, routePlaylistValidationError()
	}
	cursor, err := optionalCursor(c)
	if err != nil {
		return playlist.ListOwnedInput{}, err
	}
	limit, err := optionalPageLimit(c)
	if err != nil {
		return playlist.ListOwnedInput{}, err
	}
	return playlist.ListOwnedInput{Sort: playlist.Sort(rawSort), Cursor: cursor, Limit: limit}, nil
}

func bindPageQuery(c *gin.Context) (playlist.GetInput, error) {
	cursor, err := optionalCursor(c)
	if err != nil {
		return playlist.GetInput{}, err
	}
	limit, err := optionalPageLimit(c)
	if err != nil {
		return playlist.GetInput{}, err
	}
	return playlist.GetInput{Cursor: cursor, Limit: limit}, nil
}

func bindExpectedVersion(c *gin.Context) (int, error) {
	raw, exists := httpserver.LastQueryValue(c, "expectedVersion")
	if !exists {
		return 0, routePlaylistValidationError()
	}
	value, err := parseJavaScriptInteger(raw)
	if err != nil || value < 1 {
		return 0, routePlaylistValidationError()
	}
	return value, nil
}

func optionalCursor(c *gin.Context) (string, error) {
	value, exists := httpserver.LastQueryValue(c, "cursor")
	if !exists {
		return "", nil
	}
	length := textlength.UTF16(value)
	if length < 1 || length > 512 {
		return "", routePlaylistValidationError()
	}
	return value, nil
}

func optionalPageLimit(c *gin.Context) (*int, error) {
	raw, exists := httpserver.LastQueryValue(c, "limit")
	if !exists || raw == "" {
		return nil, nil
	}
	value, err := parseJavaScriptInteger(raw)
	if err != nil || value < 1 || value > playlist.MaximumPageLimit {
		return nil, routePlaylistValidationError()
	}
	return &value, nil
}

func parseJavaScriptInteger(raw string) (int, error) {
	value, err := strconv.ParseFloat(strings.TrimSpace(raw), 64)
	if err != nil || math.IsNaN(value) || math.IsInf(value, 0) || math.Trunc(value) != value || value > float64(1<<53-1) || value < -float64(1<<53-1) {
		return 0, errors.New("not a safe integer")
	}
	return int(value), nil
}

func bindUUID(value, _ string) (string, error) {
	if !identifiers.IsUUID(value) {
		return "", routePlaylistValidationError()
	}
	return value, nil
}

func validateCreateRoute(input playlist.CreateInput) error {
	length := textlength.UTF16(input.Name)
	if length < 1 || length > 100 {
		return routePlaylistValidationError()
	}
	if input.Description.Set && input.Description.Value != nil && textlength.UTF16(*input.Description.Value) > 1000 {
		return routePlaylistValidationError()
	}
	return nil
}

func validateUpdateRoute(input playlist.UpdateInput) error {
	if input.ExpectedVersion < 1 {
		return routePlaylistValidationError()
	}
	if !input.Name.Set && !input.Description.Set {
		return routePlaylistValidationError()
	}
	if input.Name.Set {
		length := textlength.UTF16(input.Name.Value)
		if length < 1 || length > 100 {
			return routePlaylistValidationError()
		}
	}
	if input.Description.Set && input.Description.Value != nil && textlength.UTF16(*input.Description.Value) > 1000 {
		return routePlaylistValidationError()
	}
	return nil
}

func validateReorderRoute(input playlist.ReorderInput) error {
	if input.ExpectedVersion < 1 {
		return routePlaylistValidationError()
	}
	if !input.OrderedEntryIDs.Set {
		return routePlaylistValidationError()
	}
	if len(input.OrderedEntryIDs.Values) > playlist.MaxPlaylistEntries {
		return routePlaylistValidationError()
	}
	seen := make(map[string]struct{}, len(input.OrderedEntryIDs.Values))
	for _, id := range input.OrderedEntryIDs.Values {
		if _, duplicate := seen[id]; duplicate {
			return routePlaylistValidationError()
		}
		seen[id] = struct{}{}
	}
	return nil
}

func routePlaylistValidationError() error {
	return apperror.Validation("请求参数不符合接口要求")
}

func decodePlaylistJSON(c *gin.Context, destination any) error {
	return httpserver.DecodeJSON(c, destination)
}
