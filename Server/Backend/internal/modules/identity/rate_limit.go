package identity

import (
	"crypto/sha256"
	"encoding/base64"
)

func RateLimitSubject(value string) string {
	normalized := NormalizeUsername(value)
	digest := sha256.Sum256([]byte(normalized))
	return base64.RawURLEncoding.EncodeToString(digest[:])[:22]
}
