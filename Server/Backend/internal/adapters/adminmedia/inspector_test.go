package adminmediaadapter

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"xymusic/server/internal/modules/adminmedia"
	"xymusic/server/internal/platform/localmedia"
	"xymusic/server/internal/platform/mediaexec"
)

type mediaCommandRunnerStub struct {
	calls int
}

func (stub *mediaCommandRunnerStub) Run(_ context.Context, executable string, arguments []string, _ time.Duration) (mediaexec.CommandResult, error) {
	stub.calls++
	if executable == "ffprobe" {
		// Audio probe
		if strings.Contains(strings.Join(arguments, " "), "a:0") {
			return mediaexec.CommandResult{Stdout: `{"format":{"duration":"180.5","bit_rate":"320000"},"streams":[{"sample_rate":"44100","channels":2}]}`}, nil
		}
		if stub.calls >= 3 {
			return mediaexec.CommandResult{Stdout: `{"streams":[{"codec_type":"video","codec_name":"mjpeg","width":1000,"height":800}]}`}, nil
		}
		// Initial image probe
		return mediaexec.CommandResult{Stdout: `{"streams":[{"codec_type":"video","codec_name":"png","width":1000,"height":800}]}`}, nil
	}
	if executable == "ffmpeg" {
		if err := os.WriteFile(arguments[len(arguments)-1], []byte("norm-image"), 0o600); err != nil {
			return mediaexec.CommandResult{}, err
		}
		return mediaexec.CommandResult{}, nil
	}
	return mediaexec.CommandResult{}, errors.New("unknown executable")
}

func TestInspectorAudioSuccess(t *testing.T) {
	tempDir := t.TempDir()
	mediaStore, err := localmedia.NewStore(
		filepath.Join(tempDir, "assets"),
		1024*1024*1024,
	)
	if err != nil {
		t.Fatal(err)
	}

	inputRelPath := "temp/upload_1.partial"
	inputAbsPath := filepath.Join(mediaStore.AssetDirectory(), "temp", "upload_1.partial")
	_ = os.MkdirAll(filepath.Dir(inputAbsPath), 0o755)
	if err := os.WriteFile(inputAbsPath, []byte("audio-data"), 0o600); err != nil {
		t.Fatal(err)
	}

	inspector, err := NewFFmpegMediaInspector(mediaStore, "ffprobe", "ffmpeg", &mediaCommandRunnerStub{})
	if err != nil {
		t.Fatal(err)
	}

	inspected, err := inspector.Inspect(context.Background(), adminmedia.UploadReservation{
		ID:                     "upload-1",
		Purpose:                adminmedia.PurposeTrackSource,
		StoragePath:            inputRelPath,
		ExpectedSize:           int64(len("audio-data")),
		ExpectedMIMEType:       "audio/flac",
		ExpectedChecksumSHA256: "abc",
		OriginalFileName:       "track.flac",
	})
	if err != nil {
		t.Fatalf("unexpected Inspect error: %v", err)
	}

	if inspected.Kind != "AUDIO_SOURCE" || inspected.StoragePath != "sources/upload-1.flac" {
		t.Fatalf("unexpected inspected audio: %+v", inspected)
	}
	if inspected.DurationMs == nil || *inspected.DurationMs != 180500 {
		t.Fatalf("unexpected duration: %v", inspected.DurationMs)
	}
}

func TestInspectorRejectsDisallowedAudioExtensionAndInvalidDuration(t *testing.T) {
	if _, err := safeAudioExtension("evil.html", "audio/flac", "flac"); err == nil {
		t.Fatal("expected .html audio extension to be rejected")
	}
	if _, err := safeAudioExtension("cover.svg", "audio/mpeg", "mp3"); err == nil {
		t.Fatal("expected .svg audio extension to be rejected")
	}
	if ext, err := safeAudioExtension("track", "audio/flac", "flac"); err != nil || ext != ".flac" {
		t.Fatalf("expected MIME fallback .flac, got %q err=%v", ext, err)
	}
	for _, raw := range []string{
		`{"format":{"duration":"NaN"},"streams":[{"codec_name":"flac"}]}`,
		`{"format":{"duration":"Inf"},"streams":[{"codec_name":"flac"}]}`,
		`{"format":{"duration":"0"},"streams":[{"codec_name":"flac"}]}`,
		`{"format":{"duration":"-5"},"streams":[{"codec_name":"flac"}]}`,
		`{"format":{"duration":"999999"},"streams":[{"codec_name":"flac"}]}`,
	} {
		if _, _, _, _, _, err := parseAudioProbe(raw); err == nil {
			t.Fatalf("expected invalid duration error for %s", raw)
		}
	}
}
