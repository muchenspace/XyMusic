package adminmanagementadapter

import (
	"context"

	"xymusic/server/internal/modules/catalog"
)

type managementArtworkStub struct{}

func (managementArtworkStub) Artworks(context.Context, []string) (map[string]catalog.ArtworkDTO, error) {
	return map[string]catalog.ArtworkDTO{}, nil
}
