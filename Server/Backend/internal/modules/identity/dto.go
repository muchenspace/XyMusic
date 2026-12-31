package identity

import "xymusic/server/internal/shared/identitycontract"

// RegistrationDTO is returned after a user account is created.
type RegistrationDTO struct {
	UserID   string                      `json:"userId"`
	Username string                      `json:"username"`
	Status   identitycontract.UserStatus `json:"status"`
}
