package adminmanagementadapter

import (
	"context"

	"xymusic/server/internal/shared/mediadto"
)

type managementArtworkStub struct{}

func (managementArtworkStub) Artworks(context.Context, []string) (map[string]mediadto.ArtworkDTO, error) {
	return map[string]mediadto.ArtworkDTO{}, nil
}
