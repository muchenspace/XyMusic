package metadata

import (
	"maps"
	"reflect"
	"slices"

	"xymusic/server/internal/shared/apperror"
)

// Document holds validated source tags and the effective values of one revision.
type Document struct {
	Raw       MetadataSnapshot
	Overrides MetadataOverrides
	Effective MetadataSnapshot
}

func DecodeDocument(rawJSON, overridesJSON []byte) (Document, error) {
	raw, err := DecodeSnapshot(rawJSON)
	if err != nil {
		return Document{}, apperror.Internal("Stored track metadata is invalid", err)
	}
	overrides, err := DecodeOverrides(overridesJSON)
	if err != nil {
		return Document{}, apperror.Internal("Stored metadata overrides are invalid", err)
	}
	effective := raw
	if len(overrides) > 0 {
		effective, err = ApplyMetadataOverrides(raw, overrides)
		if err != nil {
			return Document{}, apperror.Internal("Stored metadata overrides are invalid", err)
		}
	}
	return Document{Raw: raw, Overrides: overrides, Effective: effective}, nil
}

// Change is the single validated edit against a locked revision for every metadata writer.
type Change struct {
	TrackID             string
	Version             int
	Overrides           MetadataOverrides
	Previous, Effective MetadataSnapshot
}

func (c Change) CreditsChanged() bool {
	return !slices.Equal(c.Effective.Credits, c.Previous.Credits)
}

func (c Change) AlbumChanged() bool {
	return !equalOptional(c.Effective.Album, c.Previous.Album) ||
		!equalOptional(c.Effective.ReleaseDate, c.Previous.ReleaseDate) ||
		!slices.Equal(c.Effective.AlbumArtists, c.Previous.AlbumArtists)
}

func (document Document) PrepareChange(trackID string, version int, patch MetadataOverrides) (Change, error) {
	current := document.Overrides
	if len(patch) == 0 {
		return Change{}, apperror.Validation("At least one metadata field must be changed")
	}
	next := make(MetadataOverrides, len(current)+len(patch))
	maps.Copy(next, current)
	maps.Copy(next, patch)
	if reflect.DeepEqual(current, next) {
		return Change{}, apperror.Conflict(apperror.CodeResourceConflict, "The metadata edit does not change any field", nil)
	}
	effective, err := ApplyMetadataOverrides(document.Raw, next)
	if err != nil {
		return Change{}, err
	}
	return Change{TrackID: trackID, Version: version, Overrides: next, Previous: document.Effective, Effective: effective}, nil
}
