package identitycontract

import "xymusic/server/internal/shared/mediadto"

type UserRole string

const (
	RoleUser  UserRole = "USER"
	RoleAdmin UserRole = "ADMIN"
)

type UserStatus string

const (
	UserStatusActive    UserStatus = "ACTIVE"
	UserStatusSuspended UserStatus = "SUSPENDED"
	UserStatusDeleted   UserStatus = "DELETED"
)

type DevicePlatform string

const (
	DevicePlatformAndroid DevicePlatform = "ANDROID"
	DevicePlatformWindows DevicePlatform = "WINDOWS"
	DevicePlatformWeb     DevicePlatform = "WEB"
)

type DeviceInfoInput struct {
	InstallationID string         `json:"installationId"`
	Name           string         `json:"name"`
	Platform       DevicePlatform `json:"platform"`
	AppVersion     string         `json:"appVersion"`
}

type LoginInput struct {
	Username string          `json:"username"`
	Password string          `json:"password"`
	Device   DeviceInfoInput `json:"device"`
}

// AuthenticatedActor is the authorization context handed to downstream
// application services after both the JWT and its backing session are checked.
type AuthenticatedActor struct {
	UserID         string
	SessionID      string
	Role           UserRole
	AuthVersion    int
	InstallationID string
	Platform       DevicePlatform
}

// CurrentUserDTO is the canonical authenticated-user representation used by
// login, refresh and GET /api/v1/users/me.
type CurrentUserDTO struct {
	ID          string               `json:"id"`
	Username    string               `json:"username"`
	DisplayName string               `json:"displayName"`
	Bio         *string              `json:"bio"`
	Avatar      *mediadto.ArtworkDTO `json:"avatar"`
	Role        UserRole             `json:"role"`
	Status      UserStatus           `json:"status"`
	Version     int                  `json:"version"`
	CreatedAt   string               `json:"createdAt"`
	UpdatedAt   string               `json:"updatedAt"`
}

// AuthSessionDTO is returned by login and refresh.
type AuthSessionDTO struct {
	User    CurrentUserDTO `json:"user"`
	Session SessionDTO     `json:"session"`
	Tokens  TokensDTO      `json:"tokens"`
}

type SessionDTO struct {
	ID         string `json:"id"`
	DeviceName string `json:"deviceName"`
	CreatedAt  string `json:"createdAt"`
}

type TokensDTO struct {
	TokenType             string `json:"tokenType"`
	AccessToken           string `json:"accessToken"`
	AccessTokenExpiresAt  string `json:"accessTokenExpiresAt"`
	RefreshToken          string `json:"refreshToken"`
	RefreshTokenExpiresAt string `json:"refreshTokenExpiresAt"`
}

// RefreshResult carries transport metadata separately from the response body.
// HTTP adapters use Replayed for X-Idempotent-Replay and serialize Session.
type RefreshResult struct {
	Session  AuthSessionDTO
	Replayed bool
}
