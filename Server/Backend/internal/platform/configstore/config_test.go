package configstore

import (
	"errors"
	"os"
	"path/filepath"
	"testing"

	"xymusic/server/internal/config"
)

func TestStoreDistinguishesMissingAndMalformedFiles(t *testing.T) {
	store := NewStore(filepath.Join(t.TempDir(), ".env"))
	if _, err := store.Load(); !errors.Is(err, config.ErrNotConfigured) {
		t.Fatalf("expected first-run state, got %v", err)
	}
	if err := os.WriteFile(store.Path, []byte("this is invalid\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := store.Load(); err == nil || errors.Is(err, config.ErrNotConfigured) {
		t.Fatalf("expected malformed configuration, got %v", err)
	}
}

func TestStoreRoundTrip(t *testing.T) {
	cfg, err := Host().Parse(map[string]string{})
	if err != nil {
		t.Fatal(err)
	}
	store := NewStore(filepath.Join(t.TempDir(), ".env"))
	if err := store.Save(cfg); err != nil {
		t.Fatal(err)
	}
	loaded, err := store.Load()
	if err != nil {
		t.Fatal(err)
	}
	if loaded.Database.URL != cfg.Database.URL || loaded.Paths.MediaAssetDirectory != cfg.Paths.MediaAssetDirectory {
		t.Fatalf("round trip mismatch: %#v", loaded)
	}
}

func TestStoreRecoverPromotesCompletedNextFile(t *testing.T) {
	cfg, err := Host().Parse(map[string]string{})
	if err != nil {
		t.Fatal(err)
	}
	directory := t.TempDir()
	store := NewStore(filepath.Join(directory, ".env"))
	nextStore := NewStore(store.Path + ".next")
	if err := nextStore.Save(cfg); err != nil {
		t.Fatal(err)
	}
	// Save writes atomically to the requested .next path itself.
	if err := store.Recover(); err != nil {
		t.Fatal(err)
	}
	if _, err := store.Load(); err != nil {
		t.Fatalf("recovered configuration could not be loaded: %v", err)
	}
}

func TestStoreClearRemovesRecoveryArtifacts(t *testing.T) {
	store := NewStore(filepath.Join(t.TempDir(), ".env"))
	for _, path := range []string{store.Path, store.Path + ".next", store.Path + ".backup"} {
		if err := os.WriteFile(path, []byte("temporary"), 0o600); err != nil {
			t.Fatal(err)
		}
	}
	if err := store.Clear(); err != nil {
		t.Fatal(err)
	}
	for _, path := range []string{store.Path, store.Path + ".next", store.Path + ".backup"} {
		if _, err := os.Stat(path); !errors.Is(err, os.ErrNotExist) {
			t.Fatalf("artifact still exists: %s", path)
		}
	}
}

func TestRelativePathsAreResolvedAtRuntime(t *testing.T) {
	cfg, err := Host().Parse(map[string]string{"LOCAL_MUSIC_DIRECTORY": "library"})
	if err != nil {
		t.Fatal(err)
	}
	if cfg.Paths.LocalMusicDirectory != "library" {
		t.Fatalf("parse changed relative path: %s", cfg.Paths.LocalMusicDirectory)
	}
	root := t.TempDir()
	resolved, err := (Paths{}).ResolveRuntime(cfg, root)
	if err != nil {
		t.Fatal(err)
	}
	if resolved.Paths.LocalMusicDirectory != filepath.Join(root, "library") {
		t.Fatalf("unexpected resolved path: %s", resolved.Paths.LocalMusicDirectory)
	}
}

func TestMediaExecutablesSupportPathAbsoluteAndRelativeValues(t *testing.T) {
	root := t.TempDir()
	cfg, err := Host().Parse(map[string]string{
		"MEDIA_TOOLS_MODE": "ADVANCED",
		"FFMPEG_PATH":      "",
		"FFPROBE_PATH":     filepath.Join("tools", "ffprobe-custom"),
	})
	if err != nil {
		t.Fatal(err)
	}
	resolved, err := (Paths{}).ResolveRuntime(cfg, root)
	if err != nil {
		t.Fatal(err)
	}
	if resolved.Media.FFmpegPath != "ffmpeg" {
		t.Fatalf("blank FFmpeg path did not use PATH: %q", resolved.Media.FFmpegPath)
	}
	if resolved.Media.FFprobePath != filepath.Join(root, "tools", "ffprobe-custom") {
		t.Fatalf("relative FFprobe path was not rooted: %q", resolved.Media.FFprobePath)
	}
}
