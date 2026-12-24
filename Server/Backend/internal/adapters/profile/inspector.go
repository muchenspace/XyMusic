package profileadapter

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"

	"xymusic/server/internal/modules/profile"
	"xymusic/server/internal/platform/mediaexec"
	"xymusic/server/internal/shared/apperror"
)

type CommandResult = mediaexec.CommandResult

type CommandRunner = mediaexec.CommandRunner

type FFmpegAvatarInspector struct {
	localMedia  profile.AssetStore
	ffprobePath string
	ffmpegPath  string
	runner      CommandRunner
}

var _ profile.AvatarInspector = (*FFmpegAvatarInspector)(nil)

func NewFFmpegAvatarInspector(
	localMedia profile.AssetStore,
	ffprobePath string,
	ffmpegPath string,
) (*FFmpegAvatarInspector, error) {
	return newFFmpegAvatarInspector(localMedia, ffprobePath, ffmpegPath, osCommandRunner{})
}

func newFFmpegAvatarInspector(
	localMedia profile.AssetStore,
	ffprobePath string,
	ffmpegPath string,
	runner CommandRunner,
) (*FFmpegAvatarInspector, error) {
	if localMedia == nil {
		return nil, errors.New("avatar inspector local media store is required")
	}
	if strings.TrimSpace(ffprobePath) == "" {
		return nil, errors.New("avatar inspector ffprobe path is required")
	}
	if strings.TrimSpace(ffmpegPath) == "" {
		return nil, errors.New("avatar inspector ffmpeg path is required")
	}
	if runner == nil {
		runner = osCommandRunner{}
	}
	return &FFmpegAvatarInspector{
		localMedia:  localMedia,
		ffprobePath: ffprobePath,
		ffmpegPath:  ffmpegPath,
		runner:      runner,
	}, nil
}

func (inspector *FFmpegAvatarInspector) Inspect(
	ctx context.Context,
	upload profile.AvatarUpload,
) (profile.InspectedAvatar, error) {
	inputPath, err := inspector.localMedia.ResolveAssetPath(upload.StoragePath)
	if err != nil {
		return profile.InspectedAvatar{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded avatar file path is invalid", nil)
	}

	info, err := os.Stat(inputPath)
	if err != nil || info.IsDir() {
		return profile.InspectedAvatar{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded avatar file is missing", nil)
	}

	if info.Size() != upload.ExpectedSize {
		return profile.InspectedAvatar{}, apperror.Unprocessable(apperror.CodeMediaUploadMismatch, "Uploaded file size mismatch", nil)
	}

	normalized, err := mediaexec.InspectAndNormalizeImage(ctx, mediaexec.ImageNormalizationRequest{
		Runner:           inspector.runner,
		FFprobePath:      inspector.ffprobePath,
		FFmpegPath:       inspector.ffmpegPath,
		TempDirectory:    filepath.Join(inspector.localMedia.AssetDirectory(), "temp"),
		TempPrefix:       "norm_" + upload.ID,
		InputPath:        inputPath,
		ExpectedMIMEType: upload.ExpectedMIMEType,
		Label:            "Avatar image",
	})
	if err != nil {
		return profile.InspectedAvatar{}, err
	}

	destRelPath := fmt.Sprintf("avatars/%s.jpg", upload.ID)
	committedRelPath, err := inspector.localMedia.CommitUpload(ctx, normalized.TempFilePath, destRelPath)
	if err != nil {
		_ = os.Remove(normalized.TempFilePath)
		return profile.InspectedAvatar{}, fmt.Errorf("commit normalized avatar: %w", err)
	}

	_ = os.Remove(inputPath)

	return profile.InspectedAvatar{
		StoragePath:    committedRelPath,
		MIMEType:       normalized.MIMEType,
		SizeBytes:      normalized.SizeBytes,
		ChecksumSHA256: normalized.ChecksumSHA256,
		Width:          normalized.Width,
		Height:         normalized.Height,
	}, nil
}

type osCommandRunner = mediaexec.OSCommandRunner
