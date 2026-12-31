package libraryhttp

import "xymusic/server/internal/shared/mediadto"

func testTrack(id string, favorite bool) mediadto.TrackSummaryDTO {
	return mediadto.TrackSummaryDTO{
		ID: id, Title: "Title " + id, Artists: []mediadto.ArtistReferenceDTO{},
		DurationMS: 123, DiscNumber: 1, IsFavorite: favorite,
		PublishedAt: "2026-07-01T00:00:00.000Z",
	}
}
