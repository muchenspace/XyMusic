package playback

import "context"

type ResolvedAudioSource struct {
	TrackID        string
	SourcePath     string
	DurationMs     int64
	SizeBytes      int64
	ChecksumSHA256 string
	SourceKind     string
	Bitrate        int
	SampleRate     *int
}

type SourceResolver interface {
	ResolveSource(ctx context.Context, trackID string) (*ResolvedAudioSource, error)
	PublishedTrackExists(ctx context.Context, trackID string) (bool, error)
}
