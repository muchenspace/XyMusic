package catalog

import "xymusic/server/internal/shared/mediadto"

type LyricDTO struct {
	ID           string  `json:"id"`
	TrackID      string  `json:"trackId"`
	Language     string  `json:"language"`
	Format       string  `json:"format"`
	Timing       string  `json:"timing"`
	OffsetTenths int64   `json:"offsetTenths"`
	Content      string  `json:"content"`
	Translation  *string `json:"translation,omitempty"`
	Romanization *string `json:"romanization,omitempty"`
	TrackVersion int     `json:"trackVersion"`
	UpdatedAt    string  `json:"updatedAt"`
}

type TrackDetailDTO struct {
	mediadto.TrackSummaryDTO
	Lyric *LyricDTO `json:"lyric"`
}

type ArtistSummaryDTO struct {
	ID      string               `json:"id"`
	Name    string               `json:"name"`
	Artwork *mediadto.ArtworkDTO `json:"artwork"`
}

type ArtistDetailDTO struct {
	ID          string               `json:"id"`
	Name        string               `json:"name"`
	Artwork     *mediadto.ArtworkDTO `json:"artwork"`
	Description *string              `json:"description"`
}

type AlbumSummaryDTO struct {
	ID          string                        `json:"id"`
	Title       string                        `json:"title"`
	Artists     []mediadto.ArtistReferenceDTO `json:"artists"`
	Cover       *mediadto.ArtworkDTO          `json:"cover"`
	ReleaseDate *string                       `json:"releaseDate"`
	TrackCount  int                           `json:"trackCount"`
}

type AlbumDetailDTO struct {
	AlbumSummaryDTO
	Description *string `json:"description"`
}

type TrackPageDTO struct {
	Items      []mediadto.TrackSummaryDTO `json:"items"`
	NextCursor *string                    `json:"nextCursor"`
}

type ArtistPageDTO struct {
	Items      []ArtistSummaryDTO `json:"items"`
	NextCursor *string            `json:"nextCursor"`
}

type AlbumPageDTO struct {
	Items      []AlbumSummaryDTO `json:"items"`
	NextCursor *string           `json:"nextCursor"`
}

type RandomTracksDTO struct {
	Items []mediadto.TrackSummaryDTO `json:"items"`
}

type RandomAlbumsDTO struct {
	Items []AlbumSummaryDTO `json:"items"`
}

type SearchResultDTO struct {
	Query   string         `json:"query"`
	Scope   SearchScope    `json:"scope"`
	Tracks  *TrackPageDTO  `json:"tracks,omitempty"`
	Artists *ArtistPageDTO `json:"artists,omitempty"`
	Albums  *AlbumPageDTO  `json:"albums,omitempty"`
}

type ListTracksInput struct {
	Cursor   string
	Limit    *int
	ArtistID string
	AlbumID  string
	Sort     TrackSort
}

type ListArtistsInput struct {
	Cursor string
	Limit  *int
	Sort   ArtistSort
}

type ListAlbumsInput struct {
	Cursor   string
	Limit    *int
	ArtistID string
	Sort     AlbumSort
}

type SearchInput struct {
	Query  string
	Scope  SearchScope
	Cursor string
	Limit  *int
}
