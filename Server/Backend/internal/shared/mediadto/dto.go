// Package mediadto holds artwork, references and media summaries shared by catalog,
// identity, playlist and admin modules. JSON tags are part of the API v1
// contract and must not change.
package mediadto

type ArtworkDTO struct {
	AssetID  string `json:"assetId"`
	URL      string `json:"url"`
	CacheKey string `json:"cacheKey"`
	MimeType string `json:"mimeType"`
	Width    *int   `json:"width,omitempty"`
	Height   *int   `json:"height,omitempty"`
}

type AlbumReferenceDTO struct {
	ID    string `json:"id"`
	Title string `json:"title"`
}

type ArtistReferenceDTO struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

type ArtistSummaryDTO struct {
	ID      string      `json:"id"`
	Name    string      `json:"name"`
	Artwork *ArtworkDTO `json:"artwork"`
}

type AlbumSummaryDTO struct {
	ID          string               `json:"id"`
	Title       string               `json:"title"`
	Artists     []ArtistReferenceDTO `json:"artists"`
	Cover       *ArtworkDTO          `json:"cover"`
	ReleaseDate *string              `json:"releaseDate"`
	TrackCount  int                  `json:"trackCount"`
}

type TrackSummaryDTO struct {
	ID          string               `json:"id"`
	Title       string               `json:"title"`
	Artists     []ArtistReferenceDTO `json:"artists"`
	Album       *AlbumReferenceDTO   `json:"album"`
	Artwork     *ArtworkDTO          `json:"artwork"`
	DurationMS  int64                `json:"durationMs"`
	TrackNumber *int                 `json:"trackNumber"`
	DiscNumber  int                  `json:"discNumber"`
	IsFavorite  bool                 `json:"isFavorite"`
	PublishedAt string               `json:"publishedAt"`
}
