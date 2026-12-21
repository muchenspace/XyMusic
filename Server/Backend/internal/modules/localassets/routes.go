package localassets

import (
	"bytes"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"strconv"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"

	"xymusic/server/internal/platform/httpserver"
	"xymusic/server/internal/platform/localmedia"
	"xymusic/server/internal/shared/apperror"
)

type Routes struct {
	store      Store
	media      *localmedia.Store
	thumbnails *thumbnailStore
}

func NewRoutes(store Store, media *localmedia.Store) (*Routes, error) {
	if store == nil || media == nil {
		return nil, errors.New("local assets routes require store and media")
	}
	return &Routes{store: store, media: media, thumbnails: newThumbnailStore(media)}, nil
}

func (routes *Routes) Register(router gin.IRouter) {
	router.GET("/api/v1/assets/:assetId/:version", httpserver.Handle(routes.serveAsset))
	router.HEAD("/api/v1/assets/:assetId/:version", httpserver.Handle(routes.serveAsset))
}

func (routes *Routes) serveAsset(c *gin.Context) error {
	assetID := c.Param("assetId")
	if _, err := uuid.Parse(assetID); err != nil {
		return apperror.NotFound("Asset was not found")
	}
	version := c.Param("version")
	if version == "" {
		return apperror.NotFound("Asset version is required")
	}

	asset, err := routes.store.FindReadyAsset(c.Request.Context(), assetID)
	if err != nil {
		return err
	}
	if asset == nil {
		return apperror.NotFound("Asset was not found")
	}

	expectedVersion := AssetVersion(asset.ChecksumSHA256, asset.UpdatedAt)
	if version != expectedVersion {
		return apperror.NotFound("Asset version mismatch")
	}

	size := c.Query("size")
	if size != "" && asset.Kind == "ARTWORK" {
		switch size {
		case "128", "256", "512", "1024":
		default:
			return apperror.Validation("Artwork size must be 128, 256, 512, or 1024")
		}
		edge, _ := strconv.Atoi(size)
		variant := expectedVersion + "-thumbnail-v1-" + size
		image, err := routes.thumbnails.get(c.Request.Context(), asset, asset.ID+":"+variant, edge)
		if err == nil {
			serveAssetContent(c, asset.ID, variant, image.contentType, image.modTime, bytes.NewReader(image.data))
			return nil
		}
		if !errors.Is(err, errThumbnailSource) {
			if errors.Is(err, os.ErrNotExist) {
				return apperror.NotFound("Asset file was not found")
			}
			return err
		}
	}

	file, err := routes.media.OpenAsset(asset.StoragePath)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return apperror.NotFound("Asset file was not found")
		}
		return fmt.Errorf("open asset file: %w", err)
	}
	defer file.Close()

	stat, err := file.Stat()
	if err != nil {
		return fmt.Errorf("stat asset file: %w", err)
	}

	serveAssetContent(c, asset.ID, expectedVersion, asset.MimeType, stat.ModTime(), file)
	return nil
}

func serveAssetContent(c *gin.Context, assetID, version, contentType string, modTime time.Time, content io.ReadSeeker) {
	etag := fmt.Sprintf(`"%s"`, version)
	c.Header("Cache-Control", "public, max-age=31536000, immutable")
	c.Header("ETag", etag)
	if contentType != "" {
		c.Header("Content-Type", contentType)
	}
	http.ServeContent(c.Writer, c.Request, assetID, modTime, content)
}
