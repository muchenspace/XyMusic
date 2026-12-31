package admintagscrapingadapter

import (
	"testing"

	"xymusic/server/internal/shared/apperror"
	metatags "xymusic/server/internal/shared/metadata"
)

func TestDecodeMetadataDocumentsRejectsStoredLyricsWithMismatchedTiming(t *testing.T) {
	_, err := metatags.DecodeDocument(
		[]byte(`{"title":"Sample","credits":[{"name":"Artist","role":"PRIMARY"}],"genres":[],"lyrics":{"content":"[00:01.00]line","format":"LRC","language":"und","timing":"WORD"}}`),
		[]byte(`{}`),
	)
	if !apperror.IsCode(err, apperror.CodeInternalError) {
		t.Fatalf("DecodeDocument() error = %v, want internal error", err)
	}
}

func TestApplyOverridesRejectsStoredLyricsWithMismatchedTiming(t *testing.T) {
	raw := metatags.MetadataSnapshot{
		Title: "Sample", Credits: []metatags.MetadataCredit{{Name: "Artist", Role: metatags.CreditPrimary}},
		AlbumArtists: []string{"Artist"}, Genres: []string{},
		Lyrics: &metatags.MetadataLyrics{
			Content: "[00:01.00]line", Format: "LRC", Language: "und", Timing: "LINE",
		},
	}
	overrides := map[string]any{
		"lyrics": map[string]any{
			"content": "[00:01.00]line", "format": "LRC", "language": "und", "timing": "WORD",
		},
	}
	rawJSON, err := metatags.EncodeJSON(raw)
	if err != nil {
		t.Fatal(err)
	}
	overridesJSON, err := metatags.EncodeJSON(overrides)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := metatags.DecodeDocument(rawJSON, []byte("{}")); err != nil {
		t.Fatalf("bad fixture: %v", err)
	}
	_, err = metatags.DecodeDocument(rawJSON, overridesJSON)
	if !apperror.IsCode(err, apperror.CodeInternalError) {
		t.Fatalf("DecodeDocument() error = %v, want internal error", err)
	}
}
