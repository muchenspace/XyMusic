package adminsourcesadapter

import (
	"fmt"
	"os"
	"path/filepath"
	"testing"

	"xymusic/server/internal/modules/adminsources"
)

func TestLibrarySourcePathsResolveRelativeToExecutableRoot(t *testing.T) {
	root := t.TempDir()
	music := filepath.Join(root, "music")
	child := filepath.Join(music, "Album")
	if err := os.MkdirAll(child, 0o755); err != nil {
		t.Fatal(err)
	}
	mutation, err := adminsources.ValidateRootInput(root, OSRootProbe{}, adminsources.RootMutation{
		Name: " Music ", Path: "music", Mode: adminsources.RootModeReadOnly, Enabled: true,
		IncludePatterns: []string{}, ExcludePatterns: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	if mutation.Name != "Music" || mutation.Path != music || mutation.NormalizedPath != adminsources.NormalizeRootPath(music) {
		t.Fatalf("validated mutation=%+v", mutation)
	}
	resolved, directories, err := adminsources.ReadBrowseDirectories(OSDirectoryBrowser{}, root, "music")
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
	resolved, directories, err := adminsources.ReadBrowseDirectories(OSDirectoryBrowser{}, root, "")
	if err != nil {
		t.Fatal(err)
	}
	if resolved != root || len(directories) != 505 ||
		directories[0].Name != "dir-000" || directories[504].Name != "dir-504" {
		t.Fatalf("browse=%q len=%d", resolved, len(directories))
	}
}
