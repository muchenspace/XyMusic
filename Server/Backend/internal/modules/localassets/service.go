package localassets

import (
	"context"
	"errors"
	"strconv"
	"time"

	"xymusic/server/internal/shared/apperror"
)

// AssetVersion selects a single immutable URL version for each asset.
func AssetVersion(checksum *string, updatedAt time.Time) string {
	if checksum != nil && *checksum != "" {
		return *checksum
	}
	return strconv.FormatInt(updatedAt.UnixMilli(), 10)
}

type Service struct {
	store   Store
	content ContentReader
}

func NewService(store Store, content ContentReader) (*Service, error) {
	if store == nil || content == nil {
		return nil, errors.New("local assets routes require store and media")
	}
	return &Service{store: store, content: content}, nil
}

// Open checks the requested immutable version before any file or thumbnail is read.
func (s *Service) Open(ctx context.Context, assetID, version, size string) (Content, error) {
	if version == "" {
		return Content{}, apperror.NotFound("Asset version is required")
	}
	asset, err := s.store.FindReadyAsset(ctx, assetID)
	if err != nil {
		return Content{}, err
	}
	if asset == nil {
		return Content{}, apperror.NotFound("Asset was not found")
	}
	expected := AssetVersion(asset.ChecksumSHA256, asset.UpdatedAt)
	if version != expected {
		return Content{}, apperror.NotFound("Asset version mismatch")
	}
	if size != "" && asset.Kind == "ARTWORK" {
		switch size {
		case "128", "256", "512", "1024":
		default:
			return Content{}, apperror.Validation("Artwork size must be 128, 256, 512, or 1024")
		}
		edge, _ := strconv.Atoi(size)
		variant := expected + "-thumbnail-v1-" + size
		content, err := s.content.Thumbnail(ctx, asset, variant, edge)
		if !errors.Is(err, ErrThumbnailSource) {
			return content, err
		}
	}
	return s.content.Original(asset, expected)
}
