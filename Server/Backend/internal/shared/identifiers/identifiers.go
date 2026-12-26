package identifiers

import (
	"regexp"

	"github.com/google/uuid"
)

var idempotencyKeyPattern = regexp.MustCompile(`^[A-Za-z0-9._~-]{8,128}$`)

// IsUUID reports whether value is a canonical 36-character UUID string.
func IsUUID(value string) bool {
	if len(value) != 36 {
		return false
	}
	_, err := uuid.Parse(value)
	return err == nil
}

// IsIdempotencyKey reports whether key matches the server's idempotency-key contract.
func IsIdempotencyKey(key string) bool {
	return idempotencyKeyPattern.MatchString(key)
}
