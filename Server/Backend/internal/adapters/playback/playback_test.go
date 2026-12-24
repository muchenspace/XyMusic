package playbackadapter

import (
	"testing"
	"time"

	"github.com/google/uuid"

	"xymusic/server/internal/modules/playback"
)

func TestTicketSignerAndVerification(t *testing.T) {
	signer, err := NewTicketSigner("01234567890123456789012345678901")
	if err != nil {
		t.Fatal(err)
	}

	claims := playback.TicketClaims{
		UserID:    uuid.NewString(),
		TrackID:   uuid.NewString(),
		ExpiresAt: time.Now().Add(5 * time.Minute).Unix(),
	}

	token, err := signer.Sign(claims)
	if err != nil {
		t.Fatalf("sign error: %v", err)
	}

	verified, err := signer.Verify(token)
	if err != nil {
		t.Fatalf("verify error: %v", err)
	}
	if verified.UserID != claims.UserID || verified.TrackID != claims.TrackID {
		t.Fatalf("verified claims mismatch: %+v", verified)
	}

	// Tampered token
	tampered := token[:len(token)-4] + "xxxx"
	if _, err := signer.Verify(tampered); err == nil {
		t.Fatal("expected error on tampered signature, got nil")
	}

	// Expired token
	expiredClaims := claims
	expiredClaims.ExpiresAt = time.Now().Add(-1 * time.Minute).Unix()
	expiredToken, _ := signer.Sign(expiredClaims)
	if _, err := signer.Verify(expiredToken); err == nil {
		t.Fatal("expected error on expired token, got nil")
	}
}
