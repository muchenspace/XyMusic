package identity

import (
	"context"
	"errors"
	"time"

	"xymusic/server/internal/shared/identitycontract"
)

var (
	ErrNotFound             = errors.New("identity record not found")
	ErrDuplicateUsername    = errors.New("username already exists")
	ErrRefreshTokenConsumed = errors.New("refresh token was already consumed")
)

// Store is the persistence boundary used by Service. Repository is its pgx
// implementation; tests and alternate persistence adapters can implement this
// interface without coupling business logic to PostgreSQL primitives.
type Store interface {
	UsernameExists(ctx context.Context, normalizedUsername string) (bool, error)
	CreateUser(ctx context.Context, input CreateUserParams) (User, error)
	FindUserByNormalizedUsername(ctx context.Context, normalizedUsername string) (User, error)
	CreateSession(ctx context.Context, input CreateSessionParams) (AuthSession, error)
	FindRefreshRecord(ctx context.Context, tokenHash string) (RefreshRecord, error)
	RotateRefreshToken(ctx context.Context, input RotateRefreshTokenParams) error
	RevokeRefreshFamily(ctx context.Context, familyID, sessionID string, revokedAt time.Time) error
	FindAuthenticatedSession(ctx context.Context, userID, sessionID string) (User, AuthSession, error)
	RevokeSession(ctx context.Context, userID, sessionID string, revokedAt time.Time) error
	RevokeAllSessions(ctx context.Context, userID string, revokedAt time.Time) error
	FindCurrentUser(ctx context.Context, userID string) (CurrentUserRecord, error)
}

type CreateUserParams struct {
	Username           string
	NormalizedUsername string
	PasswordHash       string
}

type CreateSessionParams struct {
	UserID                string
	Device                identitycontract.DeviceInfoInput
	RefreshTokenHash      string
	RefreshTokenFamilyID  string
	RefreshTokenExpiresAt time.Time
}

type RotateRefreshTokenParams struct {
	TokenID       string
	SessionID     string
	FamilyID      string
	TokenHash     string
	ParentTokenID string
	ExpiresAt     time.Time
	ConsumedAt    time.Time
}
