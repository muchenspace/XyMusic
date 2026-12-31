package admintagscraping

import (
	"context"
	"errors"
	"reflect"
	"sort"
	"sync"
	"testing"
	"time"

	"xymusic/server/internal/shared/apperror"
	sharedlyrics "xymusic/server/internal/shared/lyrics"
	metatags "xymusic/server/internal/shared/metadata"
)

func TestSmartSearchToleratesFailedSourcesAndRanksCandidates(t *testing.T) {
	music := &musicStub{
		searchResults: map[Source][]Candidate{
			SourceQMusic: {{ID: "best", Name: "Song", Artist: "Artist", Album: "Album", Source: SourceQMusic}},
			SourceKugou:  {{ID: "partial", Name: "Song live", Artist: "Artist", Album: "Album", Source: SourceKugou}},
		},
		searchErrors: map[Source]error{SourceNetease: errors.New("upstream down")},
	}
	store := &storeStub{}
	service, err := NewService(ServiceDependencies{
		Store: store, Music: music, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	title, artist, album := "Song", "Artist", "Album"
	result, err := service.Search(context.Background(), SearchInput{
		Source: SourceSmart, Title: &title, Artist: &artist, Album: &album,
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(result) != 2 || result[0].ID != "best" || result[1].ID != "partial" {
		t.Fatalf("ranked results = %#v", result)
	}
	if valueOrZero(result[0].Score) != 6 || valueOrZero(result[0].TitleScore) != 2 {
		t.Fatalf("best score = %#v", result[0])
	}
	calls := music.searchCallSources()
	sort.Slice(calls, func(left, right int) bool { return calls[left] < calls[right] })
	expected := []Source{SourceKugou, SourceNetease, SourceQMusic}
	sort.Slice(expected, func(left, right int) bool { return expected[left] < expected[right] })
	if !reflect.DeepEqual(calls, expected) {
		t.Fatalf("smart sources = %#v", calls)
	}
}

func TestVerbatimSmartSearchUsesSupportedSources(t *testing.T) {
	music := &musicStub{
		searchResults: map[Source][]Candidate{
			SourceQMusic:  {{ID: "qmusic", Name: "Song", Source: SourceQMusic}},
			SourceNetease: {{ID: "netease", Name: "Song", Source: SourceNetease}},
			SourceKugou:   {{ID: "kugou", Name: "Song", Source: SourceKugou}},
		},
	}
	service, err := NewService(ServiceDependencies{
		Store: &storeStub{}, Music: music, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	title := "Song"
	result, err := service.Search(context.Background(), SearchInput{
		Source: SourceSmart, Verbatim: true, Title: &title,
		Sources: []Source{SourceNetease, SourceKugou},
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(result) != 2 {
		t.Fatalf("verbatim results count = %d, want 2", len(result))
	}
	calls := music.searchCallSources()
	if len(calls) != 2 {
		t.Fatalf("verbatim search sources = %#v", calls)
	}
}

func TestVerbatimSearchSupportsAllPlatformSources(t *testing.T) {
	music := &musicStub{
		searchResults: map[Source][]Candidate{
			SourceQMusic:  {{ID: "qmusic", Name: "Song", Source: SourceQMusic}},
			SourceNetease: {{ID: "netease", Name: "Song", Source: SourceNetease}},
			SourceKugou:   {{ID: "kugou", Name: "Song", Source: SourceKugou}},
		},
	}
	service, err := NewService(ServiceDependencies{
		Store: &storeStub{}, Music: music, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	title := "Song"
	for _, source := range []Source{SourceQMusic, SourceNetease, SourceKugou} {
		candidates, err := service.Search(context.Background(), SearchInput{Source: source, Verbatim: true, Title: &title})
		if err != nil {
			t.Fatalf("source %q verbatim search failed: %v", source, err)
		}
		if len(candidates) != 1 || candidates[0].Source != source {
			t.Fatalf("source %q candidates = %#v", source, candidates)
		}
	}
	// Invalid source should still be rejected
	_, err = service.Search(context.Background(), SearchInput{Source: Source("unknown"), Verbatim: true, Title: &title})
	if !apperror.IsCode(err, apperror.CodeValidationError) {
		t.Fatalf("unknown source error = %v", err)
	}
}

func TestSearchRejectsRemovedMusicSources(t *testing.T) {
	service, err := NewService(ServiceDependencies{
		Store: &storeStub{}, Music: &musicStub{}, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	title := "Song"
	for _, source := range []Source{Source("migu"), Source("kuwo")} {
		_, err := service.Search(context.Background(), SearchInput{Source: source, Title: &title})
		if !apperror.IsCode(err, apperror.CodeValidationError) {
			t.Fatalf("source %q error = %v", source, err)
		}
	}
}

func TestSearchUsesQueryForProviderAndTitleForMatching(t *testing.T) {
	music := &musicStub{
		searchResults: map[Source][]Candidate{
			SourceQMusic: {{ID: "manual", Name: "Manual Result", Artist: "Artist", Album: "Album", Source: SourceQMusic}},
		},
	}
	service, err := NewService(ServiceDependencies{
		Store: &storeStub{}, Music: music, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	query, title, artist, album := "manual search", "Track Title", "Artist", "Album"
	result, err := service.Search(context.Background(), SearchInput{
		Source: SourceQMusic, Query: &query, Title: &title, Artist: &artist, Album: &album,
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(result) != 1 || result[0].ID != "manual" {
		t.Fatalf("search result = %#v", result)
	}
	queries := music.searchCallQueries()
	if !reflect.DeepEqual(queries, []string{query}) {
		t.Fatalf("provider queries = %#v", queries)
	}
	if valueOrZero(result[0].TitleScore) != 0 || valueOrZero(result[0].ArtistScore) != 2 || valueOrZero(result[0].AlbumScore) != 2 {
		t.Fatalf("matching scores = %#v", result[0])
	}
}

func TestSearchFallsBackToTitleWhenQueryIsAbsent(t *testing.T) {
	music := &musicStub{
		searchResults: map[Source][]Candidate{
			SourceQMusic: {{ID: "title", Name: "Track Title", Source: SourceQMusic}},
		},
	}
	service, err := NewService(ServiceDependencies{
		Store: &storeStub{}, Music: music, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	title := "Track Title"
	if _, err := service.Search(context.Background(), SearchInput{Source: SourceQMusic, Title: &title}); err != nil {
		t.Fatal(err)
	}
	if queries := music.searchCallQueries(); !reflect.DeepEqual(queries, []string{title}) {
		t.Fatalf("provider queries = %#v", queries)
	}
}

func TestSearchTreatsUnknownArtistAsAbsentForMatching(t *testing.T) {
	music := &musicStub{
		searchResults: map[Source][]Candidate{
			SourceQMusic: {{ID: "title-match", Name: "Song", Artist: "Remote Artist", Source: SourceQMusic}},
		},
	}
	service, err := NewService(ServiceDependencies{
		Store: &storeStub{}, Music: music, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	title, artist := "Song", "Unknown Artist"
	result, err := service.Search(context.Background(), SearchInput{
		Source: SourceQMusic, Title: &title, Artist: &artist,
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(result) != 1 || result[0].ID != "title-match" {
		t.Fatalf("search result = %#v", result)
	}
	if queries := music.searchCallQueries(); !reflect.DeepEqual(queries, []string{title}) {
		t.Fatalf("provider queries = %#v", queries)
	}
	if valueOrZero(result[0].ArtistScore) != 0 || valueOrZero(result[0].Score) != 2 {
		t.Fatalf("matching scores = %#v", result[0])
	}
}

func TestCandidateDetailsReturnsCandidateAndClassifiesLyrics(t *testing.T) {
	lyricFailure := errors.New("lyrics unavailable")
	candidate := Candidate{
		ID: "song", Name: "Song", Artist: "Artist", Album: "Album", Source: SourceQMusic,
	}
	tests := []struct {
		name           string
		content        string
		timing         sharedlyrics.Timing
		lyricErr       error
		wantValidation bool
		want           *metatags.MetadataLyrics
	}{
		{
			name: "LRC", content: "[00:01.00]line", timing: sharedlyrics.TimingLine,
			want: &metatags.MetadataLyrics{Content: "[00:01.00]line", Format: "LRC", Language: "und", Timing: "LINE"},
		},
		{
			name: "word LRC", content: "[00:01.00]<00:01.00>word", timing: sharedlyrics.TimingWord,
			want: &metatags.MetadataLyrics{Content: "[00:01.00]<00:01.00>word", Format: "LRC", Language: "und", Timing: "WORD"},
		},
		{
			name: "plain text", content: "first line\nsecond line", timing: sharedlyrics.TimingLine,
			want: &metatags.MetadataLyrics{Content: "first line\nsecond line", Format: "PLAIN", Language: "und", Timing: "LINE"},
		},
		{name: "empty", content: "  \n\t", timing: sharedlyrics.TimingLine, want: nil},
		{
			name: "missing timing", content: "[00:01.00]line",
			wantValidation: true,
		},
		{
			name: "incomplete word timing", content: "[00:01.00]<00:01.00>word\n[00:02.00]line",
			timing: sharedlyrics.TimingWord, wantValidation: true,
		},
		{name: "upstream error", lyricErr: lyricFailure},
	}
	for _, item := range tests {
		t.Run(item.name, func(t *testing.T) {
			service, err := NewService(ServiceDependencies{
				Store: &storeStub{}, Music: &musicStub{lyrics: item.content, lyricTiming: item.timing, lyricErr: item.lyricErr},
				Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
			})
			if err != nil {
				t.Fatal(err)
			}
			result, err := service.CandidateDetails(context.Background(), candidate, item.name == "LRC")
			if item.lyricErr != nil {
				if !errors.Is(err, item.lyricErr) {
					t.Fatalf("error = %v, want %v", err, item.lyricErr)
				}
				return
			}
			if item.wantValidation {
				if !apperror.IsCode(err, apperror.CodeValidationError) {
					t.Fatalf("error = %v, want validation error", err)
				}
				return
			}
			if err != nil {
				t.Fatal(err)
			}
			if !reflect.DeepEqual(result.Candidate, candidate) || !reflect.DeepEqual(result.Lyrics, item.want) {
				t.Fatalf("details = %#v, want candidate=%#v lyrics=%#v", result, candidate, item.want)
			}
		})
	}
}

func TestApplyPassesVerbatimToLyricProvider(t *testing.T) {
	metadata := metadataFixture(1)
	updated := metadataFixture(2)
	music := &musicStub{lyrics: "[00:01.00]line", lyricTiming: sharedlyrics.TimingLine}
	service, err := NewService(ServiceDependencies{
		Store: &storeStub{metadata: metadata, updatedMetadata: updated}, Music: music,
		Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	_, err = service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate:       Candidate{ID: "candidate", Name: "Song", Source: SourceQMusic},
		Fields:          ApplyFields{Lyrics: true, Overwrite: true},
		Verbatim:        true,
		Reason:          "verbatim lyrics",
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(music.lyricCalls) != 1 || !music.lyricCalls[0].verbatim {
		t.Fatalf("lyric calls = %#v", music.lyricCalls)
	}
}

func TestApplyWithClaimedMetadataSkipsMetadataReload(t *testing.T) {
	metadata := metadataFixture(1)
	metadataErr := errors.New("metadata reload should not happen")
	store := &storeStub{metadataErr: metadataErr, updatedMetadata: metadataFixture(2)}
	service, err := NewService(ServiceDependencies{
		Store: store, Music: &musicStub{}, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	_, err = service.ApplyWithMetadata(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate:       Candidate{ID: "candidate", Name: "Changed", Source: SourceQMusic},
		Fields:          ApplyFields{Title: true, Overwrite: true},
		Reason:          "claimed metadata",
	}, metadata)
	if err != nil {
		t.Fatalf("ApplyWithMetadata() error = %v", err)
	}
	if store.updateCalls != 1 {
		t.Fatalf("metadata update calls = %d, want 1", store.updateCalls)
	}
}

func TestApplyPreservesExistingFieldsAndCoordinatesLyricsCoverAndWriteback(t *testing.T) {
	albumID := "00000000-0000-0000-0000-000000000010"
	version := 3
	metadata := metadataFixture(version)
	metadata.Effective.Title = "Existing title"
	metadata.Source = &MetadataSource{ID: "source", CanWriteBack: true}
	updated := metadata
	updated.Version = version + 1
	store := &storeStub{metadata: metadata, updatedMetadata: updated, albumID: &albumID, writeback: WritebackJob{ID: "writeback"}}
	music := &musicStub{
		lyrics:      "[00:01.00]line",
		lyricTiming: sharedlyrics.TimingLine,
		artwork:     DownloadedArtwork{Bytes: []byte{0xff, 0xd8, 0xff, 0x00}, ContentType: "image/jpeg", Extension: "jpg"},
	}
	artwork := &artworkStub{}
	service, _ := NewService(ServiceDependencies{
		Store: store, Music: music, Artwork: artwork, DefaultLibraryDirectory: "music",
	})
	result, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: version,
		Candidate: Candidate{
			ID: "candidate", Name: "New title", Artist: "Artist A & Artist B", Album: "New album",
			AlbumImg: "https://y.qq.com/cover.jpg", Year: "released 2020-05", Track: "2/10",
			Disc: "1/2", Genre: "Rock", Source: SourceQMusic,
		},
		Fields:    ApplyFields{Title: true, Artist: true, Album: true, Year: true, Genre: true, Lyrics: true, Cover: true},
		WriteBack: true,
		Reason:    "operator scrape",
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, changed := store.patch["title"]; changed {
		t.Fatalf("existing title was overwritten: %#v", store.patch)
	}
	for _, field := range []string{"credits", "albumArtists", "album", "releaseDate", "trackNumber", "trackTotal", "discNumber", "discTotal", "genres", "lyrics"} {
		if _, changed := store.patch[field]; !changed {
			t.Fatalf("missing patch field %s: %#v", field, store.patch)
		}
	}
	if artwork.calls != 1 || artwork.albumID != albumID || !result.CoverApplied {
		t.Fatalf("artwork calls/result = %d/%s/%v", artwork.calls, artwork.albumID, result.CoverApplied)
	}
	if store.writebackExpectedVersion != version+1 || result.WritebackJob == nil || result.WritebackJob.ID != "writeback" {
		t.Fatalf("writeback = %d/%#v", store.writebackExpectedVersion, result.WritebackJob)
	}
	if containsString(result.AppliedFields, "title") || !containsString(result.AppliedFields, "lyrics") {
		t.Fatalf("applied fields = %#v", result.AppliedFields)
	}
}

func TestApplyReturnsTransientLyricFailureBeforeMetadataMutation(t *testing.T) {
	metadata := metadataFixture(1)
	store := &storeStub{metadata: metadata, updatedMetadata: metadataFixture(2)}
	music := &musicStub{lyricErr: apperror.DependencyUnavailable("music provider unavailable")}
	service, err := NewService(ServiceDependencies{
		Store: store, Music: music, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	_, err = service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion:        1,
		Candidate:              Candidate{ID: "candidate", Name: "Song", Source: SourceQMusic},
		Fields:                 ApplyFields{Title: true, Lyrics: true},
		Reason:                 "transient lyric failure",
		retryTransientOptional: true,
	})
	if !apperror.IsCode(err, apperror.CodeDependencyUnavailable) || store.updateCalls != 0 {
		t.Fatalf("error/update calls = %v/%d", err, store.updateCalls)
	}
}

func TestApplyDownloadsCoverBeforeMetadataMutationOnTransientFailure(t *testing.T) {
	albumID := "album"
	metadata := metadataFixture(1)
	store := &storeStub{metadata: metadata, updatedMetadata: metadataFixture(2), albumID: &albumID}
	music := &musicStub{artworkErr: apperror.DependencyUnavailable("artwork host unavailable")}
	artwork := &artworkStub{}
	service, err := NewService(ServiceDependencies{
		Store: store, Music: music, Artwork: artwork, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	_, err = service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate: Candidate{
			ID: "candidate", Name: "Song", AlbumImg: "https://y.qq.com/cover.jpg", Source: SourceQMusic,
		},
		Fields:                 ApplyFields{Title: true, Cover: true},
		Reason:                 "transient cover failure",
		retryTransientOptional: true,
	})
	if !apperror.IsCode(err, apperror.CodeDependencyUnavailable) || store.updateCalls != 0 || artwork.calls != 0 {
		t.Fatalf("error/update/artwork calls = %v/%d/%d", err, store.updateCalls, artwork.calls)
	}
}

func TestApplyKeepsPartialMetadataSuccessForDirectTransientCoverFailure(t *testing.T) {
	albumID := "album"
	metadata := metadataFixture(1)
	store := &storeStub{metadata: metadata, updatedMetadata: metadataFixture(2), albumID: &albumID}
	music := &musicStub{artworkErr: apperror.DependencyUnavailable("artwork host unavailable")}
	service, err := NewService(ServiceDependencies{
		Store: store, Music: music, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}
	result, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate: Candidate{
			ID: "candidate", Name: "Song", AlbumImg: "https://y.qq.com/cover.jpg", Source: SourceQMusic,
		},
		Fields: ApplyFields{Title: true, Cover: true},
		Reason: "direct transient cover failure",
	})
	if err != nil || store.updateCalls != 1 || len(result.Warnings) != 1 {
		t.Fatalf("error/update/warnings = %v/%d/%#v", err, store.updateCalls, result.Warnings)
	}
}

func TestApplyReturnsVersionConflictBeforeSideEffects(t *testing.T) {
	metadata := metadataFixture(5)
	store := &storeStub{metadata: metadata}
	service, _ := NewService(ServiceDependencies{
		Store: store, Music: &musicStub{}, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	_, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 4,
		Candidate:       Candidate{ID: "id", Name: "name", Source: SourceNetease},
		Fields:          ApplyFields{Title: true},
		Reason:          "reason",
	})
	if !apperror.IsCode(err, apperror.CodeVersionConflict) || store.updateCalls != 0 {
		t.Fatalf("error/update calls = %v/%d", err, store.updateCalls)
	}
}

func TestApplyRejectsArchivedTrackBeforeSideEffects(t *testing.T) {
	albumID := "album"
	metadata := metadataFixture(1)
	metadata.TrackStatus = ArchivedTrackStatus
	metadata.Source = &MetadataSource{ID: "source", CanWriteBack: true}
	store := &storeStub{metadata: metadata, albumID: &albumID}
	artwork := &artworkStub{}
	service, _ := NewService(ServiceDependencies{
		Store: store, Music: &musicStub{}, Artwork: artwork, DefaultLibraryDirectory: "music",
	})
	_, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate: Candidate{
			ID: "candidate", Name: "Changed", AlbumImg: "https://example.com/cover.jpg", Source: SourceQMusic,
		},
		Fields:    ApplyFields{Title: true, Cover: true, Overwrite: true},
		WriteBack: true,
		Reason:    "archived track guard",
	})
	applicationError, ok := apperror.As(err)
	if !ok || !IsArchivedTrackError(err) || applicationError.Metadata["trackId"] != "track" {
		t.Fatalf("error = %#v", err)
	}
	if store.updateCalls != 0 || store.writebackCalls != 0 || artwork.calls != 0 {
		t.Fatalf(
			"update/writeback/artwork calls = %d/%d/%d",
			store.updateCalls, store.writebackCalls, artwork.calls,
		)
	}
}

func TestApplyRechecksWritebackEligibilityAfterBatchPreflight(t *testing.T) {
	reason := "The music source is read-only"
	metadata := metadataFixture(1)
	metadata.Source = &MetadataSource{
		ID: "source", CanWriteBack: false, WritebackBlockReason: &reason,
	}
	store := &storeStub{metadata: metadata}
	service, _ := NewService(ServiceDependencies{
		Store: store, Music: &musicStub{}, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	_, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate:       Candidate{ID: "candidate", Name: "Changed", Source: SourceQMusic},
		Fields:          ApplyFields{Title: true, Overwrite: true},
		WriteBack:       true,
		Reason:          "batch state change",
	})
	if !apperror.IsCode(err, apperror.CodeForbidden) || store.updateCalls != 0 || store.writebackCalls != 0 {
		t.Fatalf("error/update/writeback = %v/%d/%d", err, store.updateCalls, store.writebackCalls)
	}
}

func TestApplyCancellationGuardFencesMetadataAndWritebackSideEffects(t *testing.T) {
	cancelled := errors.New("batch cancelled")
	t.Run("metadata update", func(t *testing.T) {
		metadata := metadataFixture(1)
		metadata.Source = &MetadataSource{ID: "source", CanWriteBack: true}
		store := &storeStub{metadata: metadata, updatedMetadata: metadataFixture(2)}
		service, _ := NewService(ServiceDependencies{
			Store: store, Music: &musicStub{}, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
		})
		checks := 0
		_, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
			ExpectedVersion: 1,
			Candidate:       Candidate{ID: "candidate", Name: "Changed", Source: SourceQMusic},
			Fields:          ApplyFields{Title: true, Overwrite: true},
			Reason:          "batch update",
			cancellationCheck: func(context.Context) error {
				checks++
				if checks == 3 {
					return cancelled
				}
				return nil
			},
		})
		if !errors.Is(err, cancelled) || store.updateCalls != 0 || store.writebackCalls != 0 {
			t.Fatalf("error/update/writeback = %v/%d/%d", err, store.updateCalls, store.writebackCalls)
		}
	})

	t.Run("writeback enqueue", func(t *testing.T) {
		metadata := metadataFixture(1)
		metadata.Source = &MetadataSource{ID: "source", CanWriteBack: true}
		updated := metadataFixture(2)
		updated.Source = metadata.Source
		store := &storeStub{metadata: metadata, updatedMetadata: updated}
		service, _ := NewService(ServiceDependencies{
			Store: store, Music: &musicStub{}, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
		})
		checks := 0
		_, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
			ExpectedVersion: 1,
			Candidate:       Candidate{ID: "candidate", Name: "Changed", Source: SourceQMusic},
			Fields:          ApplyFields{Title: true, Overwrite: true},
			WriteBack:       true,
			Reason:          "batch update",
			cancellationCheck: func(context.Context) error {
				checks++
				if checks == 4 {
					return cancelled
				}
				return nil
			},
		})
		if !errors.Is(err, cancelled) || store.updateCalls != 1 || store.writebackCalls != 0 {
			t.Fatalf("error/update/writeback = %v/%d/%d", err, store.updateCalls, store.writebackCalls)
		}
	})
}

func TestApplyAppliesCoverToLatestAlbumWhenAlbumChanges(t *testing.T) {
	oldAlbumID := "00000000-0000-0000-0000-000000000001"
	newAlbumID := "00000000-0000-0000-0000-000000000002"
	metadata := metadataFixture(1)
	metadata.Effective.Album = &[]string{"Old Album"}[0]
	updated := metadata
	updated.Version = 2
	updated.Effective.Album = &[]string{"New Album"}[0]

	store := &storeStub{
		metadata:        metadata,
		updatedMetadata: updated,
		albumID:         &oldAlbumID,
	}
	store.onUpdateMetadata = func(patch MetadataPatch) {
		// Simulates metadata projection moving the track to the new album and deleting the empty old album
		store.albumID = &newAlbumID
	}

	music := &musicStub{
		artwork: DownloadedArtwork{Bytes: []byte{0xff, 0xd8, 0xff, 0x00}, ContentType: "image/jpeg", Extension: "jpg"},
	}
	artwork := &artworkStub{}
	service, err := NewService(ServiceDependencies{
		Store: store, Music: music, Artwork: artwork, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}

	result, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate: Candidate{
			ID: "candidate", Name: "Song", Album: "New Album", AlbumImg: "https://example.com/cover.jpg", Source: SourceQMusic,
		},
		Fields: ApplyFields{Title: true, Album: true, Cover: true, Overwrite: true},
	})
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if artwork.calls != 1 || artwork.albumID != newAlbumID || !result.CoverApplied {
		t.Fatalf("expected artwork applied to new album %s, got calls=%d albumID=%s coverApplied=%v", newAlbumID, artwork.calls, artwork.albumID, result.CoverApplied)
	}
	if !result.Metadata.Effective.HasArtwork {
		t.Fatal("expected result.Metadata.Effective.HasArtwork to be true")
	}
}

func TestApplyAttachesCoverWhenTrackInitiallyHasNoAlbum(t *testing.T) {
	createdAlbumID := "00000000-0000-0000-0000-000000000003"
	metadata := metadataFixture(1)
	metadata.Effective.Album = nil
	updated := metadata
	updated.Version = 2
	updated.Effective.Album = &[]string{"Created Album"}[0]

	store := &storeStub{
		metadata:        metadata,
		updatedMetadata: updated,
		albumID:         nil, // Track has no album before metadata update
	}
	store.onUpdateMetadata = func(patch MetadataPatch) {
		// Simulates metadata projection creating the album for the track
		store.albumID = &createdAlbumID
	}

	music := &musicStub{
		artwork: DownloadedArtwork{Bytes: []byte{0xff, 0xd8, 0xff, 0x00}, ContentType: "image/jpeg", Extension: "jpg"},
	}
	artwork := &artworkStub{}
	service, err := NewService(ServiceDependencies{
		Store: store, Music: music, Artwork: artwork, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}

	result, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate: Candidate{
			ID: "candidate", Name: "Song", Album: "Created Album", AlbumImg: "https://example.com/cover.jpg", Source: SourceQMusic,
		},
		Fields: ApplyFields{Title: true, Album: true, Cover: true, Overwrite: true},
	})
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if artwork.calls != 1 || artwork.albumID != createdAlbumID || !result.CoverApplied {
		t.Fatalf("expected artwork applied to created album %s, got calls=%d albumID=%s coverApplied=%v", createdAlbumID, artwork.calls, artwork.albumID, result.CoverApplied)
	}
	if len(result.Warnings) != 0 {
		t.Fatalf("unexpected warnings: %v", result.Warnings)
	}
}

func TestApplyAcceptsEmptyReason(t *testing.T) {
	metadata := metadataFixture(1)
	updated := metadata
	updated.Version = 2
	store := &storeStub{metadata: metadata, updatedMetadata: updated}
	service, err := NewService(ServiceDependencies{
		Store: store, Music: &musicStub{}, Artwork: &artworkStub{}, DefaultLibraryDirectory: "music",
	})
	if err != nil {
		t.Fatal(err)
	}

	result, err := service.Apply(context.Background(), "admin", "track", ApplyInput{
		ExpectedVersion: 1,
		Candidate:       Candidate{ID: "id", Name: "New Name", Source: SourceNetease},
		Fields:          ApplyFields{Title: true, Overwrite: true},
		Reason:          "", // Empty reason must be accepted
	})
	if err != nil {
		t.Fatalf("unexpected error with empty reason: %v", err)
	}
	if store.updateCalls != 1 || len(result.AppliedFields) == 0 {
		t.Fatalf("expected update to succeed, got calls=%d appliedFields=%v", store.updateCalls, result.AppliedFields)
	}
}

func metadataFixture(version int) TrackMetadata {
	return TrackMetadata{
		TrackID: "track", Version: version,
		Effective: metatags.MetadataSnapshot{
			Title: "", Credits: []metatags.MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
		},
	}
}

type musicStub struct {
	mu                  sync.Mutex
	searchResults       map[Source][]Candidate
	searchErrors        map[Source]error
	searchCalls         []Source
	searchQueries       []string
	artistSearchResults map[Source][]ArtistCandidate
	artistSearchErrors  map[Source]error
	artistSearchCalls   []Source
	lyrics              string
	lyricTiming         sharedlyrics.Timing
	lyricErr            error
	lyricCalls          []lyricCall
	artwork             DownloadedArtwork
	artworkErr          error
	artworkURL          string
}

type lyricCall struct {
	source    Source
	candidate Candidate
	verbatim  bool
}

func (stub *musicStub) Search(_ context.Context, source Source, query string) ([]Candidate, error) {
	stub.mu.Lock()
	stub.searchCalls = append(stub.searchCalls, source)
	stub.searchQueries = append(stub.searchQueries, query)
	items := append([]Candidate(nil), stub.searchResults[source]...)
	err := stub.searchErrors[source]
	stub.mu.Unlock()
	return items, err
}

func (stub *musicStub) SearchArtists(_ context.Context, source Source, _ string) ([]ArtistCandidate, error) {
	stub.mu.Lock()
	defer stub.mu.Unlock()
	stub.artistSearchCalls = append(stub.artistSearchCalls, source)
	return append([]ArtistCandidate(nil), stub.artistSearchResults[source]...), stub.artistSearchErrors[source]
}

func (stub *musicStub) Lyric(_ context.Context, source Source, candidate Candidate, verbatim bool) (LyricResult, error) {
	stub.mu.Lock()
	stub.lyricCalls = append(stub.lyricCalls, lyricCall{source: source, candidate: candidate, verbatim: verbatim})
	stub.mu.Unlock()
	return LyricResult{Content: stub.lyrics, Timing: stub.lyricTiming}, stub.lyricErr
}

func (stub *musicStub) DownloadArtwork(_ context.Context, rawURL string) (DownloadedArtwork, error) {
	stub.artworkURL = rawURL
	return stub.artwork, stub.artworkErr
}

func (stub *musicStub) searchCallSources() []Source {
	stub.mu.Lock()
	defer stub.mu.Unlock()
	return append([]Source(nil), stub.searchCalls...)
}

func (stub *musicStub) searchCallQueries() []string {
	stub.mu.Lock()
	defer stub.mu.Unlock()
	return append([]string(nil), stub.searchQueries...)
}

type artworkStub struct {
	calls                 int
	albumID               string
	artistCalls           int
	artistID              string
	artistExpectedVersion int
	artistOverwrite       bool
	artistContext         context.Context
	err                   error
}

func (stub *artworkStub) ApplyAlbumArtwork(_ context.Context, _, albumID string, _ DownloadedArtwork) error {
	stub.calls++
	stub.albumID = albumID
	return stub.err
}

func (stub *artworkStub) ApplyArtistArtwork(
	ctx context.Context,
	_ string,
	artistID string,
	expectedVersion int,
	overwrite bool,
	_ DownloadedArtwork,
) error {
	stub.artistCalls++
	stub.artistID = artistID
	stub.artistExpectedVersion = expectedVersion
	stub.artistOverwrite = overwrite
	stub.artistContext = ctx
	return stub.err
}

type storeStub struct {
	metadata                 TrackMetadata
	metadataErr              error
	updatedMetadata          TrackMetadata
	patch                    MetadataPatch
	updateCalls              int
	albumID                  *string
	albumErr                 error
	writeback                WritebackJob
	writebackErr             error
	writebackExpectedVersion int
	writebackCalls           int

	validateBatchWritebackErr   error
	validateBatchWritebackItems []BatchItemInput
	validateBatchWritebackCalls int
	createBatchID               string
	createBatchCalls            int
	createBatchInput            CreateBatchInput
	batchJob                    BatchJobRecord
	batchItems                  []BatchItemRecord
	batchErr                    error
	cancelErr                   error
	retryErr                    error
	cancelRequests              int
	retryRequests               int
	recoverCalls                int
	claim                       BatchClaimResult
	claimErr                    error
	cancelled                   bool
	onUpdateMetadata            func(MetadataPatch)
}

func (stub *storeStub) Metadata(context.Context, string) (TrackMetadata, error) {
	return stub.metadata, stub.metadataErr
}

func (stub *storeStub) MetadataBatch(_ context.Context, trackIDs []string) (map[string]TrackMetadata, error) {
	if stub.metadataErr != nil {
		return nil, stub.metadataErr
	}
	result := make(map[string]TrackMetadata, len(trackIDs))
	for _, trackID := range trackIDs {
		metadata := stub.metadata
		if metadata.TrackID == "" {
			metadata.TrackID = trackID
		}
		result[trackID] = metadata
	}
	return result, nil
}

func (stub *storeStub) UpdateMetadata(_ context.Context, _, _ string, _ int, patch MetadataPatch, _ string) (TrackMetadata, error) {
	stub.updateCalls++
	stub.patch = patch
	if stub.onUpdateMetadata != nil {
		stub.onUpdateMetadata(patch)
	}
	return stub.updatedMetadata, nil
}

func (stub *storeStub) TrackAlbumID(context.Context, string) (*string, error) {
	return stub.albumID, stub.albumErr
}

func (stub *storeStub) EnqueueWriteback(_ context.Context, _, _ string, expected int, _ string) (WritebackJob, error) {
	stub.writebackCalls++
	stub.writebackExpectedVersion = expected
	return stub.writeback, stub.writebackErr
}

func (stub *storeStub) ValidateBatchWriteback(_ context.Context, items []BatchItemInput) error {
	stub.validateBatchWritebackCalls++
	stub.validateBatchWritebackItems = append([]BatchItemInput(nil), items...)
	return stub.validateBatchWritebackErr
}

func (stub *storeStub) CreateBatch(_ context.Context, _ string, input CreateBatchInput) (string, error) {
	stub.createBatchCalls++
	stub.createBatchInput = input
	stub.createBatchInput.Items = append([]BatchItemInput(nil), input.Items...)
	return stub.createBatchID, stub.batchErr
}

func (stub *storeStub) Batch(context.Context, string, *time.Time) (BatchJobRecord, []BatchItemRecord, error) {
	return stub.batchJob, stub.batchItems, stub.batchErr
}

func (stub *storeStub) RequestBatchCancel(context.Context, string) error {
	stub.cancelRequests++
	return stub.cancelErr
}

func (stub *storeStub) RetryBatch(context.Context, string) error {
	stub.retryRequests++
	return stub.retryErr
}

func (stub *storeStub) RecoverExpiredBatchItems(context.Context, time.Time) error {
	stub.recoverCalls++
	return nil
}

func (stub *storeStub) ClaimBatchItems(context.Context, string, time.Time, time.Duration, int) (BatchClaimResult, error) {
	return stub.claim, stub.claimErr
}

func (stub *storeStub) RenewBatchItemLease(context.Context, string, string, string, string, time.Time) (BatchLeaseControl, error) {
	return BatchLeaseControl{Owned: true, CancelRequested: stub.cancelled}, nil
}

func (stub *storeStub) BatchCancelRequested(context.Context, string) (bool, error) {
	return stub.cancelled, nil
}

func (stub *storeStub) RetryBatchItem(
	context.Context,
	string,
	string,
	string,
	string,
	*Candidate,
	string,
	time.Time,
	time.Time,
) (BatchLeaseControl, error) {
	return BatchLeaseControl{Owned: true}, nil
}

func (stub *storeStub) CompleteBatchItems(_ context.Context, _, _ string, completions []BatchItemCompletion, _ time.Time) ([]string, error) {
	ids := make([]string, 0, len(completions))
	for _, completion := range completions {
		ids = append(ids, completion.ItemID)
	}
	return ids, nil
}

func (stub *storeStub) ReleaseBatchItem(context.Context, string, string, string, time.Time) error {
	return nil
}

func (stub *storeStub) FinishBatch(context.Context, string, time.Time) (bool, error) {
	return true, nil
}

func containsString(values []string, expected string) bool {
	for _, value := range values {
		if value == expected {
			return true
		}
	}
	return false
}
