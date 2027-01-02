package catalog

import (
	"context"

	"xymusic/server/internal/shared/mediadto"
)

// TrackSummaries preserves order and repeats for playback queues, while fetching
// and presenting each visible track just once.
func (s *Service) TrackSummaries(ctx context.Context, userID string, trackIDs []string) ([]mediadto.TrackSummaryDTO, error) {
	find := func(ctx context.Context, ids []string) ([]TrackRecord, error) {
		return s.repository.FindTracks(ctx, userID, ids)
	}
	byID, err := summariesByID(ctx, trackIDs, find, s.presentTracks, func(t mediadto.TrackSummaryDTO) string { return t.ID })
	if err != nil {
		return nil, err
	}
	result := make([]mediadto.TrackSummaryDTO, 0, len(trackIDs))
	for _, id := range trackIDs {
		if track, exists := byID[id]; exists {
			result = append(result, track)
		}
	}
	return result, nil
}

func (s *Service) ArtistSummaries(ctx context.Context, ids []string) (map[string]mediadto.ArtistSummaryDTO, error) {
	return summariesByID(ctx, ids, s.repository.FindArtists, s.presentArtists, func(a mediadto.ArtistSummaryDTO) string { return a.ID })
}

func (s *Service) AlbumSummaries(ctx context.Context, ids []string) (map[string]mediadto.AlbumSummaryDTO, error) {
	return summariesByID(ctx, ids, s.repository.FindAlbums, s.presentAlbums, func(a mediadto.AlbumSummaryDTO) string { return a.ID })
}

// A media item can appear in several periods. Resolve IDs in a single batch per
// media type and use the same visibility and artwork rules as the catalog.
func summariesByID[Record, Summary any](
	ctx context.Context,
	ids []string,
	find func(context.Context, []string) ([]Record, error),
	present func(context.Context, []Record) ([]Summary, error),
	idOf func(Summary) string,
) (map[string]Summary, error) {
	if len(ids) == 0 {
		return nil, nil
	}
	unique := make([]string, 0, len(ids))
	seen := make(map[string]struct{}, len(ids))
	for _, id := range ids {
		if _, exists := seen[id]; !exists {
			seen[id] = struct{}{}
			unique = append(unique, id)
		}
	}
	records, err := find(ctx, unique)
	if err != nil {
		return nil, err
	}
	items, err := present(ctx, records)
	if err != nil {
		return nil, err
	}
	byID := make(map[string]Summary, len(items))
	for _, item := range items {
		byID[idOf(item)] = item
	}
	return byID, nil
}
