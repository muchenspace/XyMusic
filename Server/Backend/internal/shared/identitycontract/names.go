package identitycontract

import (
	"crypto/sha256"
	"encoding/base64"
	"strings"

	"golang.org/x/text/unicode/norm"
)

func RateLimitSubject(value string) string {
	normalized := NormalizeUsername(value)
	digest := sha256.Sum256([]byte(normalized))
	return base64.RawURLEncoding.EncodeToString(digest[:])[:22]
}

func NormalizeUsername(value string) string {
	return strings.ToLower(norm.NFKC.String(strings.TrimSpace(value)))
}
