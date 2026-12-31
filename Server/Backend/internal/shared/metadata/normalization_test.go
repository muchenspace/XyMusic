package metadata

import (
	"reflect"
	"testing"
)

func TestNormalizeMetadataSnapshotAndOverrides(t *testing.T) {
	snapshot, err := NormalizeMetadataSnapshot(map[string]any{
		"title": "  Song\tTitle  ",
		"credits": []any{
			map[string]any{"name": "Artist", "role": "PRIMARY"},
			map[string]any{"name": " artist ", "role": "PRIMARY"},
			map[string]any{"name": "Writer", "role": "COMPOSER"},
		},
		"albumArtists": []string{"Artist", " artist "},
		"album":        "Album", "releaseDate": "2026-07",
		"trackNumber": 2, "trackTotal": 10,
		"discNumber": 1, "discTotal": 2,
		"genres": []any{"Rock", " rock ", "Pop"}, "bpm": 120.126,
		"isrc": "us-abc-1234567", "comment": " line 1\r\nline 2\rline 3 ",
		"copyright":  nil,
		"lyrics":     map[string]any{"content": " lyric\r\nline 2\r", "format": "PLAIN", "language": "EN-us", "timing": "LINE", "offsetTenths": 0},
		"hasArtwork": true,
	})
	if err != nil {
		t.Fatal(err)
	}
	if snapshot.Title != "Song Title" || len(snapshot.Credits) != 2 ||
		!reflect.DeepEqual(snapshot.AlbumArtists, []string{"Artist"}) ||
		!reflect.DeepEqual(snapshot.Genres, []string{"Rock", "Pop"}) ||
		snapshot.BPM == nil || *snapshot.BPM != 120.13 ||
		snapshot.ISRC == nil || *snapshot.ISRC != "USABC1234567" ||
		snapshot.Comment == nil || *snapshot.Comment != "line 1\nline 2\nline 3" ||
		snapshot.Lyrics == nil || snapshot.Lyrics.Language != "en-us" ||
		snapshot.Lyrics.Content != "lyric\nline 2" {
		t.Fatalf("snapshot=%+v", snapshot)
	}

	patch, err := NormalizeMetadataPatch(map[string]any{
		"album": nil, "trackNumber": 3, "bpm": 99.5, "comment": " note ",
	})
	if err != nil {
		t.Fatal(err)
	}
	next, err := UpdateMetadataOverrides(MetadataOverrides{"genres": []any{"Old"}}, patch)
	if err != nil {
		t.Fatal(err)
	}
	if next["album"] != nil || next["trackNumber"] != 3 || next["bpm"] != 99.5 ||
		next["comment"] != "note" {
		t.Fatalf("overrides=%#v", next)
	}
	if _, exists := next["genres"]; !exists {
		t.Fatalf("existing override was unexpectedly removed: %#v", next)
	}
	effective, err := ApplyMetadataOverrides(snapshot, next)
	if err != nil {
		t.Fatal(err)
	}
	if effective.Album != nil || effective.TrackNumber == nil || *effective.TrackNumber != 3 ||
		effective.HasArtwork != snapshot.HasArtwork {
		t.Fatalf("effective=%+v", effective)
	}
}

func TestStoredEditRoundTripsAllOptionalFieldsWithoutAliasing(t *testing.T) {
	source := []byte(`{"title":"Sample","credits":[{"role":"PRIMARY","name":"Artist"}],"genres":[],"hasArtwork":true}`)
	override := []byte(`{"album":"Album","albumArtists":["Editor"],"releaseDate":"2026-01-03","trackNumber":1,"discNumber":1,"discTotal":2,"trackTotal":12,
        "bpm":78.52,"isrc":"USABC1234567","comment":"kept","copyright":"Artist","lyrics":{"content":"Line","language":"en","timing":"LINE","format":"PLAIN","offsetTenths":0,"translation":"Text","romanization":"Copy"}}`)
	document, err := DecodeDocument(source, override)
	if err != nil {
		t.Fatal(err)
	}
	patch := MetadataOverrides{}
	for key := range document.Overrides {
		if key != "albumArtists" && key != "comment" {
			patch[key] = nil
		}
	}
	change, err := document.PrepareChange("track", 3, patch)
	if err != nil {
		t.Fatal(err)
	}
	if !change.AlbumChanged() || change.CreditsChanged() || change.Previous.TrackTotal == nil || change.Effective.TrackNumber != nil || change.Effective.Lyrics != nil || !change.Effective.HasArtwork {
		t.Fatalf("unexpected edit: %+v", change)
	}
	if len(MetadataChangedFields(change.Previous, change.Effective)) != len(patch) {
		t.Fatal("missing changed field")
	}
	if len(document.Overrides) == 0 || document.Overrides["trackNumber"] != 1 || document.Overrides["lyrics"] == nil {
		t.Fatal("mutated source overrides")
	}
	if _, err := document.PrepareChange("track", 3, document.Overrides); err == nil {
		t.Fatal("unchanged edit accepted")
	}
	restored, err := MetadataOverridesForTarget(change.Effective, change.Previous)
	if err != nil {
		t.Fatal(err)
	}
	next, err := ApplyMetadataOverrides(change.Effective, restored)
	if err != nil || !MetadataSnapshotsEqual(next, change.Previous) {
		t.Fatalf("round trip error=%v next=%+v", err, next)
	}
	if _, err := document.PrepareChange("track", 3, MetadataOverrides{"unknown": true}); err == nil {
		t.Fatal("unknown metadata field accepted")
	}
}
