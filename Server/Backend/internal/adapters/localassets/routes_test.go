package localassetsadapter

import (
	"path/filepath"
	"testing"

	"xymusic/server/internal/platform/localmedia"
)

func TestNewCleanerValidatesDependencies(t *testing.T) {
	if _, err := NewCleaner(nil, nil); err == nil {
		t.Fatal("expected cleaner dependency validation error")
	}
	tempDir := t.TempDir()
	mediaStore, err := localmedia.NewStore(filepath.Join(tempDir, "assets"), 1)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := NewCleaner(nil, mediaStore); err == nil {
		t.Fatal("expected cleaner database validation error")
	}
}
