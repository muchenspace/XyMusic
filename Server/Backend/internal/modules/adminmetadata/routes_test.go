package adminmetadata

import "testing"

func TestMetadataRejectsInvalidOffsetOrCompetingTags(t *testing.T) {
	for _, invalid := range []any{nil, 1.5, "123", true} {
		if _, err := inputLyrics(map[string]any{
			"content": "[00:01.00]Line", "language": "und", "format": "LRC", "timing": "LINE", "offsetTenths": invalid,
		}); err == nil {
			t.Fatalf("accepted invalid offset %#v", invalid)
		}
	}
	if _, err := inputLyrics(map[string]any{
		"content": "[offset:500]\n[00:01.00]Line", "language": "und", "format": "LRC", "timing": "LINE", "offsetTenths": 10,
	}); err == nil {
		t.Fatal("accepted two offset sources")
	}
}
