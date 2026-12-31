package cataloghttp

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"math"
	"net/http"
	"regexp"
	"strconv"
	"strings"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/catalog"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/textlength"
	"xymusic/server/internal/transport/httpserver"
)

type API interface {
	ListTracks(ctx context.Context, userID string, input catalog.ListTracksInput) (catalog.TrackPageDTO, error)
	RandomTracks(ctx context.Context, userID string, requestedLimit int) (catalog.RandomTracksDTO, error)
	GetTrack(ctx context.Context, userID, trackID string) (catalog.TrackDetailDTO, error)
	ListArtists(ctx context.Context, input catalog.ListArtistsInput) (catalog.ArtistPageDTO, error)
	GetArtist(ctx context.Context, artistID string) (catalog.ArtistDetailDTO, error)
	ListAlbums(ctx context.Context, input catalog.ListAlbumsInput) (catalog.AlbumPageDTO, error)
	RandomAlbums(ctx context.Context, requestedLimit int) (catalog.RandomAlbumsDTO, error)
	GetAlbum(ctx context.Context, albumID string) (catalog.AlbumDetailDTO, error)
	Search(ctx context.Context, userID string, input catalog.SearchInput) (catalog.SearchResultDTO, error)
}

// Authenticator intentionally returns only the user ID needed by catalog.
// The identity module can be connected with a one-line adapter without making
// catalog depend on identity's actor model.
type Authenticator interface {
	Authenticate(ctx context.Context, authorization string) (userID string, err error)
}

type AuthenticateFunc func(ctx context.Context, authorization string) (userID string, err error)

func (function AuthenticateFunc) Authenticate(ctx context.Context, authorization string) (string, error) {
	return function(ctx, authorization)
}

type Routes struct {
	service       API
	authenticator Authenticator
}

func NewRoutes(service API, authenticator Authenticator) (*Routes, error) {
	if service == nil {
		return nil, errors.New("catalog API service is required")
	}
	if authenticator == nil {
		return nil, errors.New("catalog authenticator is required")
	}
	return &Routes{service: service, authenticator: authenticator}, nil
}

func (routes *Routes) Register(router gin.IRouter) {
	api := router.Group("/api/v1")
	api.GET("/tracks", httpserver.Handle(routes.listTracks))
	api.POST("/tracks/random", httpserver.Handle(routes.randomTracks))
	api.GET("/tracks/:id", httpserver.Handle(routes.getTrack))
	api.GET("/artists", httpserver.Handle(routes.listArtists))
	api.GET("/artists/:id", httpserver.Handle(routes.getArtist))
	api.GET("/albums", httpserver.Handle(routes.listAlbums))
	api.POST("/albums/random", httpserver.Handle(routes.randomAlbums))
	api.GET("/albums/:id", httpserver.Handle(routes.getAlbum))
	api.GET("/search", httpserver.Handle(routes.search))
}

func (routes *Routes) listTracks(c *gin.Context) error {
	input, err := bindListTracks(c)
	if err != nil {
		return err
	}
	userID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	input.Limit, err = optionalPageLimit(c)
	if err != nil {
		return err
	}
	result, err := routes.service.ListTracks(c.Request.Context(), userID, input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) randomTracks(c *gin.Context) error {
	limit, err := bindRandomLimit(c)
	if err != nil {
		return err
	}
	userID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.service.RandomTracks(c.Request.Context(), userID, limit)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) getTrack(c *gin.Context) error {
	id, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	if c.Request.URL.RawQuery != "" {
		return routeValidationError()
	}
	userID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	result, err := routes.service.GetTrack(c.Request.Context(), userID, id)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) listArtists(c *gin.Context) error {
	input, err := bindListArtists(c)
	if err != nil {
		return err
	}
	if _, err := routes.authenticate(c); err != nil {
		return err
	}
	input.Limit, err = optionalPageLimit(c)
	if err != nil {
		return err
	}
	result, err := routes.service.ListArtists(c.Request.Context(), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) getArtist(c *gin.Context) error {
	id, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	if _, err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.GetArtist(c.Request.Context(), id)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) listAlbums(c *gin.Context) error {
	input, err := bindListAlbums(c)
	if err != nil {
		return err
	}
	if _, err := routes.authenticate(c); err != nil {
		return err
	}
	input.Limit, err = optionalPageLimit(c)
	if err != nil {
		return err
	}
	result, err := routes.service.ListAlbums(c.Request.Context(), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) randomAlbums(c *gin.Context) error {
	limit, err := bindRandomLimit(c)
	if err != nil {
		return err
	}
	if _, err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.RandomAlbums(c.Request.Context(), limit)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) getAlbum(c *gin.Context) error {
	id, err := bindUUID(c.Param("id"), "id")
	if err != nil {
		return err
	}
	if _, err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.GetAlbum(c.Request.Context(), id)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) search(c *gin.Context) error {
	input, err := bindSearch(c)
	if err != nil {
		return err
	}
	userID, err := routes.authenticate(c)
	if err != nil {
		return err
	}
	if input.Scope != catalog.SearchScopeAll {
		input.Limit, err = optionalPageLimit(c)
		if err != nil {
			return err
		}
	}
	result, err := routes.service.Search(c.Request.Context(), userID, input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) authenticate(c *gin.Context) (string, error) {
	return routes.authenticator.Authenticate(c.Request.Context(), c.GetHeader("Authorization"))
}

func bindListTracks(c *gin.Context) (catalog.ListTracksInput, error) {
	sort := catalog.TrackSortPublishedDesc
	if raw, exists := httpserver.LastQueryValue(c, "sort"); exists {
		sort = catalog.TrackSort(raw)
		if !catalog.ValidTrackSort(sort) {
			return catalog.ListTracksInput{}, routeValidationError()
		}
	}
	cursor, err := optionalCursor(c)
	if err != nil {
		return catalog.ListTracksInput{}, err
	}
	artistID, err := optionalUUID(c, "artistId")
	if err != nil {
		return catalog.ListTracksInput{}, err
	}
	albumID, err := optionalUUID(c, "albumId")
	if err != nil {
		return catalog.ListTracksInput{}, err
	}
	return catalog.ListTracksInput{Sort: sort, Cursor: cursor, ArtistID: artistID, AlbumID: albumID}, nil
}

func bindListArtists(c *gin.Context) (catalog.ListArtistsInput, error) {
	sort := catalog.ArtistSortNameAsc
	if raw, exists := httpserver.LastQueryValue(c, "sort"); exists {
		sort = catalog.ArtistSort(raw)
		if !catalog.ValidArtistSort(sort) {
			return catalog.ListArtistsInput{}, routeValidationError()
		}
	}
	cursor, err := optionalCursor(c)
	if err != nil {
		return catalog.ListArtistsInput{}, err
	}
	return catalog.ListArtistsInput{Sort: sort, Cursor: cursor}, nil
}

func bindListAlbums(c *gin.Context) (catalog.ListAlbumsInput, error) {
	sort := catalog.AlbumSortReleaseDateDesc
	if raw, exists := httpserver.LastQueryValue(c, "sort"); exists {
		sort = catalog.AlbumSort(raw)
		if !catalog.ValidAlbumSort(sort) {
			return catalog.ListAlbumsInput{}, routeValidationError()
		}
	}
	cursor, err := optionalCursor(c)
	if err != nil {
		return catalog.ListAlbumsInput{}, err
	}
	artistID, err := optionalUUID(c, "artistId")
	if err != nil {
		return catalog.ListAlbumsInput{}, err
	}
	return catalog.ListAlbumsInput{Sort: sort, Cursor: cursor, ArtistID: artistID}, nil
}

func bindSearch(c *gin.Context) (catalog.SearchInput, error) {
	query, exists := httpserver.LastQueryValue(c, "q")
	if !exists || query == "" || textlength.UTF16(query) > 200 {
		return catalog.SearchInput{}, routeValidationError()
	}
	rawScope, exists := httpserver.LastQueryValue(c, "scope")
	if !exists || !catalog.ValidSearchScope(catalog.SearchScope(rawScope)) {
		return catalog.SearchInput{}, routeValidationError()
	}
	cursor, err := optionalCursor(c)
	if err != nil {
		return catalog.SearchInput{}, err
	}
	return catalog.SearchInput{Query: query, Scope: catalog.SearchScope(rawScope), Cursor: cursor}, nil
}

type randomLimitRequest struct {
	Limit int `json:"limit"`
}

func bindRandomLimit(c *gin.Context) (int, error) {
	var body randomLimitRequest
	decoder := json.NewDecoder(c.Request.Body)
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&body); err != nil {
		return 0, routeValidationError()
	}
	if err := ensureJSONEnd(decoder); err != nil {
		return 0, routeValidationError()
	}
	if _, err := catalog.RandomLimit(body.Limit); err != nil {
		return 0, routeValidationError()
	}
	return body.Limit, nil
}

func ensureJSONEnd(decoder *json.Decoder) error {
	var extra any
	err := decoder.Decode(&extra)
	if errors.Is(err, io.EOF) {
		return nil
	}
	if err == nil {
		return errors.New("multiple JSON values")
	}
	return err
}

func optionalCursor(c *gin.Context) (string, error) {
	value, exists := httpserver.LastQueryValue(c, "cursor")
	if !exists {
		return "", nil
	}
	length := textlength.UTF16(value)
	if length < 1 || length > 512 {
		return "", routeValidationError()
	}
	return value, nil
}

func optionalPageLimit(c *gin.Context) (*int, error) {
	raw, exists := httpserver.LastQueryValue(c, "limit")
	if !exists || raw == "" {
		return nil, nil
	}
	value, err := strconv.ParseFloat(strings.TrimSpace(raw), 64)
	if err != nil || math.IsNaN(value) || math.IsInf(value, 0) || math.Trunc(value) != value || value < 1 || value > catalog.MaximumPageLimit {
		return nil, apperror.Validation("limit is invalid")
	}
	converted := int(value)
	return &converted, nil
}

func optionalInteger(c *gin.Context, name string, minimum, maximum int) (int, error) {
	raw, exists := httpserver.LastQueryValue(c, name)
	if !exists || raw == "" {
		return 0, nil
	}
	value, err := strconv.ParseFloat(strings.TrimSpace(raw), 64)
	if err != nil || math.IsNaN(value) || math.IsInf(value, 0) || math.Trunc(value) != value ||
		value < float64(minimum) || value > float64(maximum) {
		return 0, apperror.Validation(name + " is invalid")
	}
	return int(value), nil
}

func optionalUUID(c *gin.Context, name string) (string, error) {
	value, exists := httpserver.LastQueryValue(c, name)
	if !exists {
		return "", nil
	}
	return bindUUID(value, name)
}

var canonicalUUID = regexp.MustCompile(`(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`)

func bindUUID(value, field string) (string, error) {
	if !canonicalUUID.MatchString(value) {
		return "", routeValidationError()
	}
	return value, nil
}

func routeValidationError() error {
	return apperror.Validation("请求参数不符合接口要求")
}
