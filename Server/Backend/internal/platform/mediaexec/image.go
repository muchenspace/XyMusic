package mediaexec

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"

	"xymusic/server/internal/shared/apperror"
)

const (
	ImageInspectionTimeout = 15 * time.Second
	ImageNormalizeTimeout  = 30 * time.Second
	MaximumImageDimension  = 8192
	MaximumImagePixels     = 32_000_000
	NormalizedImageMaxEdge = 1600
)

type ImageNormalizationRequest struct {
	Runner           CommandRunner
	FFprobePath      string
	FFmpegPath       string
	TempDirectory    string
	TempPrefix       string
	InputPath        string
	ExpectedMIMEType string
	Label            string
}

type NormalizedImage struct {
	TempFilePath   string
	MIMEType       string
	SizeBytes      int64
	ChecksumSHA256 string
	Width          int
	Height         int
}

// InspectAndNormalizeImage probes the uploaded image for codec and dimension safety,
// transcodes a single stripped JPEG frame into a unique temp file, and re-probes
// the output dimensions cleanly.
func InspectAndNormalizeImage(ctx context.Context, request ImageNormalizationRequest) (NormalizedImage, error) {
	label := strings.TrimSpace(request.Label)
	if label == "" {
		label = "Image"
	}
	probe, err := request.Runner.Run(ctx, request.FFprobePath, []string{
		"-v", "error",
		"-select_streams", "v:0",
		"-show_entries", "stream=codec_type,codec_name,width,height",
		"-of", "json",
		request.InputPath,
	}, ImageInspectionTimeout)
	if err != nil {
		return NormalizedImage{}, apperror.DependencyUnavailable(label + " image inspection is unavailable")
	}
	if probe.TimedOut {
		return NormalizedImage{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Image processing timed out", nil)
	}
	if probe.ExitCode != 0 {
		return NormalizedImage{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded image is invalid", nil)
	}
	width, height, codec, err := ParseImageProbe(probe.Stdout)
	if err != nil || !ValidImageDimensions(width, height) || !CodecMatchesMIME(codec, request.ExpectedMIMEType) {
		return NormalizedImage{}, apperror.Unprocessable(
			apperror.CodeMediaUploadMismatch,
			"Uploaded image dimensions or encoding are invalid or unsafe",
			nil,
		)
	}

	if err := os.MkdirAll(request.TempDirectory, 0o755); err != nil {
		return NormalizedImage{}, fmt.Errorf("create temp image directory: %w", err)
	}
	tempFile, err := os.CreateTemp(request.TempDirectory, request.TempPrefix+"_*.jpg")
	if err != nil {
		return NormalizedImage{}, fmt.Errorf("create temp image file: %w", err)
	}
	normalizedTempPath := tempFile.Name()
	if err := tempFile.Close(); err != nil {
		_ = os.Remove(normalizedTempPath)
		return NormalizedImage{}, fmt.Errorf("close temp image file: %w", err)
	}

	cleanupTemp := true
	defer func() {
		if cleanupTemp {
			_ = os.Remove(normalizedTempPath)
		}
	}()

	normalized, err := request.Runner.Run(ctx, request.FFmpegPath, []string{
		"-nostdin", "-v", "error", "-y",
		"-i", request.InputPath,
		"-map", "0:v:0",
		"-frames:v", "1",
		"-map_metadata", "-1",
		"-vf", fmt.Sprintf(
			"scale='min(%d,iw)':'min(%d,ih)':force_original_aspect_ratio=decrease",
			NormalizedImageMaxEdge,
			NormalizedImageMaxEdge,
		),
		"-c:v", "mjpeg",
		"-q:v", "2",
		normalizedTempPath,
	}, ImageNormalizeTimeout)
	if err != nil {
		return NormalizedImage{}, apperror.DependencyUnavailable(label + " normalization is unavailable")
	}
	if normalized.TimedOut || normalized.ExitCode != 0 {
		return NormalizedImage{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, label+" normalization failed", nil)
	}

	size, checksum, err := fileSizeAndSHA256(normalizedTempPath)
	if err != nil {
		return NormalizedImage{}, fmt.Errorf("inspect normalized %s: %w", strings.ToLower(label), err)
	}
	finalWidth, finalHeight, err := probeNormalizedJPEG(ctx, request.Runner, request.FFprobePath, normalizedTempPath, label)
	if err != nil {
		return NormalizedImage{}, err
	}

	cleanupTemp = false
	return NormalizedImage{
		TempFilePath:   normalizedTempPath,
		MIMEType:       "image/jpeg",
		SizeBytes:      size,
		ChecksumSHA256: checksum,
		Width:          finalWidth,
		Height:         finalHeight,
	}, nil
}

func ParseImageProbe(raw string) (int, int, string, error) {
	var payload struct {
		Streams []struct {
			CodecType string      `json:"codec_type"`
			CodecName string      `json:"codec_name"`
			Width     json.Number `json:"width"`
			Height    json.Number `json:"height"`
		} `json:"streams"`
	}
	decoder := json.NewDecoder(strings.NewReader(raw))
	decoder.UseNumber()
	if err := decoder.Decode(&payload); err != nil {
		return 0, 0, "", err
	}
	for _, stream := range payload.Streams {
		if stream.CodecType != "video" {
			continue
		}
		width, widthErr := strconv.Atoi(stream.Width.String())
		height, heightErr := strconv.Atoi(stream.Height.String())
		if widthErr != nil || heightErr != nil {
			return 0, 0, "", errors.New("image dimensions are not integers")
		}
		return width, height, strings.ToLower(stream.CodecName), nil
	}
	return 0, 0, "", errors.New("image stream was not found")
}

func ValidImageDimensions(width, height int) bool {
	return width > 0 && height > 0 &&
		width <= MaximumImageDimension && height <= MaximumImageDimension &&
		int64(width)*int64(height) <= MaximumImagePixels
}

func CodecMatchesMIME(codec, mimeType string) bool {
	switch strings.ToLower(strings.TrimSpace(mimeType)) {
	case "image/jpeg", "image/jpg":
		return codec == "mjpeg" || codec == "jpeg"
	case "image/png":
		return codec == "png"
	case "image/webp":
		return codec == "webp"
	default:
		return false
	}
}

func probeNormalizedJPEG(
	ctx context.Context,
	runner CommandRunner,
	ffprobePath string,
	path string,
	label string,
) (int, int, error) {
	result, err := runner.Run(ctx, ffprobePath, []string{
		"-v", "error",
		"-select_streams", "v:0",
		"-show_entries", "stream=codec_type,codec_name,width,height",
		"-of", "json",
		path,
	}, ImageInspectionTimeout)
	if err != nil {
		return 0, 0, apperror.DependencyUnavailable("Normalized " + strings.ToLower(label) + " inspection is unavailable")
	}
	if result.TimedOut || result.ExitCode != 0 {
		return 0, 0, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Normalized "+strings.ToLower(label)+" could not be verified", nil)
	}
	width, height, codec, err := ParseImageProbe(result.Stdout)
	if err != nil || codec != "mjpeg" || !ValidImageDimensions(width, height) || width > NormalizedImageMaxEdge || height > NormalizedImageMaxEdge {
		return 0, 0, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Normalized "+strings.ToLower(label)+" could not be verified", nil)
	}
	return width, height, nil
}

func fileSizeAndSHA256(path string) (int64, string, error) {
	file, err := os.Open(path)
	if err != nil {
		return 0, "", err
	}
	defer file.Close()
	info, err := file.Stat()
	if err != nil {
		return 0, "", err
	}
	hasher := sha256.New()
	if _, err := file.WriteTo(hasher); err != nil {
		return 0, "", err
	}
	return info.Size(), hex.EncodeToString(hasher.Sum(nil)), nil
}
