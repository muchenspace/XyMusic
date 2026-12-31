package libraryfs

import (
	"errors"
	"io"
	"os"
	"path/filepath"
	"runtime"
	"strings"

	"golang.org/x/text/unicode/norm"

	"xymusic/server/internal/shared/libraryroot"
)

type Probe struct{}

func (Probe) Resolve(root, candidate string) (libraryroot.Location, error) {
	if !filepath.IsAbs(candidate) {
		candidate = filepath.Join(root, candidate)
	}
	absolute, err := filepath.Abs(candidate)
	if err != nil {
		return libraryroot.Location{}, err
	}
	path := filepath.Clean(absolute)
	name := filepath.Base(path)
	if name == "." || name == string(filepath.Separator) {
		name = ""
	}
	return libraryroot.Location{Path: path, Key: RootKey(path), Name: name}, nil
}

func (Probe) IsDirectory(path string) (bool, error) {
	info, err := os.Stat(path)
	if err != nil {
		return false, err
	}
	return info.IsDir(), nil
}

func (Probe) Readable(path string) error {
	opened, err := os.Open(path)
	if err != nil {
		return err
	}
	_, readErr := opened.Readdirnames(1)
	closeErr := opened.Close()
	if (readErr != nil && !errors.Is(readErr, io.EOF)) || closeErr != nil {
		return errors.Join(readErr, closeErr)
	}
	return nil
}

func (Probe) Writable(path string) error {
	probe, err := os.CreateTemp(path, ".xymusic-write-probe-*")
	if err != nil {
		return err
	}
	probePath := probe.Name()
	return errors.Join(probe.Close(), os.Remove(probePath))
}

// SourcePathKey retains distinct filenames that Unicode normalization would
// collapse. Windows lookups retain the scanner's case-insensitive behavior.
func SourcePathKey(path string) string {
	value := filepath.ToSlash(path)
	if runtime.GOOS == "windows" {
		return strings.ToLower(value)
	}
	return value
}

// RootKey applies library identity rules to a resolved path.
func RootKey(absolute string) string {
	portable := filepath.ToSlash(norm.NFKC.String(filepath.Clean(absolute)))
	volumeRoot := filepath.VolumeName(absolute) + string(filepath.Separator)
	root := filepath.ToSlash(norm.NFKC.String(filepath.Clean(volumeRoot)))
	if portable != root {
		portable = strings.TrimSuffix(portable, "/")
	}
	if runtime.GOOS == "windows" {
		portable = strings.ToLower(portable)
	}
	return portable
}
