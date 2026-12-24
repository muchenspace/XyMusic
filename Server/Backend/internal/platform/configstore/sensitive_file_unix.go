//go:build !windows

package configstore

import "os"

func protectSensitiveFile(path string) error {
	return os.Chmod(path, 0o600)
}
