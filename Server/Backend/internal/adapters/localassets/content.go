package localassetsadapter

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"io/fs"

	"xymusic/server/internal/modules/localassets"
	"xymusic/server/internal/shared/apperror"
)

func (store *MediaReader) Original(asset *localassets.AssetRecord, version string) (localassets.Content, error) {
	file, err := store.media.OpenAsset(asset.StoragePath)
	if err != nil {
		if errors.Is(err, fs.ErrNotExist) {
			return localassets.Content{}, apperror.NotFound("Asset file was not found")
		}
		return localassets.Content{}, fmt.Errorf("open asset file: %w", err)
	}
	stat, err := file.Stat()
	if err != nil {
		_ = file.Close()
		return localassets.Content{}, fmt.Errorf("stat asset file: %w", err)
	}
	return localassets.Content{AssetID: asset.ID, Version: version, MIMEType: asset.MimeType, ModifiedAt: stat.ModTime(), Reader: file}, nil
}

type thumbnailReader struct{ *bytes.Reader }

func (thumbnailReader) Close() error { return nil }

func (store *MediaReader) Thumbnail(ctx context.Context, asset *localassets.AssetRecord, version string, edge int) (localassets.Content, error) {
	image, err := store.get(ctx, asset, asset.ID+":"+version, edge)
	if err != nil {
		if errors.Is(err, fs.ErrNotExist) {
			return localassets.Content{}, apperror.NotFound("Asset file was not found")
		}
		return localassets.Content{}, err
	}
	return localassets.Content{AssetID: asset.ID, Version: version, MIMEType: image.contentType, ModifiedAt: image.modTime, Reader: thumbnailReader{bytes.NewReader(image.data)}}, nil
}
