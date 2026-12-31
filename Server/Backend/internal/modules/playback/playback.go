package playback

import (
	"context"
	"errors"
	"fmt"
	"mime"
	logicalpath "path"
	"strings"
	"time"

	"xymusic/server/internal/shared/apperror"
)

type Grant struct {
	TrackID       string
	Ticket        string
	DurationMs    int64
	ExpiresAt     time.Time
	MimeType      string
	Codec         string
	Container     string
	Bitrate       int
	SampleRate    *int
	ContentLength *int64
}

type TicketIssuer interface {
	Sign(TicketClaims) (string, error)
}

func (s *Service) StreamTTL() time.Duration { return s.ttl }

type Service struct {
	resolver SourceResolver
	signer   TicketIssuer
	ttl      time.Duration
	now      func() time.Time
}

func NewService(
	resolver SourceResolver,
	signer TicketIssuer,
	ttl time.Duration,
	now func() time.Time,
) (*Service, error) {
	if resolver == nil || signer == nil || now == nil {
		return nil, errors.New("playback service requires resolver, signer and clock")
	}
	if ttl <= 0 {
		return nil, errors.New("playback stream TTL must be positive")
	}
	return &Service{
		resolver: resolver,
		signer:   signer,
		ttl:      ttl,
		now:      now,
	}, nil
}

func (s *Service) ResolveSource(ctx context.Context, trackID string) (*ResolvedAudioSource, error) {
	return s.resolver.ResolveSource(ctx, trackID)
}

func (s *Service) CreateGrant(ctx context.Context, userID, trackID string) (Grant, error) {
	source, err := s.resolver.ResolveSource(ctx, trackID)
	if err != nil {
		return Grant{}, err
	}

	format := SourceFormatForPath(source.SourcePath)
	if format.Codec == "" {
		return Grant{}, apperror.Unprocessable(
			apperror.CodeTrackNotPlayable,
			"Audio format cannot be identified for direct playback",
			nil,
		)
	}

	now := s.now().UTC()
	expiresAt := now.Add(s.ttl)

	ticket, err := s.signer.Sign(TicketClaims{
		UserID:    userID,
		TrackID:   trackID,
		ExpiresAt: expiresAt.Unix(),
	})
	if err != nil {
		return Grant{}, fmt.Errorf("sign playback ticket: %w", err)
	}

	var contentLength *int64
	if source.SizeBytes > 0 {
		contentLength = &source.SizeBytes
	}

	return Grant{
		TrackID:       trackID,
		Ticket:        ticket,
		DurationMs:    source.DurationMs,
		ExpiresAt:     expiresAt,
		MimeType:      format.MimeType,
		Codec:         format.Codec,
		Container:     format.Container,
		Bitrate:       source.Bitrate,
		SampleRate:    source.SampleRate,
		ContentLength: contentLength,
	}, nil
}

type SourceFormat struct {
	Codec     string
	Container string
	MimeType  string
}

func SourceFormatForPath(path string) SourceFormat {
	ext := strings.ToLower(strings.TrimPrefix(logicalpath.Ext(strings.ReplaceAll(path, "\\", "/")), "."))
	switch ext {
	case "flac":
		return SourceFormat{Codec: "flac", Container: "flac", MimeType: "audio/flac"}
	case "mp3":
		return SourceFormat{Codec: "mp3", Container: "mp3", MimeType: "audio/mpeg"}
	case "m4a", "mp4":
		return SourceFormat{Codec: "m4a", Container: "m4a", MimeType: "audio/mp4"}
	case "ogg":
		return SourceFormat{Codec: "ogg", Container: "ogg", MimeType: "audio/ogg"}
	case "opus":
		return SourceFormat{Codec: "opus", Container: "ogg", MimeType: "audio/ogg"}
	case "aac":
		return SourceFormat{Codec: "aac", Container: "aac", MimeType: "audio/aac"}
	case "wav":
		return SourceFormat{Codec: "wav", Container: "wav", MimeType: "audio/wav"}
	case "aiff", "aif":
		return SourceFormat{Codec: "aiff", Container: "aiff", MimeType: "audio/aiff"}
	case "ape":
		return SourceFormat{Codec: "ape", Container: "ape", MimeType: "audio/ape"}
	case "alac":
		return SourceFormat{Codec: "alac", Container: "m4a", MimeType: "audio/mp4"}
	default:
		if ext == "" {
			return SourceFormat{}
		}
		mimeType := mime.TypeByExtension("." + ext)
		return SourceFormat{Codec: ext, Container: ext, MimeType: mimeType}
	}
}
