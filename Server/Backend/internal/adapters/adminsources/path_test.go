package adminsourcesadapter

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"testing"

	"xymusic/server/internal/platform/libraryfs"
	"xymusic/server/internal/shared/libraryroot"
)

func TestLibrarySourcePathsResolveRelativeToExecutableRoot(t *testing.T) {
	root := t.TempDir()
	music := filepath.Join(root, "music")
	child := filepath.Join(music, "Album")
	if err := os.MkdirAll(child, 0o755); err != nil {
		t.Fatal(err)
	}
	mutation, err := libraryroot.Validate(root, libraryfs.Probe{}, libraryroot.Spec{
		Name: " Music ", Path: "music", Mode: libraryroot.ReadOnly, Enabled: true,
		IncludePatterns: []string{}, ExcludePatterns: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	if mutation.Name != "Music" || mutation.Path != music || mutation.NormalizedPath != libraryfs.RootKey(music) {
		t.Fatalf("validated mutation=%+v", mutation)
	}
	resolved := mutation.Path
	directories, total, err := (OSDirectoryBrowser{}).List(t.Context(), resolved, "", 100)
	if err != nil {
		t.Fatal(err)
	}
	if resolved != music || total != 1 || len(directories) != 1 || directories[0].Path != child {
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
	resolved := root
	directories, total, err := (OSDirectoryBrowser{}).List(t.Context(), resolved, "", 505)
	if err != nil {
		t.Fatal(err)
	}
	if resolved != root || total != 505 || len(directories) != 505 ||
		directories[0].Name != "dir-000" || directories[504].Name != "dir-504" {
		t.Fatalf("browse=%q len=%d", resolved, len(directories))
	}
	page, total, err := (OSDirectoryBrowser{}).List(t.Context(), root, "dir-299", 25)
	if err != nil || total != 505 || len(page) != 25 || page[0].Name != "dir-300" || page[24].Name != "dir-324" {
		t.Fatalf("bounded browse page=%v total=%d err=%v", page, total, err)
	}
	ctx, cancel := context.WithCancel(t.Context())
	cancel()
	if _, _, err := (OSDirectoryBrowser{}).List(ctx, root, "", 10); !errors.Is(err, context.Canceled) {
		t.Fatalf("cancelled page: %v", err)
	}
}
