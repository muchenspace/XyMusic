package admintagscrapinghttp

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
	"time"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/admintagscraping"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/idempotencyport"
	"xymusic/server/internal/shared/identitycontract"
	metatags "xymusic/server/internal/shared/metadata"
	"xymusic/server/internal/transport/httpserver"
)

func TestRoutesExposeAllFourteenTagScrapingAPIs(t *testing.T) {
	gin.SetMode(gin.TestMode)
	scraping := &scrapingAPIStub{}
	batches := &batchAPIStub{}
	artistBatches := &artistArtworkBatchAPIStub{}
	identityService := &scrapingIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	idempotency := &scrapingIdempotencyStub{replayed: true}
	routes, err := NewRoutes(scraping, batches, artistBatches, identityService, idempotency)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	engine.Use(httpserver.TraceIDMiddleware(func() string { return "trace-scrape-123" }))
	routes.Register(engine)
	id := "00000000-0000-0000-0000-000000000001"
	candidate := `{"id":"song","name":"Song","artist":"Artist","artistId":"artist","album":"Album","albumId":"album","albumImg":"https://y.qq.com/cover.jpg","year":"2020","track":"1","disc":"1","genre":"Rock","source":"qmusic"}`
	artistCandidate := `{"source":"qmusic","id":"artist","name":"Artist","imageUrl":"https://y.qq.com/music/photo_new/T001R500x500M000artist.jpg","aliases":[],"score":2}`
	fields := `{"title":true,"artist":true,"album":true,"year":true,"genre":true,"lyrics":true,"cover":true,"overwrite":false}`
	requests := []struct {
		method, path, body string
		status             int
		idempotent         bool
	}{
		{http.MethodPost, "/api/v1/admin/tag-scraping/search", `{"source":"smart","title":"Song","artist":"Artist","verbatim":true}`, http.StatusOK, false},
		{http.MethodPost, "/api/v1/admin/tag-scraping/candidates/details", `{"candidate":` + candidate + `,"verbatim":true}`, http.StatusOK, false},
		{http.MethodPost, "/api/v1/admin/tag-scraping/artists/search", `{"source":"smart","query":"Artist"}`, http.StatusOK, false},
		{http.MethodPost, "/api/v1/admin/tag-scraping/artists/" + id + "/apply", `{"expectedVersion":1,"candidate":` + artistCandidate + `,"overwrite":false,"reason":"operator apply"}`, http.StatusOK, true},
		{http.MethodPost, "/api/v1/admin/tag-scraping/artists/batches", `{"items":[{"artistId":"` + id + `","expectedVersion":1}],"options":{"sources":["qmusic"],"overwrite":false,"reason":"batch avatar"}}`, http.StatusAccepted, true},
		{http.MethodGet, "/api/v1/admin/tag-scraping/artists/batches/" + id + "?updatedAfter=2026-07-16T01%3A02%3A03Z", "", http.StatusOK, false},
		{http.MethodPost, "/api/v1/admin/tag-scraping/artists/batches/" + id + "/cancel", "", http.StatusAccepted, true},
		{http.MethodPost, "/api/v1/admin/tag-scraping/artists/batches/" + id + "/retry", "", http.StatusAccepted, true},
		{http.MethodPost, "/api/v1/admin/tag-scraping/tracks/" + id + "/apply", `{"expectedVersion":1,"candidate":` + candidate + `,"verbatim":true,"fields":` + fields + `,"writeBack":false,"reason":"operator apply"}`, http.StatusOK, true},
		{http.MethodGet, "/api/v1/admin/tag-scraping/artwork?url=https%3A%2F%2Fy.qq.com%2Fcover.jpg", "", http.StatusOK, false},
		{http.MethodPost, "/api/v1/admin/tag-scraping/batches", `{"items":[{"trackId":"` + id + `","expectedVersion":1}],"options":{"sources":["qmusic"],"verbatim":true,"matchMode":"strict","missingFields":["lyrics"],"fields":` + fields + `,"writeBack":false,"reason":"batch apply"}}`, http.StatusAccepted, true},
		{http.MethodGet, "/api/v1/admin/tag-scraping/batches/" + id + "?updatedAfter=2026-07-16T01%3A02%3A03Z", "", http.StatusOK, false},
		{http.MethodPost, "/api/v1/admin/tag-scraping/batches/" + id + "/cancel", "", http.StatusAccepted, true},
		{http.MethodPost, "/api/v1/admin/tag-scraping/batches/" + id + "/retry", "", http.StatusAccepted, true},
	}
	for _, item := range requests {
		request := httptest.NewRequest(item.method, item.path, bytes.NewBufferString(item.body))
		request.Header.Set("Authorization", "Bearer admin")
		if item.body != "" {
			request.Header.Set("Content-Type", "application/json")
		}
		if item.idempotent {
			request.Header.Set("Idempotency-Key", "request-key-123")
		}
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != item.status {
			t.Fatalf("%s %s status=%d body=%s", item.method, item.path, response.Code, response.Body.String())
		}
		if response.Header().Get("X-Trace-Id") != "trace-scrape-123" {
			t.Fatalf("trace header = %q", response.Header().Get("X-Trace-Id"))
		}
		if item.idempotent && response.Header().Get("X-Idempotent-Replay") != "true" {
			t.Fatalf("%s replay=%q", item.path, response.Header().Get("X-Idempotent-Replay"))
		}
		if item.path == "/api/v1/admin/tag-scraping/candidates/details" {
			var details admintagscraping.CandidateDetailsDTO
			decodeJSON(t, response.Body.Bytes(), &details)
			if details.Candidate.ID != "song" || details.Lyrics == nil || details.Lyrics.Format != "LRC" {
				t.Fatalf("candidate details=%#v", details)
			}
		}
	}
	if scraping.searchCalls != 1 || scraping.candidateDetailsCalls != 1 || scraping.artistSearchCalls != 1 ||
		scraping.applyCalls != 1 || scraping.artistApplyCalls != 1 || scraping.artworkCalls != 1 {
		t.Fatalf("scraping calls=%d/%d/%d/%d/%d/%d", scraping.searchCalls, scraping.candidateDetailsCalls,
			scraping.artistSearchCalls, scraping.applyCalls, scraping.artistApplyCalls, scraping.artworkCalls)
	}
	if !scraping.candidateDetailsVerbatim || !scraping.applyVerbatim || !batches.createVerbatim {
		t.Fatalf("verbatim parameters were not forwarded: details=%t apply=%t batch=%t", scraping.candidateDetailsVerbatim, scraping.applyVerbatim, batches.createVerbatim)
	}
	if batches.createCalls != 1 || batches.jobCalls != 1 || batches.cancelCalls != 1 || batches.retryCalls != 1 {
		t.Fatalf("batch calls=%d/%d/%d/%d", batches.createCalls, batches.jobCalls, batches.cancelCalls, batches.retryCalls)
	}
	if artistBatches.createCalls != 1 || artistBatches.jobCalls != 1 ||
		artistBatches.cancelCalls != 1 || artistBatches.retryCalls != 1 {
		t.Fatalf("artist batch calls=%d/%d/%d/%d", artistBatches.createCalls,
			artistBatches.jobCalls, artistBatches.cancelCalls, artistBatches.retryCalls)
	}
	expectedScopes := []string{
		"admin.tag-scraping.artist-artwork.apply:" + id,
		"admin.tag-scraping.artist-artwork.batch.create",
		"admin.tag-scraping.artist-artwork.batch.cancel:" + id,
		"admin.tag-scraping.artist-artwork.batch.retry:" + id,
		"admin.tag-scraping.apply:" + id,
		"admin.tag-scraping.batch.create",
		"admin.tag-scraping.batch.cancel:" + id,
		"admin.tag-scraping.batch.retry:" + id,
	}
	if !reflect.DeepEqual(idempotency.scopes, expectedScopes) {
		t.Fatalf("idempotency scopes=%#v", idempotency.scopes)
	}
	if identityService.calls != 14 {
		t.Fatalf("authentication calls=%d", identityService.calls)
	}
	if response := scraping.artworkResponse; string(response.Bytes) != "JPEG" {
		t.Fatalf("artwork response=%#v", response)
	}
	if batches.updatedAfter == nil || !batches.updatedAfter.Equal(time.Date(2026, 7, 16, 1, 2, 3, 0, time.UTC)) {
		t.Fatalf("updatedAfter=%v", batches.updatedAfter)
	}
	if artistBatches.updatedAfter == nil || !artistBatches.updatedAfter.Equal(time.Date(2026, 7, 16, 1, 2, 3, 0, time.UTC)) {
		t.Fatalf("artist updatedAfter=%v", artistBatches.updatedAfter)
	}
}

func TestCreateBatchRouteAcceptsLargeBatchesWithoutQuantityLimit(t *testing.T) {
	gin.SetMode(gin.TestMode)
	batches := &batchAPIStub{}
	identityService := &scrapingIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	idempotency := &scrapingIdempotencyStub{}
	routes, err := NewRoutes(&scrapingAPIStub{}, batches, &artistArtworkBatchAPIStub{}, identityService, idempotency)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	routes.Register(engine)
	items := make([]admintagscraping.BatchItemInput, 50_001)
	for index := range items {
		items[index] = admintagscraping.BatchItemInput{
			TrackID:         fmt.Sprintf("00000000-0000-4000-8000-%012d", index+1),
			ExpectedVersion: 1,
		}
	}
	input := admintagscraping.CreateBatchInput{
		Items: items,
		Options: admintagscraping.BatchOptions{
			Sources: []admintagscraping.Source{admintagscraping.SourceQMusic}, MatchMode: admintagscraping.MatchStrict, MissingFields: []admintagscraping.MissingField{},
			Fields: admintagscraping.ApplyFields{Title: true}, Reason: "large batch route contract",
		},
	}
	body, err := json.Marshal(input)
	if err != nil {
		t.Fatal(err)
	}
	request := httptest.NewRequest(http.MethodPost, "/api/v1/admin/tag-scraping/batches", bytes.NewReader(body))
	request.Header.Set("Authorization", "Bearer admin")
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Idempotency-Key", "large-batch-key")
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusAccepted {
		t.Fatalf("status=%d body=%s", response.Code, response.Body.String())
	}
	if batches.createCalls != 1 || len(idempotency.payloads) != 1 {
		t.Fatalf("batch/idempotency calls=%d/%d", batches.createCalls, len(idempotency.payloads))
	}
	created, ok := idempotency.payloads[0].(admintagscraping.CreateBatchInput)
	if !ok || len(created.Items) != len(items) {
		t.Fatalf("created payload=%#v", idempotency.payloads[0])
	}
}

func TestRouteContractsRejectMalformedBodiesAfterAuthentication(t *testing.T) {
	gin.SetMode(gin.TestMode)
	identityService := &scrapingIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	routes, _ := NewRoutes(&scrapingAPIStub{}, &batchAPIStub{}, &artistArtworkBatchAPIStub{}, identityService, &scrapingIdempotencyStub{})
	engine := gin.New()
	routes.Register(engine)
	id := "00000000-0000-0000-0000-000000000001"
	invalid := []struct {
		method, path, body string
	}{
		{http.MethodPost, "/api/v1/admin/tag-scraping/search", `{"source":"invalid","title":"Song"}`},
		{http.MethodPost, "/api/v1/admin/tag-scraping/candidates/details", `{"candidate":{}}`},
		{http.MethodPost, "/api/v1/admin/tag-scraping/artists/search", `{"source":"kugou","query":"Artist"}`},
		{http.MethodPost, "/api/v1/admin/tag-scraping/artists/" + id + "/apply", `{"expectedVersion":1,"candidate":{},"overwrite":false,"reason":"ok"}`},
		{http.MethodPost, "/api/v1/admin/tag-scraping/tracks/" + id + "/apply", `{"expectedVersion":1,"candidate":{},"fields":{},"reason":"ok"}`},
		{http.MethodGet, "/api/v1/admin/tag-scraping/artwork?url=short", ""},
		{http.MethodPost, "/api/v1/admin/tag-scraping/batches", `{"items":[],"options":{}}`},
		{http.MethodGet, "/api/v1/admin/tag-scraping/batches/" + id + "?updatedAfter=invalid", ""},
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
	if identityService.calls != len(invalid) {
		t.Fatalf("invalid requests authenticated %d times, want %d", identityService.calls, len(invalid))
	}
}

func TestReadOnlyContractProbesReturnValidationDetailAfterAuthentication(t *testing.T) {
	gin.SetMode(gin.TestMode)
	id := "00000000-0000-4000-8000-000000000001"
	tests := []struct {
		name, method, path, body string
	}{
		{"search", http.MethodPost, "/api/v1/admin/tag-scraping/search", `{}`},
		{"candidate details", http.MethodPost, "/api/v1/admin/tag-scraping/candidates/details", `{}`},
		{"artist search", http.MethodPost, "/api/v1/admin/tag-scraping/artists/search", `{}`},
		{"artist apply", http.MethodPost, "/api/v1/admin/tag-scraping/artists/" + id + "/apply", `{}`},
		{"apply", http.MethodPost, "/api/v1/admin/tag-scraping/tracks/" + id + "/apply", `{}`},
		{"artwork", http.MethodGet, "/api/v1/admin/tag-scraping/artwork", ""},
		{"create batch", http.MethodPost, "/api/v1/admin/tag-scraping/batches", `{}`},
	}
	for _, item := range tests {
		t.Run(item.name, func(t *testing.T) {
			scraping := &scrapingAPIStub{}
			batches := &batchAPIStub{}
			identityService := &scrapingIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
			idempotency := &scrapingIdempotencyStub{}
			routes, _ := NewRoutes(scraping, batches, &artistArtworkBatchAPIStub{}, identityService, idempotency)
			engine := gin.New()
			routes.Register(engine)
			request := httptest.NewRequest(item.method, item.path, bytes.NewBufferString(item.body))
			request.Header.Set("Authorization", "Bearer admin")
			if item.body != "" {
				request.Header.Set("Content-Type", "application/json")
			}
			response := httptest.NewRecorder()
			engine.ServeHTTP(response, request)
			assertTagScrapingProblem(t, response, http.StatusBadRequest, string(apperror.CodeValidationError), "请求参数不符合接口要求")
			if identityService.calls != 1 || len(idempotency.scopes) != 0 {
				t.Fatalf("authentication/idempotency calls = %d/%d", identityService.calls, len(idempotency.scopes))
			}
			if scraping.searchCalls != 0 || scraping.candidateDetailsCalls != 0 || scraping.artistSearchCalls != 0 || scraping.applyCalls != 0 ||
				scraping.artistApplyCalls != 0 || scraping.artworkCalls != 0 || batches.createCalls != 0 {
				t.Fatalf("service calls = %d/%d/%d/%d/%d/%d/%d", scraping.searchCalls, scraping.candidateDetailsCalls,
					scraping.artistSearchCalls, scraping.applyCalls, scraping.artistApplyCalls, scraping.artworkCalls, batches.createCalls)
			}
		})
	}
}

func TestTagScrapingJSONContractPreservesSchemaParseAndPayloadErrors(t *testing.T) {
	gin.SetMode(gin.TestMode)
	newEngine := func(t *testing.T) (*gin.Engine, *scrapingIdentityStub) {
		t.Helper()
		identityService := &scrapingIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
		routes, _ := NewRoutes(&scrapingAPIStub{}, &batchAPIStub{}, &artistArtworkBatchAPIStub{}, identityService, &scrapingIdempotencyStub{})
		engine := gin.New()
		limiter, err := httpserver.RequestSizeLimiter(httpserver.DefaultRequestLimits())
		if err != nil {
			t.Fatal(err)
		}
		engine.Use(limiter)
		routes.Register(engine)
		return engine, identityService
	}
	tests := []struct {
		name, body, detail string
	}{
		{"wrong JSON type is schema validation", `{"source":1}`, "请求参数不符合接口要求"},
		{"malformed JSON is parse validation", `{`, "请求内容无法解析"},
	}
	for _, item := range tests {
		t.Run(item.name, func(t *testing.T) {
			engine, identityService := newEngine(t)
			request := httptest.NewRequest(http.MethodPost, "/api/v1/admin/tag-scraping/search", bytes.NewBufferString(item.body))
			request.Header.Set("Authorization", "Bearer admin")
			request.Header.Set("Content-Type", "application/json")
			response := httptest.NewRecorder()
			engine.ServeHTTP(response, request)
			assertTagScrapingProblem(t, response, http.StatusBadRequest, string(apperror.CodeValidationError), item.detail)
			if identityService.calls != 1 {
				t.Fatalf("authentication calls = %d, want 1", identityService.calls)
			}
		})
	}
	t.Run("chunked oversized JSON remains payload too large", func(t *testing.T) {
		engine, identityService := newEngine(t)
		body := bytes.Repeat([]byte{' '}, int(httpserver.MaxStructuredRequestBodyBytes)+1)
		request := httptest.NewRequest(http.MethodPost, "/api/v1/admin/tag-scraping/search", bytes.NewReader(body))
		request.ContentLength = -1
		request.Header.Set("Authorization", "Bearer admin")
		request.Header.Set("Content-Type", "application/json")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		assertTagScrapingProblem(t, response, http.StatusRequestEntityTooLarge, string(apperror.CodePayloadTooLarge), "提交内容超过允许大小，请缩小后重试。")
		if identityService.calls != 1 {
			t.Fatalf("authentication calls = %d, want 1", identityService.calls)
		}
	})
}

func assertTagScrapingProblem(t *testing.T, response *httptest.ResponseRecorder, status int, code, detail string) {
	t.Helper()
	var problem struct {
		Status int    `json:"status"`
		Code   string `json:"code"`
		Detail string `json:"detail"`
	}
	decodeJSON(t, response.Body.Bytes(), &problem)
	if response.Code != status || problem.Status != status || problem.Code != code || problem.Detail != detail {
		t.Fatalf("response/problem = %d/%#v", response.Code, problem)
	}
}

func TestRouteQueriesIgnoreUnknownFieldsAndUseLastRepeatedValue(t *testing.T) {
	gin.SetMode(gin.TestMode)
	scraping := &scrapingAPIStub{}
	batches := &batchAPIStub{}
	identityService := &scrapingIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	routes, _ := NewRoutes(scraping, batches, &artistArtworkBatchAPIStub{}, identityService, &scrapingIdempotencyStub{})
	engine := gin.New()
	routes.Register(engine)

	artworkRequest := httptest.NewRequest(http.MethodGet,
		"/api/v1/admin/tag-scraping/artwork?url=https%3A%2F%2Fignored.example%2Fold.jpg&unknown=true&url=https%3A%2F%2Fy.qq.com%2Fcover.jpg", nil)
	artworkRequest.Header.Set("Authorization", "Bearer admin")
	artworkResponse := httptest.NewRecorder()
	engine.ServeHTTP(artworkResponse, artworkRequest)
	if artworkResponse.Code != http.StatusOK {
		t.Fatalf("artwork status=%d body=%s", artworkResponse.Code, artworkResponse.Body.String())
	}
	if scraping.artworkURL != "https://y.qq.com/cover.jpg" {
		t.Fatalf("artwork url=%q", scraping.artworkURL)
	}

	id := "00000000-0000-0000-0000-000000000001"
	batchRequest := httptest.NewRequest(http.MethodGet,
		"/api/v1/admin/tag-scraping/batches/"+id+"?updatedAfter=invalid&unknown=true&updatedAfter=2026-07-16T01%3A02%3A03Z", nil)
	batchRequest.Header.Set("Authorization", "Bearer admin")
	batchResponse := httptest.NewRecorder()
	engine.ServeHTTP(batchResponse, batchRequest)
	if batchResponse.Code != http.StatusOK {
		t.Fatalf("batch status=%d body=%s", batchResponse.Code, batchResponse.Body.String())
	}
	if batches.updatedAfter == nil || !batches.updatedAfter.Equal(time.Date(2026, 7, 16, 1, 2, 3, 0, time.UTC)) {
		t.Fatalf("updatedAfter=%v", batches.updatedAfter)
	}
}

func TestUnknownJSONFieldsAreStrippedFromIdempotentPayloads(t *testing.T) {
	gin.SetMode(gin.TestMode)
	identityService := &scrapingIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: "admin", Role: identitycontract.RoleAdmin}}
	idempotency := &scrapingIdempotencyStub{}
	routes, _ := NewRoutes(&scrapingAPIStub{}, &batchAPIStub{}, &artistArtworkBatchAPIStub{}, identityService, idempotency)
	engine := gin.New()
	routes.Register(engine)
	id := "00000000-0000-0000-0000-000000000001"
	body := `{"expectedVersion":1,"candidate":{"id":"song","name":"Song","artist":"","artistId":"","album":"","albumId":"","albumImg":"","year":"","track":"","disc":"","genre":"","source":"qmusic","ignoredCandidate":true},"fields":{"title":true,"artist":false,"album":false,"year":false,"genre":false,"lyrics":false,"cover":false,"overwrite":false,"ignoredField":true},"writeBack":false,"reason":"operator apply","ignoredTop":true}`
	request := httptest.NewRequest(http.MethodPost, "/api/v1/admin/tag-scraping/tracks/"+id+"/apply", bytes.NewBufferString(body))
	request.Header.Set("Authorization", "Bearer admin")
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Idempotency-Key", "request-key-123")
	response := httptest.NewRecorder()
	engine.ServeHTTP(response, request)
	if response.Code != http.StatusOK {
		t.Fatalf("status=%d body=%s", response.Code, response.Body.String())
	}
	if len(idempotency.payloads) != 1 {
		t.Fatalf("payloads=%#v", idempotency.payloads)
	}
	encoded, err := json.Marshal(idempotency.payloads[0])
	if err != nil {
		t.Fatal(err)
	}
	if bytes.Contains(encoded, []byte("ignored")) {
		t.Fatalf("unknown fields reached idempotency payload: %s", encoded)
	}
}

type scrapingAPIStub struct {
	searchCalls, candidateDetailsCalls, artistSearchCalls int
	applyCalls, artistApplyCalls, artworkCalls            int
	candidateDetailsVerbatim, applyVerbatim               bool
	artworkResponse                                       admintagscraping.DownloadedArtwork
	artworkURL                                            string
}

func (stub *scrapingAPIStub) Search(context.Context, admintagscraping.SearchInput) ([]admintagscraping.Candidate, error) {
	stub.searchCalls++
	return []admintagscraping.Candidate{}, nil
}

func (stub *scrapingAPIStub) CandidateDetails(_ context.Context, candidate admintagscraping.Candidate, verbatim bool) (admintagscraping.CandidateDetailsDTO, error) {
	stub.candidateDetailsCalls++
	stub.candidateDetailsVerbatim = verbatim
	return admintagscraping.CandidateDetailsDTO{
		Candidate: candidate,
		Lyrics:    &metatags.MetadataLyrics{Content: "[00:01.00]line", Format: "LRC", Language: "und", Timing: "LINE"},
	}, nil
}

func (stub *scrapingAPIStub) SearchArtists(context.Context, admintagscraping.ArtistSearchInput) ([]admintagscraping.ArtistCandidate, error) {
	stub.artistSearchCalls++
	return []admintagscraping.ArtistCandidate{}, nil
}

func (stub *scrapingAPIStub) Apply(_ context.Context, _ string, _ string, input admintagscraping.ApplyInput) (admintagscraping.ApplyResult, error) {
	stub.applyCalls++
	stub.applyVerbatim = input.Verbatim
	return admintagscraping.ApplyResult{Warnings: []string{}}, nil
}

func (stub *scrapingAPIStub) ApplyArtistArtwork(
	context.Context,
	string,
	string,
	admintagscraping.ArtistArtworkApplyInput,
) (admintagscraping.ArtistArtworkApplyResult, error) {
	stub.artistApplyCalls++
	return admintagscraping.ArtistArtworkApplyResult{Applied: true, Version: 2}, nil
}

func (stub *scrapingAPIStub) Artwork(_ context.Context, rawURL string) (admintagscraping.DownloadedArtwork, error) {
	stub.artworkCalls++
	stub.artworkURL = rawURL
	stub.artworkResponse = admintagscraping.DownloadedArtwork{Bytes: []byte("JPEG"), ContentType: "image/jpeg", Extension: "jpg"}
	return stub.artworkResponse, nil
}

type batchAPIStub struct {
	createCalls, jobCalls, cancelCalls, retryCalls int
	createVerbatim                                 bool
	updatedAfter                                   *time.Time
}

func (stub *batchAPIStub) Create(_ context.Context, _ string, input admintagscraping.CreateBatchInput) (admintagscraping.BatchJobDTO, error) {
	stub.createCalls++
	stub.createVerbatim = input.Options.Verbatim
	return admintagscraping.BatchJobDTO{Items: []admintagscraping.BatchItemDTO{}}, nil
}

func (stub *batchAPIStub) Job(_ context.Context, _ string, updatedAfter *time.Time) (admintagscraping.BatchJobDTO, error) {
	stub.jobCalls++
	stub.updatedAfter = updatedAfter
	return admintagscraping.BatchJobDTO{Items: []admintagscraping.BatchItemDTO{}}, nil
}

func (stub *batchAPIStub) Cancel(context.Context, string) (admintagscraping.BatchJobDTO, error) {
	stub.cancelCalls++
	return admintagscraping.BatchJobDTO{Items: []admintagscraping.BatchItemDTO{}}, nil
}

func (stub *batchAPIStub) Retry(context.Context, string) (admintagscraping.BatchJobDTO, error) {
	stub.retryCalls++
	return admintagscraping.BatchJobDTO{Items: []admintagscraping.BatchItemDTO{}}, nil
}

type scrapingIdentityStub struct {
	actor identitycontract.AuthenticatedActor
	err   error
	calls int
}

func (stub *scrapingIdentityStub) Authenticate(context.Context, string) (identitycontract.AuthenticatedActor, error) {
	stub.calls++
	return stub.actor, stub.err
}

func (*scrapingIdentityStub) Login(context.Context, identitycontract.LoginInput) (identitycontract.AuthSessionDTO, error) {
	return identitycontract.AuthSessionDTO{}, errors.New("unexpected Login call")
}

func (*scrapingIdentityStub) Refresh(context.Context, string, string) (identitycontract.RefreshResult, error) {
	return identitycontract.RefreshResult{}, errors.New("unexpected Refresh call")
}

func (*scrapingIdentityStub) Logout(context.Context, identitycontract.AuthenticatedActor) error {
	return errors.New("unexpected Logout call")
}

func (*scrapingIdentityStub) GetAuthenticatedUser(context.Context, identitycontract.AuthenticatedActor) (identitycontract.CurrentUserDTO, error) {
	return identitycontract.CurrentUserDTO{}, errors.New("unexpected GetAuthenticatedUser call")
}

type scrapingIdempotencyStub struct {
	scopes   []string
	payloads []any
	replayed bool
}

func (stub *scrapingIdempotencyStub) Execute(
	_ context.Context,
	input idempotencyport.Input,
	operation func() (idempotencyport.Response, error),
) (idempotencyport.Result, error) {
	stub.scopes = append(stub.scopes, input.Scope)
	stub.payloads = append(stub.payloads, input.Payload)
	response, err := operation()
	return idempotencyport.Result{Status: response.Status, Body: response.Body, Replayed: stub.replayed}, err
}

func decodeJSON(t *testing.T, raw []byte, target any) {
	t.Helper()
	if err := json.Unmarshal(raw, target); err != nil {
		t.Fatal(err)
	}
}
