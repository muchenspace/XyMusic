package localassetshttp

import (
	"errors"
	"fmt"
	"time"

	"xymusic/server/internal/modules/localassets"
)

// Presenter builds artwork URLs and cache keys for other modules.
type Presenter struct{}

func NewPresenter() *Presenter {
	return &Presenter{}
}

func (p *Presenter) PresentArtwork(assetID string, checksum *string, updatedAt time.Time) (string, string, error) {
	if assetID == "" {
		return "", "", errors.New("asset ID is required")
	}
	version := localassets.AssetVersion(checksum, updatedAt)
	return fmt.Sprintf("/api/v1/assets/%s/%s", assetID, version), fmt.Sprintf("%s:%s", assetID, version), nil
}
