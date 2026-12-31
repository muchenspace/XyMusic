package adminmetadatahttp

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"reflect"
	"testing"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/adminmetadata"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/idempotencyport"
	"xymusic/server/internal/shared/identitycontract"
	"xymusic/server/internal/shared/requestdto"
	"xymusic/server/internal/transport/httpserver"
)

func TestRoutesExposeEightMetadataEndpoints(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &metadataAPIStub{calls: make(map[string]int)}
	identityService := &metadataIdentityStub{actor: identitycontract.AuthenticatedActor{
		UserID: "admin-1", Role: identitycontract.RoleAdmin,
	}}
	idempotency := &metadataIdempotencyStub{replayed: true}
	routes, err := NewRoutes(api, identityService, idempotency)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	engine.Use(httpserver.TraceIDMiddleware(func() string { return "trace-metadata-123" }))
	routes.Register(engine)
	trackID := "00000000-0000-0000-0000-000000000001"
	jobID := "00000000-0000-0000-0000-000000000002"
	requests := []struct {
		method, path, body string
		status             int
		mutation           bool
	}{
		{http.MethodGet, "/api/v1/admin/tracks/" + trackID + "/metadata", "", http.StatusOK, false},
		{http.MethodPatch, "/api/v1/admin/tracks/" + trackID + "/metadata", `{"expectedVersion":1,"patch":{"title":"New title"},"reason":"edit"}`, http.StatusOK, true},
		{http.MethodPost, "/api/v1/admin/metadata/batch", `{"items":[{"trackId":"` + trackID + `","expectedVersion":2}],"patch":{"genres":["Rock"]},"reason":"batch"}`, http.StatusOK, true},
		{http.MethodPost, "/api/v1/admin/tracks/" + trackID + "/metadata/writeback", `{"expectedVersion":3,"reason":"write"}`, http.StatusAccepted, true},
		{http.MethodGet, "/api/v1/admin/metadata/writeback-jobs?page=1&pageSize=1000&status=FAILED&trackId=" + trackID, "", http.StatusOK, false},
		{http.MethodGet, "/api/v1/admin/metadata/writeback-jobs/" + jobID, "", http.StatusOK, false},
		{http.MethodPost, "/api/v1/admin/metadata/writeback-jobs/" + jobID + "/retry", `{"expectedVersion":2,"reason":"retry"}`, http.StatusAccepted, true},
		{http.MethodPost, "/api/v1/admin/metadata/writeback-jobs/" + jobID + "/cancel", `{"expectedVersion":3,"reason":"cancel"}`, http.StatusAccepted, true},
	}
	for _, item := range requests {
		request := httptest.NewRequest(item.method, item.path, bytes.NewBufferString(item.body))
		request.Header.Set("Authorization", "Bearer admin")
		if item.body != "" {
			request.Header.Set("Content-Type", "application/json")
		}
		if item.mutation {
			request.Header.Set("Idempotency-Key", "metadata-key-123")
		}
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != item.status {
			t.Fatalf("%s %s status=%d body=%s", item.method, item.path, response.Code, response.Body.String())
		}
		if response.Header().Get("X-Trace-Id") != "trace-metadata-123" {
			t.Fatalf("%s trace=%q", item.path, response.Header().Get("X-Trace-Id"))
		}
		if item.mutation && response.Header().Get("X-Idempotent-Replay") != "true" {
			t.Fatalf("%s replay=%q", item.path, response.Header().Get("X-Idempotent-Replay"))
		}
	}
	for _, name := range []string{
		"metadata", "update", "batch",
		"enqueue", "writebacks", "writeback", "retry", "cancel",
	} {
		if api.calls[name] != 1 {
			t.Fatalf("%s calls=%d all=%v", name, api.calls[name], api.calls)
		}
	}
	if identityService.calls != 8 {
		t.Fatalf("identity calls=%d", identityService.calls)
	}
	wantScopes := []string{
		"admin.track.metadata.update:" + trackID,
		"admin.track.metadata.batch",
		"admin.track.metadata.writeback:" + trackID,
		"admin.track.metadata.writeback.retry:" + jobID,
		"admin.track.metadata.writeback.cancel:" + jobID,
	}
	if !reflect.DeepEqual(idempotency.scopes, wantScopes) {
		t.Fatalf("scopes=%v", idempotency.scopes)
	}
	if api.writebackFilter.PageSize != 1000 || api.writebackFilter.Status != adminmetadata.WritebackFailed || api.writebackFilter.TrackID != trackID {
		t.Fatalf("writeback query=%+v", api.writebackFilter)
	}
}

func TestRoutesStripUnknownJSONFieldsBeforeIdempotency(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &metadataAPIStub{calls: make(map[string]int)}
	identityService := &metadataIdentityStub{actor: identitycontract.AuthenticatedActor{
		UserID: "admin-1", Role: identitycontract.RoleAdmin,
	}}
	idempotency := &metadataIdempotencyStub{}
	routes, _ := NewRoutes(api, identityService, idempotency)
	engine := gin.New()
	routes.Register(engine)
	trackID := "00000000-0000-0000-0000-000000000001"
	body := `{
		"expectedVersion":1,
		"patch":{
			"credits":[{"name":"Artist","role":"PRIMARY","nestedUnknown":true}],
			"lyrics":{"content":"text","format":"PLAIN","language":"en","timing":"LINE", "offsetTenths": 0,"lyricUnknown":true},
			"patchUnknown":"discard"
		},
		"reason":"edit",
		"topUnknown":{"secret":"discard"}
	}`
	request := httptest.NewRequest(
		http.MethodPatch, "/api/v1/admin/tracks/"+trackID+"/metadata", bytes.NewBufferString(body),
	)
	request.Header.Set("Authorization", "Bearer admin")
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Idempotency-Key", "metadata-unknown-1")
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusOK {
		t.Fatalf("status=%d body=%s", response.Code, response.Body.String())
	}
	if len(idempotency.payloads) != 1 {
		t.Fatalf("payloads=%v", idempotency.payloads)
	}
	encoded, err := json.Marshal(idempotency.payloads[0])
	if err != nil {
		t.Fatal(err)
	}
	for _, unknown := range []string{"topUnknown", "patchUnknown", "nestedUnknown", "lyricUnknown", "secret"} {
		if bytes.Contains(encoded, []byte(unknown)) {
			t.Fatalf("unknown %q leaked into idempotency payload: %s", unknown, encoded)
		}
	}
	if _, found := api.updateInput.Patch["patchUnknown"]; found {
		t.Fatalf("unknown patch reached service: %#v", api.updateInput.Patch)
	}
	lyrics, ok := api.updateInput.Patch["lyrics"].(map[string]any)
	if !ok || lyrics["timing"] != "LINE" {
		t.Fatalf("lyrics timing=%#v", api.updateInput.Patch["lyrics"])
	}
}

func TestRoutesPreserveWordLyricTimingInMetadataPatch(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &metadataAPIStub{calls: make(map[string]int)}
	identityService := &metadataIdentityStub{actor: identitycontract.AuthenticatedActor{
		UserID: "admin-1", Role: identitycontract.RoleAdmin,
	}}
	routes, _ := NewRoutes(api, identityService, &metadataIdempotencyStub{})
	engine := gin.New()
	routes.Register(engine)
	trackID := "00000000-0000-0000-0000-000000000001"
	body := `{"expectedVersion":1,"patch":{"lyrics":{"content":"[00:01.00]<00:01.00>word","format":"LRC","language":"und","timing":"WORD", "offsetTenths": -99999}},"reason":"edit lyrics"}`
	request := httptest.NewRequest(
		http.MethodPatch, "/api/v1/admin/tracks/"+trackID+"/metadata", bytes.NewBufferString(body),
	)
	request.Header.Set("Authorization", "Bearer admin")
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Idempotency-Key", "metadata-lyrics-timing-1")
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusOK {
		t.Fatalf("status=%d body=%s", response.Code, response.Body.String())
	}
	lyrics, ok := api.updateInput.Patch["lyrics"].(map[string]any)
	if !ok || lyrics["timing"] != "WORD" || lyrics["offsetTenths"] != int64(-99999) {
		t.Fatalf("lyrics patch=%#v", api.updateInput.Patch["lyrics"])
	}
}

func TestRoutesRejectNonCanonicalLyricTimingBeforeAPI(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &metadataAPIStub{calls: make(map[string]int)}
	identityService := &metadataIdentityStub{actor: identitycontract.AuthenticatedActor{
		UserID: "admin-1", Role: identitycontract.RoleAdmin,
	}}
	routes, _ := NewRoutes(api, identityService, &metadataIdempotencyStub{})
	engine := gin.New()
	routes.Register(engine)
	trackID := "00000000-0000-0000-0000-000000000001"
	for _, timing := range []string{"word", " WORD "} {
		body := fmt.Sprintf(`{"expectedVersion":1,"patch":{"lyrics":{"content":"[00:01.00]<00:01.00>word","format":"LRC","language":"und","timing":%q,"offsetTenths":0}},"reason":"edit lyrics"}`, timing)
		request := httptest.NewRequest(
			http.MethodPatch, "/api/v1/admin/tracks/"+trackID+"/metadata", bytes.NewBufferString(body),
		)
		request.Header.Set("Authorization", "Bearer admin")
		request.Header.Set("Content-Type", "application/json")
		request.Header.Set("Idempotency-Key", "metadata-lyrics-timing-invalid")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != http.StatusBadRequest {
			t.Fatalf("timing %q status=%d body=%s", timing, response.Code, response.Body.String())
		}
	}
	if api.calls["update"] != 0 {
		t.Fatalf("non-canonical timing reached API %d times", api.calls["update"])
	}
}

func TestRoutesRejectInvalidContractsBeforeAuthentication(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &metadataAPIStub{calls: make(map[string]int)}
	identityService := &metadataIdentityStub{actor: identitycontract.AuthenticatedActor{
		UserID: "admin-1", Role: identitycontract.RoleAdmin,
	}}
	routes, _ := NewRoutes(api, identityService, &metadataIdempotencyStub{})
	engine := gin.New()
	routes.Register(engine)
	trackID := "00000000-0000-0000-0000-000000000001"
	invalid := []struct{ method, path, body string }{
		{http.MethodPatch, "/api/v1/admin/tracks/not-a-uuid/metadata", `{"expectedVersion":1,"patch":{"title":"x"},"reason":"x"}`},
		{http.MethodPatch, "/api/v1/admin/tracks/" + trackID + "/metadata", `{"expectedVersion":0,"patch":{"title":"x"},"reason":"x"}`},
		{http.MethodPatch, "/api/v1/admin/tracks/" + trackID + "/metadata", `{"expectedVersion":1,"patch":{"title":1},"reason":"x"}`},
		{http.MethodPatch, "/api/v1/admin/tracks/" + trackID + "/metadata", `{"expectedVersion":1,"patch":{"lyrics":{"content":"text","format":"PLAIN","language":"und"}},"reason":"x"}`},
		{http.MethodPost, "/api/v1/admin/metadata/batch", `{"items":[],"patch":{"title":"x"},"reason":"x"}`},
	}
	for _, item := range invalid {
		request := httptest.NewRequest(item.method, item.path, bytes.NewBufferString(item.body))
		if item.body != "" {
			request.Header.Set("Content-Type", "application/json")
		}
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != http.StatusBadRequest {
			t.Fatalf("%s status=%d body=%s", item.path, response.Code, response.Body.String())
		}
	}
	if identityService.calls != 0 {
		t.Fatalf("invalid requests authenticated %d times", identityService.calls)
	}
}

func TestRoutesIgnoreUnknownQueryAndUseLastDuplicateValue(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &metadataAPIStub{calls: make(map[string]int)}
	identityService := &metadataIdentityStub{actor: identitycontract.AuthenticatedActor{
		UserID: "admin-1", Role: identitycontract.RoleAdmin,
	}}
	routes, _ := NewRoutes(api, identityService, &metadataIdempotencyStub{})
	engine := gin.New()
	routes.Register(engine)
	trackID := "00000000-0000-0000-0000-000000000001"
	requests := []string{
		"/api/v1/admin/metadata/writeback-jobs?status=PENDING&status=FAILED&trackId=bad&trackId=" + trackID + "&unknown=true",
	}
	for _, path := range requests {
		request := httptest.NewRequest(http.MethodGet, path, nil)
		request.Header.Set("Authorization", "Bearer admin")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != http.StatusOK {
			t.Fatalf("%s status=%d body=%s", path, response.Code, response.Body.String())
		}
	}
	if api.writebackFilter.Status != adminmetadata.WritebackFailed || api.writebackFilter.TrackID != trackID {
		t.Fatalf("writeback query=%+v", api.writebackFilter)
	}
}

func TestMutationAuthenticatesBeforeIdempotencyKeyValidation(t *testing.T) {
	gin.SetMode(gin.TestMode)
	api := &metadataAPIStub{calls: make(map[string]int)}
	identityService := &metadataIdentityStub{err: apperror.Unauthorized(
		apperror.CodeAuthenticationRequired, "Authentication is required",
	)}
	idempotency := &metadataIdempotencyStub{}
	routes, _ := NewRoutes(api, identityService, idempotency)
	engine := gin.New()
	routes.Register(engine)
	trackID := "00000000-0000-0000-0000-000000000001"
	body := `{"expectedVersion":1,"patch":{"title":"x"},"reason":"x"}`
	request := httptest.NewRequest(
		http.MethodPatch, "/api/v1/admin/tracks/"+trackID+"/metadata", bytes.NewBufferString(body),
	)
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusUnauthorized || len(idempotency.scopes) != 0 {
		t.Fatalf("status/scopes=%d/%v body=%s", response.Code, idempotency.scopes, response.Body.String())
	}
}

type metadataAPIStub struct {
	calls           map[string]int
	updateInput     adminmetadata.MetadataMutationInput
	writebackFilter adminmetadata.WritebackListInput
}

func (stub *metadataAPIStub) Metadata(context.Context, string) (adminmetadata.MetadataDTO, error) {
	stub.calls["metadata"]++
	return adminmetadata.MetadataDTO{}, nil
}

func (stub *metadataAPIStub) Update(_ context.Context, _, _ string, input adminmetadata.MetadataMutationInput) (adminmetadata.MetadataDTO, error) {
	stub.calls["update"]++
	stub.updateInput = input
	return adminmetadata.MetadataDTO{}, nil
}

func (stub *metadataAPIStub) BatchUpdate(context.Context, string, adminmetadata.BatchMetadataMutationInput) (adminmetadata.BatchUpdateDTO, error) {
	stub.calls["batch"]++
	return adminmetadata.BatchUpdateDTO{Items: []adminmetadata.BatchUpdateItemDTO{}}, nil
}

func (stub *metadataAPIStub) EnqueueWriteback(context.Context, string, string, adminmetadata.VersionReasonInput) (adminmetadata.WritebackJobDTO, error) {
	stub.calls["enqueue"]++
	return adminmetadata.WritebackJobDTO{}, nil
}

func (stub *metadataAPIStub) ListWritebacks(_ context.Context, input adminmetadata.WritebackListInput) (adminmetadata.WritebackJobPageDTO, error) {
	stub.calls["writebacks"]++
	stub.writebackFilter = input
	return adminmetadata.WritebackJobPageDTO{Items: []adminmetadata.WritebackJobDTO{}}, nil
}

func (stub *metadataAPIStub) WritebackJob(context.Context, string) (adminmetadata.WritebackJobDTO, error) {
	stub.calls["writeback"]++
	return adminmetadata.WritebackJobDTO{}, nil
}

func (stub *metadataAPIStub) RetryWriteback(context.Context, string, string, adminmetadata.VersionReasonInput) (adminmetadata.WritebackJobDTO, error) {
	stub.calls["retry"]++
	return adminmetadata.WritebackJobDTO{}, nil
}

func (stub *metadataAPIStub) CancelWriteback(context.Context, string, requestdto.VersionInput) (adminmetadata.WritebackJobDTO, error) {
	stub.calls["cancel"]++
	return adminmetadata.WritebackJobDTO{}, nil
}

type metadataIdentityStub struct {
	actor identitycontract.AuthenticatedActor
	err   error
	calls int
}

func (stub *metadataIdentityStub) Authenticate(context.Context, string) (identitycontract.AuthenticatedActor, error) {
	stub.calls++
	return stub.actor, stub.err
}

func (*metadataIdentityStub) Login(context.Context, identitycontract.LoginInput) (identitycontract.AuthSessionDTO, error) {
	return identitycontract.AuthSessionDTO{}, errors.New("unexpected Login call")
}

func (*metadataIdentityStub) Refresh(context.Context, string, string) (identitycontract.RefreshResult, error) {
	return identitycontract.RefreshResult{}, errors.New("unexpected Refresh call")
}

func (*metadataIdentityStub) Logout(context.Context, identitycontract.AuthenticatedActor) error {
	return errors.New("unexpected Logout call")
}

func (*metadataIdentityStub) GetAuthenticatedUser(context.Context, identitycontract.AuthenticatedActor) (identitycontract.CurrentUserDTO, error) {
	return identitycontract.CurrentUserDTO{}, errors.New("unexpected GetAuthenticatedUser call")
}

type metadataIdempotencyStub struct {
	scopes   []string
	payloads []any
	replayed bool
}

func (stub *metadataIdempotencyStub) Execute(
	_ context.Context,
	input idempotencyport.Input,
	operation func() (idempotencyport.Response, error),
) (idempotencyport.Result, error) {
	stub.scopes = append(stub.scopes, input.Scope)
	stub.payloads = append(stub.payloads, input.Payload)
	result, err := operation()
	return idempotencyport.Result{
		Status: result.Status, Body: result.Body, Replayed: stub.replayed,
	}, err
}
