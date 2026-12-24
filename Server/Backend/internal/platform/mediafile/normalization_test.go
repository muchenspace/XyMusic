package mediafile

import (
	"reflect"
	"testing"

	"xymusic/server/internal/shared/apperror"
	metatags "xymusic/server/internal/shared/metadata"
)

func TestMetadataValidationRejectsInvalidRelationshipsAndUnknownFields(t *testing.T) {
	base := validSnapshotValue()
	base["trackNumber"] = nil
	base["trackTotal"] = 10
	if _, err := metatags.NormalizeMetadataSnapshot(base); !apperror.IsCode(err, apperror.CodeValidationError) {
		t.Fatalf("track total error=%v", err)
	}
	if _, err := metatags.NormalizeMetadataPatch(map[string]any{"unknown": true}); !apperror.IsCode(err, apperror.CodeValidationError) {
		t.Fatalf("unknown error=%v", err)
	}
	if _, err := metatags.UpdateMetadataOverrides(metatags.MetadataOverrides{}, map[string]any{}); !apperror.IsCode(err, apperror.CodeValidationError) {
		t.Fatalf("empty patch error=%v", err)
	}
}

func TestMetadataLyricsRequireConsistentTiming(t *testing.T) {
	tests := []struct {
		name   string
		lyrics map[string]any
	}{
		{
			name:   "missing timing",
			lyrics: map[string]any{"content": "plain text", "format": "PLAIN", "language": "und"},
		},
		{
			name:   "plain word timing",
			lyrics: map[string]any{"content": "plain text", "format": "PLAIN", "language": "und", "timing": "WORD", "offsetTenths": -99999},
		},
		{
			name:   "incomplete word timing",
			lyrics: map[string]any{"content": "[00:01.00]<00:01.00>word\n[00:02.00]line", "format": "LRC", "language": "und", "timing": "WORD", "offsetTenths": -99999},
		},
		{
			name:   "word content declared as line",
			lyrics: map[string]any{"content": "[00:01.00]<00:01.00>word", "format": "LRC", "language": "und", "timing": "LINE", "offsetTenths": 0},
		},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			value := validSnapshotValue()
			value["lyrics"] = test.lyrics
			if _, err := metatags.NormalizeMetadataSnapshot(value); !apperror.IsCode(err, apperror.CodeValidationError) {
				t.Fatalf("NormalizeMetadataSnapshot() error = %v", err)
			}
		})
	}
}

func TestNormalizeMetadataRejectsNonCanonicalLyricTiming(t *testing.T) {
	lyricsValue := func(timing string) map[string]any {
		return map[string]any{
			"content": "[00:01.00]<00:01.00>word", "format": "LRC", "language": "und", "timing": timing,
		}
	}
	for _, timing := range []string{"word", " WORD "} {
		t.Run("snapshot_"+timing, func(t *testing.T) {
			value := validSnapshotValue()
			value["lyrics"] = lyricsValue(timing)
			if _, err := metatags.NormalizeMetadataSnapshot(value); !apperror.IsCode(err, apperror.CodeValidationError) {
				t.Fatalf("NormalizeMetadataSnapshot() timing %q error = %v", timing, err)
			}
		})
		t.Run("overrides_"+timing, func(t *testing.T) {
			if _, err := metatags.NormalizeMetadataOverrides(map[string]any{"lyrics": lyricsValue(timing)}); !apperror.IsCode(err, apperror.CodeValidationError) {
				t.Fatalf("NormalizeMetadataOverrides() timing %q error = %v", timing, err)
			}
		})
	}
}

func TestMetadataOverridesForTargetAndChangedFields(t *testing.T) {
	raw, err := metatags.NormalizeMetadataSnapshot(validSnapshotValue())
	if err != nil {
		t.Fatal(err)
	}
	target := raw
	target.Title = "Changed"
	target.Genres = []string{"Rock"}
	overrides, err := metatags.MetadataOverridesForTarget(raw, target)
	if err != nil {
		t.Fatal(err)
	}
	if !reflect.DeepEqual(metatags.SortedOverrideFields(overrides), []string{"title", "genres"}) {
		t.Fatalf("overrides=%#v", overrides)
	}
	if !reflect.DeepEqual(metatags.MetadataChangedFields(raw, target), []string{"title", "genres"}) {
		t.Fatalf("changed=%v", metatags.MetadataChangedFields(raw, target))
	}
}

func validSnapshotValue() map[string]any {
	return map[string]any{
		"title":        "Song",
		"credits":      []any{map[string]any{"name": "Artist", "role": "PRIMARY"}},
		"albumArtists": []any{"Artist"}, "album": nil, "releaseDate": nil,
		"trackNumber": nil, "trackTotal": nil, "discNumber": nil, "discTotal": nil,
		"genres": []any{}, "bpm": nil, "isrc": nil, "comment": nil,
		"copyright": nil, "lyrics": nil, "hasArtwork": false,
	}
}
