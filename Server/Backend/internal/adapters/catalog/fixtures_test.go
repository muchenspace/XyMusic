package catalogadapter

import (
	"testing"
	"time"

	"xymusic/server/internal/modules/catalog"
	"xymusic/server/internal/shared/pagination"
)

func newTestService(t *testing.T, store catalog.Store, signer catalog.ArtworkURLProvider) *catalog.Service {
	t.Helper()
	service, err := catalog.NewService(catalog.ServiceDependencies{
		Repository:  store,
		Cursors:     pagination.NewCursorCodec("catalog-test-secret"),
		ArtworkURLs: signer,
	})
	if err != nil {
		t.Fatalf("NewService() error = %v", err)
	}
	return service
}

type signerStub struct {
	calls int
	err   error
}

func (signer *signerStub) PresentArtwork(
	assetID string,
	checksumSHA256 *string,
	updatedAt time.Time,
) (string, string, error) {
	signer.calls++
	if signer.err != nil {
		return "", "", signer.err
	}
	version := updatedAt.UTC().Format("20060102150405")
	if checksumSHA256 != nil {
		version = *checksumSHA256
	}
	return "https://media.example/" + assetID, assetID + ":" + version, nil
}
