package metadatapg

import (
	"context"
	"encoding/json"
	"fmt"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/shared/metadata"
)

type albumChanges struct {
	next     map[string]*string
	previous []string
}

type albumRequest struct {
	TrackID    string   `json:"track_id"`
	Title      *string  `json:"title"`
	Lookup     string   `json:"lookup"`
	Release    *string  `json:"released"`
	ArtistIDs  []string `json:"artists"`
	HasArtwork bool     `json:"artwork"`
}

func projectAlbums(ctx context.Context, tx pgx.Tx, changes []metadata.Change, artists map[string]string) (albumChanges, error) {
	var requests []albumRequest
	var titles []string
	for _, c := range changes {
		if !c.AlbumChanged() {
			continue
		}
		value := c.Effective
		request := albumRequest{TrackID: c.TrackID, Title: value.Album, Release: catalogReleaseDate(value.ReleaseDate), HasArtwork: value.HasArtwork}
		if value.Album != nil {
			request.Lookup = metadata.NormalizeLookup(*value.Album)
			titles = append(titles, request.Lookup)
			request.ArtistIDs = make([]string, len(value.AlbumArtists))
			for i, name := range value.AlbumArtists {
				request.ArtistIDs[i] = artists[metadata.NormalizeLookup(name)]
			}
		}
		requests = append(requests, request)
	}
	if len(requests) == 0 {
		return albumChanges{}, nil
	}
	payload, err := json.Marshal(requests)
	if err != nil {
		return albumChanges{}, fmt.Errorf("encode album changes: %w", err)
	}
	if len(titles) > 0 {
		if _, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock(hashtextextended(name,0))
            FROM (SELECT DISTINCT name FROM unnest($1::text[]) names(name) ORDER BY name) locked`, titles); err != nil {
			return albumChanges{}, fmt.Errorf("lock projected albums: %w", err)
		}
	}
	rows, err := tx.Query(ctx, projectAlbumsSQL, payload)
	if err != nil {
		return albumChanges{}, fmt.Errorf("project albums: %w", err)
	}
	defer rows.Close()
	result := albumChanges{next: make(map[string]*string, len(requests))}
	for rows.Next() {
		var trackID string
		var next, previous *string
		if err := rows.Scan(&trackID, &previous, &next); err != nil {
			return albumChanges{}, fmt.Errorf("read projected album: %w", err)
		}
		result.next[trackID] = next
		if previous != nil && !sameValue(previous, next) {
			result.previous = append(result.previous, *previous)
		}
	}
	if err := rows.Err(); err != nil {
		return albumChanges{}, fmt.Errorf("read projected albums: %w", err)
	}
	if len(result.next) != len(requests) {
		return albumChanges{}, fmt.Errorf("projected %d of %d albums", len(result.next), len(requests))
	}
	return result, nil
}

// A normalized title and ordered primary credits identify an album. Keep a
// track's own match first. Create at most one row for each missing identity.
const projectAlbumsSQL = `
    WITH requested AS MATERIALIZED (
        SELECT r.*,t.album_id AS previous,CASE WHEN r.artwork THEN a.cover_asset_id END AS cover
        FROM jsonb_to_recordset($1::jsonb) r(track_id uuid,title text,lookup text,released date,artists uuid[],artwork boolean)
        JOIN tracks t ON t.id=r.track_id LEFT JOIN albums a ON a.id=t.album_id
    ), candidates AS MATERIALIZED (
        SELECT a.id,a.normalized_title,ARRAY(
            SELECT artist_id FROM album_artists WHERE album_id=a.id AND role='PRIMARY' ORDER BY sort_order
        ) AS artists
        -- Lock both sides of a move in the same order, including vacated albums.
        FROM albums a WHERE a.normalized_title IN (SELECT lookup FROM requested WHERE title IS NOT NULL)
            OR a.id IN (SELECT previous FROM requested WHERE previous IS NOT NULL)
        ORDER BY a.id FOR UPDATE OF a
    ), matched AS MATERIALIZED (
        SELECT r.*,(
            SELECT c.id FROM candidates c WHERE c.normalized_title=r.lookup AND c.artists=r.artists
            ORDER BY (c.id=r.previous) DESC NULLS LAST,c.id LIMIT 1
        ) AS existing
        FROM requested r
    ), planned AS MATERIALIZED (
        SELECT DISTINCT ON (lookup,artists) gen_random_uuid() AS id,lookup,artists,title,released,cover
        FROM matched WHERE existing IS NULL AND title IS NOT NULL
        ORDER BY lookup,artists,cover IS NULL,track_id
    ), inserted AS (
        INSERT INTO albums(id,title,normalized_title,release_date,cover_asset_id)
        SELECT id,title,lookup,released,cover FROM planned RETURNING id
    ), credits AS (
        INSERT INTO album_artists(album_id,artist_id,role,sort_order)
        SELECT a.id,c.artist,'PRIMARY',c.ord-1 FROM inserted a JOIN planned p ON p.id=a.id
        CROSS JOIN LATERAL unnest(p.artists) WITH ORDINALITY AS c(artist,ord)
    ), existing_changes AS (
        SELECT DISTINCT ON (existing) existing,released,cover FROM matched WHERE existing IS NOT NULL
        ORDER BY existing,cover IS NULL,track_id
    ), updated AS (
        UPDATE albums a SET release_date=e.released,cover_asset_id=coalesce(a.cover_asset_id,e.cover),
            version=a.version+1,updated_at=now()
        FROM existing_changes e WHERE a.id=e.existing
            AND (a.release_date IS DISTINCT FROM e.released OR (a.cover_asset_id IS NULL AND e.cover IS NOT NULL))
    )
    SELECT m.track_id::text,m.previous::text,coalesce(m.existing,p.id)::text
    FROM matched m LEFT JOIN planned p ON p.lookup=m.lookup AND p.artists=m.artists`

func removeEmptyAlbums(ctx context.Context, tx pgx.Tx, previous []string) error {
	if len(previous) == 0 {
		return nil
	}
	_, err := tx.Exec(ctx, `
        WITH removed AS (
            DELETE FROM albums a WHERE a.id=ANY($1::uuid[])
            AND NOT EXISTS (SELECT 1 FROM tracks WHERE album_id=a.id)
            RETURNING a.id,a.cover_asset_id
        )
        UPDATE media_assets asset SET status='DELETE_PENDING',updated_at=now()
        WHERE asset.id IN (SELECT cover_asset_id FROM removed)
            AND NOT EXISTS (SELECT 1 FROM artists WHERE artwork_asset_id=asset.id)
            AND NOT EXISTS (SELECT 1 FROM albums a WHERE a.cover_asset_id=asset.id AND a.id NOT IN (SELECT id FROM removed))
            AND NOT EXISTS (SELECT 1 FROM playlists WHERE cover_asset_id=asset.id)
            AND NOT EXISTS (SELECT 1 FROM user_profiles WHERE avatar_asset_id=asset.id)`, previous)
	if err != nil {
		return fmt.Errorf("remove vacated albums: %w", err)
	}
	return nil
}

func catalogReleaseDate(value *string) *string {
	if value == nil || len(*value) == 10 {
		return value
	}
	converted := *value + "-01"
	if len(*value) == 4 {
		converted += "-01"
	}
	return &converted
}
