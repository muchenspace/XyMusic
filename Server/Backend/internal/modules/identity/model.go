package identity

import (
	"time"

	"xymusic/server/internal/shared/identitycontract"
)

type RegisterInput struct {
	Username string `json:"username"`
	Password string `json:"password"`
}

type User struct {
	ID                 string
	Username           string
	NormalizedUsername string
	PasswordHash       string
	Role               identitycontract.UserRole
	Status             identitycontract.UserStatus
	AuthVersion        int
	Version            int
	CreatedAt          time.Time
	UpdatedAt          time.Time
}

type AuthSession struct {
	ID             string
	UserID         string
	InstallationID string
	DeviceName     string
	Platform       identitycontract.DevicePlatform
	AppVersion     string
	CreatedAt      time.Time
	LastSeenAt     time.Time
	RevokedAt      *time.Time
}

type RefreshToken struct {
	ID            string
	SessionID     string
	TokenHash     string
	FamilyID      string
	ParentTokenID *string
	CreatedAt     time.Time
	ExpiresAt     time.Time
	UsedAt        *time.Time
	RevokedAt     *time.Time
}

type RefreshRecord struct {
	Token   RefreshToken
	Session AuthSession
	User    User
}

type AvatarAsset struct {
	ID             string
	MimeType       string
	ChecksumSHA256 *string
	Width          *int
	Height         *int
	UpdatedAt      time.Time
}

type CurrentUserRecord struct {
	User             User
	DisplayName      string
	Bio              *string
	ProfileUpdatedAt time.Time
	Avatar           *AvatarAsset
}
