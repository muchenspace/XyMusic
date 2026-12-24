package admincatalogadapter

import (
	"context"
	"fmt"
	"strings"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/modules/admincatalog"
	"xymusic/server/internal/shared/apperror"
)

func (repository *Repository) ListTracks(
	ctx context.Context,
	query admincatalog.TrackQuery,
) ([]admincatalog.TrackRecord, int, error) {
	arguments := make([]any, 0, 10)
	conditions := make([]string, 0, 5)
	switch query.Status {
	case "":
		// The derived status can only be ARCHIVED when the catalog row itself is
		// archived, so the default catalog view can use a cheap base-column
		// predicate instead of evaluating the CASE for every row.
		conditions = append(conditions, "t.status <> 'ARCHIVED'")
	case admincatalog.AudioStatusArchived:
		// ARCHIVED is a direct property of tracks.status. Keeping this branch
		// out of the derived audio-status CASE lets PostgreSQL use the status
		// index before evaluating the more expensive source/scan checks.
		conditions = append(conditions, "t.status = 'ARCHIVED'")
	case admincatalog.AudioStatusReady:
		// READY is the hot path in the admin UI. Express its CASE branch as
		// indexed base predicates so PostgreSQL can discard non-ready rows
		// before calculating audio_status for the selected page.
		conditions = append(conditions, "t.status = 'READY' AND t.published_at IS NOT NULL AND t.duration_ms > 0 AND audio_status.value = 'READY'")
	default:
		conditions = append(conditions, fmt.Sprintf("audio_status.value = $%d", appendArgument(&arguments, query.Status)))
	}
	if query.SourceID != "" {
		position := appendArgument(&arguments, query.SourceID)
		conditions = append(conditions, fmt.Sprintf(`EXISTS (
			SELECT 1 FROM local_music_source_tracks mapped
			JOIN local_music_sources source ON source.id = mapped.source_id
			WHERE mapped.track_id = t.id AND source.root_id = $%d
		)`, position))
	}
	if query.MetadataStatus != "" {
		position := appendArgument(&arguments, query.MetadataStatus)
		conditions = append(conditions, fmt.Sprintf(metadataStatusConditionSQL, position))
	}
	if query.Search != "" {
		position := appendArgument(&arguments, "%"+escapeLike(query.Search)+"%")
		conditions = append(conditions, fmt.Sprintf(`t.id IN (
			SELECT id FROM tracks WHERE title ILIKE $%[1]d ESCAPE E'\\'
			UNION ALL
			SELECT track.id FROM albums album JOIN tracks track ON track.album_id = album.id
			WHERE album.title ILIKE $%[1]d ESCAPE E'\\'
			UNION ALL
			SELECT credit.track_id FROM artists artist JOIN track_artists credit ON credit.artist_id = artist.id
			WHERE artist.name ILIKE $%[1]d ESCAPE E'\\'
			UNION ALL
			SELECT mapped.track_id FROM local_music_sources source
			JOIN local_music_source_tracks mapped ON mapped.source_id = source.id
			WHERE source.source_path ILIKE $%[1]d ESCAPE E'\\'
		)`, position))
	}
	column := map[string]string{
		"title": "t.normalized_title", "createdAt": "t.created_at",
		"updatedAt": "t.updated_at", "status": "audio_status.value",
	}[query.Sort]
	if column == "" {
		return nil, 0, fmt.Errorf("unsupported track sort %q", query.Sort)
	}
	baseConditions := append([]string(nil), conditions...)
	countArguments := append([]any(nil), arguments...)
	if query.After != nil {
		condition, err := catalogSeekCondition(column, "t.id", query.Sort, query.Order, query.After, false, &arguments)
		if err != nil {
			return nil, 0, err
		}
		conditions = append(conditions, condition)
	}
	where := " WHERE " + strings.Join(conditions, " AND ")
	direction := sqlDirection(query.Order)
	limitPosition := appendArgument(&arguments, query.Limit)
	projection := trackSelectSQL
	if query.Sort == "status" || query.Status == admincatalog.AudioStatusError || query.Status == admincatalog.AudioStatusProcessing {
		projection = trackColumnsSQL + trackStatusSQL
	}
	statement := projection + where + fmt.Sprintf(
		" ORDER BY %s %s, t.id %s LIMIT $%d", column, direction, direction, limitPosition,
	)
	countDone, countCancel := startPageCount(ctx, query.TotalHint == nil, func(countCtx context.Context) (int, error) {
		var total int
		countSQL := "SELECT count(*)::int FROM tracks t"
		if query.Status != "" && query.Status != admincatalog.AudioStatusArchived {
			countSQL += trackStatusSQL
		}
		countSQL += " WHERE " + strings.Join(baseConditions, " AND ")
		if err := repository.pool.QueryRow(countCtx, countSQL, countArguments...).Scan(&total); err != nil {
			return 0, fmt.Errorf("count admin tracks: %w", err)
		}
		return total, nil
	})
	if countCancel != nil {
		defer countCancel()
	}

	rows, err := repository.pool.Query(ctx, statement, arguments...)
	if err != nil {
		return nil, 0, fmt.Errorf("query admin tracks: %w", err)
	}
	records, err := scanTracksWithCapacity(rows, query.Limit)
	rows.Close()
	if err != nil {
		return nil, 0, err
	}
	// Cursor pages request one look-ahead row. That row is only used to
	// determine hasNext and must not trigger the four enrichment queries or
	// artwork/metadata work performed for visible rows.
	enrichmentRecords := recordsWithoutLookahead(records, query.Limit, query.HasNextProbe)
	if err := repository.enrichTracks(ctx, enrichmentRecords); err != nil {
		return nil, 0, err
	}
	var total int
	if query.TotalHint != nil {
		if *query.TotalHint < 0 {
			return nil, 0, fmt.Errorf("pagination total hint is invalid")
		}
		total = *query.TotalHint
	} else {
		count := <-countDone
		if count.err != nil {
			return nil, 0, count.err
		}
		total = count.total
	}
	return records, total, nil
}

func (repository *Repository) FindTrack(ctx context.Context, id string, lyricLimit int, after *admincatalog.TrackLyricCursor, totalHint *int) (admincatalog.TrackRecord, int, error) {
	rows, err := repository.pool.Query(ctx, trackSelectSQL+" WHERE t.id = $1 LIMIT 1", id)
	if err != nil {
		return admincatalog.TrackRecord{}, 0, fmt.Errorf("query admin track: %w", err)
	}
	records, scanErr := scanTracks(rows)
	rows.Close()
	if scanErr != nil {
		return admincatalog.TrackRecord{}, 0, scanErr
	}
	if len(records) == 0 {
		return admincatalog.TrackRecord{}, 0, apperror.NotFound("Track was not found")
	}
	if err := repository.enrichTracks(ctx, records); err != nil {
		return admincatalog.TrackRecord{}, 0, err
	}
	lyrics, total, err := repository.listLyrics(ctx, id, lyricLimit, after, totalHint)
	if err != nil {
		return admincatalog.TrackRecord{}, 0, err
	}
	records[0].Lyrics = lyrics
	return records[0], total, nil
}

func (repository *Repository) listLyrics(ctx context.Context, trackID string, limit int, after *admincatalog.TrackLyricCursor, totalHint *int) ([]admincatalog.LyricRecord, int, error) {
	if limit <= 0 {
		limit = 1
	}
	arguments := []any{trackID}
	where := "track_id = $1"
	if after != nil {
		defaultKey := 1
		if after.IsDefault {
			defaultKey = 0
		}
		arguments = append(arguments, defaultKey, after.Language, after.ID)
		where += ` AND (CASE WHEN is_default THEN 0 ELSE 1 END, language, id) > ($2::int, $3, $4)`
	}
	limitPosition := len(arguments) + 1
	arguments = append(arguments, limit)
	rows, err := repository.pool.Query(ctx, `
		SELECT id, language, format::text, timing::text, offset_tenths, content, translation, romanization, is_default, version, updated_at
		FROM lyrics
		WHERE `+where+`
		ORDER BY is_default DESC, language ASC, id ASC
		LIMIT $`+fmt.Sprint(limitPosition), arguments...)
	if err != nil {
		return nil, 0, fmt.Errorf("query admin track lyrics: %w", err)
	}
	lyrics := make([]admincatalog.LyricRecord, 0, limit)
	for rows.Next() {
		var lyric admincatalog.LyricRecord
		if err := rows.Scan(
			&lyric.ID, &lyric.Language, &lyric.Format, &lyric.Timing, &lyric.OffsetTenths, &lyric.Content, &lyric.Translation, &lyric.Romanization,
			&lyric.IsDefault, &lyric.Version, &lyric.UpdatedAt,
		); err != nil {
			rows.Close()
			return nil, 0, fmt.Errorf("scan admin track lyric: %w", err)
		}
		lyrics = append(lyrics, lyric)
	}
	if err := closeRows(rows, "iterate admin track lyrics"); err != nil {
		return nil, 0, err
	}
	var total int
	if totalHint != nil {
		if *totalHint < 0 {
			return nil, 0, fmt.Errorf("pagination total hint is invalid")
		}
		total = *totalHint
	} else if err := repository.pool.QueryRow(ctx, `SELECT count(*)::int FROM lyrics WHERE track_id = $1`, trackID).Scan(&total); err != nil {
		return nil, 0, fmt.Errorf("count admin track lyrics: %w", err)
	}
	return lyrics, total, nil
}

func (repository *Repository) enrichTracks(ctx context.Context, records []admincatalog.TrackRecord) error {
	if len(records) == 0 {
		return nil
	}
	ids, byID := initializeTrackEnrichment(records)
	var batch pgx.Batch
	batch.Queue(trackCreditsSQL, ids).Query(func(rows pgx.Rows) error {
		return scanTrackCredits(rows, byID)
	})
	batch.Queue(trackSourcesSQL, ids).Query(func(rows pgx.Rows) error {
		return scanTrackSources(rows, byID)
	})
	batch.Queue(`SELECT track_id, version FROM track_metadata WHERE track_id = ANY($1::uuid[])`, ids).Query(func(rows pgx.Rows) error {
		for rows.Next() {
			var trackID string
			var version int
			if err := rows.Scan(&trackID, &version); err != nil {
				return fmt.Errorf("scan admin track metadata: %w", err)
			}
			byID[trackID].MetadataVersion = &version
		}
		return rows.Err()
	})
	batch.Queue(trackWritebacksSQL, ids).Query(func(rows pgx.Rows) error {
		return scanTrackWritebacks(rows, byID)
	})
	if err := repository.pool.SendBatch(ctx, &batch).Close(); err != nil {
		return fmt.Errorf("enrich admin tracks: %w", err)
	}
	return nil
}

func initializeTrackEnrichment(records []admincatalog.TrackRecord) ([]string, map[string]*admincatalog.TrackRecord) {
	ids := trackIDs(records)
	byID := make(map[string]*admincatalog.TrackRecord, len(records))
	for index := range records {
		records[index].Credits = []admincatalog.CreditRecord{}
		records[index].MetadataStatus = admincatalog.MetadataNormal
		records[index].Lyrics = []admincatalog.LyricRecord{}
		byID[records[index].ID] = &records[index]
	}
	return ids, byID
}

const trackCreditsSQL = `
		SELECT credit.track_id, artist.id, artist.name, credit.role::text, credit.sort_order
		FROM track_artists credit JOIN artists artist ON artist.id = credit.artist_id
		WHERE credit.track_id = ANY($1::uuid[])
		ORDER BY credit.track_id, credit.sort_order, artist.name
	`

func scanTrackCredits(creditRows pgx.Rows, byID map[string]*admincatalog.TrackRecord) error {
	for creditRows.Next() {
		var trackID string
		var credit admincatalog.CreditRecord
		if err := creditRows.Scan(&trackID, &credit.ArtistID, &credit.ArtistName, &credit.Role, &credit.SortOrder); err != nil {
			creditRows.Close()
			return fmt.Errorf("scan admin track credit: %w", err)
		}
		if record := byID[trackID]; record != nil {
			record.Credits = append(record.Credits, credit)
		}
	}
	return closeRows(creditRows, "iterate admin track credits")
}

type trackWritebackSnapshot struct {
	id              string
	status          string
	metadataVersion int
	lastErrorCode   *string
	lastError       *string
}

func applyTrackWriteback(record *admincatalog.TrackRecord, writeback trackWritebackSnapshot) {
	if writeback.status == "PENDING" || writeback.status == "PROCESSING" {
		record.MetadataStatus = admincatalog.MetadataPendingWrite
		record.ActiveWritebackJobID = &writeback.id
		return
	}
	if writebackHasTerminalError(writeback.status, writeback.lastErrorCode, writeback.lastError) {
		record.LatestWritebackErrorCode = writeback.lastErrorCode
		record.LatestWritebackError = writeback.lastError
		if record.MetadataVersion != nil && *record.MetadataVersion == writeback.metadataVersion {
			record.MetadataStatus = admincatalog.MetadataWriteFailed
		}
	}
}

const trackSourcesSQL = `
		WITH chosen AS (
			SELECT DISTINCT ON (mapped.track_id)
				mapped.track_id, mapped.source_id
			FROM local_music_source_tracks mapped
			JOIN local_music_sources source ON source.id = mapped.source_id
			LEFT JOIN track_metadata metadata ON metadata.track_id = mapped.track_id
			WHERE mapped.track_id = ANY($1::uuid[])
			ORDER BY mapped.track_id,
			         CASE WHEN source.id = metadata.source_id THEN 0 ELSE 1 END,
			         CASE source.status WHEN 'READY' THEN 0 WHEN 'PROCESSING' THEN 1 WHEN 'FAILED' THEN 2 ELSE 3 END,
			         source.updated_at DESC, source.id ASC
		)
		SELECT chosen.track_id, source.id, source.root_id, root.name, source.source_path,
		       source.status, source.last_error, source.checksum_sha256, root.mode::text, root.enabled,
		       EXISTS (
		         SELECT 1 FROM library_scan_runs active_scan
		         WHERE active_scan.root_id = root.id
		           AND active_scan.status = 'RUNNING' AND active_scan.locked_until > now()
		       ), (SELECT count(*)::int FROM local_music_source_tracks mapping_count
		          WHERE mapping_count.source_id = source.id)
		FROM chosen
		JOIN local_music_sources source ON source.id = chosen.source_id
		LEFT JOIN library_roots root ON root.id = source.root_id
	`

func scanTrackSources(sourceRows pgx.Rows, byID map[string]*admincatalog.TrackRecord) error {
	for sourceRows.Next() {
		var trackID string
		var source admincatalog.SourceRecord
		if err := sourceRows.Scan(
			&trackID, &source.ID, &source.RootID, &source.RootName, &source.RelativePath,
			&source.Status, &source.LastError, &source.ChecksumSHA256, &source.Mode, &source.RootEnabled,
			&source.ScanActive, &source.MappingCount,
		); err != nil {
			sourceRows.Close()
			return fmt.Errorf("scan admin track source: %w", err)
		}
		byID[trackID].Source = &source
	}
	return closeRows(sourceRows, "iterate admin track sources")
}

const trackWritebacksSQL = `
		SELECT DISTINCT ON (track_id) id, track_id, status::text, metadata_version,
		       last_error_code,last_error
		FROM metadata_writeback_jobs
		WHERE track_id = ANY($1::uuid[])
		ORDER BY track_id, created_at DESC, id DESC
	`

func scanTrackWritebacks(writebackRows pgx.Rows, byID map[string]*admincatalog.TrackRecord) error {
	for writebackRows.Next() {
		var trackID string
		var snapshot trackWritebackSnapshot
		if err := writebackRows.Scan(
			&snapshot.id, &trackID, &snapshot.status, &snapshot.metadataVersion,
			&snapshot.lastErrorCode, &snapshot.lastError,
		); err != nil {
			writebackRows.Close()
			return fmt.Errorf("scan admin track writeback: %w", err)
		}
		applyTrackWriteback(byID[trackID], snapshot)
	}
	return closeRows(writebackRows, "iterate admin track writebacks")
}
