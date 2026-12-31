package configstore

import (
	"fmt"
	"path/filepath"
	"runtime"
	"strings"

	"xymusic/server/internal/config"
)

func Host() config.Host {
	return config.Host{Platform: runtime.GOOS, Architecture: runtime.GOARCH, Version: runtime.Version(), Processors: runtime.GOMAXPROCS(0)}
}

func (paths Paths) ResolveRuntime(cfg config.Config, root string) (config.Config, error) {
	absRoot, err := filepath.Abs(root)
	if err != nil {
		return config.Config{}, fmt.Errorf("resolve executable root: %w", err)
	}
	resolve := func(candidate, name string) (string, error) {
		candidate = strings.TrimSpace(candidate)
		if err := config.ValidatePath(candidate, name); err != nil {
			return "", err
		}
		return paths.Resolve(absRoot, candidate), nil
	}
	resolveExecutable := func(candidate, name string) (string, error) {
		candidate = strings.TrimSpace(candidate)
		if err := config.ValidatePath(candidate, name); err != nil {
			return "", err
		}
		return paths.ResolveExecutable(absRoot, candidate), nil
	}
	if cfg.Paths.MigrationsDirectory, err = resolve(cfg.Paths.MigrationsDirectory, "MIGRATIONS_DIRECTORY"); err != nil {
		return config.Config{}, err
	}
	if cfg.Paths.AdminWebDirectory, err = resolve(cfg.Paths.AdminWebDirectory, "ADMIN_WEB_DIRECTORY"); err != nil {
		return config.Config{}, err
	}
	if cfg.Paths.MediaToolsDirectory, err = resolve(cfg.Paths.MediaToolsDirectory, "MEDIA_TOOLS_DIRECTORY"); err != nil {
		return config.Config{}, err
	}
	if cfg.Paths.LocalMusicDirectory, err = resolve(cfg.Paths.LocalMusicDirectory, "LOCAL_MUSIC_DIRECTORY"); err != nil {
		return config.Config{}, err
	}
	if cfg.Paths.MediaAssetDirectory, err = resolve(cfg.Paths.MediaAssetDirectory, "MEDIA_ASSET_DIRECTORY"); err != nil {
		return config.Config{}, err
	}
	if cfg.Media.FFmpegPath, err = resolveExecutable(cfg.Media.FFmpegPath, "FFMPEG_PATH"); err != nil {
		return config.Config{}, err
	}
	if cfg.Media.FFprobePath, err = resolveExecutable(cfg.Media.FFprobePath, "FFPROBE_PATH"); err != nil {
		return config.Config{}, err
	}
	cfg.LocalLibrary.Directory = cfg.Paths.LocalMusicDirectory
	cfg.MediaStorage.AssetDirectory = cfg.Paths.MediaAssetDirectory
	return cfg, nil
}

// Paths interprets configured values using the host's native path conventions.
type Paths struct{}

func (Paths) Resolve(root, value string) string {
	if filepath.IsAbs(value) {
		return filepath.Clean(value)
	}
	return filepath.Join(root, value)
}

func (p Paths) ResolveExecutable(root, value string) string {
	if filepath.Base(value) == value && filepath.VolumeName(value) == "" {
		return value
	}
	return p.Resolve(root, value)
}

func (Paths) ConfiguredTool(directory, detected string) string {
	if filepath.IsAbs(directory) {
		return detected
	}
	return filepath.Join(directory, filepath.Base(detected))
}

func (Paths) ToolPath(directory, name string) string {
	if runtime.GOOS == "windows" {
		name += ".exe"
	}
	return filepath.Join(directory, name)
}
