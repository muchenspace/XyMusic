// Package metadatapg maintains the catalog projection shared by metadata writers.
package metadatapg

import (
	"context"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/metadata"
)

// Both pgx.Tx and pgxpool.Pool implement Database. Fenced jobs keep their transaction.
type Database interface {
	Query(context.Context, string, ...any) (pgx.Rows, error)
	Exec(context.Context, string, ...any) (pgconn.CommandTag, error)
}

const missingSnapshots = `
    WITH missing AS (
        SELECT DISTINCT id FROM unnest($1::uuid[]) AS requested(id)
        WHERE NOT EXISTS (SELECT 1 FROM track_metadata m WHERE m.track_id=requested.id)
    )
    SELECT missing.id::text, track.title, track.track_number, track.disc_number,
        album.title, album.release_date::text, album.cover_asset_id IS NOT NULL,
        COALESCE((
            SELECT jsonb_agg(jsonb_build_object('name', artist.name, 'role', credit.role)
                ORDER BY credit.sort_order, artist.name, artist.id)
            FROM track_artists credit JOIN artists artist ON artist.id=credit.artist_id
            WHERE credit.track_id=track.id
        ), '[]'::jsonb),
        ARRAY(
            SELECT artist.name::text FROM album_artists credit JOIN artists artist ON artist.id=credit.artist_id
            WHERE credit.album_id=track.album_id AND credit.role='PRIMARY'
            ORDER BY credit.sort_order, artist.name, artist.id
        ),
        (
            SELECT jsonb_build_object('content', l.content, 'format', l.format,
                'language', l.language, 'timing', l.timing, 'offsetTenths', l.offset_tenths,
                'translation', l.translation, 'romanization', l.romanization)
            FROM lyrics l WHERE l.track_id=track.id AND l.content IS NOT NULL
            ORDER BY l.is_default DESC, l.created_at, l.id LIMIT 1
        ),
        source.id::text, source.checksum_sha256, source.updated_at
    FROM missing
    LEFT JOIN tracks track ON track.id=missing.id
    LEFT JOIN albums album ON album.id=track.album_id
    LEFT JOIN LATERAL (
        SELECT s.id,s.checksum_sha256,s.updated_at
        FROM local_music_source_tracks mapping JOIN local_music_sources s ON s.id=mapping.source_id
        WHERE mapping.track_id=track.id
        ORDER BY CASE s.status WHEN 'READY' THEN 0 WHEN 'PROCESSING' THEN 1 ELSE 2 END,
            s.updated_at DESC, s.id LIMIT 1
    ) source ON true
    ORDER BY missing.id`

// Ensure validates every missing baseline before issuing a single atomic insert.
// The UUID projection deduplicates different spellings of the same ID.
func Ensure(ctx context.Context, db Database, ids []string) error {
	if len(ids) == 0 {
		return nil
	}
	rows, err := db.Query(ctx, missingSnapshots, ids)
	if err != nil {
		return fmt.Errorf("load catalog metadata baselines: %w", err)
	}
	defer rows.Close()
	var tracks, documents []string
	var sources, checksums []*string
	var scannedAt []*time.Time
	for rows.Next() {
		var trackID string
		var sourceID, checksum *string
		var scanned *time.Time
		var title *string
		var snapshot metadata.MetadataSnapshot
		if err := rows.Scan(&trackID, &title, &snapshot.TrackNumber, &snapshot.DiscNumber,
			&snapshot.Album, &snapshot.ReleaseDate, &snapshot.HasArtwork, &snapshot.Credits,
			&snapshot.AlbumArtists, &snapshot.Lyrics, &sourceID, &checksum, &scanned); err != nil {
			return fmt.Errorf("scan catalog metadata baseline: %w", err)
		}
		if title == nil {
			return apperror.NotFound("One or more tracks were not found")
		}
		normalized, err := metadata.NormalizeMetadataSnapshot(map[string]any{
			"title": *title, "credits": snapshot.Credits, "albumArtists": snapshot.AlbumArtists,
			"album": snapshot.Album, "releaseDate": snapshot.ReleaseDate,
			"trackNumber": snapshot.TrackNumber, "discNumber": snapshot.DiscNumber, "genres": []string{},
			"lyrics": snapshot.Lyrics, "hasArtwork": snapshot.HasArtwork,
		})
		if err != nil {
			return err
		}
		document, err := metadata.EncodeJSON(normalized)
		if err != nil {
			return err
		}
		tracks = append(tracks, trackID)
		sources = append(sources, sourceID)
		documents = append(documents, string(document))
		checksums = append(checksums, checksum)
		scannedAt = append(scannedAt, scanned)
	}
	if err := rows.Err(); err != nil {
		return fmt.Errorf("read catalog metadata baselines: %w", err)
	}
	if len(tracks) == 0 {
		return nil
	}
	_, err = db.Exec(ctx, `
        INSERT INTO track_metadata (track_id,source_id,raw_tags,raw_checksum_sha256,last_scanned_at)
        SELECT track_id,source_id,document::jsonb,checksum,scanned_at
        FROM unnest($1::uuid[],$2::uuid[],$3::text[],$4::text[],$5::timestamptz[])
            AS batch(track_id,source_id,document,checksum,scanned_at)
        ORDER BY track_id
        ON CONFLICT (track_id) DO NOTHING`, tracks, sources, documents, checksums, scannedAt)
	if err != nil {
		return fmt.Errorf("create catalog metadata baselines: %w", err)
	}
	return nil
}
