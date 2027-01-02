package library

import (
	"context"
	"encoding/json"
	"errors"
	"testing"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/mediadto"
)

type memoryReportStub struct {
	libraryStoreStub
	report ListeningReport
}

func (store *memoryReportStub) Memories(context.Context, MemoryWindow) (ListeningReport, error) {
	return store.report, nil
}

func TestMemoriesProjectsRankingsByIdentityAcrossPeriods(t *testing.T) {
	store := &memoryReportStub{}
	store.report.Month.Artists = []Ranking[mediadto.ArtistSummaryDTO]{
		{ID: "missing", Plays: 9}, {ID: "b", Plays: 7}, {ID: "a", Plays: 4},
	}
	store.report.Year.Artists = []Ranking[mediadto.ArtistSummaryDTO]{{ID: "a", Plays: 21}}
	store.report.AllTime.Albums = []Ranking[mediadto.AlbumSummaryDTO]{{ID: "album", Plays: 42}}
	presenter := &catalogPresenterStub{
		artists: map[string]mediadto.ArtistSummaryDTO{
			"a": {ID: "a", Name: "相同名称"},
			"b": {ID: "b", Name: "相同名称", Artwork: &mediadto.ArtworkDTO{URL: "/photo"}},
		},
		albums: map[string]mediadto.AlbumSummaryDTO{
			"album": {ID: "album", Title: "相同名称", Cover: &mediadto.ArtworkDTO{URL: "/cover"}, TrackCount: 6},
		},
	}
	service := newLibraryTestService(t, store, presenter, &passthroughIdempotency{})
	read := func() (ListeningReport, error) {
		return service.Memories(context.Background(), "owner", "2026-12-28", "UTC")
	}
	report, err := read()
	if err != nil || presenter.artistCalls != 1 || presenter.albumCalls != 1 {
		t.Fatalf("batch projection: %v, %+v", err, presenter)
	}
	artists := report.Month.Artists
	if len(artists) != 2 || artists[0].Item.ID != "b" || artists[0].Item.Artwork == nil ||
		artists[0].Item.Artwork.URL != "/photo" || artists[0].Plays != 7 ||
		artists[1].Item.ID != "a" || artists[1].Item.Artwork != nil || artists[1].Plays != 4 ||
		len(report.Year.Artists) != 1 || report.Year.Artists[0].Plays != 21 {
		t.Fatalf("incorrect artist ranks: %+v, %+v", artists, report.Year.Artists)
	}
	albums := report.AllTime.Albums
	if len(albums) != 1 || albums[0].Item.ID != "album" || albums[0].Item.Cover == nil ||
		albums[0].Item.Cover.URL != "/cover" || albums[0].Item.TrackCount != 6 || albums[0].Plays != 42 {
		t.Fatalf("incorrect album ranks: %+v", albums)
	}
	if report.Month.Albums == nil || report.AllTime.Artists == nil {
		t.Fatal("empty rankings must serialize as arrays")
	}
	if raw, err := json.Marshal(artists[1]); err != nil || string(raw) != `{"item":{"id":"a","name":"相同名称","artwork":null},"plays":4}` {
		t.Fatalf("artist wire format: %s, %v", raw, err)
	}
	failure := errors.New("catalog unavailable")
	presenter.artistErr = failure
	if _, err := read(); !errors.Is(err, failure) {
		t.Fatalf("missing artist error: %v", err)
	}
	presenter.artistErr, presenter.albumErr = nil, failure
	if _, err := read(); !errors.Is(err, failure) {
		t.Fatalf("missing album error: %v", err)
	}
}

func TestInvalidMemoriesInputsAreRejectedBeforeStorage(t *testing.T) {
	s := newLibraryTestService(t, &libraryStoreStub{}, &catalogPresenterStub{}, &passthroughIdempotency{})
	ctx := context.Background()
	id := "00000000-0000-4000-8000-000000000001"
	negative := int64(-1)
	for _, input := range []NoteInput{{Body: "   "}, {Body: "a", PositionMS: &negative}, {Body: "a", TrackID: "bad"}} {
		if _, err := s.SaveNote(ctx, "owner", id, input); !apperror.IsCode(err, apperror.CodeValidationError) {
			t.Fatal(err)
		}
	}
	for _, pair := range [][2]string{{"2026-02-29", "UTC"}, {"2026-05-15", "../other"}} {
		if _, err := s.Memories(ctx, "owner", pair[0], pair[1]); !apperror.IsCode(err, apperror.CodeValidationError) {
			t.Fatal(err)
		}
	}
	if _, err := s.recordPlayback(ctx, "owner", id, RecordPlaybackInput{PlaybackSessionID: id, ListenedMS: -1}); !apperror.IsCode(err, apperror.CodeValidationError) {
		t.Fatal(err)
	}
	if !apperror.IsCode(noteError(ErrNoteConflict), apperror.CodeVersionConflict) {
		t.Fatal("missing conflict response")
	}
}
