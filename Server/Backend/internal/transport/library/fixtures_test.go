package libraryhttp

import "xymusic/server/internal/modules/catalog"

func testTrack(id string, favorite bool) catalog.TrackSummaryDTO {
	return catalog.TrackSummaryDTO{
		ID: id, Title: "Title " + id, Artists: []catalog.ArtistReferenceDTO{},
		DurationMS: 123, DiscNumber: 1, IsFavorite: favorite,
		PublishedAt: "2026-07-01T00:00:00.000Z",
	}
}
