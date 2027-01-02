package catalog

import (
	"context"
	"errors"
)

var ErrNotFound = errors.New("catalog record not found")

// Store is the catalog persistence boundary. Repository is the production
// pgxpool implementation; the interface also keeps service tests independent
// from PostgreSQL.
type Store interface {
	ListTracks(ctx context.Context, query ListTracksQuery) ([]TrackRecord, error)
	RandomTracks(ctx context.Context, userID string, limit int) ([]TrackRecord, error)
	FindTracks(ctx context.Context, userID string, trackIDs []string) ([]TrackRecord, error)
	FindTrack(ctx context.Context, userID, trackID string) (TrackRecord, error)
	FindLyric(ctx context.Context, trackID string) (*LyricRecord, error)
	ListArtists(ctx context.Context, query ListArtistsQuery) ([]ArtistRecord, error)
	FindArtists(ctx context.Context, artistIDs []string) ([]ArtistRecord, error)
	FindArtist(ctx context.Context, artistID string) (ArtistRecord, error)
	ListAlbums(ctx context.Context, query ListAlbumsQuery) ([]AlbumRecord, error)
	RandomAlbums(ctx context.Context, limit int) ([]AlbumRecord, error)
	FindAlbums(ctx context.Context, albumIDs []string) ([]AlbumRecord, error)
	FindAlbum(ctx context.Context, albumID string) (AlbumRecord, error)
	SearchTracks(ctx context.Context, query SearchQuery) ([]TrackRecord, error)
	SearchArtists(ctx context.Context, query SearchQuery) ([]ArtistRecord, error)
	SearchAlbums(ctx context.Context, query SearchQuery) ([]AlbumRecord, error)
}
