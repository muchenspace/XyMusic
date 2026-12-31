package adminsettingshttp

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/adminsettings"
	"xymusic/server/internal/platform/runtimemetrics"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identitycontract"
	"xymusic/server/internal/shared/runtimeinfo"
	"xymusic/server/internal/transport/httpserver"
)

func TestRoutesExposeSevenSystemSettingsEndpoints(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &settingsAPIStub{}
	identityService := &settingsIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin-1", Role: identitycontract.RoleAdmin}}
	routes, err := NewRoutes(api, identityService)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	routes.Register(engine)
	requests := []struct {
		method, path, body string
	}{
		{http.MethodGet, "/api/v1/admin/settings", ""},
		{http.MethodPatch, "/api/v1/admin/settings", `{"expectedVersion":1,"registration":{"enabled":true}}`},
		{http.MethodPost, "/api/v1/admin/settings/test/database", `{}`},
		{http.MethodPost, "/api/v1/admin/settings/test/storage", `{}`},
		{http.MethodPost, "/api/v1/admin/settings/test/media-tools", `{}`},
		{http.MethodPost, "/api/v1/admin/settings/test/local-library", `{}`},
		{http.MethodGet, "/api/v1/admin/system", ""},
	}
	for _, item := range requests {
		request := httptest.NewRequest(item.method, item.path, bytes.NewBufferString(item.body))
		request.Header.Set("Authorization", "Bearer admin")
		if item.body != "" {
			request.Header.Set("Content-Type", "application/json")
		}
		if item.method == http.MethodPatch {
			request.Header.Set("Idempotency-Key", "settings-key-123")
		}
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != http.StatusOK {
			t.Fatalf("%s %s = %d %s", item.method, item.path, response.Code, response.Body.String())
		}
		if item.method == http.MethodPatch && response.Header().Get("X-Idempotent-Replay") != "true" {
			t.Fatalf("settings replay header = %q", response.Header().Get("X-Idempotent-Replay"))
		}
		if item.method == http.MethodGet && (item.path == "/api/v1/admin/settings" || item.path == "/api/v1/admin/system") && response.Header().Get("Cache-Control") != "no-store" {
			t.Fatalf("%s cache control = %q", item.path, response.Header().Get("Cache-Control"))
		}
	}
	if api.calls != 7 || identityService.calls != 7 || api.actorID != "admin-1" || api.key != "settings-key-123" {
		t.Fatalf("calls/auth/apply = %d/%d/%q/%q", api.calls, identityService.calls, api.actorID, api.key)
	}
}

func TestSettingsMutationRequiresContractAndIdempotencyKey(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &settingsAPIStub{}
	identityService := &settingsIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	routes, _ := NewRoutes(api, identityService)
	engine := gin.New()
	routes.Register(engine)
	for _, body := range []string{
		`{"expectedVersion":0,"registration":{"enabled":true}}`,
		`{"expectedVersion":1}`,
		`{"expectedVersion":1,"http":{"host":"127.0.0.1","port":3000}}`,
	} {
		request := httptest.NewRequest(http.MethodPatch, "/api/v1/admin/settings", strings.NewReader(body))
		request.Header.Set("Authorization", "Bearer admin")
		request.Header.Set("Content-Type", "application/json")
		request.Header.Set("Idempotency-Key", "settings-key-123")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != http.StatusBadRequest {
			t.Fatalf("body %s status=%d response=%s", body, response.Code, response.Body.String())
		}
	}
	request := httptest.NewRequest(http.MethodPatch, "/api/v1/admin/settings", strings.NewReader(`{"expectedVersion":1,"registration":{"enabled":true}}`))
	request.Header.Set("Authorization", "Bearer admin")
	request.Header.Set("Content-Type", "application/json")
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusBadRequest || api.calls != 0 {
		t.Fatalf("missing key status/calls = %d/%d body=%s", response.Code, api.calls, response.Body.String())
	}
	unknown := httptest.NewRequest(
		http.MethodPatch,
		"/api/v1/admin/settings",
		strings.NewReader(`{"expectedVersion":1,"registration":{"enabled":true},"unknown":true}`),
	)
	unknown.Header.Set("Authorization", "Bearer admin")
	unknown.Header.Set("Content-Type", "application/json")
	unknown.Header.Set("Idempotency-Key", "settings-key-unknown")
	unknownResponse := httptest.NewRecorder()
	engine.ServeHTTP(unknownResponse, unknown)
	if unknownResponse.Code != http.StatusBadRequest || api.calls != 0 {
		t.Fatalf("unknown field status/calls = %d/%d body=%s", unknownResponse.Code, api.calls, unknownResponse.Body.String())
	}
}

func TestSettingsMutationAuthenticationPrecedesContractValidation(t *testing.T) {
	gin.SetMode(gin.TestMode)
	identityService := &settingsIdentityStub{err: apperror.Unauthorized(
		apperror.CodeAuthenticationRequired,
		"Authentication is required",
	)}
	routes, err := NewRoutes(&settingsAPIStub{}, identityService)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	routes.Register(engine)

	for _, body := range []string{`{}`, `{`} {
		request := httptest.NewRequest(http.MethodPatch, "/api/v1/admin/settings", strings.NewReader(body))
		request.Header.Set("Content-Type", "application/json")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != http.StatusUnauthorized ||
			response.Header().Get("WWW-Authenticate") != "Bearer" ||
			!strings.Contains(response.Body.String(), `"code":"AUTHENTICATION_REQUIRED"`) {
			t.Fatalf("body %q = %d headers=%v response=%s", body, response.Code, response.Header(), response.Body.String())
		}
	}
	if identityService.calls != 2 {
		t.Fatalf("unauthenticated contracts authenticated %d time(s), want 2", identityService.calls)
	}

	authedIdentity := &settingsIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	authedRoutes, err := NewRoutes(&settingsAPIStub{}, authedIdentity)
	if err != nil {
		t.Fatal(err)
	}
	authedEngine := gin.New()
	authedRoutes.Register(authedEngine)
	for _, body := range []string{`{}`, `{`} {
		request := httptest.NewRequest(http.MethodPatch, "/api/v1/admin/settings", strings.NewReader(body))
		request.Header.Set("Authorization", "Bearer admin")
		request.Header.Set("Content-Type", "application/json")
		response := httptest.NewRecorder()
		authedEngine.ServeHTTP(response, request)
		if response.Code != http.StatusBadRequest || !strings.Contains(response.Body.String(), `"code":"VALIDATION_ERROR"`) {
			t.Fatalf("authenticated body %q = %d response=%s", body, response.Code, response.Body.String())
		}
	}
}

func TestSystemRouteReportsCurrentRequestAndCompletesMetricOnce(t *testing.T) {
	gin.SetMode(gin.TestMode)
	metrics, err := runtimemetrics.New(runtimemetrics.Options{SampleLimit: 32, SampleInterval: time.Hour})
	if err != nil {
		t.Fatal(err)
	}
	defer metrics.Close()
	api := &settingsAPIStub{metrics: metrics}
	routes, err := NewRoutes(
		api,
		&settingsIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}},
	)
	if err != nil {
		t.Fatal(err)
	}
	engine, err := httpserver.New(httpserver.Options{
		Metrics: metrics,
		RegisterRoutes: func(engine *gin.Engine) {
			routes.Register(engine)
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	request := httptest.NewRequest(http.MethodGet, "/api/v1/admin/system", nil)
	request.Header.Set("Authorization", "Bearer admin")
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusOK {
		t.Fatalf("status=%d body=%s", response.Code, response.Body.String())
	}
	var body struct {
		Metrics runtimeinfo.Snapshot `json:"metrics"`
	}
	if err := json.Unmarshal(response.Body.Bytes(), &body); err != nil {
		t.Fatal(err)
	}
	if body.Metrics.Requests.Total != 0 || body.Metrics.Requests.InFlight != 1 {
		t.Fatalf("metrics during system request = %+v", body.Metrics.Requests)
	}
	after := metrics.Snapshot()
	if after.Requests.Total != 1 || after.Requests.InFlight != 0 || after.Requests.Sampled != 1 {
		t.Fatalf("metrics after system request = %+v", after.Requests)
	}
}

type settingsAPIStub struct {
	calls   int
	actorID string
	key     string
	metrics adminsettings.RuntimeMetrics
}

func (stub *settingsAPIStub) Settings() (adminsettings.SettingsDTO, error) {
	stub.calls++
	return adminsettings.SettingsDTO{Version: 1}, nil
}

func (stub *settingsAPIStub) TestDatabase(context.Context, adminsettings.DatabaseInput) (adminsettings.TestResponse, error) {
	stub.calls++
	return adminsettings.TestResponse{OK: true}, nil
}

func (stub *settingsAPIStub) TestStorage(context.Context, adminsettings.StorageInput) (adminsettings.StorageTestResponse, error) {
	stub.calls++
	return adminsettings.StorageTestResponse{OK: true}, nil
}

func (stub *settingsAPIStub) TestMediaTools(context.Context, adminsettings.MediaToolsInput) (adminsettings.TestResponse, error) {
	stub.calls++
	return adminsettings.TestResponse{OK: true}, nil
}

func (stub *settingsAPIStub) TestLocalLibrary(context.Context, *string) (adminsettings.LocalLibraryTestResponse, error) {
	stub.calls++
	return adminsettings.LocalLibraryTestResponse{OK: true}, nil
}

func (stub *settingsAPIStub) ApplyIdempotently(_ context.Context, actorID, key string, _ adminsettings.UpdateInput) (adminsettings.IdempotentSettingsResult, error) {
	stub.calls++
	stub.actorID = actorID
	stub.key = key
	return adminsettings.IdempotentSettingsResult{Status: http.StatusOK, Body: adminsettings.SettingsDTO{Version: 2}, Replayed: true}, nil
}

func (stub *settingsAPIStub) SystemInformation(context.Context) (adminsettings.SystemInformationDTO, error) {
	stub.calls++
	result := adminsettings.SystemInformationDTO{}
	if stub.metrics != nil {
		result.Metrics = stub.metrics.Snapshot()
	}
	return result, nil
}

type settingsIdentityStub struct {
	actor identitycontract.AuthenticatedActor
	err   error
	calls int
}

func (stub *settingsIdentityStub) Authenticate(context.Context, string) (identitycontract.AuthenticatedActor, error) {
	stub.calls++
	return stub.actor, stub.err
}

func (*settingsIdentityStub) Login(context.Context, identitycontract.LoginInput) (identitycontract.AuthSessionDTO, error) {
	return identitycontract.AuthSessionDTO{}, nil
}

func (*settingsIdentityStub) Refresh(context.Context, string, string) (identitycontract.RefreshResult, error) {
	return identitycontract.RefreshResult{}, nil
}

func (*settingsIdentityStub) Logout(context.Context, identitycontract.AuthenticatedActor) error {
	return nil
}

func (*settingsIdentityStub) GetAuthenticatedUser(context.Context, identitycontract.AuthenticatedActor) (identitycontract.CurrentUserDTO, error) {
	return identitycontract.CurrentUserDTO{}, nil
}
