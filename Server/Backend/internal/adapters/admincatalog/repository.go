package admincatalogadapter

import (
	"context"
	"fmt"
	"strings"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"xymusic/server/internal/modules/admincatalog"
	"xymusic/server/internal/shared/audiostatus"
)

type Repository struct {
	pool *pgxpool.Pool
}

func NewRepository(pool *pgxpool.Pool) *Repository { return &Repository{pool: pool} }

func catalogSeekCondition(
	column, idColumn, sort string, order admincatalog.SortOrder, cursor *admincatalog.ListCursor, nullable bool, arguments *[]any,
) (string, error) {
	if cursor == nil || cursor.ID == "" {
		return "", fmt.Errorf("catalog cursor is invalid")
	}
	idPosition := appendArgument(arguments, cursor.ID)
	operator := ">"
	if order == admincatalog.SortDescending {
		operator = "<"
	}
	if nullable {
		if cursor.Null {
			return fmt.Sprintf("(%s IS NULL AND %s %s $%d)", column, idColumn, operator, idPosition), nil
		}
		valuePosition := appendArgument(arguments, cursor.Value)
		value := fmt.Sprintf("$%d::date", valuePosition)
		if order == admincatalog.SortDescending {
			return fmt.Sprintf("(%s < %s OR (%s = %s AND %s < $%d))", column, value, column, value, idColumn, idPosition), nil
		}
		return fmt.Sprintf("(%s > %s OR (%s = %s AND %s > $%d) OR %s IS NULL)", column, value, column, value, idColumn, idPosition, column), nil
	}
	valuePosition := appendArgument(arguments, cursor.Value)
	value := fmt.Sprintf("$%d", valuePosition)
	if sort == "createdAt" || sort == "updatedAt" {
		value += "::timestamptz"
	}
	return fmt.Sprintf("(%s, %s) %s (%s, $%d)", column, idColumn, operator, value, idPosition), nil
}

type pageCountResult struct {
	total int
	err   error
}

func startPageCount(
	ctx context.Context,
	enabled bool,
	count func(context.Context) (int, error),
) (chan pageCountResult, context.CancelFunc) {
	if !enabled {
		return nil, nil
	}
	countCtx, cancel := context.WithCancel(ctx)
	result := make(chan pageCountResult, 1)
	go func() {
		total, err := count(countCtx)
		result <- pageCountResult{total: total, err: err}
	}()
	return result, cancel
}

// recordsWithoutLookahead prevents a cursor page's probe row from entering
// expensive secondary queries. The service always requests pageSize+1 when
// HasNextProbe is set, so a full result means the final row is not visible.
func recordsWithoutLookahead[T any](records []T, limit int, hasNextProbe bool) []T {
	if hasNextProbe && limit > 1 && len(records) == limit {
		return records[:len(records)-1]
	}
	return records
}

func scanArtists(rows pgx.Rows) ([]admincatalog.ArtistRecord, error) {
	return scanArtistsWithCapacity(rows, 0)
}

func scanArtistsWithCapacity(rows pgx.Rows, capacity int) ([]admincatalog.ArtistRecord, error) {
	result := make([]admincatalog.ArtistRecord, 0, max(0, capacity))
	for rows.Next() {
		var record admincatalog.ArtistRecord
		if err := rows.Scan(
			&record.ID, &record.Name, &record.NormalizedName, &record.ArtworkAssetID,
			&record.Description, &record.Version, &record.CreatedAt, &record.UpdatedAt,
		); err != nil {
			return nil, fmt.Errorf("scan admin artist: %w", err)
		}
		result = append(result, record)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate admin artists: %w", err)
	}
	return result, nil
}

func scanAlbums(rows pgx.Rows) ([]admincatalog.AlbumRecord, error) {
	return scanAlbumsWithCapacity(rows, 0)
}

func scanAlbumsWithCapacity(rows pgx.Rows, capacity int) ([]admincatalog.AlbumRecord, error) {
	result := make([]admincatalog.AlbumRecord, 0, max(0, capacity))
	for rows.Next() {
		var record admincatalog.AlbumRecord
		if err := rows.Scan(
			&record.ID, &record.Title, &record.NormalizedTitle, &record.Description,
			&record.CoverAssetID, &record.ReleaseDate, &record.Version, &record.CreatedAt, &record.UpdatedAt,
		); err != nil {
			return nil, fmt.Errorf("scan admin album: %w", err)
		}
		result = append(result, record)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate admin albums: %w", err)
	}
	return result, nil
}

func scanTracks(rows pgx.Rows) ([]admincatalog.TrackRecord, error) {
	return scanTracksWithCapacity(rows, 0)
}

func scanTracksWithCapacity(rows pgx.Rows, capacity int) ([]admincatalog.TrackRecord, error) {
	result := make([]admincatalog.TrackRecord, 0, max(0, capacity))
	for rows.Next() {
		var record admincatalog.TrackRecord
		if err := rows.Scan(
			&record.ID, &record.AlbumID, &record.AlbumTitle, &record.AlbumCoverAssetID,
			&record.Title, &record.NormalizedTitle, &record.TrackNumber, &record.DiscNumber, &record.DurationMS,
			&record.Status, &record.AudioStatus, &record.Version, &record.PublishedAt, &record.CreatedAt, &record.UpdatedAt,
		); err != nil {
			return nil, fmt.Errorf("scan admin track: %w", err)
		}
		result = append(result, record)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate admin tracks: %w", err)
	}
	return result, nil
}

func closeRows(rows pgx.Rows, operation string) error {
	err := rows.Err()
	rows.Close()
	if err != nil {
		return fmt.Errorf("%s: %w", operation, err)
	}
	return nil
}

func sqlDirection(order admincatalog.SortOrder) string {
	if order == admincatalog.SortDescending {
		return "DESC"
	}
	return "ASC"
}

func appendArgument(arguments *[]any, value any) int {
	*arguments = append(*arguments, value)
	return len(*arguments)
}

func escapeLike(value string) string {
	value = strings.ReplaceAll(value, `\`, `\\`)
	value = strings.ReplaceAll(value, `%`, `\%`)
	return strings.ReplaceAll(value, `_`, `\_`)
}

func artistIDs(records []admincatalog.ArtistRecord) []string {
	result := make([]string, 0, len(records))
	for _, record := range records {
		result = append(result, record.ID)
	}
	return result
}

func albumIDs(records []admincatalog.AlbumRecord) []string {
	result := make([]string, 0, len(records))
	for _, record := range records {
		result = append(result, record.ID)
	}
	return result
}

func trackIDs(records []admincatalog.TrackRecord) []string {
	result := make([]string, 0, len(records))
	for _, record := range records {
		result = append(result, record.ID)
	}
	return result
}

func nonNilCredits(input []admincatalog.CreditRecord) []admincatalog.CreditRecord {
	if input == nil {
		return []admincatalog.CreditRecord{}
	}
	return input
}

const artistSelectSQL = `
	SELECT id, name, normalized_name, artwork_asset_id, description,
	       version, created_at, updated_at
	FROM artists
`

// Archived tracks remain linked so they can be restored; parent catalog entries
// are therefore considered archived when no non-archived track still references them.
const adminArtistHasActiveTracksSQL = `(
	EXISTS (
		SELECT 1
		FROM track_artists credit
		JOIN tracks track ON track.id = credit.track_id
		WHERE credit.artist_id = artists.id AND track.status <> 'ARCHIVED'
	)
	OR EXISTS (
		SELECT 1
		FROM album_artists credit
		JOIN tracks track ON track.album_id = credit.album_id
		WHERE credit.artist_id = artists.id AND track.status <> 'ARCHIVED'
	)
)`

const adminAlbumHasActiveTracksSQL = `EXISTS (
	SELECT 1
	FROM tracks track
	WHERE track.album_id = al.id AND track.status <> 'ARCHIVED'
)`

const albumSelectSQL = `
	SELECT al.id, al.title, al.normalized_title, al.description, al.cover_asset_id,
	       al.release_date::text, al.version, al.created_at, al.updated_at
	FROM albums al
`

var trackStatusSQL = ` CROSS JOIN LATERAL (SELECT ` + audiostatus.Expression("t") + ` AS value) audio_status`

const trackColumnsSQL = `
	SELECT t.id, t.album_id, al.title, al.cover_asset_id, t.title, t.normalized_title,
	       t.track_number, t.disc_number, t.duration_ms, t.status::text,
	       audio_status.value, t.version, t.published_at, t.created_at, t.updated_at
	FROM tracks t
	LEFT JOIN albums al ON al.id = t.album_id`

var trackSelectSQL = trackColumnsSQL + ` CROSS JOIN LATERAL (` + audiostatus.PageStatusQuery("t") + `) audio_status`

const metadataStatusConditionSQL = `COALESCE((
	SELECT CASE
		WHEN latest.status IN ('PENDING', 'PROCESSING') THEN 'PENDING_WRITE'
		WHEN latest.status = 'FAILED' AND latest.metadata_version = metadata.version THEN 'WRITE_FAILED'
		WHEN latest.status = 'CANCELLED' AND latest.metadata_version = metadata.version
			AND (latest.last_error_code IS NOT NULL OR latest.last_error IS NOT NULL) THEN 'WRITE_FAILED'
		ELSE 'NORMAL'
	END
	FROM track_metadata metadata
	LEFT JOIN LATERAL (
		SELECT job.status::text AS status, job.metadata_version, job.last_error_code, job.last_error
		FROM metadata_writeback_jobs job
		WHERE job.track_id = metadata.track_id
		ORDER BY job.created_at DESC, job.id DESC LIMIT 1
	) latest ON true
	WHERE metadata.track_id = t.id
), 'NORMAL') = $%d`

func writebackHasTerminalError(status string, errorCode, message *string) bool {
	return status == "FAILED" || status == "CANCELLED" && (errorCode != nil || message != nil)
}

var _ admincatalog.Store = (*Repository)(nil)
