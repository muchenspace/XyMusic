package localassetshttp

import (
	"bytes"
	"context"
	"image"
	"image/color"
	"image/jpeg"
	"image/png"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"

	"xymusic/server/internal/adapters/localassets"
	"xymusic/server/internal/modules/localassets"
	"xymusic/server/internal/platform/localmedia"
)

type mockStore struct {
	assets map[string]*localassets.AssetRecord
}

func (m *mockStore) FindReadyAsset(_ context.Context, assetID string) (*localassets.AssetRecord, error) {
	return m.assets[assetID], nil
}

func TestServeAssetSuccess(t *testing.T) {
	gin.SetMode(gin.TestMode)
	tempDir := t.TempDir()
	assetDir := filepath.Join(tempDir, "assets")

	mediaStore, err := localmedia.NewStore(assetDir, 10*1024*1024)
	if err != nil {
		t.Fatal(err)
	}

	assetID := uuid.NewString()
	relPath := "artworks/" + assetID + ".png"
	absPath := filepath.Join(assetDir, "artworks", assetID+".png")
	_ = os.MkdirAll(filepath.Dir(absPath), 0o755)
	fileContent := []byte("fake png image content here")
	if err := os.WriteFile(absPath, fileContent, 0o644); err != nil {
		t.Fatal(err)
	}

	checksum := "abc123sha"
	now := time.Now().UTC()
	store := &mockStore{
		assets: map[string]*localassets.AssetRecord{
			assetID: {
				ID:             assetID,
				StoragePath:    relPath,
				Kind:           "ARTWORK",
				MimeType:       "image/png",
				SizeBytes:      int64(len(fileContent)),
				ChecksumSHA256: &checksum,
				Status:         "READY",
				UpdatedAt:      now,
			},
		},
	}

	routes, err := newTestRoutes(store, mediaStore)
	if err != nil {
		t.Fatal(err)
	}

	engine := gin.New()
	routes.Register(engine)

	req := httptest.NewRequest(http.MethodGet, "/api/v1/assets/"+assetID+"/"+checksum, nil)
	rec := httptest.NewRecorder()
	engine.ServeHTTP(rec, req)

	if rec.Code != http.StatusOK {
		t.Fatalf("expected status 200, got %d", rec.Code)
	}
	if rec.Header().Get("Content-Type") != "image/png" {
		t.Fatalf("expected image/png, got %s", rec.Header().Get("Content-Type"))
	}
	if rec.Header().Get("Cache-Control") != "public, max-age=31536000, immutable" {
		t.Fatalf("unexpected cache control: %s", rec.Header().Get("Cache-Control"))
	}
	if rec.Body.String() != string(fileContent) {
		t.Fatalf("body mismatch")
	}

	timestampURL := "/api/v1/assets/" + assetID + "/" + localassets.AssetVersion(nil, now)
	wrongVersion := httptest.NewRecorder()
	engine.ServeHTTP(wrongVersion, httptest.NewRequest(http.MethodGet, timestampURL, nil))
	if wrongVersion.Code != http.StatusNotFound {
		t.Fatalf("noncanonical artwork version status = %d", wrongVersion.Code)
	}

	// Test HEAD
	headReq := httptest.NewRequest(http.MethodHead, "/api/v1/assets/"+assetID+"/"+checksum, nil)
	headRec := httptest.NewRecorder()
	engine.ServeHTTP(headRec, headReq)
	if headRec.Code != http.StatusOK {
		t.Fatalf("expected status 200 for HEAD, got %d", headRec.Code)
	}
}

func TestServeAssetNotFoundOrMismatch(t *testing.T) {
	gin.SetMode(gin.TestMode)
	tempDir := t.TempDir()
	mediaStore, _ := localmedia.NewStore(filepath.Join(tempDir, "assets"), 10*1024*1024)

	store := &mockStore{assets: map[string]*localassets.AssetRecord{}}
	routes, _ := newTestRoutes(store, mediaStore)

	engine := gin.New()
	routes.Register(engine)

	req := httptest.NewRequest(http.MethodGet, "/api/v1/assets/"+uuid.NewString()+"/v1", nil)
	rec := httptest.NewRecorder()
	engine.ServeHTTP(rec, req)

	if rec.Code != http.StatusNotFound {
		t.Fatalf("expected 404, got %d", rec.Code)
	}
}

func TestServeArtworkVariantKeepsAspectRatioAndHasItsOwnCacheIdentity(t *testing.T) {
	gin.SetMode(gin.TestMode)
	assetDir := t.TempDir()
	mediaStore, err := localmedia.NewStore(assetDir, 10*1024*1024)
	if err != nil {
		t.Fatal(err)
	}
	const path = "artwork.png"
	source := image.NewRGBA(image.Rect(0, 0, 800, 400))
	for y := range source.Bounds().Dy() {
		for x := range source.Bounds().Dx() {
			source.SetRGBA(x, y, color.RGBA{R: uint8(x * 71), G: uint8(y * 47), B: uint8(x * y), A: 255})
		}
	}
	var original bytes.Buffer
	if err := png.Encode(&original, source); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(assetDir, path), original.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
	assetID, version := uuid.NewString(), "example-version"
	record := &localassets.AssetRecord{ID: assetID, Kind: "ARTWORK", MimeType: "image/png", StoragePath: path, ChecksumSHA256: &version}
	routes, err := newTestRoutes(&mockStore{assets: map[string]*localassets.AssetRecord{assetID: record}}, mediaStore)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	routes.Register(engine)
	request := func(method, query, cacheTag string) *httptest.ResponseRecorder {
		req := httptest.NewRequest(method, "/api/v1/assets/"+assetID+"/"+version+query, nil)
		req.Header.Set("If-None-Match", cacheTag)
		rec := httptest.NewRecorder()
		engine.ServeHTTP(rec, req)
		return rec
	}
	full := request(http.MethodGet, "", "")
	reduced := request(http.MethodGet, "?size=128", full.Header().Get("ETag"))
	config, err := jpeg.DecodeConfig(bytes.NewReader(reduced.Body.Bytes()))
	if reduced.Code != http.StatusOK || err != nil || config.Width != 128 || config.Height != 64 ||
		reduced.Header().Get("ETag") == full.Header().Get("ETag") ||
		reduced.Header().Get("Content-Type") != "image/jpeg" || reduced.Body.Len() >= full.Body.Len()/4 {
		t.Fatalf("thumbnail: status %d, dimensions %dx%d, bytes %d vs original %d, headers %#v, error %v",
			reduced.Code, config.Width, config.Height, reduced.Body.Len(), full.Body.Len(), reduced.Header(), err)
	}
	if !bytes.Equal(full.Body.Bytes(), original.Bytes()) {
		t.Fatal("original artwork response changed")
	}
	t.Logf("800×400 PNG %d bytes, 128×64 thumbnail %d bytes", full.Body.Len(), reduced.Body.Len())
	if cached := request(http.MethodGet, "?size=128", reduced.Header().Get("ETag")); cached.Code != http.StatusNotModified {
		t.Fatalf("revalidated thumbnail status = %d", cached.Code)
	}
	if head := request(http.MethodHead, "?size=128", ""); head.Code != http.StatusOK || head.Body.Len() != 0 ||
		head.Header().Get("Content-Length") != reduced.Header().Get("Content-Length") {
		t.Fatalf("HEAD response: status=%d, body=%q, headers=%v", head.Code, head.Body, head.Header())
	}
	if invalid := request(http.MethodGet, "?size=129", ""); invalid.Code != http.StatusBadRequest {
		t.Fatalf("unsupported size status = %d", invalid.Code)
	}
}

func newTestRoutes(store localassets.Store, media *localmedia.Store) (*Routes, error) {
	assets, err := localassets.NewService(store, localassetsadapter.NewMediaReader(media))
	if err != nil {
		return nil, err
	}
	return NewRoutes(assets)
}
