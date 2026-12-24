package playbackhttp

import (
	"fmt"

	"xymusic/server/internal/modules/playback"
	"xymusic/server/internal/shared/timeformat"
)

type DescriptorDTO struct {
	TrackID       string `json:"trackId"`
	StreamURL     string `json:"streamUrl"`
	DurationMs    int64  `json:"durationMs"`
	ExpiresAt     string `json:"expiresAt"`
	MimeType      string `json:"mimeType"`
	Codec         string `json:"codec"`
	Container     string `json:"container"`
	Bitrate       int    `json:"bitrate"`
	SampleRate    *int   `json:"sampleRate"`
	ContentLength *int64 `json:"contentLength"`
}

func describeGrant(grant playback.Grant) DescriptorDTO {
	return DescriptorDTO{
		TrackID:       grant.TrackID,
		StreamURL:     fmt.Sprintf("/api/v1/playback/streams/%s?ticket=%s", grant.TrackID, grant.Ticket),
		DurationMs:    grant.DurationMs,
		ExpiresAt:     timeformat.Timestamp(grant.ExpiresAt),
		MimeType:      grant.MimeType,
		Codec:         grant.Codec,
		Container:     grant.Container,
		Bitrate:       grant.Bitrate,
		SampleRate:    grant.SampleRate,
		ContentLength: grant.ContentLength,
	}
}
