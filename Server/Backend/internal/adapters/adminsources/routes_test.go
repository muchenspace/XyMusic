package adminsourcesadapter

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/shared/idempotencyport"
	"xymusic/server/internal/shared/identitycontract"
	"xymusic/server/internal/transport/adminsources"
	"xymusic/server/internal/transport/sse"
)

func TestRoutesExposeLibrarySourceAPIs(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &sourceAPIStub{calls: make(map[string]int)}
	identityService := &sourceIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: testRootID, Role: identitycontract.RoleAdmin}}
	idempotency := &sourceIdempotencyStub{}
	events := sse.MustNew(sse.Options{})
	defer events.Close()
	routes, err := adminsourceshttp.NewRoutes(api, identityService, idempotency, events)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	routes.Register(engine)

	requests := []struct {
		method string
		path   string
		body   string
		status int
	}{
		{http.MethodGet, "/api/v1/admin/sources/browse?path=ignored&path=music&page=bad&page=2&pageSize=bad&pageSize=1000&unknown=x", "", http.StatusOK},
		{http.MethodGet, "/api/v1/admin/sources?page=bad&page=3&pageSize=bad&pageSize=20", "", http.StatusOK},
		{http.MethodPost, "/api/v1/admin/sources", `{"name":"Music","path":"music","mode":"READ_ONLY","enabled":true,"scanOnStartup":false,"scanIntervalMinutes":5e0,"includePatterns":[],"excludePatterns":[],"ignored":true}`, http.StatusCreated},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID, "", http.StatusOK},
		{http.MethodPatch, "/api/v1/admin/sources/" + testRootID, `{"expectedVersion":1.0,"name":"Updated","ignored":true}`, http.StatusOK},
		{http.MethodDelete, "/api/v1/admin/sources/" + testRootID, `{"expectedVersion":1e0,"ignored":true}`, http.StatusOK},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/files?page=0&page=1&pageSize=25&status=READY&unknown=x", "", http.StatusOK},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/processing", "", http.StatusOK},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/scans?page=1&pageSize=25", "", http.StatusOK},
		{http.MethodPost, "/api/v1/admin/sources/" + testRootID + "/scans", "", http.StatusAccepted},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/scans/" + testRunID, "", http.StatusOK},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/scans/" + testRunID + "/failures?page=2&pageSize=5&cursor=next", "", http.StatusOK},
		{http.MethodPost, "/api/v1/admin/sources/" + testRootID + "/scans/" + testRunID + "/cancel", "", http.StatusAccepted},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/scans/" + testRunID + "/events", "", http.StatusOK},
	}
	for _, item := range requests {
		request := httptest.NewRequest(item.method, item.path, strings.NewReader(item.body))
		request.Header.Set("Authorization", "Bearer admin")
		if item.body != "" {
			request.Header.Set("Content-Type", "application/json")
		}
		if item.method == http.MethodPost || item.method == http.MethodPatch || item.method == http.MethodDelete {
			request.Header.Set("Idempotency-Key", "source-test-key")
		}
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != item.status {
			t.Fatalf("%s %s status=%d body=%s", item.method, item.path, response.Code, response.Body.String())
		}
	}
	for _, name := range []string{
		"browse", "list", "create", "root", "update", "delete", "files", "processing",
		"runs", "enqueue", "cancel", "failures",
	} {
		if api.calls[name] != 1 {
			t.Fatalf("%s calls=%d", name, api.calls[name])
		}
	}
	if api.calls["run"] < 2 {
		t.Fatalf("run calls=%d, want GET and SSE polling", api.calls["run"])
	}
	if identityService.calls != 14 {
		t.Fatalf("identity calls=%d", identityService.calls)
	}
	if idempotency.calls != 5 {
		t.Fatalf("idempotency calls=%d", idempotency.calls)
	}
	if idempotency.payloadHadUnknown {
		t.Fatal("ignored JSON property entered idempotency payload")
	}
	if api.browsePath != "music" || api.browsePage.Page != 2 || api.browsePage.PageSize != 1000 ||
		api.rootPage.Page != 3 || api.rootPage.PageSize != 20 || api.filePage != 1 {
		t.Fatalf("query projection browse=%q/%#v roots=%#v filePage=%d", api.browsePath, api.browsePage, api.rootPage, api.filePage)
	}
}

func TestScanRouteBindsEmptyCleanupConfirmationToIdempotencyPayload(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &sourceAPIStub{calls: make(map[string]int)}
	identityService := &sourceIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: testRootID, Role: identitycontract.RoleAdmin}}
	idempotency := &sourceIdempotencyStub{}
	events := sse.MustNew(sse.Options{})
	defer events.Close()
	routes, err := adminsourceshttp.NewRoutes(api, identityService, idempotency, events)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	routes.Register(engine)
	request := httptest.NewRequest(http.MethodPost, "/api/v1/admin/sources/"+testRootID+"/scans",
		strings.NewReader(`{"confirmEmptyCleanupRunId":"`+testRunID+`"}`))
	request.Header.Set("Authorization", "Bearer admin")
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Idempotency-Key", "confirm-cleanup")
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusAccepted || api.scanInput.ConfirmEmptyCleanupRunID != testRunID {
		t.Fatalf("status=%d body=%s input=%+v", response.Code, response.Body.String(), api.scanInput)
	}
	if !strings.Contains(idempotency.lastPayload, `"confirmEmptyCleanupRunId":"`+testRunID+`"`) {
		t.Fatalf("confirmation missing from idempotency payload: %s", idempotency.lastPayload)
	}
}

func TestRouteValidationPrecedesAuthenticationAndEnforcesBounds(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &sourceAPIStub{calls: make(map[string]int)}
	identityService := &sourceIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: testRootID, Role: identitycontract.RoleAdmin}}
	events := sse.MustNew(sse.Options{})
	defer events.Close()
	routes, _ := adminsourceshttp.NewRoutes(api, identityService, &sourceIdempotencyStub{}, events)
	engine := gin.New()
	routes.Register(engine)

	requests := []struct{ method, path, body string }{
		{http.MethodGet, "/api/v1/admin/sources/browse?path=" + strings.Repeat("a", 4001), ""},
		{http.MethodGet, "/api/v1/admin/sources/browse?page=0", ""},
		{http.MethodGet, "/api/v1/admin/sources?pageSize=1001", ""},
		{http.MethodPost, "/api/v1/admin/sources/" + testRootID + "/scans", `{"confirmEmptyCleanupRunId":null}`},
		{http.MethodPost, "/api/v1/admin/sources/" + testRootID + "/scans", `{"confirmEmptyCleanupRunId":"not-a-uuid"}`},
		{http.MethodGet, "/api/v1/admin/sources/not-a-uuid", ""},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/files?page=0", ""},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/files?status=INVALID", ""},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/scans/invalid/failures", ""},
		{http.MethodGet, "/api/v1/admin/sources/" + testRootID + "/scans/" + testRunID + "/failures?pageSize=1001", ""},
		{http.MethodPost, "/api/v1/admin/sources", `{"name":"Music","path":"music","mode":"BAD","enabled":true,"scanOnStartup":false,"includePatterns":[],"excludePatterns":[]}`},
		{http.MethodPatch, "/api/v1/admin/sources/" + testRootID, `{"expectedVersion":0}`},
		{http.MethodDelete, "/api/v1/admin/sources/" + testRootID, `{"expectedVersion":0}`},
	}
	for _, item := range requests {
		request := httptest.NewRequest(item.method, item.path, strings.NewReader(item.body))
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != http.StatusBadRequest {
			t.Fatalf("%s %s status=%d body=%s", item.method, item.path, response.Code, response.Body.String())
		}
	}
	if identityService.calls != 0 {
		t.Fatalf("identity calls=%d", identityService.calls)
	}
}

type sourceAPIStub struct {
	calls      map[string]int
	browsePath string
	browsePage adminsources.PageQuery
	rootPage   adminsources.PageQuery
	filePage   int
	scanInput  adminsources.EnqueueScanInput
}

func (stub *sourceAPIStub) Browse(_ context.Context, path string, page adminsources.PageQuery) (adminsources.BrowseDTO, error) {
	stub.calls["browse"]++
	stub.browsePath = path
	stub.browsePage = page
	return adminsources.BrowseDTO{Directories: []adminsources.DirectoryDTO{}}, nil
}

func (stub *sourceAPIStub) ListRoots(_ context.Context, page adminsources.PageQuery) (adminsources.RootListDTO, error) {
	stub.calls["list"]++
	stub.rootPage = page
	return adminsources.RootListDTO{Items: []adminsources.RootDTO{}}, nil
}

func (stub *sourceAPIStub) CreateRoot(context.Context, adminsources.CreateRootInput) (adminsources.RootDTO, error) {
	stub.calls["create"]++
	return adminsources.RootDTO{IncludePatterns: []string{}, ExcludePatterns: []string{}}, nil
}

func (stub *sourceAPIStub) Root(context.Context, string) (adminsources.RootDTO, error) {
	stub.calls["root"]++
	return adminsources.RootDTO{IncludePatterns: []string{}, ExcludePatterns: []string{}}, nil
}

func (stub *sourceAPIStub) UpdateRoot(context.Context, string, adminsources.UpdateRootInput) (adminsources.RootDTO, error) {
	stub.calls["update"]++
	return adminsources.RootDTO{IncludePatterns: []string{}, ExcludePatterns: []string{}}, nil
}

func (stub *sourceAPIStub) DeleteRoot(context.Context, string, adminsources.DeleteRootInput) (adminsources.DeletedDTO, error) {
	stub.calls["delete"]++
	return adminsources.DeletedDTO{Deleted: true}, nil
}

func (stub *sourceAPIStub) ListFiles(_ context.Context, _ string, query adminsources.FileQuery) (adminsources.SourceFilePageDTO, error) {
	stub.calls["files"]++
	stub.filePage = query.Page
	return adminsources.SourceFilePageDTO{Items: []adminsources.SourceFileDTO{}}, nil
}

func (stub *sourceAPIStub) ProcessingSummary(context.Context, string) (adminsources.ProcessingSummaryDTO, error) {
	stub.calls["processing"]++
	return adminsources.ProcessingSummaryDTO{Jobs: []adminsources.ProcessingJobDTO{}}, nil
}

func (stub *sourceAPIStub) ListRuns(context.Context, string, adminsources.PageQuery) (adminsources.ScanRunPageDTO, error) {
	stub.calls["runs"]++
	return adminsources.ScanRunPageDTO{Items: []adminsources.ScanRunDTO{}}, nil
}

func (stub *sourceAPIStub) EnqueueScan(_ context.Context, _, _ string, input adminsources.EnqueueScanInput) (adminsources.ScanRunDTO, error) {
	stub.scanInput = input
	stub.calls["enqueue"]++
	return adminsources.ScanRunDTO{ID: testRunID, RootID: testRootID, Status: adminsources.ScanStatusPending}, nil
}

func (stub *sourceAPIStub) ScanRun(context.Context, string, string) (adminsources.ScanRunDTO, error) {
	stub.calls["run"]++
	return adminsources.ScanRunDTO{ID: testRunID, RootID: testRootID, Status: adminsources.ScanStatusCompleted}, nil
}

func (stub *sourceAPIStub) ListScanFailures(_ context.Context, rootID, runID string, query adminsources.PageQuery) (adminsources.ScanFileFailurePageDTO, error) {
	if rootID != testRootID || runID != testRunID || query.Page != 2 || query.PageSize != 5 || query.Cursor != "next" {
		return adminsources.ScanFileFailurePageDTO{}, errors.New("wrong failure page")
	}
	stub.calls["failures"]++
	return adminsources.ScanFileFailurePageDTO{Items: []adminsources.ScanFileFailureDTO{}}, nil
}

func (stub *sourceAPIStub) CancelScan(context.Context, string, string) (adminsources.CancelledDTO, error) {
	stub.calls["cancel"]++
	return adminsources.CancelledDTO{Cancelled: true}, nil
}

type sourceIdentityStub struct {
	actor identitycontract.AuthenticatedActor
	err   error
	calls int
}

func (stub *sourceIdentityStub) Authenticate(context.Context, string) (identitycontract.AuthenticatedActor, error) {
	stub.calls++
	return stub.actor, stub.err
}

func (*sourceIdentityStub) Login(context.Context, identitycontract.LoginInput) (identitycontract.AuthSessionDTO, error) {
	return identitycontract.AuthSessionDTO{}, errors.New("unexpected Login call")
}

func (*sourceIdentityStub) Refresh(context.Context, string, string) (identitycontract.RefreshResult, error) {
	return identitycontract.RefreshResult{}, errors.New("unexpected Refresh call")
}

func (*sourceIdentityStub) Logout(context.Context, identitycontract.AuthenticatedActor) error {
	return errors.New("unexpected Logout call")
}

func (*sourceIdentityStub) GetAuthenticatedUser(context.Context, identitycontract.AuthenticatedActor) (identitycontract.CurrentUserDTO, error) {
	return identitycontract.CurrentUserDTO{}, errors.New("unexpected GetAuthenticatedUser call")
}

type sourceIdempotencyStub struct {
	calls             int
	payloadHadUnknown bool
	lastPayload       string
}

func (stub *sourceIdempotencyStub) Execute(
	_ context.Context,
	input idempotencyport.Input,
	operation func() (idempotencyport.Response, error),
) (idempotencyport.Result, error) {
	stub.calls++
	encoded, _ := json.Marshal(input.Payload)
	stub.lastPayload = string(encoded)
	stub.payloadHadUnknown = stub.payloadHadUnknown || strings.Contains(stub.lastPayload, "ignored")
	response, err := operation()
	return idempotencyport.Result{Status: response.Status, Body: response.Body}, err
}

const (
	testRootID = "00000000-0000-4000-8000-000000000001"
	testRunID  = "00000000-0000-4000-8000-000000000002"
)
