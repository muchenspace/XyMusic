package adminauth

import (
	"crypto/rand"
	"encoding/base64"
)

func newCSRFToken() (string, error) {
	value := make([]byte, 24)
	if _, err := rand.Read(value); err != nil {
		return "", err
	}
	return base64.RawURLEncoding.EncodeToString(value), nil
}
