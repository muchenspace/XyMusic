// Package webassets adapts the configured admin bundle to the HTTP file interface.
package webassets

import (
	"io/fs"
	"net/http"
	"os"
	"path/filepath"
	"strings"

	"xymusic/server/internal/platform/fsguard"
)

type Directory struct{ root string }

func New(root string) (*Directory, error) {
	absolute, err := filepath.Abs(root)
	if err != nil {
		return nil, err
	}
	return &Directory{root: filepath.Clean(absolute)}, nil
}

func (d *Directory) Open(name string) (http.File, error) {
	if strings.Contains(name, ":") {
		return nil, fs.ErrInvalid
	}
	path, err := fsguard.ResolveContained(d.root, name, false)
	if err != nil {
		return nil, fs.ErrInvalid
	}
	return os.Open(path)
}
