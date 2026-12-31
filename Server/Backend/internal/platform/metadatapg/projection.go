// The catalog projection is transaction-scoped. All writers share the same
// identity, credit order, version, and lyric provenance rules.
package metadatapg

import (
	"context"
	"encoding/json"
	"fmt"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/metadata"
)

type Origin string

const (
	Manual  Origin = "MANUAL"
	Scraped Origin = "SCRAPED"
)

func sameValue[T comparable](a, b *T) bool { return a == b || a != nil && b != nil && *a == *b }

// Apply accepts locked track revisions only. The caller commits after all
// projections succeed. Unrelated columns and their update clocks are preserved.
func Apply(ctx context.Context, tx pgx.Tx, actorID string, changes []metadata.Change, origin Origin) error {
	if len(changes) == 0 {
		return nil
	}
	artists, err := resolveArtists(ctx, tx, changes)
	if err != nil {
		return err
	}
	albums, err := projectAlbums(ctx, tx, changes, artists)
	if err != nil {
		return err
	}
	if err := updateTracks(ctx, tx, actorID, changes, albums.next); err != nil {
		return err
	}
	if err := removeEmptyAlbums(ctx, tx, albums.previous); err != nil {
		return err
	}
	if err := replaceCredits(ctx, tx, changes, artists); err != nil {
		return err
	}
	return projectLyrics(ctx, tx, changes, origin)
}

type trackUpdate struct {
	ID              string                     `json:"id"`
	Version         int                        `json:"version"`
	Overrides       metadata.MetadataOverrides `json:"overrides"`
	Title           *string                    `json:"title,omitempty"`
	NormalizedTitle *string                    `json:"lookup,omitempty"`
	SetAlbum        bool                       `json:"set_album"`
	AlbumID         *string                    `json:"album_id,omitempty"`
	SetTrack        bool                       `json:"set_track"`
	TrackNumber     *int                       `json:"track_number,omitempty"`
	SetDisc         bool                       `json:"set_disc"`
	DiscNumber      *int                       `json:"disc_number,omitempty"`
}

func updateTracks(ctx context.Context, tx pgx.Tx, actorID string, changes []metadata.Change, albums map[string]*string) error {
	rows := make([]trackUpdate, len(changes))
	for i, c := range changes {
		current, previous := c.Effective, c.Previous
		row := trackUpdate{ID: c.TrackID, Version: c.Version, Overrides: c.Overrides,
			SetTrack: !sameValue(previous.TrackNumber, current.TrackNumber), TrackNumber: current.TrackNumber,
			SetDisc: !sameValue(previous.DiscNumber, current.DiscNumber), DiscNumber: current.DiscNumber}
		row.AlbumID, row.SetAlbum = albums[c.TrackID]
		if previous.Title != current.Title {
			lookup := metadata.NormalizeLookup(current.Title)
			row.Title, row.NormalizedTitle = &current.Title, &lookup
		}
		rows[i] = row
	}
	document, err := json.Marshal(rows)
	if err != nil {
		return fmt.Errorf("encode track edits: %w", err)
	}
	cmd, err := tx.Exec(ctx, `
        WITH changes AS MATERIALIZED (
            SELECT * FROM jsonb_to_recordset($1::jsonb) AS edits(
                id uuid, version integer, overrides jsonb, title text, lookup text,
                set_album boolean, album_id uuid, set_track boolean, track_number integer,
                set_disc boolean, disc_number integer
            )
        ), edited AS (
            UPDATE track_metadata m SET overrides=c.overrides,updated_by=$2,
                version=m.version+1,updated_at=now()
            FROM changes c WHERE m.track_id=c.id AND m.version=c.version
            RETURNING m.track_id
        )
        UPDATE tracks t SET title=coalesce(c.title,t.title), normalized_title=coalesce(c.lookup,t.normalized_title),
            album_id=CASE WHEN c.set_album THEN c.album_id ELSE t.album_id END,
            track_number=CASE WHEN c.set_track THEN c.track_number ELSE t.track_number END,
            disc_number=CASE WHEN c.set_disc THEN c.disc_number ELSE t.disc_number END,
            version=t.version+1,updated_at=now()
        FROM changes c JOIN edited e ON e.track_id=c.id WHERE t.id=c.id`, document, actorID)
	if err != nil {
		return fmt.Errorf("apply track metadata edits: %w", err)
	}
	if cmd.RowsAffected() != int64(len(changes)) {
		return apperror.Conflict(apperror.CodeVersionConflict, "Track metadata version is stale", nil)
	}
	return nil
}
