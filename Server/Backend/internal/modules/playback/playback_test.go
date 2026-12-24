package playback

import "testing"

func TestSourceFormatForPath(t *testing.T) {
	cases := []struct {
		path     string
		codec    string
		mimeType string
	}{
		{"track.flac", "flac", "audio/flac"},
		{"track.mp3", "mp3", "audio/mpeg"},
		{"track.m4a", "m4a", "audio/mp4"},
		{"track.wav", "wav", "audio/wav"},
		{"track.ogg", "ogg", "audio/ogg"},
		{"track.opus", "opus", "audio/ogg"},
		{"track.unknown", "unknown", ""},
	}

	for _, tc := range cases {
		f := SourceFormatForPath(tc.path)
		if f.Codec != tc.codec {
			t.Errorf("%s: expected codec %s, got %s", tc.path, tc.codec, f.Codec)
		}
		if tc.mimeType != "" && f.MimeType != tc.mimeType {
			t.Errorf("%s: expected mime %s, got %s", tc.path, tc.mimeType, f.MimeType)
		}
	}
}
