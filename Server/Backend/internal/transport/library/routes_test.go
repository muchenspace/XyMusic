package libraryhttp

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/library"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/mediadto"
	"xymusic/server/internal/shared/mutationresult"
	"xymusic/server/internal/transport/httpserver"
)

func TestRoutesRegisterFavoritesAndHistoryEndpoints(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &libraryAPIStub{calls: make(map[string]int)}
	auth := &libraryAuthStub{userID: "user-1"}
	engine := gin.New()
	routes, err := NewRoutes(api, auth)
	if err != nil {
		t.Fatal(err)
	}
	routes.Register(engine)
	trackID := "00000000-0000-0000-0000-000000000010"
	requests := []struct {
		method string
		path   string
		body   string
		status int
	}{
		{http.MethodGet, "/api/v1/library/favorites?sort=INVALID&sort=FAVORITED_DESC&limit=bad&limit=5&cursor=&cursor=favorite-cursor&unknown=true", "", http.StatusOK},
		{http.MethodPut, "/api/v1/library/favorites/" + trackID, "", http.StatusOK},
		{http.MethodDelete, "/api/v1/library/favorites/" + trackID, "", http.StatusNoContent},
		{http.MethodGet, "/api/v1/library/history?limit=bad&limit=6&cursor=&cursor=history-cursor&unknown=true", "", http.StatusOK},
		{http.MethodPut, "/api/v1/library/history/" + trackID, `{
			"playbackSessionId":"00000000-0000-0000-0000-000000000020",
			"positionMs":321,
			"occurredAt":"2026-07-16T08:00:00.000Z",
			"event":"PROGRESS"
		}`, http.StatusOK},
	}
	for _, item := range requests {
		request := httptest.NewRequest(item.method, item.path, bytes.NewBufferString(item.body))
		request.Header.Set("Authorization", "Bearer library-token")
		if item.body != "" {
			request.Header.Set("Content-Type", "application/json")
			request.Header.Set("Idempotency-Key", "library-event-key")
		}
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != item.status {
			t.Fatalf("%s %s status = %d, body = %s", item.method, item.path, response.Code, response.Body.String())
		}
		if item.method == http.MethodPut && item.body != "" && response.Header().Get("X-Idempotent-Replay") != "true" {
			t.Fatalf("replay header = %q", response.Header().Get("X-Idempotent-Replay"))
		}
	}
	if auth.calls != 5 || auth.lastAuthorization != "Bearer library-token" {
		t.Fatalf("authentication = %d/%q", auth.calls, auth.lastAuthorization)
	}
	for _, name := range []string{"listFavorites", "addFavorite", "removeFavorite", "listHistory", "recordPlayback"} {
		if api.calls[name] != 1 {
			t.Fatalf("%s calls = %d", name, api.calls[name])
		}
	}
	if api.favoriteInput.Sort != library.FavoriteSortFavoritedDesc || api.favoriteInput.Limit == nil || *api.favoriteInput.Limit != 5 {
		t.Fatalf("favorite input = %#v", api.favoriteInput)
	}
	if api.historyInput.Limit == nil || *api.historyInput.Limit != 6 {
		t.Fatalf("history input = %#v", api.historyInput)
	}
	if api.userID != "user-1" || api.trackID != trackID || api.idempotencyKey != "library-event-key" || api.playbackInput.PositionMS != 321 {
		t.Fatalf("route arguments = %#v", api)
	}
}

func TestPlaybackSnapshotRoutesUseAuthenticatedDevice(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &libraryAPIStub{calls: make(map[string]int)}
	auth := &libraryAuthStub{userID: "user-1", installationID: "installation-1", platform: "ANDROID"}
	engine := gin.New()
	routes, err := NewRoutes(api, auth)
	if err != nil {
		t.Fatal(err)
	}
	routes.Register(engine)
	call := func(method, body string, status int) *httptest.ResponseRecorder {
		t.Helper()
		path := "/api/v1/library/playback-snapshot"
		if method == http.MethodPost {
			path += "/confirm"
		}
		request := httptest.NewRequest(method, path, bytes.NewBufferString(body))
		request.Header.Set("Authorization", "Bearer library-token")
		request.Header.Set("Content-Type", "application/json")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != status {
			t.Fatalf("%s status = %d, body = %s", method, response.Code, response.Body.String())
		}
		return response
	}
	expected := library.PlaybackDevice{UserID: auth.userID, InstallationID: auth.installationID, Platform: auth.platform}
	empty := call(http.MethodGet, "", http.StatusOK)
	if empty.Body.String() != `{"snapshot":null}` || api.device != expected || empty.Header().Get("Cache-Control") != "no-store" {
		t.Fatalf("empty snapshot = %s for %#v", empty.Body.String(), api.device)
	}
	filtered := func(query string) *httptest.ResponseRecorder {
		request := httptest.NewRequest(http.MethodGet, "/api/v1/library/playback-snapshot?"+query, nil)
		request.Header.Set("Authorization", "Bearer library-token")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		return response
	}
	const pauseID = "00000000-0000-0000-0000-000000000088"
	response := filtered("afterRevision=7&afterOccurredAt=2026-07-16T08:00:00.123Z&excludePauseId=" + pauseID)
	wantTime := time.Date(2026, 7, 16, 8, 0, 0, 123_000_000, time.UTC)
	if response.Code != http.StatusOK || api.snapshotFilter.AfterRevision != 7 ||
		!api.snapshotFilter.AfterOccurredAt.Equal(wantTime) || api.snapshotFilter.ExcludePauseID != pauseID {
		t.Fatalf("filter = %#v, status %d", api.snapshotFilter, response.Code)
	}
	for _, query := range []string{"afterRevision=0", "afterRevision=9007199254740992", "afterOccurredAt=bad", "excludePauseId=bad"} {
		if response := filtered(query); response.Code != http.StatusBadRequest {
			t.Fatalf("invalid query %q status = %d", query, response.Code)
		}
	}
	const full = `{
		"queueId":"00000000-0000-0000-0000-000000000099",
		"trackIds":["00000000-0000-0000-0000-000000000010","00000000-0000-0000-0000-000000000010"],
		"currentIndex":1,"positionMs":321,"occurredAt":"2026-07-16T08:00:00Z","state":"PAUSED",
		"pauseId":"00000000-0000-0000-0000-000000000088",
		"userId":"forged","installationId":"forged","sourcePlatform":"WINDOWS"
	}`
	call(http.MethodPut, full, http.StatusNoContent)
	if api.device != expected || len(api.snapshotInput.TrackIDs) != 2 || api.snapshotInput.CurrentIndex != 1 ||
		api.snapshotInput.PositionMS != 321 || api.snapshotInput.State != library.SnapshotPaused || api.snapshotInput.PauseID == "" ||
		auth.lastAuthorization != "Bearer library-token" {
		t.Fatalf("snapshot device = %#v, payload = %#v", api.device, api.snapshotInput)
	}
	api.snapshotResponse.Snapshot = &library.PlaybackSnapshotDTO{
		Revision: 3, SourcePlatform: "WINDOWS", QueueID: api.snapshotInput.QueueID,
		State: library.SnapshotPaused, PauseID: api.snapshotInput.PauseID,
		Tracks:     []mediadto.TrackSummaryDTO{testTrack(api.snapshotInput.TrackIDs[0], false)},
		PositionMS: 321, OccurredAt: api.snapshotInput.OccurredAt,
	}
	read := call(http.MethodGet, "", http.StatusOK)
	var result library.PlaybackSnapshotResponse
	if err := json.Unmarshal(read.Body.Bytes(), &result); err != nil || result.Snapshot == nil ||
		result.Snapshot.Revision != 3 || result.Snapshot.SourcePlatform != "WINDOWS" ||
		result.Snapshot.PositionMS != 321 || result.Snapshot.PauseID != api.snapshotInput.PauseID || len(result.Snapshot.Tracks) != 1 {
		t.Fatalf("snapshot response = %s, error = %v", read.Body.String(), err)
	}
	claim := call(http.MethodPost, `{"pauseId":"00000000-0000-0000-0000-000000000088","revision":3,"claim":true}`, http.StatusOK)
	if api.device != expected || claim.Body.String() != `{"valid":true}` {
		t.Fatalf("unexpected claim: %s", claim.Body.String())
	}
	const progress = `{
		"queueId":"00000000-0000-0000-0000-000000000099",
		"currentIndex":0,"positionMs":0,"occurredAt":"2026-07-16T08:00:01Z","state":"PLAYING"
	}`
	api.snapshotError = apperror.Conflict(apperror.CodeVersionConflict, "Queue changed", nil)
	call(http.MethodPut, progress, http.StatusConflict)
	if api.snapshotInput.TrackIDs != nil || api.snapshotInput.CurrentIndex != 0 || api.snapshotInput.PositionMS != 0 {
		t.Fatalf("incremental snapshot = %#v", api.snapshotInput)
	}
	auth.err = apperror.Unauthorized(apperror.CodeAuthenticationRequired, "Authentication is required")
	call(http.MethodGet, "", http.StatusUnauthorized)
	call(http.MethodPut, full, http.StatusUnauthorized)
	if api.calls["getPlaybackSnapshot"] != 3 || api.calls["savePlaybackSnapshot"] != 2 {
		t.Fatalf("unauthorized requests reached the service: %#v", api.calls)
	}
}

func TestRecordPlaybackRouteRejectsUnknownJSONFields(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &libraryAPIStub{calls: make(map[string]int)}
	auth := &libraryAuthStub{userID: "user-1"}
	engine := gin.New()
	routes, _ := NewRoutes(api, auth)
	routes.Register(engine)
	body := `{
		"playbackSessionId":"00000000-0000-0000-0000-000000000020",
		"positionMs":1e2,
		"occurredAt":"2026-07-16T08:00:00.000Z",
		"event":"STARTED",
		"unknown":{"nested":true}
	}`
	request := httptest.NewRequest(http.MethodPut, "/api/v1/library/history/00000000-0000-0000-0000-000000000010", bytes.NewBufferString(body))
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Idempotency-Key", "unknown-field-key")
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusBadRequest {
		t.Fatalf("status = %d, body = %s", response.Code, response.Body.String())
	}
	if api.calls["recordPlayback"] != 0 {
		t.Fatalf("record call/input = %d/%#v", api.calls["recordPlayback"], api.playbackInput)
	}
}

func TestRoutesRejectInvalidContractBeforeAuthentication(t *testing.T) {
	gin.SetMode(gin.TestMode)
	tests := []struct {
		name   string
		method string
		path   string
		body   string
	}{
		{"favorites sort is required", http.MethodGet, "/api/v1/library/favorites", ""},
		{"favorite track UUID", http.MethodPut, "/api/v1/library/favorites/not-a-uuid", ""},
		{"history cursor cannot be empty", http.MethodGet, "/api/v1/library/history?cursor=", ""},
		{"snapshot requires state", http.MethodPut, "/api/v1/library/playback-snapshot", `{
			"queueId":"00000000-0000-0000-0000-000000000010",
			"currentIndex":0,"positionMs":0,"occurredAt":"2026-07-16T08:00:00Z"
		}`},
		{"snapshot requires an explicit index", http.MethodPut, "/api/v1/library/playback-snapshot", `{
			"queueId":"00000000-0000-0000-0000-000000000010",
			"positionMs":0,"occurredAt":"2026-07-16T08:00:00Z","state":"PLAYING"
		}`},
		{"history rejects an empty object", http.MethodPut, "/api/v1/library/history/00000000-0000-0000-0000-000000000010", `{}`},
		{"history rejects a wrong JSON type", http.MethodPut, "/api/v1/library/history/00000000-0000-0000-0000-000000000010", `{
			"playbackSessionId":1,"positionMs":0,"occurredAt":"2026-07-16T08:00:00Z","event":"STARTED"
		}`},
		{"history rejects fractional position", http.MethodPut, "/api/v1/library/history/00000000-0000-0000-0000-000000000010", `{
			"playbackSessionId":"00000000-0000-0000-0000-000000000020",
			"positionMs":1.5,"occurredAt":"2026-07-16T08:00:00Z","event":"PROGRESS"
		}`},
	}
	for _, item := range tests {
		t.Run(item.name, func(t *testing.T) {
			api := &libraryAPIStub{calls: make(map[string]int)}
			auth := &libraryAuthStub{userID: "user-1"}
			engine := gin.New()
			routes, _ := NewRoutes(api, auth)
			routes.Register(engine)
			request := httptest.NewRequest(item.method, item.path, bytes.NewBufferString(item.body))
			if item.body != "" {
				request.Header.Set("Content-Type", "application/json")
			}
			response := httptest.NewRecorder()
			engine.ServeHTTP(response, request)
			if response.Code != http.StatusBadRequest {
				t.Fatalf("status = %d, body = %s", response.Code, response.Body.String())
			}
			if auth.calls != 0 {
				t.Fatalf("authentication calls = %d", auth.calls)
			}
			var problem struct {
				Status int    `json:"status"`
				Code   string `json:"code"`
				Detail string `json:"detail"`
			}
			if err := json.Unmarshal(response.Body.Bytes(), &problem); err != nil {
				t.Fatal(err)
			}
			if problem.Status != http.StatusBadRequest || problem.Code != string(apperror.CodeValidationError) || problem.Detail != "请求参数不符合接口要求" {
				t.Fatalf("problem = %#v", problem)
			}
		})
	}
}

func TestRecordPlaybackRoutePreservesParseAndPayloadErrors(t *testing.T) {
	gin.SetMode(gin.TestMode)
	newEngine := func(t *testing.T) (*gin.Engine, *libraryAuthStub) {
		t.Helper()
		api := &libraryAPIStub{calls: make(map[string]int)}
		auth := &libraryAuthStub{userID: "user-1"}
		engine := gin.New()
		limiter, err := httpserver.RequestSizeLimiter(httpserver.DefaultRequestLimits())
		if err != nil {
			t.Fatal(err)
		}
		engine.Use(limiter)
		routes, _ := NewRoutes(api, auth)
		routes.Register(engine)
		return engine, auth
	}
	t.Run("malformed JSON remains a parse error", func(t *testing.T) {
		engine, auth := newEngine(t)
		request := httptest.NewRequest(http.MethodPut, "/api/v1/library/history/00000000-0000-0000-0000-000000000010", bytes.NewBufferString(`{`))
		request.Header.Set("Content-Type", "application/json")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		assertLibraryProblem(t, response, http.StatusBadRequest, string(apperror.CodeValidationError), "请求内容无法解析")
		if auth.calls != 0 {
			t.Fatalf("authentication calls = %d", auth.calls)
		}
	})
	t.Run("chunked oversized JSON remains payload too large", func(t *testing.T) {
		engine, auth := newEngine(t)
		body := bytes.Repeat([]byte{' '}, int(httpserver.MaxStructuredRequestBodyBytes)+1)
		request := httptest.NewRequest(http.MethodPut, "/api/v1/library/history/00000000-0000-0000-0000-000000000010", bytes.NewReader(body))
		request.ContentLength = -1
		request.Header.Set("Content-Type", "application/json")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		assertLibraryProblem(t, response, http.StatusRequestEntityTooLarge, string(apperror.CodePayloadTooLarge), "提交内容超过允许大小，请缩小后重试。")
		if auth.calls != 0 {
			t.Fatalf("authentication calls = %d", auth.calls)
		}
	})
}

func assertLibraryProblem(t *testing.T, response *httptest.ResponseRecorder, status int, code, detail string) {
	t.Helper()
	var problem struct {
		Status int    `json:"status"`
		Code   string `json:"code"`
		Detail string `json:"detail"`
	}
	if err := json.Unmarshal(response.Body.Bytes(), &problem); err != nil {
		t.Fatal(err)
	}
	if response.Code != status || problem.Status != status || problem.Code != code || problem.Detail != detail {
		t.Fatalf("response/problem = %d/%#v", response.Code, problem)
	}
}

func TestRoutesPropagateAuthenticationFailure(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &libraryAPIStub{calls: make(map[string]int)}
	auth := &libraryAuthStub{err: apperror.Unauthorized(apperror.CodeAuthenticationRequired, "Authentication is required")}
	engine := gin.New()
	routes, _ := NewRoutes(api, auth)
	routes.Register(engine)
	request := httptest.NewRequest(http.MethodGet, "/api/v1/library/favorites?sort=TITLE_ASC", nil)
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusUnauthorized || response.Header().Get("WWW-Authenticate") != "Bearer" {
		t.Fatalf("status/header = %d/%q, body = %s", response.Code, response.Header().Get("WWW-Authenticate"), response.Body.String())
	}
	if api.calls["listFavorites"] != 0 {
		t.Fatalf("service calls = %d", api.calls["listFavorites"])
	}
}

type libraryAuthStub struct {
	userID            string
	installationID    string
	platform          string
	err               error
	calls             int
	lastAuthorization string
}

func (auth *libraryAuthStub) Authenticate(_ context.Context, authorization string) (library.PlaybackDevice, error) {
	auth.calls++
	auth.lastAuthorization = authorization
	return library.PlaybackDevice{UserID: auth.userID, InstallationID: auth.installationID, Platform: auth.platform}, auth.err
}

type libraryAPIStub struct {
	MemoriesAPI
	calls map[string]int

	userID         string
	trackID        string
	idempotencyKey string
	favoriteInput  library.ListFavoritesInput
	historyInput   library.ListHistoryInput
	playbackInput  library.RecordPlaybackInput

	device           library.PlaybackDevice
	snapshotFilter   library.PlaybackSnapshotFilter
	snapshotInput    library.SavePlaybackSnapshotInput
	snapshotResponse library.PlaybackSnapshotResponse
	snapshotError    error
}

func (api *libraryAPIStub) ConfirmPlayback(_ context.Context, device library.PlaybackDevice, input library.ConfirmPlaybackInput) (bool, error) {
	api.device = device
	return input.Claim && input.Revision == 3 && input.PauseID == api.snapshotInput.PauseID, nil
}

func (api *libraryAPIStub) GetPlaybackSnapshot(_ context.Context, device library.PlaybackDevice, filter library.PlaybackSnapshotFilter) (library.PlaybackSnapshotResponse, error) {
	api.calls["getPlaybackSnapshot"]++
	api.device = device
	api.snapshotFilter = filter
	return api.snapshotResponse, nil
}

func (api *libraryAPIStub) SavePlaybackSnapshot(_ context.Context, device library.PlaybackDevice, input library.SavePlaybackSnapshotInput) error {
	api.calls["savePlaybackSnapshot"]++
	api.device = device
	api.snapshotInput = input
	return api.snapshotError
}

func (api *libraryAPIStub) ListFavorites(_ context.Context, userID string, input library.ListFavoritesInput) (library.FavoritePageDTO, error) {
	api.calls["listFavorites"]++
	api.userID = userID
	api.favoriteInput = input
	return library.FavoritePageDTO{Items: []library.FavoriteItemDTO{}}, nil
}

func (api *libraryAPIStub) AddFavorite(_ context.Context, userID, trackID string) (library.FavoriteItemDTO, error) {
	api.calls["addFavorite"]++
	api.userID = userID
	api.trackID = trackID
	return library.FavoriteItemDTO{Track: mediadto.TrackSummaryDTO{ID: trackID, Artists: []mediadto.ArtistReferenceDTO{}}}, nil
}

func (api *libraryAPIStub) RemoveFavorite(_ context.Context, userID, trackID string) error {
	api.calls["removeFavorite"]++
	api.userID = userID
	api.trackID = trackID
	return nil
}

func (api *libraryAPIStub) ListHistory(_ context.Context, userID string, input library.ListHistoryInput) (library.HistoryPageDTO, error) {
	api.calls["listHistory"]++
	api.userID = userID
	api.historyInput = input
	return library.HistoryPageDTO{Items: []library.HistoryItemDTO{}}, nil
}

func (api *libraryAPIStub) RecordPlayback(
	_ context.Context,
	userID, trackID, key string,
	input library.RecordPlaybackInput,
) (mutationresult.Result[library.HistoryItemDTO], error) {
	api.calls["recordPlayback"]++
	api.userID = userID
	api.trackID = trackID
	api.idempotencyKey = key
	api.playbackInput = input
	return mutationresult.Result[library.HistoryItemDTO]{
		Body:     library.HistoryItemDTO{Track: mediadto.TrackSummaryDTO{ID: trackID, Artists: []mediadto.ArtistReferenceDTO{}}},
		Replayed: true,
	}, nil
}
