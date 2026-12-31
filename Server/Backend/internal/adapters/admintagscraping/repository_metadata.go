package admintagscrapingadapter

import (
	"context"
	"errors"
	"fmt"
	"sort"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/modules/admintagscraping"
	artworkpostgres "xymusic/server/internal/platform/artworkcompletionpg"
	"xymusic/server/internal/platform/metadatapg"
	"xymusic/server/internal/shared/apperror"
	metatags "xymusic/server/internal/shared/metadata"
)

func (repository *Repository) Metadata(ctx context.Context, trackID string) (admintagscraping.TrackMetadata, error) {
	fence := admintagscraping.BatchMutationFenceFromContext(ctx)
	if fence == nil {
		if err := metadatapg.Ensure(ctx, repository.pool, []string{trackID}); err != nil {
			return admintagscraping.TrackMetadata{}, err
		}
		return repository.loadMetadata(ctx, trackID)
	}
	tx, err := repository.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return admintagscraping.TrackMetadata{}, fmt.Errorf("begin fenced metadata load: %w", err)
	}
	defer tx.Rollback(ctx)
	if err := fence.Lock(ctx, artworkpostgres.Bind(tx)); err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	if err := metadatapg.Ensure(ctx, tx, []string{trackID}); err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	result, err := repository.loadMetadataWith(ctx, tx, trackID)
	if err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return admintagscraping.TrackMetadata{}, fmt.Errorf("commit fenced metadata load: %w", err)
	}
	return result, nil
}

func (repository *Repository) UpdateMetadata(
	ctx context.Context,
	actorID string,
	trackID string,
	expectedVersion int,
	patch admintagscraping.MetadataPatch,
	reason string,
) (admintagscraping.TrackMetadata, error) {
	tx, err := repository.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return admintagscraping.TrackMetadata{}, fmt.Errorf("begin metadata update: %w", err)
	}
	defer tx.Rollback(ctx)
	if fence := admintagscraping.BatchMutationFenceFromContext(ctx); fence != nil {
		if err := fence.Lock(ctx, artworkpostgres.Bind(tx)); err != nil {
			return admintagscraping.TrackMetadata{}, err
		}
	}
	var trackStatus string
	err = tx.QueryRow(ctx, "SELECT status::text FROM tracks WHERE id = $1 FOR UPDATE", trackID).Scan(&trackStatus)
	if errors.Is(err, pgx.ErrNoRows) {
		return admintagscraping.TrackMetadata{}, apperror.NotFound("Track was not found")
	}
	if err != nil {
		return admintagscraping.TrackMetadata{}, fmt.Errorf("lock track for metadata update: %w", err)
	}
	if admintagscraping.TrackIsArchived(trackStatus) {
		return admintagscraping.TrackMetadata{}, admintagscraping.ArchivedTrackError(trackID)
	}
	if err := metadatapg.Ensure(ctx, tx, []string{trackID}); err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	var rawJSON, overridesJSON []byte
	var version int
	err = tx.QueryRow(ctx, `
		SELECT raw_tags, overrides, version
		FROM track_metadata WHERE track_id = $1 FOR UPDATE`, trackID).Scan(&rawJSON, &overridesJSON, &version)
	if errors.Is(err, pgx.ErrNoRows) {
		return admintagscraping.TrackMetadata{}, apperror.NotFound("Track metadata was not found")
	}
	if err != nil {
		return admintagscraping.TrackMetadata{}, fmt.Errorf("lock track metadata: %w", err)
	}
	if version != expectedVersion {
		return admintagscraping.TrackMetadata{}, apperror.Conflict(apperror.CodeVersionConflict, "Track metadata version is stale", map[string]any{
			"expectedVersion": expectedVersion,
			"currentVersion":  version,
		})
	}
	document, err := metatags.DecodeDocument(rawJSON, overridesJSON)
	if err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	normalized, err := metatags.NormalizeMetadataPatch(map[string]any(patch))
	if err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	change, err := document.PrepareChange(trackID, version, normalized)
	if err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	if err := metadatapg.Apply(ctx, tx, actorID, []metatags.Change{change}, metadatapg.Scraped); err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return admintagscraping.TrackMetadata{}, fmt.Errorf("commit metadata update: %w", err)
	}
	return repository.loadMetadata(ctx, trackID)
}

func (repository *Repository) loadMetadata(ctx context.Context, trackID string) (admintagscraping.TrackMetadata, error) {
	return repository.loadMetadataWith(ctx, repository.pool, trackID)
}

func (repository *Repository) loadMetadataWith(ctx context.Context, database metadataDatabase, trackID string) (admintagscraping.TrackMetadata, error) {
	return scanMetadataRow(database.QueryRow(ctx, `
		SELECT metadata.track_id, metadata.raw_tags, metadata.overrides, metadata.version,
		       metadata.last_scanned_at, metadata.updated_by, metadata.created_at, metadata.updated_at,
		       source.id, source.root_id, source.source_path, source.status, source.checksum_sha256,
		       root.mode, root.enabled, EXISTS (
			         SELECT 1 FROM library_scan_runs active_scan
			         WHERE active_scan.root_id = root.id
			           AND active_scan.status = 'RUNNING' AND active_scan.locked_until > now()
			       ), track.status::text,
		       COALESCE(mapping_stats.mapping_count, 0)
		FROM track_metadata metadata
		LEFT JOIN local_music_sources source ON source.id = metadata.source_id
		LEFT JOIN library_roots root ON root.id = source.root_id
		LEFT JOIN tracks track ON track.id = metadata.track_id
		LEFT JOIN LATERAL (
			SELECT count(*)::int AS mapping_count
			FROM local_music_source_tracks mapping WHERE mapping.source_id = source.id
		) mapping_stats ON true
		WHERE metadata.track_id = $1`, trackID))
}

type metadataRowScanner interface {
	Scan(...any) error
}

func scanMetadataRow(row metadataRowScanner) (admintagscraping.TrackMetadata, error) {
	var values trackMetadataRowValues
	err := row.Scan(values.scanTargets()...)
	if errors.Is(err, pgx.ErrNoRows) {
		return admintagscraping.TrackMetadata{}, apperror.NotFound("Track metadata was not found")
	}
	if err != nil {
		return admintagscraping.TrackMetadata{}, fmt.Errorf("load track metadata: %w", err)
	}
	result, err := values.build()
	if err != nil {
		return admintagscraping.TrackMetadata{}, err
	}
	return result, nil
}

func (repository *Repository) MetadataBatch(
	ctx context.Context,
	trackIDs []string,
) (map[string]admintagscraping.TrackMetadata, error) {
	result := make(map[string]admintagscraping.TrackMetadata, len(trackIDs))
	if len(trackIDs) == 0 {
		return result, nil
	}
	identifiers := make([]uuid.UUID, len(trackIDs))
	for index, trackID := range trackIDs {
		identifier, parseErr := uuid.Parse(trackID)
		if parseErr != nil {
			return nil, fmt.Errorf("parse track metadata batch id: %w", parseErr)
		}
		identifiers[index] = identifier
	}
	if err := metadatapg.Ensure(ctx, repository.pool, trackIDs); err != nil {
		return nil, err
	}
	rows, err := repository.pool.Query(ctx, `
		WITH source_stats AS (
			SELECT mapping.source_id, count(*)::int AS mapping_count
			FROM local_music_source_tracks mapping
			WHERE mapping.source_id IN (
				SELECT source_id FROM track_metadata
				WHERE track_id = ANY($1::uuid[]) AND source_id IS NOT NULL
			)
			GROUP BY mapping.source_id
		)
		SELECT metadata.track_id, metadata.raw_tags, metadata.overrides, metadata.version,
		       metadata.last_scanned_at, metadata.updated_by, metadata.created_at, metadata.updated_at,
		       source.id, source.root_id, source.source_path, source.status, source.checksum_sha256,
		       root.mode, root.enabled, EXISTS (
			         SELECT 1 FROM library_scan_runs active_scan
			         WHERE active_scan.root_id = root.id
			           AND active_scan.status = 'RUNNING' AND active_scan.locked_until > now()
		       ), track.status::text,
		       COALESCE(source_stats.mapping_count, 0)
		FROM track_metadata metadata
		LEFT JOIN local_music_sources source ON source.id = metadata.source_id
		LEFT JOIN library_roots root ON root.id = source.root_id
		LEFT JOIN tracks track ON track.id = metadata.track_id
		LEFT JOIN source_stats ON source_stats.source_id = source.id
		WHERE metadata.track_id = ANY($1::uuid[])`, identifiers)

	if err != nil {
		return nil, fmt.Errorf("query track metadata batch: %w", err)
	}
	defer rows.Close()
	for rows.Next() {
		metadata, scanErr := scanMetadataRow(rows)
		if scanErr != nil {
			return nil, scanErr
		}
		result[metadata.TrackID] = metadata
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate track metadata batch: %w", err)
	}
	return result, nil
}

func sortedMapKeys(input map[string]any) []string {
	keys := make([]string, 0, len(input))
	for key := range input {
		keys = append(keys, key)
	}
	sort.Strings(keys)
	return keys
}

func pointerValue(value *string) string {
	if value == nil {
		return ""
	}
	return *value
}

func boolPointerValue(value *bool) bool {
	return value != nil && *value
}

func intPointerValue(value *int) int {
	if value == nil {
		return 0
	}
	return *value
}

func nullableJSON(value []byte) any {
	if len(value) == 0 {
		return nil
	}
	return value
}

func boolInt(value bool) int {
	if value {
		return 1
	}
	return 0
}
