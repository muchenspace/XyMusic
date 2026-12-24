package adminsources

import "testing"

func TestLibraryGlobMatchesLegacyDoubleStarSemantics(t *testing.T) {
	tests := []struct {
		pattern string
		match   []string
		reject  []string
	}{
		{"**/*.flac", []string{"song.flac", "album/song.flac"}, []string{"song.mp3"}},
		{"Album/?rack*.mp3", []string{"Album/Track 1.mp3"}, []string{"Album/sub/Track.mp3"}},
		{"music/**", []string{"music/a.mp3", "music/sub/a.flac"}, []string{"other/a.mp3"}},
	}
	for _, item := range tests {
		pattern, err := CompileLibraryGlob(item.pattern)
		if err != nil {
			t.Fatal(err)
		}
		for _, value := range item.match {
			if !pattern.MatchString(value) {
				t.Errorf("%q should match %q", item.pattern, value)
			}
		}
		for _, value := range item.reject {
			if pattern.MatchString(value) {
				t.Errorf("%q should reject %q", item.pattern, value)
			}
		}
	}
}
