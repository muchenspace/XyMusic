package catalog

import (
	"context"
	"encoding/base64"
	"errors"
	"slices"
	"strings"
	"testing"
	"time"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/pagination"
)

func TestListTracksUsesScopedCursorAndPresentsTrackSummaries(t *testing.T) {
	published := time.Date(2026, 7, 15, 12, 34, 56, 789_456_000, time.UTC)
	updated := time.Date(2026, 7, 1, 1, 2, 3, 456_000_000, time.UTC)
	checksum := "abc123"
	tiedTrack := TrackRecord{ID: "track-0", NormalizedTitle: "track 0", PublishedAt: published}
	trackNumber := 4
	discNumber := 2
	calls := 0
	store := &storeStub{
		listTracks: func(_ context.Context, query ListTracksQuery) ([]TrackRecord, error) {
			calls++
			if query.UserID != "user-1" || query.Sort != TrackSortPublishedDesc || query.ArtistID != "artist-1" || query.AlbumID != "album-1" || query.Limit != 2 {
				t.Fatalf("unexpected track query: %#v", query)
			}
			if calls == 2 {
				if query.After == nil || query.After.PublishedAt == nil || query.After.ID != "track-1" {
					t.Fatalf("decoded cursor = %#v", query.After)
				}
				if !query.After.PublishedAt.Equal(published) {
					t.Fatalf("cursor sort key = %s, want %s", query.After.PublishedAt, published)
				}
				return []TrackRecord{tiedTrack}, nil
			}
			if query.After != nil {
				t.Fatalf("first query unexpectedly had cursor: %#v", query.After)
			}
			return []TrackRecord{
				{
					ID:              "track-1",
					Title:           "Song",
					NormalizedTitle: "song",
					Artists:         []ArtistReferenceRecord{{ID: "artist-1", Name: "Artist"}},
					Album:           &AlbumReferenceRecord{ID: "album-1", Title: "Album"},
					Artwork: &ArtworkAsset{
						ID:             "asset-1",
						MimeType:       "image/jpeg",
						ChecksumSHA256: &checksum,
						Width:          intPointer(600),
						Height:         intPointer(600),
						UpdatedAt:      updated,
					},
					DurationMS:  123456,
					TrackNumber: &trackNumber,
					DiscNumber:  &discNumber,
					Favorite:    true,
					PublishedAt: published,
				},
				tiedTrack,
			}, nil
		},
	}
	signer := &signerStub{}
	service := newTestService(t, store, signer)
	limit := 1
	input := ListTracksInput{
		Sort: TrackSortPublishedDesc, ArtistID: "artist-1", AlbumID: "album-1", Limit: &limit,
	}
	result, err := service.ListTracks(context.Background(), "user-1", input)
	if err != nil {
		t.Fatalf("ListTracks() error = %v", err)
	}
	if len(result.Items) != 1 || result.NextCursor == nil {
		t.Fatalf("ListTracks() = %#v", result)
	}
	item := result.Items[0]
	if item.ID != "track-1" || item.Album == nil || item.Album.ID != "album-1" || !item.IsFavorite || item.DiscNumber != 2 {
		t.Fatalf("track item = %#v", item)
	}
	if item.PublishedAt != "2026-07-15T12:34:56.789Z" || item.Artwork == nil || item.Artwork.CacheKey != "asset-1:abc123" {
		t.Fatalf("presented track = %#v", item)
	}
	if item.Artwork.URL != "https://media.example/asset-1" {
		t.Fatalf("artwork URL = %#v", item.Artwork)
	}
	input.Cursor = *result.NextCursor
	second, err := service.ListTracks(context.Background(), "user-1", input)
	if err != nil || len(second.Items) != 1 || second.Items[0].ID != tiedTrack.ID || second.NextCursor != nil {
		t.Fatalf("second ListTracks() = %#v, %v", second, err)
	}
	input.AlbumID = "different-album"
	if _, err := service.ListTracks(context.Background(), "user-1", input); !apperror.IsCode(err, apperror.CodeInvalidCursor) {
		t.Fatalf("cross-scope cursor error = %v", err)
	}
	if signer.calls != 1 {
		t.Fatalf("artwork signer calls = %d", signer.calls)
	}
}

func TestTrackPublishedCursorRoundTripsTimestamp(t *testing.T) {
	service := newTestService(t, &storeStub{}, &signerStub{})
	const scope = "tracks:PUBLISHED_DESC::"
	want := time.Date(2026, 7, 15, 12, 34, 56, 789_000_000, time.UTC)
	encoded, err := service.encodeTrackCursor(scope, TrackSortPublishedDesc, TrackRecord{ID: "track-1", PublishedAt: want})
	if err != nil {
		t.Fatal(err)
	}
	decoded, err := service.decodeTrackCursor(scope, TrackSortPublishedDesc, encoded)
	if err != nil || decoded == nil || decoded.ID != "track-1" || decoded.PublishedAt == nil || !decoded.PublishedAt.Equal(want) {
		t.Fatalf("decode published cursor = %#v, %v", decoded, err)
	}
}

func TestListAlbumsRoundTripsNullReleaseDateCursor(t *testing.T) {
	calls := 0
	store := &storeStub{
		listAlbums: func(_ context.Context, query ListAlbumsQuery) ([]AlbumRecord, error) {
			calls++
			if calls == 1 {
				return []AlbumRecord{
					{ID: "album-null", Title: "Unknown", NormalizedTitle: "unknown", Artists: []ArtistReferenceRecord{}},
					{ID: "album-next", Title: "Next", NormalizedTitle: "next", Artists: []ArtistReferenceRecord{}},
				}, nil
			}
			if query.After == nil || !query.After.NullRelease || query.After.ReleaseDate != nil || query.After.ID != "album-null" {
				t.Fatalf("null release cursor = %#v", query.After)
			}
			return []AlbumRecord{}, nil
		},
	}
	service := newTestService(t, store, &signerStub{})
	limit := 1
	first, err := service.ListAlbums(context.Background(), ListAlbumsInput{Sort: AlbumSortReleaseDateDesc, Limit: &limit})
	if err != nil || first.NextCursor == nil {
		t.Fatalf("first ListAlbums() = %#v, %v", first, err)
	}
	_, err = service.ListAlbums(context.Background(), ListAlbumsInput{
		Sort: AlbumSortReleaseDateDesc, Limit: &limit, Cursor: *first.NextCursor,
	})
	if err != nil {
		t.Fatalf("second ListAlbums() error = %v", err)
	}
}

func TestListArtistsUsesNormalizedSortCursor(t *testing.T) {
	calls := 0
	store := &storeStub{
		listArtists: func(_ context.Context, query ListArtistsQuery) ([]ArtistRecord, error) {
			calls++
			if calls == 1 {
				return []ArtistRecord{
					{ID: "artist-1", Name: "Artist", NormalizedName: "artist"},
					{ID: "artist-2", Name: "Other", NormalizedName: "other"},
				}, nil
			}
			if query.After == nil || query.After.Value != "artist" || query.After.ID != "artist-1" {
				t.Fatalf("artist cursor = %#v", query.After)
			}
			return []ArtistRecord{}, nil
		},
	}
	service := newTestService(t, store, &signerStub{})
	limit := 1
	first, err := service.ListArtists(context.Background(), ListArtistsInput{Sort: ArtistSortNameAsc, Limit: &limit})
	if err != nil || first.NextCursor == nil {
		t.Fatalf("first ListArtists() = %#v, %v", first, err)
	}
	payload, err := base64.RawURLEncoding.DecodeString(strings.Split(*first.NextCursor, ".")[0])
	if err != nil || !strings.Contains(string(payload), `"value":{"value":"artist","id":"artist-1"}`) {
		t.Fatalf("artist cursor payload = %s, error = %v", payload, err)
	}
	if _, err := service.ListArtists(context.Background(), ListArtistsInput{
		Sort: ArtistSortNameAsc, Limit: &limit, Cursor: *first.NextCursor,
	}); err != nil {
		t.Fatalf("second ListArtists() error = %v", err)
	}
}

func TestRandomTracksQueriesRepositoryOnceWithValidatedLimitAndPreservesOrder(t *testing.T) {
	calls := 0
	published := time.Date(2026, 7, 15, 12, 34, 56, 789_000_000, time.UTC)
	store := &storeStub{
		randomTracks: func(_ context.Context, userID string, limit int) ([]TrackRecord, error) {
			calls++
			if userID != "user-1" || limit != 3 {
				t.Fatalf("random tracks user/limit = %q/%d", userID, limit)
			}
			return []TrackRecord{
				{ID: "track-b", Title: "B", PublishedAt: published, Favorite: true},
				{ID: "track-a", Title: "A", PublishedAt: published},
				{ID: "track-c", Title: "C", PublishedAt: published},
			}, nil
		},
	}
	service := newTestService(t, store, &signerStub{})
	result, err := service.RandomTracks(context.Background(), "user-1", 3)
	if err != nil {
		t.Fatalf("RandomTracks() error = %v", err)
	}
	if calls != 1 || len(result.Items) != 3 ||
		result.Items[0].ID != "track-b" || !result.Items[0].IsFavorite ||
		result.Items[1].ID != "track-a" || result.Items[2].ID != "track-c" {
		t.Fatalf("RandomTracks() = %#v, calls = %d", result, calls)
	}
	for _, invalid := range []int{0, -1, 51} {
		if _, err := service.RandomTracks(context.Background(), "user-1", invalid); !apperror.IsCode(err, apperror.CodeValidationError) {
			t.Fatalf("RandomTracks(%d) error = %v", invalid, err)
		}
	}
	if calls != 1 {
		t.Fatalf("invalid limits should not hit repository, calls = %d", calls)
	}
}

func TestRandomAlbumsQueriesRepositoryOnceWithValidatedLimitAndPreservesOrder(t *testing.T) {
	calls := 0
	updated := time.Date(2026, 7, 1, 1, 2, 3, 456_000_000, time.UTC)
	store := &storeStub{
		randomAlbums: func(_ context.Context, limit int) ([]AlbumRecord, error) {
			calls++
			if limit != 2 {
				t.Fatalf("random albums limit = %d", limit)
			}
			return []AlbumRecord{
				{
					ID:         "album-2",
					Title:      "Two",
					TrackCount: 4,
					Cover:      &ArtworkAsset{ID: "asset-2", MimeType: "image/png", UpdatedAt: updated},
				},
				{ID: "album-1", Title: "One", TrackCount: 8},
			}, nil
		},
	}
	signer := &signerStub{}
	service := newTestService(t, store, signer)
	result, err := service.RandomAlbums(context.Background(), 2)
	if err != nil {
		t.Fatalf("RandomAlbums() error = %v", err)
	}
	if calls != 1 || len(result.Items) != 2 ||
		result.Items[0].ID != "album-2" || result.Items[0].Cover == nil || result.Items[1].ID != "album-1" {
		t.Fatalf("RandomAlbums() = %#v, calls = %d", result, calls)
	}
	if signer.calls != 1 {
		t.Fatalf("artwork signer calls = %d", signer.calls)
	}
	for _, invalid := range []int{0, 51} {
		if _, err := service.RandomAlbums(context.Background(), invalid); !apperror.IsCode(err, apperror.CodeValidationError) {
			t.Fatalf("RandomAlbums(%d) error = %v", invalid, err)
		}
	}
	if calls != 1 {
		t.Fatalf("invalid limits should not hit repository, calls = %d", calls)
	}
}

func TestGetTrackReturnsLyricsWithTrackVersion(t *testing.T) {
	updated := time.Date(2026, 1, 2, 3, 4, 5, 678_000_000, time.UTC)
	store := &storeStub{
		findTrack: func(_ context.Context, userID, trackID string) (TrackRecord, error) {
			if userID != "user-1" || trackID != "track-1" {
				t.Fatalf("find track args = %q/%q", userID, trackID)
			}
			return TrackRecord{ID: trackID, Title: "Song", PublishedAt: updated, Version: 7, Artists: []ArtistReferenceRecord{}}, nil
		},
		findLyric: func(_ context.Context, trackID string) (*LyricRecord, error) {
			if trackID != "track-1" {
				t.Fatalf("lyric query track = %q", trackID)
			}
			return &LyricRecord{
				ID: "lyric-1", TrackID: trackID, Language: "zh-CN", Format: "LRC", Timing: "WORD", OffsetTenths: 5008,
				Content: "[00:00]<00:00.00>hello", UpdatedAt: updated,
			}, nil
		},
	}
	service := newTestService(t, store, &signerStub{})
	result, err := service.GetTrack(context.Background(), "user-1", "track-1")
	if err != nil {
		t.Fatalf("GetTrack() error = %v", err)
	}
	if result.Lyric == nil || result.Lyric.TrackVersion != 7 || result.Lyric.Timing != "WORD" || result.Lyric.OffsetTenths != 5008 ||
		result.Lyric.Content != "[00:00]<00:00.00>hello" || result.Lyric.UpdatedAt != "2026-01-02T03:04:05.678Z" {
		t.Fatalf("GetTrack() = %#v", result)
	}
}

func TestGetTrackRejectsStoredLyricsWithInconsistentTiming(t *testing.T) {
	updated := time.Date(2026, 1, 2, 3, 4, 5, 0, time.UTC)
	store := &storeStub{
		findTrack: func(context.Context, string, string) (TrackRecord, error) {
			return TrackRecord{ID: "track-1", Title: "Song", PublishedAt: updated, Version: 1, Artists: []ArtistReferenceRecord{}}, nil
		},
		findLyric: func(context.Context, string) (*LyricRecord, error) {
			return &LyricRecord{
				ID: "lyric-1", TrackID: "track-1", Language: "und", Format: "LRC", Timing: "WORD",
				Content: "[00:01.00]<00:01.00>word\n[00:02.00]ordinary line", UpdatedAt: updated,
			}, nil
		},
	}
	service := newTestService(t, store, &signerStub{})
	_, err := service.GetTrack(context.Background(), "user-1", "track-1")
	if !apperror.IsCode(err, apperror.CodeInternalError) {
		t.Fatalf("GetTrack() error = %v", err)
	}
}

func TestSearchAllNormalizesQueryAndIgnoresRequestedLimit(t *testing.T) {
	assertQuery := func(query SearchQuery) {
		if query.NormalizedQuery != `a%_\` || query.Limit != 6 {
			t.Fatalf("search query = %#v", query)
		}
	}
	store := &storeStub{
		searchTracks: func(_ context.Context, query SearchQuery) ([]TrackRecord, error) {
			if query.UserID != "user-1" {
				t.Fatalf("track search user = %q", query.UserID)
			}
			assertQuery(query)
			return []TrackRecord{}, nil
		},
		searchArtists: func(_ context.Context, query SearchQuery) ([]ArtistRecord, error) {
			assertQuery(query)
			return []ArtistRecord{}, nil
		},
		searchAlbums: func(_ context.Context, query SearchQuery) ([]AlbumRecord, error) {
			assertQuery(query)
			return []AlbumRecord{}, nil
		},
	}
	service := newTestService(t, store, &signerStub{})
	ignoredLimit := 101
	result, err := service.Search(context.Background(), "user-1", SearchInput{
		Query: " Ａ%_\\ ", Scope: SearchScopeAll, Limit: &ignoredLimit,
	})
	if err != nil {
		t.Fatalf("Search() error = %v", err)
	}
	if result.Query != `Ａ%_\` || result.Tracks == nil || result.Artists == nil || result.Albums == nil {
		t.Fatalf("Search() = %#v", result)
	}
}

func TestGetCatalogDetailsMapMissingRowsToNotFound(t *testing.T) {
	store := &storeStub{
		findTrack:  func(context.Context, string, string) (TrackRecord, error) { return TrackRecord{}, ErrNotFound },
		findArtist: func(context.Context, string) (ArtistRecord, error) { return ArtistRecord{}, ErrNotFound },
		findAlbum:  func(context.Context, string) (AlbumRecord, error) { return AlbumRecord{}, ErrNotFound },
	}
	service := newTestService(t, store, &signerStub{})
	if _, err := service.GetTrack(context.Background(), "user", "track"); !apperror.IsCode(err, apperror.CodeResourceNotFound) {
		t.Fatalf("track error = %v", err)
	}
	if _, err := service.GetArtist(context.Background(), "artist"); !apperror.IsCode(err, apperror.CodeResourceNotFound) {
		t.Fatalf("artist error = %v", err)
	}
	if _, err := service.GetAlbum(context.Background(), "album"); !apperror.IsCode(err, apperror.CodeResourceNotFound) {
		t.Fatalf("album error = %v", err)
	}
}

func newTestService(t *testing.T, store Store, signer ArtworkURLProvider) *Service {
	t.Helper()
	service, err := NewService(ServiceDependencies{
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

type storeStub struct {
	listTracks    func(context.Context, ListTracksQuery) ([]TrackRecord, error)
	randomTracks  func(context.Context, string, int) ([]TrackRecord, error)
	findTracks    func(context.Context, string, []string) ([]TrackRecord, error)
	findTrack     func(context.Context, string, string) (TrackRecord, error)
	findLyric     func(context.Context, string) (*LyricRecord, error)
	listArtists   func(context.Context, ListArtistsQuery) ([]ArtistRecord, error)
	findArtists   func(context.Context, []string) ([]ArtistRecord, error)
	findArtist    func(context.Context, string) (ArtistRecord, error)
	listAlbums    func(context.Context, ListAlbumsQuery) ([]AlbumRecord, error)
	randomAlbums  func(context.Context, int) ([]AlbumRecord, error)
	findAlbums    func(context.Context, []string) ([]AlbumRecord, error)
	findAlbum     func(context.Context, string) (AlbumRecord, error)
	searchTracks  func(context.Context, SearchQuery) ([]TrackRecord, error)
	searchArtists func(context.Context, SearchQuery) ([]ArtistRecord, error)
	searchAlbums  func(context.Context, SearchQuery) ([]AlbumRecord, error)
}

func (store *storeStub) ListTracks(ctx context.Context, query ListTracksQuery) ([]TrackRecord, error) {
	if store.listTracks == nil {
		return nil, errors.New("unexpected ListTracks call")
	}
	return store.listTracks(ctx, query)
}

func (store *storeStub) RandomTracks(ctx context.Context, userID string, limit int) ([]TrackRecord, error) {
	if store.randomTracks == nil {
		return nil, errors.New("unexpected RandomTracks call")
	}
	return store.randomTracks(ctx, userID, limit)
}

func (store *storeStub) FindTracks(ctx context.Context, userID string, trackIDs []string) ([]TrackRecord, error) {
	if store.findTracks == nil {
		return nil, errors.New("unexpected FindTracks call")
	}
	return store.findTracks(ctx, userID, trackIDs)
}

func (store *storeStub) FindTrack(ctx context.Context, userID, trackID string) (TrackRecord, error) {
	if store.findTrack == nil {
		return TrackRecord{}, errors.New("unexpected FindTrack call")
	}
	return store.findTrack(ctx, userID, trackID)
}

func (store *storeStub) FindLyric(ctx context.Context, trackID string) (*LyricRecord, error) {
	if store.findLyric == nil {
		return nil, errors.New("unexpected FindLyric call")
	}
	return store.findLyric(ctx, trackID)
}

func (store *storeStub) ListArtists(ctx context.Context, query ListArtistsQuery) ([]ArtistRecord, error) {
	if store.listArtists == nil {
		return nil, errors.New("unexpected ListArtists call")
	}
	return store.listArtists(ctx, query)
}

func (store *storeStub) FindArtists(ctx context.Context, ids []string) ([]ArtistRecord, error) {
	if store.findArtists == nil {
		return nil, errors.New("unexpected FindArtists call")
	}
	return store.findArtists(ctx, ids)
}

func (store *storeStub) FindArtist(ctx context.Context, artistID string) (ArtistRecord, error) {
	if store.findArtist == nil {
		return ArtistRecord{}, errors.New("unexpected FindArtist call")
	}
	return store.findArtist(ctx, artistID)
}

func (store *storeStub) ListAlbums(ctx context.Context, query ListAlbumsQuery) ([]AlbumRecord, error) {
	if store.listAlbums == nil {
		return nil, errors.New("unexpected ListAlbums call")
	}
	return store.listAlbums(ctx, query)
}

func (store *storeStub) RandomAlbums(ctx context.Context, limit int) ([]AlbumRecord, error) {
	if store.randomAlbums == nil {
		return nil, errors.New("unexpected RandomAlbums call")
	}
	return store.randomAlbums(ctx, limit)
}

func (store *storeStub) FindAlbums(ctx context.Context, ids []string) ([]AlbumRecord, error) {
	if store.findAlbums == nil {
		return nil, errors.New("unexpected FindAlbums call")
	}
	return store.findAlbums(ctx, ids)
}

func (store *storeStub) FindAlbum(ctx context.Context, albumID string) (AlbumRecord, error) {
	if store.findAlbum == nil {
		return AlbumRecord{}, errors.New("unexpected FindAlbum call")
	}
	return store.findAlbum(ctx, albumID)
}

func (store *storeStub) SearchTracks(ctx context.Context, query SearchQuery) ([]TrackRecord, error) {
	if store.searchTracks == nil {
		return nil, errors.New("unexpected SearchTracks call")
	}
	return store.searchTracks(ctx, query)
}

func (store *storeStub) SearchArtists(ctx context.Context, query SearchQuery) ([]ArtistRecord, error) {
	if store.searchArtists == nil {
		return nil, errors.New("unexpected SearchArtists call")
	}
	return store.searchArtists(ctx, query)
}

func (store *storeStub) SearchAlbums(ctx context.Context, query SearchQuery) ([]AlbumRecord, error) {
	if store.searchAlbums == nil {
		return nil, errors.New("unexpected SearchAlbums call")
	}
	return store.searchAlbums(ctx, query)
}

func TestCatalogSummariesBatchByIDAndSignVisibleArtworkOnce(t *testing.T) {
	ctx := context.Background()
	artistCalls, albumCalls := 0, 0
	store := &storeStub{
		findArtists: func(_ context.Context, ids []string) ([]ArtistRecord, error) {
			artistCalls++
			if !slices.Equal(ids, []string{"a", "b", "hidden"}) {
				t.Fatalf("artist ids: %v", ids)
			}
			return []ArtistRecord{
				{ID: "b", Name: "同名"},
				{ID: "a", Name: "同名", Artwork: &ArtworkAsset{ID: "photo"}},
			}, nil
		},
		findAlbums: func(_ context.Context, ids []string) ([]AlbumRecord, error) {
			albumCalls++
			if !slices.Equal(ids, []string{"album"}) {
				t.Fatalf("album ids: %v", ids)
			}
			return []AlbumRecord{{ID: "album", Title: "专辑", TrackCount: 8,
				Artists: []ArtistReferenceRecord{{ID: "a", Name: "同名"}}, Cover: &ArtworkAsset{ID: "cover"}}}, nil
		},
	}
	signer := &signerStub{}
	service := newTestService(t, store, signer)
	artists, err := service.ArtistSummaries(ctx, []string{"a", "b", "hidden", "a"})
	if err != nil || len(artists) != 2 || artists["a"].Artwork == nil ||
		artists["a"].Artwork.URL != "https://media.example/photo" || artists["b"].Artwork != nil {
		t.Fatalf("artists: %#v, %v", artists, err)
	}
	albums, err := service.AlbumSummaries(ctx, []string{"album", "album"})
	album := albums["album"]
	if err != nil || album.Cover == nil || album.Cover.URL != "https://media.example/cover" ||
		album.TrackCount != 8 || len(album.Artists) != 1 || album.Artists[0].ID != "a" {
		t.Fatalf("album: %#v, %v", album, err)
	}
	if _, err := service.ArtistSummaries(ctx, nil); err != nil {
		t.Fatal(err)
	}
	if _, err := service.AlbumSummaries(ctx, nil); err != nil {
		t.Fatal(err)
	}
	if artistCalls != 1 || albumCalls != 1 || signer.calls != 2 {
		t.Fatalf("artist queries %d, album queries %d, artwork calls %d", artistCalls, albumCalls, signer.calls)
	}
}

func intPointer(value int) *int { return &value }

func TestGetTrackIncludesNormalizedLyricsTranslation(t *testing.T) {
	published := time.Date(2026, 7, 15, 12, 0, 0, 0, time.UTC)
	updated := time.Date(2026, 7, 16, 12, 0, 0, 0, time.UTC)
	rawTranslation := "[00:01.00]你好世界\r\n"
	store := &storeStub{
		findTrack: func(context.Context, string, string) (TrackRecord, error) {
			return TrackRecord{
				ID: "track-1", Title: "Lemon", NormalizedTitle: "lemon",
				DurationMS: 200_000, PublishedAt: published, Version: 3,
			}, nil
		},
		findLyric: func(context.Context, string) (*LyricRecord, error) {
			return &LyricRecord{
				ID: "lyric-1", TrackID: "track-1", Language: "ja", Format: "LRC", Timing: "LINE",
				Content: "[00:01.00]夢ならば", Translation: &rawTranslation, UpdatedAt: updated,
			}, nil
		},
	}
	service := newTestService(t, store, &signerStub{})
	detail, err := service.GetTrack(context.Background(), "user-1", "track-1")
	if err != nil {
		t.Fatal(err)
	}
	if detail.Lyric == nil || detail.Lyric.Translation == nil || *detail.Lyric.Translation != "[00:01.00]你好世界" {
		t.Fatalf("detail.Lyric = %#v", detail.Lyric)
	}
}
