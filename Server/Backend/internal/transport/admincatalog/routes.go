package admincataloghttp

import (
	"context"
	"errors"
	"math"
	"net/http"
	"regexp"
	"strconv"
	"strings"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/admincatalog"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/audiostatus"
	"xymusic/server/internal/shared/pagination"
	"xymusic/server/internal/shared/textlength"
	"xymusic/server/internal/transport/adminauth/session"
	"xymusic/server/internal/transport/httpserver"
)

type API interface {
	ListArtists(context.Context, admincatalog.ListInput) (admincatalog.ArtistPageDTO, error)
	Artist(context.Context, string) (admincatalog.ArtistDTO, error)
	ListAlbums(context.Context, admincatalog.ListInput) (admincatalog.AlbumPageDTO, error)
	DuplicateAlbums(context.Context, admincatalog.DuplicateAlbumInput) (admincatalog.DuplicateAlbumsDTO, error)
	Album(context.Context, string, admincatalog.PageInput) (admincatalog.AlbumDetailDTO, error)
	ListTracks(context.Context, admincatalog.TrackListInput) (admincatalog.TrackPageDTO, error)
	Track(context.Context, string, admincatalog.PageInput) (admincatalog.TrackDetailDTO, error)
}

type Routes struct {
	service  API
	identity adminsession.Authenticator
}

func NewRoutes(service API, identity adminsession.Authenticator) (*Routes, error) {
	if service == nil {
		return nil, errors.New("admin catalog query API is required")
	}
	if identity == nil {
		return nil, errors.New("admin catalog query identity service is required")
	}
	return &Routes{service: service, identity: identity}, nil
}

func (routes *Routes) Register(router gin.IRouter) {
	admin := router.Group("/api/v1/admin")
	admin.GET("/artists", httpserver.Handle(routes.listArtists))
	admin.GET("/artists/:id", httpserver.Handle(routes.artist))
	admin.GET("/albums", httpserver.Handle(routes.listAlbums))
	admin.GET("/albums/duplicates", httpserver.Handle(routes.duplicateAlbums))
	admin.GET("/albums/:id", httpserver.Handle(routes.album))
	admin.GET("/tracks", httpserver.Handle(routes.listTracks))
	admin.GET("/tracks/:id", httpserver.Handle(routes.track))
}

func (routes *Routes) listArtists(c *gin.Context) error {
	input, err := bindList(c, []string{"name", "createdAt", "updatedAt"})
	if err != nil {
		return err
	}
	if err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.ListArtists(c.Request.Context(), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) artist(c *gin.Context) error {
	id, err := queryUUID(c.Param("id"))
	if err != nil {
		return err
	}
	if err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.Artist(c.Request.Context(), id)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) listAlbums(c *gin.Context) error {
	input, err := bindList(c, []string{"title", "createdAt", "updatedAt", "releaseDate"})
	if err != nil {
		return err
	}
	if err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.ListAlbums(c.Request.Context(), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) duplicateAlbums(c *gin.Context) error {
	input, err := bindDuplicateAlbums(c)
	if err != nil {
		return err
	}
	if err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.DuplicateAlbums(c.Request.Context(), input)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) album(c *gin.Context) error {
	id, err := queryUUID(c.Param("id"))
	if err != nil {
		return err
	}
	page, err := bindPage(c)
	if err != nil {
		return err
	}
	if err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.Album(c.Request.Context(), id, page)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func bindPage(c *gin.Context) (admincatalog.PageInput, error) {
	page, err := queryOptionalInteger(c, "page", 1, pagination.MaxPage)
	if err != nil {
		return admincatalog.PageInput{}, err
	}
	pageSize, err := queryOptionalInteger(c, "pageSize", 1, pagination.MaxPageSize)
	if err != nil {
		return admincatalog.PageInput{}, err
	}
	cursor, err := bindNamedCursor(c, "cursor")
	if err != nil {
		return admincatalog.PageInput{}, err
	}
	return admincatalog.PageInput{Page: page, PageSize: pageSize, Cursor: cursor}, nil
}

func bindDuplicateAlbums(c *gin.Context) (admincatalog.DuplicateAlbumInput, error) {
	page, err := bindPage(c)
	if err != nil {
		return admincatalog.DuplicateAlbumInput{}, err
	}
	albumPage, err := queryOptionalInteger(c, "albumPage", 1, pagination.MaxPage)
	if err != nil {
		return admincatalog.DuplicateAlbumInput{}, err
	}
	albumPageSize, err := queryOptionalInteger(c, "albumPageSize", 1, pagination.MaxPageSize)
	if err != nil {
		return admincatalog.DuplicateAlbumInput{}, err
	}
	albumID, present := httpserver.LastQueryValue(c, "albumId")
	if present {
		albumID, err = queryUUID(albumID)
		if err != nil {
			return admincatalog.DuplicateAlbumInput{}, err
		}
	}
	albumCursor, err := bindNamedCursor(c, "albumCursor")
	if err != nil {
		return admincatalog.DuplicateAlbumInput{}, err
	}
	return admincatalog.DuplicateAlbumInput{
		PageInput: page, AlbumID: albumID, AlbumPage: albumPage, AlbumPageSize: albumPageSize,
		AlbumCursor: albumCursor,
	}, nil
}

func (routes *Routes) listTracks(c *gin.Context) error {
	base, err := bindList(c, []string{"title", "createdAt", "updatedAt", "status"})
	if err != nil {
		return err
	}
	statusValue, statusPresent := httpserver.LastQueryValue(c, "status")
	status := audiostatus.Status(statusValue)
	if statusPresent && !admincatalog.ValidAudioStatusFilter(status) {
		return queryContractError()
	}
	metadataValue, metadataPresent := httpserver.LastQueryValue(c, "metadataStatus")
	metadataStatus := admincatalog.MetadataStatus(metadataValue)
	if metadataPresent && !admincatalog.ValidMetadataStatusFilter(metadataStatus) {
		return queryContractError()
	}
	sourceID, sourcePresent := httpserver.LastQueryValue(c, "sourceId")
	if sourcePresent {
		if _, err := queryUUID(sourceID); err != nil {
			return err
		}
	}
	if err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.ListTracks(c.Request.Context(), admincatalog.TrackListInput{
		ListInput: base, Status: status, MetadataStatus: metadataStatus, SourceID: sourceID,
	})
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func (routes *Routes) track(c *gin.Context) error {
	id, err := queryUUID(c.Param("id"))
	if err != nil {
		return err
	}
	page, err := bindLyricPage(c)
	if err != nil {
		return err
	}
	if err := routes.authenticate(c); err != nil {
		return err
	}
	result, err := routes.service.Track(c.Request.Context(), id, page)
	if err != nil {
		return err
	}
	c.JSON(http.StatusOK, result)
	return nil
}

func bindLyricPage(c *gin.Context) (admincatalog.PageInput, error) {
	page, err := queryOptionalInteger(c, "lyricPage", 1, pagination.MaxPage)
	if err != nil {
		return admincatalog.PageInput{}, err
	}
	pageSize, err := queryOptionalInteger(c, "lyricPageSize", 1, pagination.MaxPageSize)
	if err != nil {
		return admincatalog.PageInput{}, err
	}
	cursor, err := bindNamedCursor(c, "lyricCursor")
	if err != nil {
		return admincatalog.PageInput{}, err
	}
	return admincatalog.PageInput{Page: page, PageSize: pageSize, Cursor: cursor}, nil
}

func bindNamedCursor(c *gin.Context, cursorName string) (string, error) {
	cursor, cursorPresent := httpserver.LastQueryValue(c, cursorName)
	if cursorPresent && len(cursor) > 4096 {
		return "", queryContractError()
	}
	return cursor, nil
}

func (routes *Routes) authenticate(c *gin.Context) error {
	_, err := adminsession.RequireAdmin(c, routes.identity, false)
	return err
}

func bindList(c *gin.Context, allowedSorts []string) (admincatalog.ListInput, error) {
	page, err := queryOptionalInteger(c, "page", 1, pagination.MaxPage)
	if err != nil {
		return admincatalog.ListInput{}, err
	}
	pageSize, err := queryOptionalInteger(c, "pageSize", 1, pagination.MaxPageSize)
	if err != nil {
		return admincatalog.ListInput{}, err
	}
	search, searchPresent := httpserver.LastQueryValue(c, "search")
	if searchPresent && javascriptLength(search) > 300 {
		return admincatalog.ListInput{}, queryContractError()
	}
	sortValue, sortPresent := httpserver.LastQueryValue(c, "sort")
	if sortPresent && !containsString(allowedSorts, sortValue) {
		return admincatalog.ListInput{}, queryContractError()
	}
	orderValue, orderPresent := httpserver.LastQueryValue(c, "order")
	order := admincatalog.SortOrder(orderValue)
	if orderPresent && !admincatalog.ValidOrder(order) {
		return admincatalog.ListInput{}, queryContractError()
	}
	cursor, cursorPresent := httpserver.LastQueryValue(c, "cursor")
	if cursorPresent && len(cursor) > 4096 {
		return admincatalog.ListInput{}, queryContractError()
	}
	return admincatalog.ListInput{
		Page: page, PageSize: pageSize, Search: search, Sort: sortValue, Order: order,
		Cursor: cursor,
	}, nil
}

func queryOptionalInteger(c *gin.Context, name string, minimum, maximum int) (int, error) {
	raw, present := httpserver.LastQueryValue(c, name)
	if !present {
		return 0, nil
	}
	value, err := strconv.ParseFloat(strings.TrimSpace(raw), 64)
	if err != nil || math.IsNaN(value) || math.IsInf(value, 0) || math.Trunc(value) != value ||
		value < float64(minimum) || value > float64(maximum) || math.Abs(value) > float64(1<<53-1) {
		return 0, queryContractError()
	}
	return int(value), nil
}

func queryUUID(value string) (string, error) {
	if !queryUUIDPattern.MatchString(value) {
		return "", queryContractError()
	}
	return value, nil
}

func queryContractError() error {
	return apperror.Validation("\u8bf7\u6c42\u53c2\u6570\u4e0d\u7b26\u5408\u63a5\u53e3\u8981\u6c42")
}

func containsString(values []string, target string) bool {
	for _, value := range values {
		if value == target {
			return true
		}
	}
	return false
}

func javascriptLength(value string) int { return textlength.UTF16(value) }

var queryUUIDPattern = regexp.MustCompile(`(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`)
