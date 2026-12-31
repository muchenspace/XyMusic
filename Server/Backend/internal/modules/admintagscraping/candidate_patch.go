package admintagscraping

import (
	"slices"
	"strconv"
	"strings"

	"xymusic/server/internal/shared/metadata"
)

func candidatePatch(candidate Candidate, fields ApplyFields, current metadata.MetadataSnapshot) (MetadataPatch, []string) {
	patch := MetadataPatch{}
	applied := make([]string, 0, 12)
	set := func(field string, value any) {
		patch[field] = value
		applied = append(applied, field)
	}
	text := func(field, value string, previous *string) {
		if value == "" || (previous != nil && *previous != "" && (!fields.Overwrite || sameText(value, *previous))) {
			return
		}
		set(field, value)
	}
	if fields.Title {
		text("title", candidate.Name, &current.Title)
	}
	if fields.Artist {
		names := SplitArtists(candidate.Artist)
		if len(names) > 0 {
			credits := make([]metadata.MetadataCredit, len(names))
			for i, name := range names {
				credits[i] = metadata.MetadataCredit{Name: name, Role: metadata.CreditPrimary}
			}
			sameCredit := func(a, b metadata.MetadataCredit) bool { return a.Role == b.Role && sameText(a.Name, b.Name) }
			if len(current.Credits) == 0 || fields.Overwrite && !slices.EqualFunc(credits, current.Credits, sameCredit) {
				set("credits", credits)
			}
			if len(current.AlbumArtists) == 0 || fields.Overwrite && !slices.EqualFunc(names, current.AlbumArtists, sameText) {
				set("albumArtists", names)
			}
		}
	}
	if fields.Album {
		text("album", candidate.Album, current.Album)
	}
	if fields.Year {
		if date := releaseDatePattern.FindStringSubmatch(candidate.Year); len(date) == 2 {
			text("releaseDate", date[1], current.ReleaseDate)
		}
	}
	position := func(field, number string, previous *int) {
		value, err := strconv.Atoi(strings.TrimSpace(number))
		if err == nil && value > 0 && (previous == nil || fields.Overwrite && *previous != value) {
			set(field, value)
		}
	}
	track, total, _ := strings.Cut(candidate.Track, "/")
	position("trackNumber", track, current.TrackNumber)
	position("trackTotal", total, current.TrackTotal)
	disc, total, _ := strings.Cut(candidate.Disc, "/")
	position("discNumber", disc, current.DiscNumber)
	position("discTotal", total, current.DiscTotal)
	if fields.Genre && candidate.Genre != "" {
		genres := []string{candidate.Genre}
		if len(current.Genres) == 0 || fields.Overwrite && !slices.EqualFunc(genres, current.Genres, sameText) {
			set("genres", genres)
		}
	}
	return patch, applied
}

func sameText(a, b string) bool {
	return a == b || NormalizeText(a) == NormalizeText(b)
}
