package adminmediaadapter

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"xymusic/server/internal/modules/adminmedia"
	"xymusic/server/internal/platform/mediaexec"
	"xymusic/server/internal/shared/apperror"
)

const (
	mediaInspectionTimeout  = 15 * time.Second
	maxAudioDurationSeconds = 24 * 60 * 60
)

var allowedAudioExtensions = map[string]struct{}{
	".aac": {}, ".aif": {}, ".aiff": {}, ".ape": {}, ".caf": {}, ".flac": {},
	".m4a": {}, ".mka": {}, ".mp3": {}, ".mp4": {}, ".ogg": {}, ".opus": {},
	".wav": {}, ".webm": {}, ".wma": {},
}

var audioExtensionByMIME = map[string]string{
	"audio/aac":        ".aac",
	"audio/aiff":       ".aiff",
	"audio/x-aiff":     ".aiff",
	"audio/ape":        ".ape",
	"audio/x-ape":      ".ape",
	"audio/x-caf":      ".caf",
	"audio/flac":       ".flac",
	"audio/x-flac":     ".flac",
	"audio/mp4":        ".m4a",
	"audio/x-m4a":      ".m4a",
	"audio/m4a":        ".m4a",
	"audio/x-matroska": ".mka",
	"audio/mpeg":       ".mp3",
	"audio/mp3":        ".mp3",
	"audio/ogg":        ".ogg",
	"audio/opus":       ".opus",
	"audio/wav":        ".wav",
	"audio/x-wav":      ".wav",
	"audio/wave":       ".wav",
	"audio/webm":       ".webm",
	"audio/x-ms-wma":   ".wma",
}

var audioExtensionByCodec = map[string]string{
	"aac":    ".m4a",
	"alac":   ".m4a",
	"ape":    ".ape",
	"flac":   ".flac",
	"mp3":    ".mp3",
	"opus":   ".opus",
	"vorbis": ".ogg",
	"wmav2":  ".wma",
	"wmapro": ".wma",
}

type CommandResult = mediaexec.CommandResult

type CommandRunner = mediaexec.CommandRunner

type FFmpegMediaInspector struct {
	localMedia  adminmedia.AssetStore
	ffprobePath string
	ffmpegPath  string
	runner      CommandRunner
}

var _ adminmedia.MediaInspector = (*FFmpegMediaInspector)(nil)

func NewFFmpegMediaInspector(
	localMedia adminmedia.AssetStore,
	ffprobePath string,
	ffmpegPath string,
) (*FFmpegMediaInspector, error) {
	return newFFmpegMediaInspector(localMedia, ffprobePath, ffmpegPath, mediaexec.OSCommandRunner{})
}

func newFFmpegMediaInspector(
	localMedia adminmedia.AssetStore,
	ffprobePath string,
	ffmpegPath string,
	runner CommandRunner,
) (*FFmpegMediaInspector, error) {
	if localMedia == nil {
		return nil, errors.New("admin media local media store is required")
	}
	if strings.TrimSpace(ffprobePath) == "" {
		return nil, errors.New("admin media ffprobe path is required")
	}
	if strings.TrimSpace(ffmpegPath) == "" {
		return nil, errors.New("admin media ffmpeg path is required")
	}
	if runner == nil {
		runner = mediaexec.OSCommandRunner{}
	}
	return &FFmpegMediaInspector{
		localMedia:  localMedia,
		ffprobePath: ffprobePath,
		ffmpegPath:  ffmpegPath,
		runner:      runner,
	}, nil
}

func (inspector *FFmpegMediaInspector) Inspect(
	ctx context.Context,
	upload adminmedia.UploadReservation,
) (adminmedia.InspectedMedia, error) {
	inputPath, err := inspector.localMedia.ResolveAssetPath(upload.StoragePath)
	if err != nil {
		return adminmedia.InspectedMedia{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded file path is invalid", nil)
	}

	info, err := os.Stat(inputPath)
	if err != nil || info.IsDir() {
		return adminmedia.InspectedMedia{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded file is missing", nil)
	}

	if info.Size() != upload.ExpectedSize {
		return adminmedia.InspectedMedia{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded file size mismatch", nil)
	}

	if upload.Purpose == adminmedia.PurposeTrackSource {
		return inspector.inspectAudio(ctx, upload, inputPath, info.Size())
	}
	return inspector.inspectArtwork(ctx, upload, inputPath)
}

func (inspector *FFmpegMediaInspector) inspectAudio(
	ctx context.Context,
	upload adminmedia.UploadReservation,
	inputPath string,
	fileSize int64,
) (adminmedia.InspectedMedia, error) {
	probe, err := inspector.runner.Run(ctx, inspector.ffprobePath, []string{
		"-v", "error",
		"-select_streams", "a:0",
		"-show_entries", "format=duration,bit_rate:stream=codec_name,sample_rate,channels",
		"-of", "json",
		inputPath,
	}, mediaInspectionTimeout)
	if err != nil {
		return adminmedia.InspectedMedia{}, apperror.DependencyUnavailable("Audio inspection is unavailable")
	}
	if probe.TimedOut || probe.ExitCode != 0 {
		return adminmedia.InspectedMedia{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded audio is invalid", nil)
	}

	codecName, durationMs, bitrate, sampleRate, channels, err := parseAudioProbe(probe.Stdout)
	if err != nil {
		return adminmedia.InspectedMedia{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded audio streams could not be decoded", nil)
	}

	ext, err := safeAudioExtension(upload.OriginalFileName, upload.ExpectedMIMEType, codecName)
	if err != nil {
		return adminmedia.InspectedMedia{}, err
	}
	destRelPath := fmt.Sprintf("sources/%s%s", upload.ID, ext)
	committedRelPath, err := inspector.localMedia.CommitUpload(ctx, inputPath, destRelPath)
	if err != nil {
		return adminmedia.InspectedMedia{}, fmt.Errorf("commit audio asset: %w", err)
	}

	return adminmedia.InspectedMedia{
		StoragePath:    committedRelPath,
		Kind:           "AUDIO_SOURCE",
		MIMEType:       upload.ExpectedMIMEType,
		SizeBytes:      fileSize,
		ChecksumSHA256: upload.ExpectedChecksumSHA256,
		DurationMs:     &durationMs,
		Bitrate:        bitrate,
		SampleRate:     sampleRate,
		Channels:       channels,
	}, nil
}

func (inspector *FFmpegMediaInspector) inspectArtwork(
	ctx context.Context,
	upload adminmedia.UploadReservation,
	inputPath string,
) (adminmedia.InspectedMedia, error) {
	normalized, err := mediaexec.InspectAndNormalizeImage(ctx, mediaexec.ImageNormalizationRequest{
		Runner:           inspector.runner,
		FFprobePath:      inspector.ffprobePath,
		FFmpegPath:       inspector.ffmpegPath,
		TempDirectory:    filepath.Join(inspector.localMedia.AssetDirectory(), "temp"),
		TempPrefix:       "norm_" + upload.ID,
		InputPath:        inputPath,
		ExpectedMIMEType: upload.ExpectedMIMEType,
		Label:            "Artwork",
	})
	if err != nil {
		return adminmedia.InspectedMedia{}, err
	}

	destRelPath := fmt.Sprintf("artworks/%s.jpg", upload.ID)
	committedRelPath, err := inspector.localMedia.CommitUpload(ctx, normalized.TempFilePath, destRelPath)
	if err != nil {
		_ = os.Remove(normalized.TempFilePath)
		return adminmedia.InspectedMedia{}, err
	}
	_ = os.Remove(inputPath)

	width := normalized.Width
	height := normalized.Height
	return adminmedia.InspectedMedia{
		StoragePath:    committedRelPath,
		Kind:           "ARTWORK",
		MIMEType:       normalized.MIMEType,
		SizeBytes:      normalized.SizeBytes,
		ChecksumSHA256: normalized.ChecksumSHA256,
		Width:          &width,
		Height:         &height,
	}, nil
}

func parseAudioProbe(raw string) (codecName string, durationMs int64, bitrate *int, sampleRate *int, channels *int, err error) {
	var payload struct {
		Format struct {
			Duration string `json:"duration"`
			BitRate  string `json:"bit_rate"`
		} `json:"format"`
		Streams []struct {
			CodecName  string `json:"codec_name"`
			SampleRate string `json:"sample_rate"`
			Channels   int    `json:"channels"`
		} `json:"streams"`
	}
	if err := json.Unmarshal([]byte(raw), &payload); err != nil {
		return "", 0, nil, nil, nil, err
	}
	if len(payload.Streams) == 0 {
		return "", 0, nil, nil, nil, errors.New("no audio stream found")
	}
	durSec, err := strconv.ParseFloat(payload.Format.Duration, 64)
	if err != nil || math.IsNaN(durSec) || math.IsInf(durSec, 0) || durSec <= 0 || durSec > maxAudioDurationSeconds {
		return "", 0, nil, nil, nil, errors.New("invalid audio duration")
	}
	durationMs = int64(durSec * 1000)
	codecName = strings.ToLower(strings.TrimSpace(payload.Streams[0].CodecName))
	if br, err := strconv.Atoi(payload.Format.BitRate); err == nil && br > 0 {
		bitrate = &br
	}
	if sr, err := strconv.Atoi(payload.Streams[0].SampleRate); err == nil && sr > 0 {
		sampleRate = &sr
	}
	if ch := payload.Streams[0].Channels; ch > 0 {
		channels = &ch
	}
	return codecName, durationMs, bitrate, sampleRate, channels, nil
}

func safeAudioExtension(originalFileName, mimeType, codecName string) (string, error) {
	ext := strings.ToLower(filepath.Ext(strings.TrimSpace(originalFileName)))
	if ext != "" {
		if _, allowed := allowedAudioExtensions[ext]; !allowed {
			return "", apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded audio file extension is not allowed", nil)
		}
		return ext, nil
	}
	baseMIME, _, _ := strings.Cut(strings.ToLower(strings.TrimSpace(mimeType)), ";")
	if mapped, ok := audioExtensionByMIME[strings.TrimSpace(baseMIME)]; ok {
		return mapped, nil
	}
	if mapped, ok := audioExtensionByCodec[codecName]; ok {
		return mapped, nil
	}
	if strings.HasPrefix(codecName, "pcm_") {
		return ".wav", nil
	}
	return "", apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded audio format is not supported", nil)
}
