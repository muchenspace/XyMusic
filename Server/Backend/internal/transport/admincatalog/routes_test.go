package admincataloghttp

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/admincatalog"
	"xymusic/server/internal/shared/identitycontract"
)

func TestBindListAcceptsDeepCursorPages(t *testing.T) {
	gin.SetMode(gin.TestMode)
	context, _ := gin.CreateTestContext(httptest.NewRecorder())
	context.Request = httptest.NewRequest(http.MethodGet, "/api/v1/admin/tracks?page=100001&pageSize=100&cursor=signed-cursor", nil)
	input, err := bindList(context, []string{"title", "createdAt", "updatedAt", "status"})
	if err != nil {
		t.Fatal(err)
	}
	if input.Page != 100001 || input.PageSize != 100 || input.Cursor != "signed-cursor" {
		t.Fatalf("deep cursor input = %#v", input)
	}
}

func TestRoutesExposeSevenAdminCatalogQueries(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &catalogAPIStub{calls: make(map[string]int)}
	identityService := &catalogIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	routes, err := NewRoutes(api, identityService)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	routes.Register(engine)
	id := "00000000-0000-4000-8000-000000000001"
	paths := []string{
		"/api/v1/admin/artists?page=bad&page=1&pageSize=bad&pageSize=1000&sort=invalid&sort=name&order=invalid&order=asc&unknown=true",
		"/api/v1/admin/artists/" + id,
		"/api/v1/admin/albums?sort=invalid&sort=releaseDate&order=invalid&order=desc&unknown=true",
		"/api/v1/admin/albums/duplicates?page=bad&page=2&pageSize=bad&pageSize=10&albumPage=bad&albumPage=3&albumPageSize=bad&albumPageSize=50&albumId=bad&albumId=" + id,
		"/api/v1/admin/albums/" + id + "?page=bad&page=3&pageSize=bad&pageSize=1000",
		"/api/v1/admin/tracks?status=INVALID&status=PROCESSING&metadataStatus=INVALID&metadataStatus=NORMAL&sourceId=bad&sourceId=" + id + "&sort=invalid&sort=status&order=invalid&order=asc&unknown=true",
		"/api/v1/admin/tracks/" + id + "?lyricPage=bad&lyricPage=2&lyricPageSize=bad&lyricPageSize=50",
	}
	for _, path := range paths {
		request := httptest.NewRequest(http.MethodGet, path, nil)
		request.Header.Set("Authorization", "Bearer admin")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != http.StatusOK {
			t.Fatalf("%s status=%d body=%s", path, response.Code, response.Body.String())
		}
	}
	for _, name := range []string{"artists", "artist", "albums", "duplicates", "album", "tracks", "track"} {
		if api.calls[name] != 1 {
			t.Fatalf("%s calls=%d", name, api.calls[name])
		}
	}
	if identityService.calls != 7 {
		t.Fatalf("identity calls=%d", identityService.calls)
	}
	if api.artistInput.Page != 1 || api.artistInput.PageSize != 1000 {
		t.Fatalf("artist input=%#v", api.artistInput)
	}
	if api.duplicateInput.Page != 2 || api.duplicateInput.PageSize != 10 || api.duplicateInput.AlbumID != id ||
		api.duplicateInput.AlbumPage != 3 || api.duplicateInput.AlbumPageSize != 50 {
		t.Fatalf("duplicate input=%#v", api.duplicateInput)
	}
	if api.albumInput.Page != 3 || api.albumInput.PageSize != 1000 {
		t.Fatalf("album input=%#v", api.albumInput)
	}
	if api.trackInput.Page != 2 || api.trackInput.PageSize != 50 {
		t.Fatalf("track lyric input=%#v", api.trackInput)
	}
}

func TestRouteSchemaValidationPrecedesAdminAuthentication(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &catalogAPIStub{calls: make(map[string]int)}
	identityService := &catalogIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	routes, _ := NewRoutes(api, identityService)
	engine := gin.New()
	routes.Register(engine)
	paths := []string{
		"/api/v1/admin/artists?page=0",
		"/api/v1/admin/albums?sort=invalid",
		"/api/v1/admin/tracks?status=PENDING",
		"/api/v1/admin/tracks?metadataStatus=INVALID",
		"/api/v1/admin/tracks?sourceId=bad",
		"/api/v1/admin/artists/not-a-uuid",
		"/api/v1/admin/albums/duplicates?albumId=bad",
		"/api/v1/admin/albums/duplicates?albumPage=0",
		"/api/v1/admin/albums/duplicates?albumPageSize=100001",
		"/api/v1/admin/albums/00000000-0000-4000-8000-000000000001?page=0",
		"/api/v1/admin/tracks/00000000-0000-4000-8000-000000000001?lyricPage=0",
		"/api/v1/admin/tracks/00000000-0000-4000-8000-000000000001?lyricPageSize=100001",
	}
	for _, path := range paths {
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, httptest.NewRequest(http.MethodGet, path, nil))
		if response.Code != http.StatusBadRequest {
			t.Fatalf("%s status=%d body=%s", path, response.Code, response.Body.String())
		}
	}
	if identityService.calls != 0 {
		t.Fatalf("identity calls=%d", identityService.calls)
	}
}

type catalogAPIStub struct {
	calls          map[string]int
	artistInput    admincatalog.ListInput
	duplicateInput admincatalog.DuplicateAlbumInput
	albumInput     admincatalog.PageInput
	trackInput     admincatalog.PageInput
}

func (stub *catalogAPIStub) ListArtists(_ context.Context, input admincatalog.ListInput) (admincatalog.ArtistPageDTO, error) {
	stub.calls["artists"]++
	stub.artistInput = input
	return admincatalog.ArtistPageDTO{Items: []admincatalog.ArtistDTO{}}, nil
}

func (stub *catalogAPIStub) Artist(context.Context, string) (admincatalog.ArtistDTO, error) {
	stub.calls["artist"]++
	return admincatalog.ArtistDTO{}, nil
}

func (stub *catalogAPIStub) ListAlbums(context.Context, admincatalog.ListInput) (admincatalog.AlbumPageDTO, error) {
	stub.calls["albums"]++
	return admincatalog.AlbumPageDTO{Items: []admincatalog.AlbumDTO{}}, nil
}

func (stub *catalogAPIStub) DuplicateAlbums(_ context.Context, input admincatalog.DuplicateAlbumInput) (admincatalog.DuplicateAlbumsDTO, error) {
	stub.calls["duplicates"]++
	stub.duplicateInput = input
	return admincatalog.DuplicateAlbumsDTO{Groups: []admincatalog.DuplicateAlbumGroupDTO{}}, nil
}

func (stub *catalogAPIStub) Album(_ context.Context, _ string, input admincatalog.PageInput) (admincatalog.AlbumDetailDTO, error) {
	stub.calls["album"]++
	stub.albumInput = input
	return admincatalog.AlbumDetailDTO{Tracks: []admincatalog.TrackDTO{}}, nil
}

func (stub *catalogAPIStub) ListTracks(context.Context, admincatalog.TrackListInput) (admincatalog.TrackPageDTO, error) {
	stub.calls["tracks"]++
	return admincatalog.TrackPageDTO{Items: []admincatalog.TrackDTO{}}, nil
}

func (stub *catalogAPIStub) Track(_ context.Context, _ string, input admincatalog.PageInput) (admincatalog.TrackDetailDTO, error) {
	stub.calls["track"]++
	stub.trackInput = input
	return admincatalog.TrackDetailDTO{Lyrics: []admincatalog.LyricDTO{}}, nil
}

type catalogIdentityStub struct {
	actor identitycontract.AuthenticatedActor
	err   error
	calls int
}

func (stub *catalogIdentityStub) Authenticate(context.Context, string) (identitycontract.AuthenticatedActor, error) {
	stub.calls++
	return stub.actor, stub.err
}

func (*catalogIdentityStub) Login(context.Context, identitycontract.LoginInput) (identitycontract.AuthSessionDTO, error) {
	return identitycontract.AuthSessionDTO{}, errors.New("unexpected Login call")
}

func (*catalogIdentityStub) Refresh(context.Context, string, string) (identitycontract.RefreshResult, error) {
	return identitycontract.RefreshResult{}, errors.New("unexpected Refresh call")
}

func (*catalogIdentityStub) Logout(context.Context, identitycontract.AuthenticatedActor) error {
	return errors.New("unexpected Logout call")
}

func (*catalogIdentityStub) GetAuthenticatedUser(context.Context, identitycontract.AuthenticatedActor) (identitycontract.CurrentUserDTO, error) {
	return identitycontract.CurrentUserDTO{}, errors.New("unexpected GetAuthenticatedUser call")
}
