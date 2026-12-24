package localassets

import (
	"context"
	"errors"
	"io"
	"time"
)

// AssetRecord is the persisted media asset row needed to serve artwork.
type AssetRecord struct {
	ID             string
	StoragePath    string
	Kind           string
	MimeType       string
	SizeBytes      int64
	ChecksumSHA256 *string
	Status         string
	UpdatedAt      time.Time
}

// Store is the persistence port for ready local assets.
type Store interface {
	FindReadyAsset(ctx context.Context, assetID string) (*AssetRecord, error)
}

var ErrThumbnailSource = errors.New("artwork cannot be used to create a thumbnail")

type Content struct {
	AssetID    string
	Version    string
	MIMEType   string
	ModifiedAt time.Time
	Reader     io.ReadSeekCloser
}

type ContentReader interface {
	Original(asset *AssetRecord, version string) (Content, error)
	Thumbnail(ctx context.Context, asset *AssetRecord, version string, edge int) (Content, error)
}
