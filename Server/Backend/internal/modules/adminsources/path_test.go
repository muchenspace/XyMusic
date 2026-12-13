package adminsources

import (
	"fmt"
	"os"
	"path/filepath"
	"testing"
)

func TestLibrarySourcePathsResolveRelativeToExecutableRoot(t *testing.T) {
	root := t.TempDir()
	music := filepath.Join(root, "music")
	child := filepath.Join(music, "Album")
	if err := os.MkdirAll(child, 0o755); err != nil {
		t.Fatal(err)
	}
	mutation, err := validateRootInput(root, OSRootProbe{}, RootMutation{
		Name: " Music ", Path: "music", Mode: RootModeReadOnly, Enabled: true,
		IncludePatterns: []string{}, ExcludePatterns: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	if mutation.Name != "Music" || mutation.Path != music || mutation.NormalizedPath != normalizeRootPath(music) {
		t.Fatalf("validated mutation=%+v", mutation)
	}
	resolved, directories, err := readBrowseDirectories(OSDirectoryBrowser{}, root, "music")
	if err != nil {
		t.Fatal(err)
	}
	if resolved != music || len(directories) != 1 || directories[0].Path != child {
		t.Fatalf("browse=%q %+v", resolved, directories)
	}
}

func TestReadBrowseDirectoriesSortsWithoutTruncation(t *testing.T) {
	root := t.TempDir()
	for index := 0; index < 505; index++ {
		name := fmt.Sprintf("dir-%03d", index)
		if err := os.Mkdir(filepath.Join(root, name), 0o755); err != nil {
			t.Fatal(err)
		}
	}
	resolved, directories, err := readBrowseDirectories(OSDirectoryBrowser{}, root, "")
	if err != nil {
		t.Fatal(err)
	}
	if resolved != root || len(directories) != 505 ||
		directories[0].Name != "dir-000" || directories[504].Name != "dir-504" {
		t.Fatalf("browse=%q len=%d", resolved, len(directories))
	}
}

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
		pattern, err := compileLibraryGlob(item.pattern)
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
