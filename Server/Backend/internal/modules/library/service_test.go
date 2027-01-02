package library

import (
	"context"
	"encoding/base64"
	"errors"
	"reflect"
	"strings"
	"testing"
	"time"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/mediadto"
	"xymusic/server/internal/shared/mutationresult"
	"xymusic/server/internal/shared/pagination"
)

func TestListFavoritesPreservesSortCursorAndTrackPresenterShape(t *testing.T) {
	favoritedAt := time.Date(2026, 7, 16, 1, 2, 3, 456_000_000, time.UTC)
	calls := 0
	store := &libraryStoreStub{
		listFavorites: func(_ context.Context, query ListFavoritesQuery) ([]FavoriteRecord, error) {
			calls++
			if query.UserID != "user-1" || query.Sort != FavoriteSortTitleAsc || query.Limit != 2 {
				t.Fatalf("favorite query = %#v", query)
			}
			if calls == 1 {
				if query.After != nil {
					t.Fatalf("first cursor = %#v", query.After)
				}
				return []FavoriteRecord{
					{TrackID: "track-1", FavoritedAt: favoritedAt, NormalizedTitle: "alpha"},
					{TrackID: "track-2", FavoritedAt: favoritedAt.Add(-time.Hour), NormalizedTitle: "beta"},
				}, nil
			}
			if query.After == nil || query.After.Title == nil || *query.After.Title != "alpha" || query.After.TrackID != "track-1" {
				t.Fatalf("decoded favorite cursor = %#v", query.After)
			}
			return []FavoriteRecord{}, nil
		},
	}
	presenter := &catalogPresenterStub{summaries: map[string]mediadto.TrackSummaryDTO{
		"track-1": testTrack("track-1", true),
		"track-2": testTrack("track-2", true),
	}}
	service := newLibraryTestService(t, store, presenter, &passthroughIdempotency{})
	limit := 1
	first, err := service.ListFavorites(context.Background(), "user-1", ListFavoritesInput{
		Sort:  FavoriteSortTitleAsc,
		Limit: &limit,
	})
	if err != nil {
		t.Fatal(err)
	}
	if len(first.Items) != 1 || first.NextCursor == nil {
		t.Fatalf("favorite page = %#v", first)
	}
	payload, err := base64.RawURLEncoding.DecodeString(strings.Split(*first.NextCursor, ".")[0])
	if err != nil || !strings.Contains(string(payload), `"scope":"favorites:user-1:TITLE_ASC","value":{"title":"alpha","trackId":"track-1"}`) {
		t.Fatalf("favorite cursor payload = %s, %v", payload, err)
	}
	if first.Items[0].Track.Title != "Title track-1" || !first.Items[0].Track.IsFavorite || first.Items[0].FavoritedAt != "2026-07-16T01:02:03.456Z" {
		t.Fatalf("favorite item = %#v", first.Items[0])
	}
	if !reflect.DeepEqual(presenter.lastIDs, []string{"track-1"}) {
		t.Fatalf("presenter IDs = %#v", presenter.lastIDs)
	}
	if _, err := service.ListFavorites(context.Background(), "user-1", ListFavoritesInput{
		Sort: FavoriteSortTitleAsc, Limit: &limit, Cursor: *first.NextCursor,
	}); err != nil {
		t.Fatalf("round-trip cursor: %v", err)
	}
	if _, err := service.ListFavorites(context.Background(), "other-user", ListFavoritesInput{
		Sort: FavoriteSortTitleAsc, Limit: &limit, Cursor: *first.NextCursor,
	}); !apperror.IsCode(err, apperror.CodeInvalidCursor) {
		t.Fatalf("cross-user cursor error = %v", err)
	}
}

func TestListFavoritesFavoritedDescCursorUsesTimestampAndDescendingTieBreaker(t *testing.T) {
	favoritedAt := time.Date(2026, 7, 16, 1, 2, 3, 456_789_000, time.UTC)
	tiedFavorite := FavoriteRecord{TrackID: "track-1", FavoritedAt: favoritedAt, NormalizedTitle: "one"}
	store := &libraryStoreStub{
		listFavorites: func(_ context.Context, query ListFavoritesQuery) ([]FavoriteRecord, error) {
			if query.After == nil {
				return []FavoriteRecord{
					{TrackID: "track-2", FavoritedAt: favoritedAt, NormalizedTitle: "two"},
					tiedFavorite,
				}, nil
			}
			if query.After.CreatedAt == nil || !query.After.CreatedAt.Equal(favoritedAt) || query.After.TrackID != "track-2" || query.After.Title != nil {
				t.Fatalf("descending cursor must carry %s and track-2, got time %v and track %q", favoritedAt, query.After.CreatedAt, query.After.TrackID)
			}
			return []FavoriteRecord{tiedFavorite}, nil
		},
	}
	presenter := &catalogPresenterStub{summaries: map[string]mediadto.TrackSummaryDTO{
		"track-2": testTrack("track-2", true),
		"track-1": testTrack("track-1", true),
	}}
	service := newLibraryTestService(t, store, presenter, &passthroughIdempotency{})
	limit := 1
	first, err := service.ListFavorites(context.Background(), "user-1", ListFavoritesInput{
		Sort: FavoriteSortFavoritedDesc, Limit: &limit,
	})
	if err != nil || len(first.Items) != 1 || first.NextCursor == nil {
		t.Fatalf("first page = %#v, %v", first, err)
	}
	if first.Items[0].Track.ID != "track-2" || first.Items[0].FavoritedAt != "2026-07-16T01:02:03.456Z" {
		t.Fatalf("favorite item = %#v", first.Items[0])
	}
	payload, err := base64.RawURLEncoding.DecodeString(strings.Split(*first.NextCursor, ".")[0])
	if err != nil || !strings.Contains(string(payload), `"value":{"createdAt":"2026-07-16T01:02:03.456789Z","trackId":"track-2"}`) {
		t.Fatalf("descending cursor payload = %s, %v", payload, err)
	}
	second, err := service.ListFavorites(context.Background(), "user-1", ListFavoritesInput{
		Sort: FavoriteSortFavoritedDesc, Limit: &limit, Cursor: *first.NextCursor,
	})
	if err != nil || len(second.Items) != 1 || second.Items[0].Track.ID != "track-1" || second.NextCursor != nil {
		t.Fatalf("second page = %#v, %v", second, err)
	}
}

func TestAddAndRemoveFavoriteIdempotencyAndNotFoundRules(t *testing.T) {
	favoritedAt := time.Date(2026, 7, 15, 4, 5, 6, 789_000_000, time.UTC)
	addCalls := 0
	removeCalls := 0
	store := &libraryStoreStub{
		playableTrackExists: func(context.Context, string) (bool, error) { return true, nil },
		trackExists:         func(context.Context, string) (bool, error) { return true, nil },
		addFavorite: func(context.Context, string, string) (time.Time, error) {
			addCalls++
			return favoritedAt, nil
		},
		removeFavorite: func(context.Context, string, string) error {
			removeCalls++
			return nil
		},
	}
	presenter := &catalogPresenterStub{summaries: map[string]mediadto.TrackSummaryDTO{"track-1": testTrack("track-1", true)}}
	service := newLibraryTestService(t, store, presenter, &passthroughIdempotency{})
	for attempt := 0; attempt < 2; attempt++ {
		item, err := service.AddFavorite(context.Background(), "user-1", "track-1")
		if err != nil || item.FavoritedAt != "2026-07-15T04:05:06.789Z" {
			t.Fatalf("AddFavorite() = %#v, %v", item, err)
		}
	}
	for attempt := 0; attempt < 2; attempt++ {
		if err := service.RemoveFavorite(context.Background(), "user-1", "track-1"); err != nil {
			t.Fatal(err)
		}
	}
	if addCalls != 2 || removeCalls != 2 {
		t.Fatalf("favorite calls = %d/%d", addCalls, removeCalls)
	}
	store.playableTrackExists = func(context.Context, string) (bool, error) { return false, nil }
	if _, err := service.AddFavorite(context.Background(), "user-1", "missing"); !apperror.IsCode(err, apperror.CodeResourceNotFound) {
		t.Fatalf("missing playable track error = %v", err)
	}
	store.trackExists = func(context.Context, string) (bool, error) { return false, nil }
	if err := service.RemoveFavorite(context.Background(), "user-1", "missing"); !apperror.IsCode(err, apperror.CodeResourceNotFound) {
		t.Fatalf("missing track delete error = %v", err)
	}
}

func TestListHistoryPaginatesByStoredRowsAndOmitsUnpresentableTracks(t *testing.T) {
	playedAt := time.Date(2026, 7, 16, 2, 0, 0, 123_456_000, time.UTC)
	updatedAt := playedAt.Add(time.Minute)
	boundary := playedAt.Add(-time.Hour)
	tiedHistory := HistoryRecord{TrackID: "track-after", LastPlayedAt: boundary, UpdatedAt: updatedAt}
	calls := 0
	store := &libraryStoreStub{
		listHistory: func(_ context.Context, query ListHistoryQuery) ([]HistoryRecord, error) {
			calls++
			if query.UserID != "user-1" || query.Limit != 3 {
				t.Fatalf("history query = %#v", query)
			}
			if calls == 2 {
				if query.After == nil || query.After.TrackID != "track-archived" {
					t.Fatalf("history cursor = %#v", query.After)
				}
				if !query.After.LastPlayedAt.Equal(boundary) {
					t.Fatalf("cursor sort key = %s, want %s", query.After.LastPlayedAt, boundary)
				}
				return []HistoryRecord{tiedHistory}, nil
			}
			return []HistoryRecord{
				{TrackID: "track-visible", LastPositionMS: 321, PlayCount: 4, LastPlayedAt: playedAt, Completed: true, UpdatedAt: updatedAt},
				{TrackID: "track-archived", LastPlayedAt: boundary, UpdatedAt: updatedAt},
				tiedHistory,
			}, nil
		},
	}
	presenter := &catalogPresenterStub{summaries: map[string]mediadto.TrackSummaryDTO{
		"track-visible": testTrack("track-visible", false),
		"track-after":   testTrack("track-after", false),
	}}
	service := newLibraryTestService(t, store, presenter, &passthroughIdempotency{})
	limit := 2
	result, err := service.ListHistory(context.Background(), "user-1", ListHistoryInput{Limit: &limit})
	if err != nil {
		t.Fatal(err)
	}
	if len(result.Items) != 1 || result.NextCursor == nil {
		t.Fatalf("history page = %#v", result)
	}
	payload, err := base64.RawURLEncoding.DecodeString(strings.Split(*result.NextCursor, ".")[0])
	if err != nil || !strings.Contains(string(payload), `"scope":"history:user-1","value":{"lastPlayedAt":"2026-07-16T01:00:00.123456Z","trackId":"track-archived"}`) {
		t.Fatalf("history cursor payload = %s, %v", payload, err)
	}
	item := result.Items[0]
	if item.LastPositionMS != 321 || item.PlayCount != 4 || !item.Completed || item.LastPlayedAt != "2026-07-16T02:00:00.123Z" || item.UpdatedAt != "2026-07-16T02:01:00.123Z" {
		t.Fatalf("history item = %#v", item)
	}
	second, err := service.ListHistory(context.Background(), "user-1", ListHistoryInput{Limit: &limit, Cursor: *result.NextCursor})
	if err != nil || len(second.Items) != 1 || second.Items[0].Track.ID != tiedHistory.TrackID || second.NextCursor != nil {
		t.Fatalf("second history page = %#v, %v", second, err)
	}
}

func TestLibraryTimeCursorsRoundTripTimestamps(t *testing.T) {
	service := newLibraryTestService(t, &libraryStoreStub{}, &catalogPresenterStub{}, &passthroughIdempotency{})
	want := time.Date(2026, 7, 16, 1, 2, 3, 456_000_000, time.UTC)

	t.Run("favorite", func(t *testing.T) {
		const scope = "favorites:user-1:FAVORITED_DESC"
		encoded, err := service.encodeFavoriteCursor(scope, FavoriteSortFavoritedDesc, FavoriteRecord{
			TrackID: "track-1", FavoritedAt: want,
		})
		if err != nil {
			t.Fatal(err)
		}
		decoded, err := service.decodeFavoriteCursor(scope, FavoriteSortFavoritedDesc, encoded)
		if err != nil || decoded == nil || decoded.TrackID != "track-1" || decoded.CreatedAt == nil || !decoded.CreatedAt.Equal(want) {
			t.Fatalf("decode favorite cursor = %#v, %v", decoded, err)
		}
	})

	t.Run("history", func(t *testing.T) {
		const scope = "history:user-1"
		encoded, err := pagination.EncodeCursor(service.cursors, scope, historyCursorValue{
			TrackID: "track-1", LastPlayedAt: want.UTC().Format(time.RFC3339Nano),
		})
		if err != nil {
			t.Fatal(err)
		}
		decoded, err := service.decodeHistoryCursor(scope, encoded)
		if err != nil || decoded == nil || decoded.TrackID != "track-1" || !decoded.LastPlayedAt.Equal(want) {
			t.Fatalf("decode history cursor = %#v, %v", decoded, err)
		}
	})
}

func TestRecordPlaybackPreservesEventOrderingPlayCountAndCompleted(t *testing.T) {
	now := time.Date(2026, 7, 16, 8, 0, 0, 0, time.UTC)
	store := newPlaybackStateStore()
	presenter := &catalogPresenterStub{summaries: map[string]mediadto.TrackSummaryDTO{"track-1": testTrack("track-1", false)}}
	idempotency := &passthroughIdempotency{}
	service := newLibraryTestServiceAt(t, store, presenter, idempotency, now)
	sessionOne := "00000000-0000-0000-0000-000000000001"
	sessionTwo := "00000000-0000-0000-0000-000000000002"
	record := func(key, session string, position int64, at time.Time, event PlaybackEvent) HistoryItemDTO {
		t.Helper()
		result, err := service.RecordPlayback(context.Background(), "user-1", "track-1", key, RecordPlaybackInput{
			PlaybackSessionID: session,
			PositionMS:        position,
			OccurredAt:        at.Format(time.RFC3339Nano),
			Event:             event,
		})
		if err != nil {
			t.Fatal(err)
		}
		return result.Body
	}
	started := record("started-1", sessionOne, 100, now.Add(-5*time.Minute), PlaybackEventStarted)
	if started.PlayCount != 1 || started.Completed {
		t.Fatalf("initial STARTED = %#v", started)
	}
	progress := record("progress-1", sessionOne, 40, now.Add(-4*time.Minute), PlaybackEventProgress)
	if progress.PlayCount != 1 || progress.LastPositionMS != 40 {
		t.Fatalf("backward seek PROGRESS = %#v", progress)
	}
	completed := record("completed-1", sessionOne, 1_000, now.Add(-3*time.Minute), PlaybackEventCompleted)
	if !completed.Completed || completed.PlayCount != 1 {
		t.Fatalf("COMPLETED = %#v", completed)
	}
	stale := record("stale-1", sessionTwo, 1, now.Add(-4*time.Minute), PlaybackEventPaused)
	if !stale.Completed || stale.LastPositionMS != 1_000 || stale.LastPlayedAt != completed.LastPlayedAt {
		t.Fatalf("stale event overwrote history = %#v", stale)
	}
	sameSession := record("started-same", sessionOne, 0, now.Add(-2*time.Minute), PlaybackEventStarted)
	if sameSession.PlayCount != 1 || sameSession.Completed {
		t.Fatalf("same-session STARTED = %#v", sameSession)
	}
	newSession := record("started-new", sessionTwo, 0, now.Add(-time.Minute), PlaybackEventStarted)
	if newSession.PlayCount != 2 {
		t.Fatalf("new-session STARTED = %#v", newSession)
	}
	if idempotency.lastInput.Scope != "library.history:track-1" || idempotency.lastInput.ActorID != "user-1" || idempotency.lastInput.Key != "started-new" {
		t.Fatalf("idempotency input = %#v", idempotency.lastInput)
	}
	if _, err := service.RecordPlayback(context.Background(), "user-1", "track-1", "future-key", RecordPlaybackInput{
		PlaybackSessionID: sessionOne,
		OccurredAt:        now.Add(5*time.Minute + time.Millisecond).Format(time.RFC3339Nano),
		Event:             PlaybackEventProgress,
	}); !apperror.IsCode(err, apperror.CodeValidationError) {
		t.Fatalf("future event error = %v", err)
	}
}

func TestRecordPlaybackReturnsIdempotentReplayWithoutRepeatingSideEffect(t *testing.T) {
	store := newPlaybackStateStore()
	presenter := &catalogPresenterStub{summaries: map[string]mediadto.TrackSummaryDTO{"track-1": testTrack("track-1", false)}}
	idempotency := &replayIdempotency{body: HistoryItemDTO{Track: testTrack("track-1", false), PlayCount: 7}}
	service := newLibraryTestService(t, store, presenter, idempotency)
	result, err := service.RecordPlayback(context.Background(), "user-1", "track-1", "replay-key", RecordPlaybackInput{})
	if err != nil || !result.Replayed || result.Body.PlayCount != 7 {
		t.Fatalf("replay = %#v, %v", result, err)
	}
	if store.upsertCalls != 0 || presenter.calls != 0 {
		t.Fatalf("replay repeated operation: upsert/presenter = %d/%d", store.upsertCalls, presenter.calls)
	}
}

func TestPlaybackSnapshotProjectsOtherDeviceQueueBySlot(t *testing.T) {
	ctx := context.Background()
	device := PlaybackDevice{UserID: "listener", InstallationID: "phone", Platform: "ANDROID"}
	var stored *PlaybackSnapshotRecord
	current := true
	store := &libraryStoreStub{
		confirmPlayback: func(_ context.Context, receiver PlaybackDevice, input ConfirmPlaybackInput) (bool, error) {
			if receiver != device || input.Claim || input.Revision != stored.Revision || input.PauseID != stored.PauseID {
				t.Fatalf("unexpected confirmation %#v for %#v", input, receiver)
			}
			return current, nil
		},
		getSnapshot: func(_ context.Context, receiver PlaybackDevice, filter PlaybackSnapshotFilter) (*PlaybackSnapshotRecord, error) {
			if receiver != device || filter != (PlaybackSnapshotFilter{}) {
				t.Fatalf("snapshot owner/filter = %#v / %#v", receiver, filter)
			}
			return stored, nil
		},
	}
	presenter := &catalogPresenterStub{summaries: map[string]mediadto.TrackSummaryDTO{
		"a": testTrack("a", true),
		"b": testTrack("b", false),
	}}
	service := newLibraryTestService(t, store, presenter, &passthroughIdempotency{})
	assertEmpty := func() {
		t.Helper()
		result, err := service.GetPlaybackSnapshot(ctx, device, PlaybackSnapshotFilter{})
		if err != nil || result.Snapshot != nil {
			t.Fatalf("expected no resumable snapshot, got %#v, %v", result, err)
		}
	}
	assertEmpty()
	stored = &PlaybackSnapshotRecord{
		PlaybackSnapshotWrite: PlaybackSnapshotWrite{
			Device: device, QueueID: "queue", TrackIDs: []string{"a", "missing", "b", "a"},
			State: SnapshotPaused, PauseID: "00000000-0000-0000-0000-000000000043",
			CurrentIndex: 3, PositionMS: 75, OccurredAt: time.Date(2026, 7, 16, 8, 0, 0, 123_000_000, time.UTC),
		},
		Revision: 42,
	}
	assertEmpty()
	if presenter.calls != 0 {
		t.Fatal("same-device snapshot looked up track metadata")
	}
	stored.Device = PlaybackDevice{UserID: device.UserID, InstallationID: "computer", Platform: "WINDOWS"}
	for _, state := range []SnapshotState{SnapshotPlaying, SnapshotInactive, SnapshotCompleted} {
		stored.State = state
		assertEmpty()
	}
	stored.State, stored.Claimed = SnapshotPaused, true
	assertEmpty()
	stored.Claimed = false
	response, err := service.GetPlaybackSnapshot(ctx, device, PlaybackSnapshotFilter{})
	if err != nil {
		t.Fatal(err)
	}
	snapshot := response.Snapshot
	if snapshot == nil || snapshot.CurrentIndex != 2 || snapshot.SourcePlatform != "WINDOWS" ||
		snapshot.QueueID != "queue" || snapshot.Revision != 42 || snapshot.PositionMS != 75 ||
		snapshot.OccurredAt != "2026-07-16T08:00:00.123Z" || snapshot.State != SnapshotPaused || snapshot.PauseID != stored.PauseID ||
		!reflect.DeepEqual(snapshot.Tracks, []mediadto.TrackSummaryDTO{testTrack("a", true), testTrack("b", false), testTrack("a", true)}) {
		t.Fatalf("projected snapshot = %#v", snapshot)
	}
	current = false
	assertEmpty()
	current = true
	stored.CurrentIndex = 1
	assertEmpty()
	stored.CurrentIndex = 4
	assertEmpty()
}

func TestSavePlaybackSnapshotValidatesQueueAndMapsProgressConflicts(t *testing.T) {
	ctx := context.Background()
	device := PlaybackDevice{UserID: "listener", InstallationID: "phone", Platform: "ANDROID"}
	var writes []PlaybackSnapshotWrite
	var writeErr error
	store := &libraryStoreStub{upsertSnapshot: func(_ context.Context, write PlaybackSnapshotWrite) error {
		writes = append(writes, write)
		return writeErr
	}}
	service := newLibraryTestService(t, store, &catalogPresenterStub{}, &passthroughIdempotency{})
	const trackID = "00000000-0000-0000-0000-000000000010"
	valid := SavePlaybackSnapshotInput{
		QueueID: "00000000-0000-0000-0000-000000000020", TrackIDs: []string{trackID, trackID},
		CurrentIndex: 1, PositionMS: 75, OccurredAt: "2026-07-16T08:00:00Z", State: SnapshotCompleted,
	}
	for name, mutate := range map[string]func(*SavePlaybackSnapshotInput){
		"missing state":      func(v *SavePlaybackSnapshotInput) { v.State = "" },
		"missing pause id":   func(v *SavePlaybackSnapshotInput) { v.State = SnapshotPaused },
		"unexpected pause":   func(v *SavePlaybackSnapshotInput) { v.PauseID = trackID },
		"invalid queue":      func(v *SavePlaybackSnapshotInput) { v.QueueID = "queue" },
		"invalid track":      func(v *SavePlaybackSnapshotInput) { v.TrackIDs = []string{trackID, "track"} },
		"empty full queue":   func(v *SavePlaybackSnapshotInput) { v.TrackIDs = []string{} },
		"out of bounds":      func(v *SavePlaybackSnapshotInput) { v.CurrentIndex = 2 },
		"negative index":     func(v *SavePlaybackSnapshotInput) { v.CurrentIndex = -1 },
		"negative position":  func(v *SavePlaybackSnapshotInput) { v.PositionMS = -1 },
		"unsafe position":    func(v *SavePlaybackSnapshotInput) { v.PositionMS = MaximumSafeJSONInteger + 1 },
		"invalid event time": func(v *SavePlaybackSnapshotInput) { v.OccurredAt = "invalid" },
		"future event time":  func(v *SavePlaybackSnapshotInput) { v.OccurredAt = "2026-07-16T08:06:00Z" },
	} {
		input := valid
		mutate(&input)
		err := service.SavePlaybackSnapshot(ctx, device, input)
		if !apperror.IsCode(err, apperror.CodeValidationError) || len(writes) != 0 {
			t.Fatalf("%s: error = %v, writes = %#v", name, err, writes)
		}
	}
	if err := service.SavePlaybackSnapshot(ctx, device, valid); err != nil {
		t.Fatal(err)
	}
	if len(writes) != 1 || writes[0].Device != device || writes[0].QueueID != valid.QueueID ||
		!reflect.DeepEqual(writes[0].TrackIDs, valid.TrackIDs) || writes[0].CurrentIndex != 1 ||
		writes[0].PositionMS != valid.PositionMS || writes[0].State != SnapshotCompleted {
		t.Fatalf("snapshot writes = %#v", writes)
	}
	progress := valid
	progress.TrackIDs = nil
	writeErr = ErrSnapshotQueueMismatch
	if err := service.SavePlaybackSnapshot(ctx, device, progress); !apperror.IsCode(err, apperror.CodeVersionConflict) {
		t.Fatalf("missing queue error = %v", err)
	}
	writeErr = ErrSnapshotIndex
	if err := service.SavePlaybackSnapshot(ctx, device, progress); !apperror.IsCode(err, apperror.CodeValidationError) {
		t.Fatalf("invalid progress index error = %v", err)
	}
}

func newLibraryTestService(t *testing.T, store Store, catalog CatalogPresenter, idempotency Idempotency) *Service {
	return newLibraryTestServiceAt(t, store, catalog, idempotency, time.Date(2026, 7, 16, 8, 0, 0, 0, time.UTC))
}

func newLibraryTestServiceAt(
	t *testing.T,
	store Store,
	catalog CatalogPresenter,
	idempotency Idempotency,
	now time.Time,
) *Service {
	t.Helper()
	service, err := NewService(ServiceDependencies{
		LocateZone:  time.LoadLocation,
		Repository:  store,
		Cursors:     pagination.NewCursorCodec("library-test-cursor-secret"),
		Catalog:     catalog,
		Idempotency: idempotency,
		Clock:       fixedLibraryClock{now: now},
	})
	if err != nil {
		t.Fatal(err)
	}
	return service
}

type fixedLibraryClock struct{ now time.Time }

func (clock fixedLibraryClock) Now() time.Time { return clock.now }

type catalogPresenterStub struct {
	artists                 map[string]mediadto.ArtistSummaryDTO
	albums                  map[string]mediadto.AlbumSummaryDTO
	artistCalls, albumCalls int
	artistErr, albumErr     error
	summaries               map[string]mediadto.TrackSummaryDTO
	err                     error
	calls                   int
	lastIDs                 []string
}

func (presenter *catalogPresenterStub) TrackSummaries(
	_ context.Context,
	_ string,
	trackIDs []string,
) ([]mediadto.TrackSummaryDTO, error) {
	presenter.calls++
	presenter.lastIDs = append([]string(nil), trackIDs...)
	if presenter.err != nil {
		return nil, presenter.err
	}
	result := make([]mediadto.TrackSummaryDTO, 0, len(trackIDs))
	for _, id := range trackIDs {
		if item, found := presenter.summaries[id]; found {
			result = append(result, item)
		}
	}
	return result, nil
}

func (p *catalogPresenterStub) ArtistSummaries(_ context.Context, _ []string) (map[string]mediadto.ArtistSummaryDTO, error) {
	p.artistCalls++
	return p.artists, p.artistErr
}

func (p *catalogPresenterStub) AlbumSummaries(_ context.Context, _ []string) (map[string]mediadto.AlbumSummaryDTO, error) {
	p.albumCalls++
	return p.albums, p.albumErr
}

type passthroughIdempotency struct {
	lastInput IdempotencyInput
}

func (adapter *passthroughIdempotency) ExecutePlayback(
	_ context.Context,
	input IdempotencyInput,
	operation func() (HistoryItemDTO, error),
) (mutationresult.Result[HistoryItemDTO], error) {
	adapter.lastInput = input
	body, err := operation()
	return mutationresult.Result[HistoryItemDTO]{Body: body}, err
}

type replayIdempotency struct{ body HistoryItemDTO }

func (adapter *replayIdempotency) ExecutePlayback(
	context.Context,
	IdempotencyInput,
	func() (HistoryItemDTO, error),
) (mutationresult.Result[HistoryItemDTO], error) {
	return mutationresult.Result[HistoryItemDTO]{Body: adapter.body, Replayed: true}, nil
}

type libraryStoreStub struct {
	MemoriesStore
	listFavorites       func(context.Context, ListFavoritesQuery) ([]FavoriteRecord, error)
	playableTrackExists func(context.Context, string) (bool, error)
	trackExists         func(context.Context, string) (bool, error)
	addFavorite         func(context.Context, string, string) (time.Time, error)
	removeFavorite      func(context.Context, string, string) error
	listHistory         func(context.Context, ListHistoryQuery) ([]HistoryRecord, error)
	upsertPlayback      func(context.Context, PlaybackWrite) (HistoryRecord, error)
	getSnapshot         func(context.Context, PlaybackDevice, PlaybackSnapshotFilter) (*PlaybackSnapshotRecord, error)
	upsertSnapshot      func(context.Context, PlaybackSnapshotWrite) error
	confirmPlayback     func(context.Context, PlaybackDevice, ConfirmPlaybackInput) (bool, error)
}

func (store *libraryStoreStub) GetPlaybackSnapshot(ctx context.Context, device PlaybackDevice, filter PlaybackSnapshotFilter) (*PlaybackSnapshotRecord, error) {
	if store.getSnapshot == nil {
		return nil, errors.New("unexpected GetPlaybackSnapshot call")
	}
	return store.getSnapshot(ctx, device, filter)
}

func (store *libraryStoreStub) ConfirmPlayback(ctx context.Context, device PlaybackDevice, input ConfirmPlaybackInput) (bool, error) {
	if store.confirmPlayback == nil {
		return false, errors.New("unexpected playback confirmation")
	}
	return store.confirmPlayback(ctx, device, input)
}

func (store *libraryStoreStub) UpsertPlaybackSnapshot(ctx context.Context, input PlaybackSnapshotWrite) error {
	if store.upsertSnapshot == nil {
		return errors.New("unexpected UpsertPlaybackSnapshot call")
	}
	return store.upsertSnapshot(ctx, input)
}

func (store *libraryStoreStub) ListFavorites(ctx context.Context, query ListFavoritesQuery) ([]FavoriteRecord, error) {
	if store.listFavorites == nil {
		return nil, errors.New("unexpected ListFavorites call")
	}
	return store.listFavorites(ctx, query)
}

func (store *libraryStoreStub) PlayableTrackExists(ctx context.Context, trackID string) (bool, error) {
	if store.playableTrackExists == nil {
		return false, errors.New("unexpected PlayableTrackExists call")
	}
	return store.playableTrackExists(ctx, trackID)
}

func (store *libraryStoreStub) TrackExists(ctx context.Context, trackID string) (bool, error) {
	if store.trackExists == nil {
		return false, errors.New("unexpected TrackExists call")
	}
	return store.trackExists(ctx, trackID)
}

func (store *libraryStoreStub) AddFavorite(ctx context.Context, userID, trackID string) (time.Time, error) {
	if store.addFavorite == nil {
		return time.Time{}, errors.New("unexpected AddFavorite call")
	}
	return store.addFavorite(ctx, userID, trackID)
}

func (store *libraryStoreStub) RemoveFavorite(ctx context.Context, userID, trackID string) error {
	if store.removeFavorite == nil {
		return errors.New("unexpected RemoveFavorite call")
	}
	return store.removeFavorite(ctx, userID, trackID)
}

func (store *libraryStoreStub) ListHistory(ctx context.Context, query ListHistoryQuery) ([]HistoryRecord, error) {
	if store.listHistory == nil {
		return nil, errors.New("unexpected ListHistory call")
	}
	return store.listHistory(ctx, query)
}

func (store *libraryStoreStub) UpsertPlayback(ctx context.Context, input PlaybackWrite) (HistoryRecord, error) {
	if store.upsertPlayback == nil {
		return HistoryRecord{}, errors.New("unexpected UpsertPlayback call")
	}
	return store.upsertPlayback(ctx, input)
}

type playbackStateStore struct {
	libraryStoreStub
	history     *HistoryRecord
	upsertCalls int
}

func newPlaybackStateStore() *playbackStateStore {
	store := &playbackStateStore{}
	store.upsertPlayback = store.writePlayback
	return store
}

func (store *playbackStateStore) writePlayback(_ context.Context, input PlaybackWrite) (HistoryRecord, error) {
	store.upsertCalls++
	if store.history == nil {
		count := int64(0)
		if input.Event == PlaybackEventStarted {
			count = 1
		}
		store.history = &HistoryRecord{
			TrackID: input.TrackID, LastPositionMS: input.PositionMS, PlayCount: count,
			LastPlayedAt: input.OccurredAt, Completed: input.Event == PlaybackEventCompleted,
			LastPlaybackSessionID: input.PlaybackSessionID, UpdatedAt: input.UpdatedAt,
		}
		return *store.history, nil
	}
	if store.history.LastPlayedAt.After(input.OccurredAt) {
		return *store.history, nil
	}
	if input.Event == PlaybackEventStarted && store.history.LastPlaybackSessionID != input.PlaybackSessionID {
		store.history.PlayCount++
	}
	store.history.LastPositionMS = input.PositionMS
	store.history.LastPlayedAt = input.OccurredAt
	store.history.Completed = input.Event == PlaybackEventCompleted
	store.history.LastPlaybackSessionID = input.PlaybackSessionID
	store.history.UpdatedAt = input.UpdatedAt
	return *store.history, nil
}

func testTrack(id string, favorite bool) mediadto.TrackSummaryDTO {
	return mediadto.TrackSummaryDTO{
		ID: id, Title: "Title " + id, Artists: []mediadto.ArtistReferenceDTO{},
		DurationMS: 123, DiscNumber: 1, IsFavorite: favorite,
		PublishedAt: "2026-07-01T00:00:00.000Z",
	}
}
