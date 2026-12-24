package admintagscraping

import (
	"context"
	"time"
)

type ScrapingAPI interface {
	Search(context.Context, SearchInput) ([]Candidate, error)
	CandidateDetails(context.Context, Candidate, bool) (CandidateDetailsDTO, error)
	SearchArtists(context.Context, ArtistSearchInput) ([]ArtistCandidate, error)
	Apply(context.Context, string, string, ApplyInput) (ApplyResult, error)
	ApplyArtistArtwork(context.Context, string, string, ArtistArtworkApplyInput) (ArtistArtworkApplyResult, error)
	Artwork(context.Context, string) (DownloadedArtwork, error)
}

type BatchAPI interface {
	Create(context.Context, string, CreateBatchInput) (BatchJobDTO, error)
	Job(context.Context, string, *time.Time) (BatchJobDTO, error)
	Cancel(context.Context, string) (BatchJobDTO, error)
	Retry(context.Context, string) (BatchJobDTO, error)
}

func IsSearchableSource(source Source) bool {
	for _, candidate := range searchableSources {
		if source == candidate {
			return true
		}
	}
	return false
}

func UniqueSources(sources []Source) bool {
	seen := make(map[Source]struct{}, len(sources))
	for _, source := range sources {
		if _, exists := seen[source]; exists {
			return false
		}
		seen[source] = struct{}{}
	}
	return true
}

func UniqueMissingFields(fields []MissingField) bool {
	seen := make(map[MissingField]struct{}, len(fields))
	for _, field := range fields {
		if _, exists := seen[field]; exists {
			return false
		}
		seen[field] = struct{}{}
	}
	return true
}
