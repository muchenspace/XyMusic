package playback

import "xymusic/server/internal/shared/apperror"

var (
	ErrInvalidTicket = apperror.Unauthorized(apperror.CodeAuthenticationRequired, "Playback ticket is invalid")
	ErrExpiredTicket = apperror.Unauthorized(apperror.CodeAccessTokenExpired, "Playback ticket has expired")
)

type TicketClaims struct {
	UserID    string `json:"u"`
	TrackID   string `json:"t"`
	ExpiresAt int64  `json:"e"`
}
