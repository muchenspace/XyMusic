package adminsources

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

var ErrScanRootUnavailable = errors.New("the scan root is unavailable or changed during the scan")

// scanRootIdentity records the directory selected for discovery. File.Stat
// captures its identity on Windows, where path Stat may defer reading it.
type scanRootIdentity struct {
	path         string
	resolvedPath string
	metadata     os.FileInfo
}

func openScanRoot(path string) (*scanRootIdentity, error) {
	resolved, err := filepath.EvalSymlinks(path)
	if err != nil {
		return nil, fmt.Errorf("%w: %w", ErrScanRootUnavailable, err)
	}
	directory, err := os.Open(resolved)
	if err != nil {
		return nil, fmt.Errorf("%w: %w", ErrScanRootUnavailable, err)
	}
	defer directory.Close()
	metadata, err := directory.Stat()
	if err != nil {
		return nil, fmt.Errorf("%w: %w", ErrScanRootUnavailable, err)
	}
	if !metadata.IsDir() {
		return nil, ErrScanRootUnavailable
	}
	return &scanRootIdentity{path: path, resolvedPath: resolved, metadata: metadata}, nil
}

func (root *scanRootIdentity) verify() error {
	current, err := os.Stat(root.path)
	if err != nil {
		return fmt.Errorf("%w: %w", ErrScanRootUnavailable, err)
	}
	if !current.IsDir() || !os.SameFile(root.metadata, current) {
		return ErrScanRootUnavailable
	}
	return nil
}
