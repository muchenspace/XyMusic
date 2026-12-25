package library

import (
	"context"
	"testing"

	"xymusic/server/internal/shared/apperror"
)

func TestInvalidMemoriesInputsAreRejectedBeforeStorage(t *testing.T) {
	s := newLibraryTestService(t, &libraryStoreStub{}, &trackPresenterStub{}, &passthroughIdempotency{})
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
