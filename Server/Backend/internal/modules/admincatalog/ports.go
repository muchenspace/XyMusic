package admincatalog

import (
	"context"

	"xymusic/server/internal/shared/mediadto"
)

type Store interface {
	ListArtists(context.Context, CollectionQuery) ([]ArtistRecord, int, error)
	FindArtist(context.Context, string) (ArtistRecord, error)
	ListAlbums(context.Context, CollectionQuery) ([]AlbumRecord, int, error)
	FindDuplicateAlbums(context.Context, DuplicateAlbumQuery) (DuplicateAlbumPage, error)
	FindAlbum(context.Context, string, int, *AlbumTrackCursor, *int) (AlbumRecord, []TrackRecord, int, error)
	ListTracks(context.Context, TrackQuery) ([]TrackRecord, int, error)
	FindTrack(context.Context, string, int, *TrackLyricCursor, *int) (TrackRecord, int, error)
}

type ArtworkPresenter interface {
	Artworks(context.Context, []string) (map[string]mediadto.ArtworkDTO, error)
}
