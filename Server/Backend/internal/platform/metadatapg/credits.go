package metadatapg

import (
	"context"
	"errors"
	"fmt"
	"sort"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/shared/metadata"
)

func replaceCredits(ctx context.Context, tx pgx.Tx, changes []metadata.Change, artists map[string]string) error {
	var targets, tracks, ids, roles []string
	var positions []int
	for _, c := range changes {
		if !c.CreditsChanged() {
			continue
		}
		targets = append(targets, c.TrackID)
		for i, credit := range c.Effective.Credits {
			tracks = append(tracks, c.TrackID)
			ids = append(ids, artists[metadata.NormalizeLookup(credit.Name)])
			roles = append(roles, string(credit.Role))
			positions = append(positions, i)
		}
	}
	if len(targets) == 0 {
		return nil
	}
	if _, err := tx.Exec(ctx, `DELETE FROM track_artists WHERE track_id=ANY($1::uuid[])`, targets); err != nil {
		return fmt.Errorf("replace track credits: %w", err)
	}
	_, err := tx.Exec(ctx, `
        INSERT INTO track_artists(track_id,artist_id,role,sort_order)
        SELECT track_id,artist_id,role::artist_credit_role,position
        FROM unnest($1::uuid[],$2::uuid[],$3::text[],$4::int[]) AS c(track_id,artist_id,role,position)`, tracks, ids, roles, positions)
	if err != nil {
		return fmt.Errorf("insert track credits: %w", err)
	}
	return nil
}

// The normalized name is indexed but not unique. Lock names in a fixed order
// before resolving them, and preserve the lowest ID when duplicates already exist.
func resolveArtists(ctx context.Context, tx pgx.Tx, changes []metadata.Change) (map[string]string, error) {
	byName := make(map[string]string)
	add := func(name string) {
		key := metadata.NormalizeLookup(name)
		if _, ok := byName[key]; !ok {
			byName[key] = name
		}
	}
	for _, change := range changes {
		if change.CreditsChanged() {
			for _, c := range change.Effective.Credits {
				add(c.Name)
			}
		}
		if change.AlbumChanged() && change.Effective.Album != nil {
			for _, name := range change.Effective.AlbumArtists {
				add(name)
			}
		}
	}
	if len(byName) == 0 {
		return nil, nil
	}
	keys := make([]string, 0, len(byName))
	for key := range byName {
		keys = append(keys, key)
	}
	sort.Strings(keys)
	names := make([]string, len(keys))
	for i, key := range keys {
		names[i] = byName[key]
	}
	if _, err := tx.Exec(ctx, `SELECT pg_advisory_xact_lock(hashtextextended(name,1))
        FROM unnest($1::text[]) WITH ORDINALITY AS requested(name,ord) ORDER BY ord`, keys); err != nil {
		return nil, fmt.Errorf("lock artist names: %w", err)
	}
	rows, err := tx.Query(ctx, `
        WITH matched AS MATERIALIZED (
            SELECT k.lookup,k.name,(SELECT id FROM artists a WHERE a.normalized_name=k.lookup ORDER BY id LIMIT 1) id
            FROM unnest($1::text[],$2::text[]) AS k(lookup,name)
        ), created AS (
            INSERT INTO artists(name,normalized_name) SELECT name,lookup FROM matched WHERE id IS NULL
            RETURNING normalized_name,id
        ) SELECT lookup,id::text FROM matched WHERE id IS NOT NULL
          UNION ALL SELECT normalized_name,id::text FROM created`, keys, names)
	if err != nil {
		return nil, fmt.Errorf("resolve projected artists: %w", err)
	}
	defer rows.Close()
	result := make(map[string]string, len(keys))
	for rows.Next() {
		var key, id string
		if err := rows.Scan(&key, &id); err != nil {
			return nil, fmt.Errorf("scan projected artist: %w", err)
		}
		result[key] = id
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("read projected artists: %w", err)
	}
	if len(result) != len(keys) {
		return nil, errors.New("incomplete projected artist list")
	}
	return result, nil
}
