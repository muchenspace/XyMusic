package localassetshttp

import (
	"context"
	"errors"
	"fmt"
	"io"
	"net/http"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"

	"xymusic/server/internal/modules/localassets"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/transport/httpserver"
)

type AssetSource interface {
	Open(context.Context, string, string, string) (localassets.Content, error)
}

type Routes struct{ assets AssetSource }

func NewRoutes(assets AssetSource) (*Routes, error) {
	if assets == nil {
		return nil, errors.New("local assets routes require store and media")
	}
	return &Routes{assets: assets}, nil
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
	content, err := routes.assets.Open(c.Request.Context(), assetID, c.Param("version"), c.Query("size"))
	if err != nil {
		return err
	}
	defer content.Reader.Close()
	serveAssetContent(c, content.AssetID, content.Version, content.MIMEType, content.ModifiedAt, content.Reader)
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
