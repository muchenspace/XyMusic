package httpserver

import "xymusic/server/internal/platform/fsguard"

// ResolveContainedPath delegates static-asset path confinement to fsguard so
// transport packages depend only on httpserver.
func ResolveContainedPath(baseDir, relativePath string) (string, error) {
	return fsguard.ResolveContained(baseDir, relativePath, false)
}
