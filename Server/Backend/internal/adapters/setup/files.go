package setupadapter

import (
	"errors"
	"os"
	"path/filepath"

	"xymusic/server/internal/platform/configstore"
)

type InstallationFiles struct{ configstore.Paths }

func (InstallationFiles) IsDirectory(path string) (bool, error) {
	info, err := os.Stat(path)
	if err != nil {
		return false, err
	}
	return info.IsDir(), nil
}

func (InstallationFiles) IndexAvailable(directory string) error {
	info, err := os.Stat(filepath.Join(directory, "index.html"))
	if err != nil {
		return err
	}
	if !info.Mode().IsRegular() {
		return errors.New("admin index must be a regular file")
	}
	return nil
}

func (f InstallationFiles) FindTool(directory, name string) (string, error) {
	path := f.ToolPath(directory, name)
	info, err := os.Stat(path)
	if err != nil {
		return "", err
	}
	if !info.Mode().IsRegular() {
		return "", errors.New("tool must be a regular file")
	}
	return path, nil
}
