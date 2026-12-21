package localassets

import (
	"errors"
	"fmt"
	"strconv"
	"time"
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
	version := AssetVersion(checksum, updatedAt)
	return fmt.Sprintf("/api/v1/assets/%s/%s", assetID, version), fmt.Sprintf("%s:%s", assetID, version), nil
}

// AssetVersion selects a single immutable URL version for each asset.
func AssetVersion(checksum *string, updatedAt time.Time) string {
	if checksum != nil && *checksum != "" {
		return *checksum
	}
	return strconv.FormatInt(updatedAt.UnixMilli(), 10)
}
