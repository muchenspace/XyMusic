package admincatalogadapter

import (
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"

	"xymusic/server/internal/modules/admincatalog"
	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/shared/audiostatus"
)

func TestRepositoryQueriesConfiguredProductionCatalog(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production admin catalog queries")
	}
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolutePath))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	repository := NewRepository(pool.Pool)
	for _, sortName := range []string{"name", "createdAt", "updatedAt"} {
		items, _, err := repository.ListArtists(ctx, admincatalog.CollectionQuery{Sort: sortName, Order: admincatalog.SortAscending, Limit: 2})
		if err != nil {
			t.Fatalf("ListArtists %s: %v", sortName, err)
		}
		if len(items) > 0 {
			if _, err := repository.FindArtist(ctx, items[0].ID); err != nil {
				t.Fatalf("FindArtist: %v", err)
			}
		}
	}
	for _, sortName := range []string{"title", "createdAt", "updatedAt", "releaseDate"} {
		items, _, err := repository.ListAlbums(ctx, admincatalog.CollectionQuery{Sort: sortName, Order: admincatalog.SortDescending, Limit: 2})
		if err != nil {
			t.Fatalf("ListAlbums %s: %v", sortName, err)
		}
		if len(items) > 0 {
			if _, _, _, err := repository.FindAlbum(ctx, items[0].ID, 25, nil, nil); err != nil {
				t.Fatalf("FindAlbum: %v", err)
			}
		}
	}
	if _, err := repository.FindDuplicateAlbums(ctx, admincatalog.DuplicateAlbumQuery{Limit: 25, AlbumLimit: 100}); err != nil {
		t.Fatalf("FindDuplicateAlbums: %v", err)
	}
	for _, metadataStatus := range []admincatalog.MetadataStatus{"", admincatalog.MetadataNormal, admincatalog.MetadataPendingWrite, admincatalog.MetadataWriteFailed} {
		items, _, err := repository.ListTracks(ctx, admincatalog.TrackQuery{
			Sort: "updatedAt", Order: admincatalog.SortDescending, MetadataStatus: metadataStatus, Limit: 2,
		})
		if err != nil {
			t.Fatalf("ListTracks metadata %s: %v", metadataStatus, err)
		}
		if len(items) > 0 {
			if _, _, err := repository.FindTrack(ctx, items[0].ID, 20, nil, nil); err != nil {
				t.Fatalf("FindTrack: %v", err)
			}
		}
	}
	for _, audioStatus := range []audiostatus.Status{admincatalog.AudioStatusProcessing, admincatalog.AudioStatusReady, admincatalog.AudioStatusError, admincatalog.AudioStatusArchived} {
		if _, _, err := repository.ListTracks(ctx, admincatalog.TrackQuery{
			Sort: "status", Order: admincatalog.SortAscending, Status: audioStatus, Limit: 2,
		}); err != nil {
			t.Fatalf("ListTracks audio status %s: %v", audioStatus, err)
		}
	}
}
