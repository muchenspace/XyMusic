package adminmutation

import (
	"context"
	"errors"
	"testing"

	"xymusic/server/internal/shared/apperror"
)

func TestUpsertLyricsRejectsMissingOrInconsistentTimingBeforeStore(t *testing.T) {
	tests := []struct {
		name    string
		format  string
		timing  string
		content string
	}{
		{name: "missing timing", format: "LRC", content: "[00:01.00]line"},
		{name: "plain word timing", format: "PLAIN", timing: "WORD", content: "plain lyrics"},
		{name: "incomplete word timing", format: "LRC", timing: "WORD", content: "[00:01.00]<00:01.00>word\n[00:02.00]line"},
		{name: "word content declared as line", format: "LRC", timing: "LINE", content: "[00:01.00]<00:01.00>word"},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			store := &lyricsValidationStoreStub{}
			service := newBatchServiceForTest(t, store)
			_, err := service.UpsertLyrics(context.Background(), "track", LyricsInput{
				ExpectedVersion: 1,
				Language:        "und",
				Format:          test.format,
				Timing:          test.timing,
				OffsetTenths:    new(int64),
				Content:         OptionalString{Set: true, Value: test.content},
				IsDefault:       OptionalBool{Set: true, Value: true},
			})
			if !apperror.IsCode(err, apperror.CodeValidationError) || store.calls != 0 {
				t.Fatalf("UpsertLyrics() error/calls = %v/%d", err, store.calls)
			}
		})
	}
}

func TestUpsertLyricsRejectsNonCanonicalTimingBeforeStore(t *testing.T) {
	for _, timing := range []string{"word", " WORD "} {
		t.Run(timing, func(t *testing.T) {
			store := &lyricsValidationStoreStub{}
			service := newBatchServiceForTest(t, store)
			_, err := service.UpsertLyrics(context.Background(), "track", LyricsInput{
				ExpectedVersion: 1,
				Language:        "und",
				Format:          "LRC",
				Timing:          timing,
				OffsetTenths:    new(int64),
				Content:         OptionalString{Set: true, Value: "[00:01.00]<00:01.00>word"},
				IsDefault:       OptionalBool{Set: true, Value: true},
			})
			if !apperror.IsCode(err, apperror.CodeValidationError) || store.calls != 0 {
				t.Fatalf("UpsertLyrics() timing %q error/calls = %v/%d", timing, err, store.calls)
			}
		})
	}
}

type lyricsValidationStoreStub struct {
	Store
	calls int
}

func (store *lyricsValidationStoreStub) UpsertLyrics(context.Context, string, LyricsInput) (StoredLyric, error) {
	store.calls++
	return StoredLyric{}, errors.New("unexpected lyric store call")
}

func TestUpsertLyricsNormalizesOptionalTranslationAndRomanization(t *testing.T) {
	var captured LyricsInput
	store := &lyricsTranslationStoreStub{
		onUpsert: func(_ context.Context, _ string, input LyricsInput) (StoredLyric, error) {
			captured = input
			return StoredLyric{
				ID: "lyric-1", Language: input.Language, Format: input.Format, Timing: input.Timing,
				OffsetTenths: *input.OffsetTenths,
				Content:      input.Content.Value, Translation: input.Translation.Value, Romanization: input.Romanization.Value,
				IsDefault: input.IsDefault.Value, TrackVersion: 2,
			}, nil
		},
	}
	service := newBatchServiceForTest(t, store)
	rawTrans := "  [00:01.00]你好\r\n"
	rawRoma := "  [00:01.00]kon ni chi wa\r\n"
	dto, err := service.UpsertLyrics(context.Background(), "track", LyricsInput{
		ExpectedVersion: 1,
		Language:        "ja",
		Format:          "LRC",
		Timing:          "LINE",
		OffsetTenths:    new(int64(5008)),
		Content:         OptionalString{Set: true, Value: "[00:01.00]こんにちは"},
		Translation:     OptionalNullableString{Set: true, Value: &rawTrans},
		Romanization:    OptionalNullableString{Set: true, Value: &rawRoma},
		IsDefault:       OptionalBool{Set: true, Value: true},
	})
	if err != nil {
		t.Fatal(err)
	}
	if dto.OffsetTenths != 5008 || captured.Translation.Value == nil || *captured.Translation.Value != "[00:01.00]你好" ||
		dto.Translation == nil || *dto.Translation != "[00:01.00]你好" ||
		captured.Romanization.Value == nil || *captured.Romanization.Value != "[00:01.00]kon ni chi wa" ||
		dto.Romanization == nil || *dto.Romanization != "[00:01.00]kon ni chi wa" {
		t.Fatalf("captured=%#v dto=%#v", captured, dto)
	}
}

type lyricsTranslationStoreStub struct {
	Store
	onUpsert func(context.Context, string, LyricsInput) (StoredLyric, error)
}

func (store *lyricsTranslationStoreStub) UpsertLyrics(ctx context.Context, trackID string, input LyricsInput) (StoredLyric, error) {
	return store.onUpsert(ctx, trackID, input)
}
