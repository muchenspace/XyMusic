package mediafile

import (
	"fmt"
	"strings"

	"xymusic/server/internal/shared/metadata"
)

func FilesystemWritebackError(err error, message string) error {
	code := "UNKNOWN"
	if err != nil {
		code = filesystemCode(err)
	}
	return metadata.WrapWritebackError(
		metadata.TruncateASCII("FILESYSTEM_"+code, 100),
		fmt.Sprintf("%s: %s", message, metadata.SafeWritebackError(err)),
		err,
	)
}

func filesystemCode(err error) string {
	text := strings.ToUpper(err.Error())
	for _, code := range []string{
		"ENOENT", "EACCES", "EPERM", "EEXIST", "EINVAL", "EISDIR", "ENOSPC", "EROFS",
	} {
		if strings.Contains(text, code) {
			return code
		}
	}
	return "UNKNOWN"
}
