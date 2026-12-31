package playbackhttp

import (
	"context"
	"testing"
	"time"

	"github.com/google/uuid"

	"xymusic/server/internal/adapters/playback"
	"xymusic/server/internal/modules/playback"
)

type mockResolver struct {
	source   *playback.ResolvedAudioSource
	err      error
	exists   bool
	existErr error
}

func (m *mockResolver) ResolveSource(_ context.Context, _ string) (*playback.ResolvedAudioSource, error) {
	if m.err != nil {
		return nil, m.err
	}
	return m.source, nil
}

func (m *mockResolver) PublishedTrackExists(_ context.Context, _ string) (bool, error) {
	return m.exists, m.existErr
}

func TestCreateGrantReturnsDirectStreamURL(t *testing.T) {
	signer, _ := playbackadapter.NewTicketSigner("01234567890123456789012345678901")
	trackID := uuid.NewString()
	userID := uuid.NewString()
	sampleRate := 44100

	source := &playback.ResolvedAudioSource{
		TrackID:        trackID,
		SourcePath:     "music/sample.flac",
		DurationMs:     180000,
		SizeBytes:      1024000,
		Bitrate:        320000,
		SampleRate:     &sampleRate,
		ChecksumSHA256: "abc123sha",
	}

	service, err := playback.NewService(&mockResolver{source: source, exists: true}, signer, 15*time.Minute, time.Now)
	if err != nil {
		t.Fatal(err)
	}

	grant, err := service.CreateGrant(context.Background(), userID, trackID)
	if err != nil {
		t.Fatalf("create grant error: %v", err)
	}

	descriptor := describeGrant(grant)
	if grant.Ticket == "" || descriptor.StreamURL != "/api/v1/playback/streams/"+trackID+"?ticket="+grant.Ticket {
		t.Fatal("unexpected stream URL")
	}
	if grant.TrackID != trackID {
		t.Errorf("expected trackID %s, got %s", trackID, grant.TrackID)
	}
	if grant.MimeType != "audio/flac" {
		t.Errorf("expected mime audio/flac, got %s", grant.MimeType)
	}
	if grant.Container != "flac" || grant.Codec != "flac" {
		t.Errorf("expected flac container and codec, got %s / %s", grant.Container, grant.Codec)
	}
	if grant.ContentLength == nil || *grant.ContentLength != 1024000 {
		t.Errorf("expected contentLength 1024000, got %v", grant.ContentLength)
	}
	if grant.DurationMs != 180000 {
		t.Errorf("expected duration 180000, got %d", grant.DurationMs)
	}
}
