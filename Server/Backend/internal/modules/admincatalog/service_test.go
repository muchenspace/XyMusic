package admincatalog

import (
	"context"
	"errors"
	"reflect"
	"testing"
	"time"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/audiostatus"
	"xymusic/server/internal/shared/mediadto"
	"xymusic/server/internal/shared/pagination"
)

func TestListArtistsAppliesDefaultsAndPresentsArtwork(t *testing.T) {
	now := time.Date(2026, 7, 16, 1, 2, 3, 456000000, time.UTC)
	assetID := "asset-1"
	var query CollectionQuery
	store := &catalogStoreStub{listArtists: func(_ context.Context, input CollectionQuery) ([]ArtistRecord, int, error) {
		query = input
		return []ArtistRecord{{
			ID: "artist-1", Name: "Artist", ArtworkAssetID: &assetID,
			AlbumCount: 2, TrackCount: 3, Version: 4, CreatedAt: now, UpdatedAt: now,
		}}, 1, nil
	}}
	service := newCatalogService(t, store, catalogArtworkStub{items: map[string]mediadto.ArtworkDTO{
		assetID: {AssetID: assetID, URL: "signed", CacheKey: "key", MimeType: "image/jpeg"},
	}})
	result, err := service.ListArtists(context.Background(), ListInput{})
	if err != nil {
		t.Fatal(err)
	}
	if query.Sort != "name" || query.Order != SortAscending || query.Limit != 101 || query.After != nil || !query.HasNextProbe {
		t.Fatalf("query = %#v", query)
	}
	if len(result.Items) != 1 || result.Items[0].Artwork == nil || result.Items[0].Artwork.URL != "signed" ||
		result.Items[0].CreatedAt != "2026-07-16T01:02:03.456Z" {
		t.Fatalf("result = %#v", result)
	}
}

func TestDuplicateAlbumsGroupsSortsAndDeduplicatesPrimaryArtists(t *testing.T) {
	now := time.Now().UTC()
	records := []AlbumRecord{
		{ID: "album-1", Title: "Same", NormalizedTitle: "same", TrackCount: 1, Version: 1, CreatedAt: now.Add(time.Hour), UpdatedAt: now,
			Credits: []CreditRecord{{ArtistID: "artist-1", ArtistName: "One", Role: "PRIMARY"}}},
		{ID: "album-2", Title: "Same", NormalizedTitle: "same", TrackCount: 4, Version: 1, CreatedAt: now, UpdatedAt: now,
			Credits: []CreditRecord{{ArtistID: "artist-1", ArtistName: "One", Role: "PRIMARY"}, {ArtistID: "artist-2", ArtistName: "Two", Role: "PRIMARY"}}},
	}
	var query DuplicateAlbumQuery
	store := &catalogStoreStub{duplicates: func(_ context.Context, input DuplicateAlbumQuery) (DuplicateAlbumPage, error) {
		query = input
		return DuplicateAlbumPage{
			Groups: []DuplicateAlbumGroupPage{{Key: "same", Title: "Same", Albums: records, AlbumTotal: 202}},
			Total:  1, GroupCount: 3, DuplicateAlbumCount: 5,
		}, nil
	}}
	service := newCatalogService(t, store, catalogArtworkStub{})
	albumCursor, err := encodeDuplicateAlbumCursor(
		service.cursors, duplicateAlbumCursorScope(DuplicateAlbumInput{AlbumID: "album-1"}),
		AlbumRecord{ID: "album-0"}, 202,
	)
	if err != nil {
		t.Fatal(err)
	}
	result, err := service.DuplicateAlbums(context.Background(), DuplicateAlbumInput{
		AlbumID: "album-1", AlbumPage: 2, AlbumPageSize: 100, AlbumCursor: albumCursor,
	})
	if err != nil {
		t.Fatal(err)
	}
	if result.GroupCount != 3 || result.DuplicateAlbumCount != 5 || result.Groups[0].Albums[0].ID != "album-2" ||
		result.Page != 1 || result.PageSize != 100 || result.Total != 1 || result.TotalPages != 1 ||
		result.Groups[0].AlbumPage != 2 || result.Groups[0].AlbumPageSize != 100 ||
		result.Groups[0].AlbumTotal != 202 || result.Groups[0].AlbumTotalPages != 3 {
		t.Fatalf("result = %#v", result)
	}
	if query.AlbumID != "album-1" || query.Limit != 101 || query.After != nil ||
		query.AlbumLimit != 101 || query.AlbumAfter == nil || query.AlbumAfter.ID != "album-0" {
		t.Fatalf("query = %#v", query)
	}
	artists := result.Groups[0].PrimaryArtists
	if len(artists) != 2 || artists[0].ID != "artist-1" || artists[1].ID != "artist-2" {
		t.Fatalf("primary artists = %#v", artists)
	}
}

func TestAlbumPaginatesTracksAndReturnsTrackTotals(t *testing.T) {
	now := time.Now().UTC()
	var limit int
	var after *AlbumTrackCursor
	store := &catalogStoreStub{findAlbum: func(_ context.Context, _ string, pageLimit int, cursor *AlbumTrackCursor, _ *int) (AlbumRecord, []TrackRecord, int, error) {
		limit, after = pageLimit, cursor
		return AlbumRecord{ID: "album-1", Title: "Album", Version: 1, CreatedAt: now, UpdatedAt: now},
			[]TrackRecord{{ID: "track-1", Title: "Track", Status: TrackStatusReady, AudioStatus: AudioStatusReady, Version: 1, CreatedAt: now, UpdatedAt: now}}, 52, nil
	}}
	service := newCatalogService(t, store, catalogArtworkStub{})
	cursor, err := encodeAlbumTrackCursor(
		service.cursors, albumTrackCursorScope("album-1"),
		TrackRecord{ID: "track-0", NormalizedTitle: "track 0"}, 52,
	)
	if err != nil {
		t.Fatal(err)
	}
	result, err := service.Album(context.Background(), "album-1", PageInput{Page: 2, PageSize: 20, Cursor: cursor})
	if err != nil {
		t.Fatal(err)
	}
	if limit != 21 || after == nil || after.ID != "track-0" || result.TrackPage != 2 || result.TrackPageSize != 20 ||
		result.TrackTotal != 52 || result.TrackTotalPages != 3 || len(result.Tracks) != 1 {
		t.Fatalf("query/result=%d/%+v %#v", limit, after, result)
	}
}

func TestTrackPresentsAdminOperationalProjection(t *testing.T) {
	now := time.Date(2026, 7, 16, 3, 4, 5, 0, time.UTC)
	albumID, albumTitle, coverID := "album-1", "Album", "cover-1"
	rootID, rootName, mode := "root-1", "Library", "READ_ONLY"
	rootEnabled := true
	metadataVersion := 2
	writebackID := "writeback-1"
	writebackErrorCode, writebackError := "WRITE_FAILED", "Tag writeback failed"
	content := "[00:00] line"
	record := TrackRecord{
		ID: "track-1", AlbumID: &albumID, AlbumTitle: &albumTitle, AlbumCoverAssetID: &coverID,
		Title: "Track", DurationMS: 123, Status: TrackStatusReady, AudioStatus: AudioStatusError, Version: 3,
		CreatedAt: now, UpdatedAt: now,
		Credits: []CreditRecord{
			{ArtistID: "artist-1", ArtistName: "Primary", Role: "PRIMARY"},
			{ArtistID: "artist-2", ArtistName: "Writer", Role: "COMPOSER"},
		},
		Source: &SourceRecord{
			ID: "source-1", RootID: &rootID, RootName: &rootName, RelativePath: `disc\song.flac`,
			Status: "READY", ChecksumSHA256: "sum", Mode: &mode, RootEnabled: &rootEnabled,
			MappingCount: 1,
		},
		MetadataStatus: MetadataPendingWrite, MetadataVersion: &metadataVersion,
		ActiveWritebackJobID:     &writebackID,
		LatestWritebackErrorCode: &writebackErrorCode,
		LatestWritebackError:     &writebackError,
		Lyrics:                   []LyricRecord{{ID: "lyric-1", Language: "zh", Format: "LRC", Timing: "LINE", Content: &content, IsDefault: true, Version: 1, UpdatedAt: now}},
	}
	store := &catalogStoreStub{findTrack: func(_ context.Context, id string, limit int, after *TrackLyricCursor, _ *int) (TrackRecord, int, error) {
		if id != "track-1" || limit != 2 || after == nil || after.ID != "lyric-0" {
			t.Fatalf("track lyric query=%q/%d/%+v", id, limit, after)
		}
		return record, 3, nil
	}}
	service := newCatalogService(t, store, catalogArtworkStub{})
	cursor, err := encodeTrackLyricCursor(
		service.cursors, trackLyricCursorScope("track-1"),
		LyricRecord{ID: "lyric-0", Language: "en", IsDefault: true}, 3,
	)
	if err != nil {
		t.Fatal(err)
	}
	result, err := service.Track(context.Background(), "track-1", PageInput{Page: 2, PageSize: 1, Cursor: cursor})
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(result.Artists, []string{"Primary"}) || result.Source == nil || result.Source.Format == nil || *result.Source.Format != "FLAC" {
		t.Fatalf("track = %#v", result)
	}
	if result.Source.CanWriteBack || result.Source.WritebackBlockReason == nil || *result.Source.WritebackBlockReason != "The music source is read-only" {
		t.Fatalf("source writeback eligibility = %#v", result.Source)
	}
	if result.Status != string(TrackStatusReady) || result.AudioStatus != AudioStatusError {
		t.Fatalf("track states = raw %q audio %q", result.Status, result.AudioStatus)
	}
	if result.LatestWritebackErrorCode == nil || *result.LatestWritebackErrorCode != writebackErrorCode ||
		result.LatestWritebackError == nil || *result.LatestWritebackError != writebackError {
		t.Fatalf("latest writeback error = %v / %v", result.LatestWritebackErrorCode, result.LatestWritebackError)
	}
	if result.LyricPage != 2 || result.LyricPageSize != 1 || result.LyricTotal != 3 || result.LyricTotalPages != 3 || len(result.Lyrics) != 1 {
		t.Fatalf("lyric page = %#v", result)
	}
}

func TestTrackRejectsStoredLyricsWithInconsistentTiming(t *testing.T) {
	content := "[00:01.00]<00:01.00>word\n[00:02.00]ordinary line"
	store := &catalogStoreStub{findTrack: func(context.Context, string, int, *TrackLyricCursor, *int) (TrackRecord, int, error) {
		return TrackRecord{
			ID: "track-1", Title: "Track", Credits: []CreditRecord{},
			Lyrics: []LyricRecord{{ID: "lyric-1", Language: "und", Format: "LRC", Timing: "WORD", Content: &content}},
		}, 1, nil
	}}
	service := newCatalogService(t, store, catalogArtworkStub{})
	_, err := service.Track(context.Background(), "track-1", PageInput{})
	if !apperror.IsCode(err, apperror.CodeInternalError) {
		t.Fatalf("Track() error = %v", err)
	}
}

func TestListTracksUsesSeekAndReturnsNextCursor(t *testing.T) {
	now := time.Date(2026, 7, 16, 1, 2, 3, 456000000, time.UTC)
	records := []TrackRecord{
		{ID: "track-1", Title: "One", NormalizedTitle: "one", AudioStatus: AudioStatusReady, CreatedAt: now, UpdatedAt: now},
		{ID: "track-2", Title: "Two", NormalizedTitle: "two", AudioStatus: AudioStatusReady, CreatedAt: now.Add(time.Second), UpdatedAt: now.Add(time.Second)},
		{ID: "track-3", Title: "Three", NormalizedTitle: "three", AudioStatus: AudioStatusReady, CreatedAt: now.Add(2 * time.Second), UpdatedAt: now.Add(2 * time.Second)},
	}
	var query TrackQuery
	store := &catalogStoreStub{listTracks: func(_ context.Context, input TrackQuery) ([]TrackRecord, int, error) {
		query = input
		return records, len(records), nil
	}}
	service, err := NewServiceWithOptions(store, catalogArtworkStub{}, pagination.NewCursorCodec("01234567890123456789012345678901"))
	if err != nil {
		t.Fatal(err)
	}
	result, err := service.ListTracks(context.Background(), TrackListInput{
		ListInput: ListInput{Page: 1, PageSize: 2, Sort: "title", Order: SortAscending},
	})
	if err != nil {
		t.Fatal(err)
	}
	if !query.HasNextProbe || query.After != nil || query.Limit != 3 {
		t.Fatalf("cursor query = %#v", query)
	}
	if len(result.Items) != 2 || result.Total != 3 || result.TotalPages != 2 || result.NextCursor == nil {
		t.Fatalf("cursor result = %#v", result)
	}
	decoded, err := decodeTrackCursor(service.cursors, trackCursorScope(TrackListInput{
		ListInput: ListInput{Sort: "title", Order: SortAscending},
	}), *result.NextCursor, "title")
	if err != nil || decoded == nil || decoded.ID != "track-2" || decoded.Value != "two" {
		t.Fatalf("decoded next cursor = %#v/%v", decoded, err)
	}
}

func TestListAlbumsSupportsNullableReleaseDateCursor(t *testing.T) {
	now := time.Date(2026, 7, 16, 1, 2, 3, 456000000, time.UTC)
	records := []AlbumRecord{
		{ID: "album-1", Title: "One", NormalizedTitle: "one", ReleaseDate: nil, CreatedAt: now, UpdatedAt: now},
		{ID: "album-2", Title: "Two", NormalizedTitle: "two", ReleaseDate: nil, CreatedAt: now.Add(time.Second), UpdatedAt: now.Add(time.Second)},
	}
	var query CollectionQuery
	store := &catalogStoreStub{listAlbums: func(_ context.Context, input CollectionQuery) ([]AlbumRecord, int, error) {
		query = input
		return records, len(records), nil
	}}
	service, err := NewServiceWithOptions(store, catalogArtworkStub{}, pagination.NewCursorCodec("01234567890123456789012345678901"))
	if err != nil {
		t.Fatal(err)
	}
	result, err := service.ListAlbums(context.Background(), ListInput{
		Page: 1, PageSize: 1, Sort: "releaseDate", Order: SortDescending,
	})
	if err != nil {
		t.Fatal(err)
	}
	if !query.HasNextProbe || query.After != nil || query.Limit != 2 {
		t.Fatalf("album cursor query = %#v", query)
	}
	if len(result.Items) != 1 || result.TotalPages != 2 || result.NextCursor == nil {
		t.Fatalf("album cursor result = %#v", result)
	}
	decoded, err := decodeCatalogCursor(service.cursors, albumCursorScope(ListInput{
		Sort: "releaseDate", Order: SortDescending,
	}), *result.NextCursor, "releaseDate", true)
	if err != nil || decoded == nil || !decoded.Null || decoded.ID != "album-1" {
		t.Fatalf("decoded album cursor = %#v/%v", decoded, err)
	}
}

func TestListTracksFiltersByAudioStatus(t *testing.T) {
	var query TrackQuery
	store := &catalogStoreStub{listTracks: func(_ context.Context, input TrackQuery) ([]TrackRecord, int, error) {
		query = input
		return []TrackRecord{}, 0, nil
	}}
	service := newCatalogService(t, store, catalogArtworkStub{})
	result, err := service.ListTracks(context.Background(), TrackListInput{Status: AudioStatusProcessing})
	if err != nil {
		t.Fatal(err)
	}
	if query.Status != AudioStatusProcessing || result.Items == nil {
		t.Fatalf("query/result = %#v / %#v", query, result)
	}
	if query.Limit != 101 || query.After != nil || result.PageSize != 100 {
		t.Fatalf("pagination defaults = %#v / %#v", query, result)
	}
	if _, err := service.ListTracks(context.Background(), TrackListInput{Status: audiostatus.Status("PENDING")}); err == nil {
		t.Fatal("PENDING must not be accepted as a public audio status")
	}
}

func newCatalogService(t *testing.T, store Store, artworks ArtworkPresenter) *Service {
	t.Helper()
	service, err := NewServiceWithOptions(store, artworks, pagination.NewCursorCodec("01234567890123456789012345678901"))
	if err != nil {
		t.Fatal(err)
	}
	return service
}

type catalogArtworkStub struct {
	items map[string]mediadto.ArtworkDTO
	err   error
}

func (stub catalogArtworkStub) Artworks(context.Context, []string) (map[string]mediadto.ArtworkDTO, error) {
	if stub.items == nil {
		stub.items = map[string]mediadto.ArtworkDTO{}
	}
	return stub.items, stub.err
}

type catalogStoreStub struct {
	listArtists func(context.Context, CollectionQuery) ([]ArtistRecord, int, error)
	findArtist  func(context.Context, string) (ArtistRecord, error)
	listAlbums  func(context.Context, CollectionQuery) ([]AlbumRecord, int, error)
	duplicates  func(context.Context, DuplicateAlbumQuery) (DuplicateAlbumPage, error)
	findAlbum   func(context.Context, string, int, *AlbumTrackCursor, *int) (AlbumRecord, []TrackRecord, int, error)
	listTracks  func(context.Context, TrackQuery) ([]TrackRecord, int, error)
	findTrack   func(context.Context, string, int, *TrackLyricCursor, *int) (TrackRecord, int, error)
}

func (stub *catalogStoreStub) ListArtists(ctx context.Context, query CollectionQuery) ([]ArtistRecord, int, error) {
	if stub.listArtists == nil {
		return nil, 0, errors.New("unexpected ListArtists call")
	}
	return stub.listArtists(ctx, query)
}
func (stub *catalogStoreStub) FindArtist(ctx context.Context, id string) (ArtistRecord, error) {
	if stub.findArtist == nil {
		return ArtistRecord{}, errors.New("unexpected FindArtist call")
	}
	return stub.findArtist(ctx, id)
}
func (stub *catalogStoreStub) ListAlbums(ctx context.Context, query CollectionQuery) ([]AlbumRecord, int, error) {
	if stub.listAlbums == nil {
		return nil, 0, errors.New("unexpected ListAlbums call")
	}
	return stub.listAlbums(ctx, query)
}
func (stub *catalogStoreStub) FindDuplicateAlbums(ctx context.Context, query DuplicateAlbumQuery) (DuplicateAlbumPage, error) {
	if stub.duplicates == nil {
		return DuplicateAlbumPage{}, errors.New("unexpected FindDuplicateAlbums call")
	}
	return stub.duplicates(ctx, query)
}
func (stub *catalogStoreStub) FindAlbum(ctx context.Context, id string, limit int, after *AlbumTrackCursor, totalHint *int) (AlbumRecord, []TrackRecord, int, error) {
	if stub.findAlbum == nil {
		return AlbumRecord{}, nil, 0, errors.New("unexpected FindAlbum call")
	}
	return stub.findAlbum(ctx, id, limit, after, totalHint)
}
func (stub *catalogStoreStub) ListTracks(ctx context.Context, query TrackQuery) ([]TrackRecord, int, error) {
	if stub.listTracks == nil {
		return nil, 0, errors.New("unexpected ListTracks call")
	}
	return stub.listTracks(ctx, query)
}
func (stub *catalogStoreStub) FindTrack(ctx context.Context, id string, limit int, after *TrackLyricCursor, totalHint *int) (TrackRecord, int, error) {
	if stub.findTrack == nil {
		return TrackRecord{}, 0, errors.New("unexpected FindTrack call")
	}
	return stub.findTrack(ctx, id, limit, after, totalHint)
}
