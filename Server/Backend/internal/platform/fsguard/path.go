package fsguard

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

var (
	ErrEmptyPath     = errors.New("path must not be empty")
	ErrPathTraversal = errors.New("path traversal detected")
	ErrSymlinkEscape = errors.New("symlink escape detected")
)

// Within reports whether candidate is contained inside root.
// Both paths must be cleaned absolute paths (or comparable under filepath.Rel).
func Within(root, candidate string, allowRoot bool) bool {
	relative, err := filepath.Rel(root, candidate)
	if err != nil {
		return false
	}
	if relative == "." {
		return allowRoot
	}
	return relative != ".." &&
		!strings.HasPrefix(relative, ".."+string(filepath.Separator)) &&
		!filepath.IsAbs(relative)
}

// ClosestExisting walks upward from target until an existing filesystem entry
// is found and returns its symlink-resolved path. Walking stops at stopAt when
// stopAt is non-empty.
func ClosestExisting(target, stopAt string) (string, error) {
	current := target
	for {
		resolved, err := filepath.EvalSymlinks(current)
		if err == nil {
			return resolved, nil
		}
		if !errors.Is(err, os.ErrNotExist) {
			return "", err
		}
		if stopAt != "" && current == stopAt {
			return "", nil
		}
		parent := filepath.Dir(current)
		if parent == current {
			return "", nil
		}
		if stopAt != "" && !Within(stopAt, parent, true) {
			return "", nil
		}
		current = parent
	}
}

// ResolveContained resolves relativePath inside baseDir and rejects traversal
// and symlink escapes, including symlinks on the closest existing ancestor for
// targets that do not exist yet.
func ResolveContained(baseDir, relativePath string, allowRoot bool) (string, error) {
	trimmed := strings.TrimSpace(relativePath)
	if trimmed == "" {
		return "", ErrEmptyPath
	}
	if strings.ContainsRune(trimmed, 0) {
		return "", ErrPathTraversal
	}
	if filepath.VolumeName(trimmed) != "" {
		return "", ErrPathTraversal
	}
	normalized := strings.ReplaceAll(trimmed, "\\", "/")
	cleanedRel := filepath.Clean(filepath.FromSlash(normalized))
	if cleanedRel == ".." || strings.HasPrefix(cleanedRel, ".."+string(filepath.Separator)) || filepath.IsAbs(cleanedRel) {
		return "", ErrPathTraversal
	}
	cleanBase := filepath.Clean(baseDir)
	cleanFull := filepath.Clean(filepath.Join(cleanBase, cleanedRel))
	if !Within(cleanBase, cleanFull, allowRoot) {
		return "", ErrPathTraversal
	}
	evalBase, err := filepath.EvalSymlinks(cleanBase)
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return "", fmt.Errorf("resolve base directory symlinks: %w", err)
	}
	if err == nil {
		evalTarget, targetErr := ClosestExisting(cleanFull, cleanBase)
		if targetErr != nil {
			return "", fmt.Errorf("resolve path symlinks: %w", targetErr)
		}
		if evalTarget != "" && !Within(evalBase, evalTarget, allowRoot || evalTarget == evalBase) {
			return "", ErrSymlinkEscape
		}
	}
	return cleanFull, nil
}
