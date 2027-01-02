package catalogadapter

import (
	"context"
	"os"
	"path/filepath"
	"testing"
	"time"

	"xymusic/server/internal/modules/catalog"
	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/testsupport"
)

// This integration test uses the isolated test database so its seeded user is
// deterministic while exercising every catalog repository query shape.
func TestRepositoryAgainstConfiguredPostgres(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run the PostgreSQL catalog repository test")
	}
	testsupport.RequireWriteIntegration(t)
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
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatalf("open PostgreSQL pool: %v", err)
	}
	t.Cleanup(pool.Close)

	var userID string
	if err := pool.QueryRow(ctx, "SELECT id FROM users ORDER BY id LIMIT 1").Scan(&userID); err != nil {
		t.Fatalf("isolated catalog database has no seeded user: %v", err)
	}
	artistID, albumID, firstTrackID, secondTrackID := insertCatalogFixtures(t, ctx, pool)
	repository := NewRepository(pool.Pool)
	service := newTestService(t, repository, &signerStub{})
	limit := 1
	input := catalog.ListTracksInput{Sort: catalog.TrackSortPublishedDesc, AlbumID: albumID, Limit: &limit}
	first, err := service.ListTracks(ctx, userID, input)
	if err != nil || len(first.Items) != 1 || first.Items[0].ID != firstTrackID || first.NextCursor == nil {
		t.Fatalf("first published page = %+v, %v", first, err)
	}
	input.Cursor = *first.NextCursor
	second, err := service.ListTracks(ctx, userID, input)
	if err != nil || len(second.Items) != 1 || second.Items[0].ID != secondTrackID || second.NextCursor != nil {
		t.Fatalf("second published page = %+v, %v", second, err)
	}
	randomTracks, err := repository.RandomTracks(ctx, userID, 2)
	if err != nil {
		t.Fatalf("RandomTracks: %v", err)
	}
	assertUniqueRandomIDs(t, "track", randomTracks, 2, func(item catalog.TrackRecord) string { return item.ID })
	if _, err := repository.FindTrack(ctx, userID, firstTrackID); err != nil {
		t.Fatalf("FindTrack: %v", err)
	}
	if _, err := repository.FindLyric(ctx, firstTrackID); err != nil {
		t.Fatalf("FindLyric: %v", err)
	}
	cursorTime := time.Now().UTC()
	cursorTitle := "cursor title"
	cursorDisc, cursorTrack := 1, 0
	trackCursorQueries := []catalog.ListTracksQuery{
		{UserID: userID, Sort: catalog.TrackSortPublishedDesc, After: &catalog.TrackCursor{PublishedAt: &cursorTime, ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1},
		{UserID: userID, Sort: catalog.TrackSortTitleAsc, After: &catalog.TrackCursor{Title: &cursorTitle, ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1},
		{UserID: userID, Sort: catalog.TrackSortTitleDesc, ArtistID: "00000000-0000-0000-0000-000000000001", After: &catalog.TrackCursor{Title: &cursorTitle, ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1},
		{UserID: userID, Sort: catalog.TrackSortAlbumOrderAsc, AlbumID: "00000000-0000-0000-0000-000000000001", After: &catalog.TrackCursor{DiscNumber: &cursorDisc, TrackNumber: &cursorTrack, ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1},
	}
	for _, query := range trackCursorQueries {
		if _, err := repository.ListTracks(ctx, query); err != nil {
			t.Fatalf("ListTracks cursor query %s: %v", query.Sort, err)
		}
	}

	if _, err := repository.ListArtists(ctx, catalog.ListArtistsQuery{Sort: catalog.ArtistSortNameAsc, Limit: 2}); err != nil {
		t.Fatalf("ListArtists: %v", err)
	}
	if _, err := repository.FindArtist(ctx, artistID); err != nil {
		t.Fatalf("FindArtist: %v", err)
	}
	artists, err := service.ArtistSummaries(ctx, []string{artistID, artistID, albumID})
	if err != nil || len(artists) != 1 || artists[artistID].Name != "Catalog fixture artist" {
		t.Fatalf("artist summaries = %+v, %v", artists, err)
	}
	if _, err := repository.ListArtists(ctx, catalog.ListArtistsQuery{
		Sort: catalog.ArtistSortNameDesc, After: &catalog.SearchCursor{Value: "cursor", ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1,
	}); err != nil {
		t.Fatalf("ListArtists descending cursor: %v", err)
	}

	if _, err := repository.ListAlbums(ctx, catalog.ListAlbumsQuery{Sort: catalog.AlbumSortReleaseDateDesc, Limit: 2}); err != nil {
		t.Fatalf("ListAlbums: %v", err)
	}
	randomAlbums, err := repository.RandomAlbums(ctx, 2)
	if err != nil {
		t.Fatalf("RandomAlbums: %v", err)
	}
	assertUniqueRandomIDs(t, "album", randomAlbums, 2, func(item catalog.AlbumRecord) string { return item.ID })
	if _, err := repository.FindAlbum(ctx, albumID); err != nil {
		t.Fatalf("FindAlbum: %v", err)
	}
	albums, err := service.AlbumSummaries(ctx, []string{albumID, artistID, albumID})
	album := albums[albumID]
	if err != nil || len(albums) != 1 || album.TrackCount != 2 || len(album.Artists) != 1 || album.Artists[0].ID != artistID {
		t.Fatalf("album summaries = %+v, %v", albums, err)
	}
	releaseDate := "2026-01-01"
	albumCursorQueries := []catalog.ListAlbumsQuery{
		{Sort: catalog.AlbumSortReleaseDateDesc, After: &catalog.AlbumCursor{ReleaseDate: &releaseDate, ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1},
		{Sort: catalog.AlbumSortReleaseDateDesc, After: &catalog.AlbumCursor{NullRelease: true, ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1},
		{Sort: catalog.AlbumSortTitleAsc, ArtistID: "00000000-0000-0000-0000-000000000001", After: &catalog.AlbumCursor{Title: &cursorTitle, ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1},
		{Sort: catalog.AlbumSortTitleDesc, After: &catalog.AlbumCursor{Title: &cursorTitle, ID: "00000000-0000-0000-0000-000000000001"}, Limit: 1},
	}
	for _, query := range albumCursorQueries {
		if _, err := repository.ListAlbums(ctx, query); err != nil {
			t.Fatalf("ListAlbums cursor query %s: %v", query.Sort, err)
		}
	}

	search := catalog.SearchQuery{UserID: userID, NormalizedQuery: "a", Limit: 2}
	if _, err := repository.SearchTracks(ctx, search); err != nil {
		t.Fatalf("SearchTracks: %v", err)
	}
	if _, err := repository.SearchArtists(ctx, search); err != nil {
		t.Fatalf("SearchArtists: %v", err)
	}
	if _, err := repository.SearchAlbums(ctx, search); err != nil {
		t.Fatalf("SearchAlbums: %v", err)
	}
	trigramSearch := catalog.SearchQuery{
		UserID: userID, NormalizedQuery: "music",
		After: &catalog.SearchCursor{Value: "cursor", ID: "00000000-0000-0000-0000-000000000001"}, Limit: 2,
	}
	if _, err := repository.SearchTracks(ctx, trigramSearch); err != nil {
		t.Fatalf("SearchTracks trigram cursor: %v", err)
	}
	if _, err := repository.SearchArtists(ctx, trigramSearch); err != nil {
		t.Fatalf("SearchArtists trigram cursor: %v", err)
	}
	if _, err := repository.SearchAlbums(ctx, trigramSearch); err != nil {
		t.Fatalf("SearchAlbums trigram cursor: %v", err)
	}
	// Both fixture tracks match the album artist. The first also has two direct
	// credits for that artist and must occupy just one slot in a one-row page.
	if _, err := pool.Exec(ctx, `INSERT INTO track_artists(track_id, artist_id, role, sort_order)
		VALUES ($1,$2,'PRIMARY',0), ($1,$2,'COMPOSER',1)`, firstTrackID, artistID); err != nil {
		t.Fatal(err)
	}
	byArtist := catalog.SearchQuery{UserID: userID, NormalizedQuery: "catalog fixture artist", Limit: 1}
	seen := make(map[string]bool)
	for range 2 {
		matches, err := repository.SearchTracks(ctx, byArtist)
		if err != nil || len(matches) != 1 || seen[matches[0].ID] {
			t.Fatalf("artist match with cursor %+v: %+v, %v", byArtist.After, matches, err)
		}
		seen[matches[0].ID] = true
		byArtist.After = &catalog.SearchCursor{Value: matches[0].NormalizedTitle, ID: matches[0].ID}
	}
	if !seen[firstTrackID] || !seen[secondTrackID] {
		t.Fatalf("missing track or album credit matches: %v", seen)
	}
	if matches, err := repository.SearchTracks(ctx, byArtist); err != nil || len(matches) != 0 {
		t.Fatalf("end of artist matches = %+v, %v", matches, err)
	}
}

func insertCatalogFixtures(t *testing.T, ctx context.Context, pool *database.Pool) (artistID, albumID, firstTrackID, secondTrackID string) {
	t.Helper()
	tx, err := pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback(context.WithoutCancel(ctx))

	if err := tx.QueryRow(ctx, `INSERT INTO artists (name, normalized_name)
		VALUES ('Catalog fixture artist', 'catalog fixture artist') RETURNING id`).Scan(&artistID); err != nil {
		t.Fatal(err)
	}
	if err := tx.QueryRow(ctx, `INSERT INTO albums (title, normalized_title)
		VALUES ('Catalog fixture album', 'catalog fixture album') RETURNING id`).Scan(&albumID); err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, `INSERT INTO album_artists (album_id, artist_id, role, sort_order)
		VALUES ($1,$2,'PRIMARY',0)`, albumID, artistID); err != nil {
		t.Fatal(err)
	}
	published := time.Date(2026, 1, 1, 12, 0, 0, 789_456_000, time.UTC)
	insertTrack := func(title string) string {
		t.Helper()
		var id string
		if err := tx.QueryRow(ctx, `INSERT INTO tracks (album_id, title, normalized_title, duration_ms, status, published_at)
			VALUES ($1,$2::text,lower($2::text),1000,'READY',$3) RETURNING id`, albumID, title, published).Scan(&id); err != nil {
			t.Fatal(err)
		}
		return id
	}
	firstTrackID, secondTrackID = insertTrack("Catalog fixture song 1"), insertTrack("Catalog fixture song 2")
	if firstTrackID < secondTrackID {
		firstTrackID, secondTrackID = secondTrackID, firstTrackID
	}
	if err := tx.Commit(ctx); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		cleanup, cancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cancel()
		tx, err := pool.Begin(cleanup)
		if err != nil {
			t.Errorf("begin catalog fixture cleanup: %v", err)
			return
		}
		defer tx.Rollback(context.WithoutCancel(cleanup))
		if _, err := tx.Exec(cleanup, `DELETE FROM tracks WHERE id IN ($1,$2)`, firstTrackID, secondTrackID); err != nil {
			t.Errorf("clean up catalog fixture tracks: %v", err)
			return
		}
		if _, err := tx.Exec(cleanup, `DELETE FROM albums WHERE id=$1`, albumID); err != nil {
			t.Errorf("clean up catalog fixture album: %v", err)
			return
		}
		if _, err := tx.Exec(cleanup, `DELETE FROM artists WHERE id=$1`, artistID); err != nil {
			t.Errorf("clean up catalog fixture artist: %v", err)
			return
		}
		if err := tx.Commit(cleanup); err != nil {
			t.Errorf("commit catalog fixture cleanup: %v", err)
		}
	})
	return artistID, albumID, firstTrackID, secondTrackID
}

func assertUniqueRandomIDs[T any](t *testing.T, label string, items []T, limit int, idOf func(T) string) {
	t.Helper()
	if len(items) > limit {
		t.Fatalf("random %s count = %d, want <= %d", label, len(items), limit)
	}
	seen := make(map[string]struct{}, len(items))
	for _, item := range items {
		id := idOf(item)
		if _, duplicate := seen[id]; duplicate {
			t.Fatalf("duplicate random %s id %q", label, id)
		}
		seen[id] = struct{}{}
	}
}
