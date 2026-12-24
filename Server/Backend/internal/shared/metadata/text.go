package metadata

import (
	"strings"

	"golang.org/x/text/unicode/norm"
)

func CleanMultiline(value string) string {
	return strings.TrimSpace(NormalizeLineEndings(norm.NFC.String(value)))
}
