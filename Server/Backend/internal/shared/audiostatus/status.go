package audiostatus

import "fmt"

type Status string

const (
	Processing Status = "PROCESSING"
	Ready      Status = "READY"
	Error      Status = "ERROR"
	Archived   Status = "ARCHIVED"
)

func Valid(value Status) bool {
	return value == Processing || value == Ready || value == Error || value == Archived
}

// Expression returns the PostgreSQL expression used to derive the public
// audio state for one track row. trackAlias is an internal SQL identifier
// supplied by repository code, never request input.
func Expression(trackAlias string) string {
	scanning := fmt.Sprintf(`EXISTS (
		SELECT 1
		FROM local_music_source_tracks scan_mapping
		JOIN local_music_sources scan_source ON scan_source.id = scan_mapping.source_id
		JOIN library_scan_runs active_scan ON active_scan.root_id = scan_source.root_id
		WHERE scan_mapping.track_id = %[1]s.id
		  AND active_scan.status IN ('PENDING', 'RUNNING')
		  AND scan_source.last_seen_at < COALESCE(active_scan.started_at, active_scan.created_at)
	)`, trackAlias)
	failed := fmt.Sprintf(`EXISTS (
		SELECT 1
		FROM local_music_source_tracks source_mapping
		JOIN local_music_sources failed_source ON failed_source.id = source_mapping.source_id
		WHERE source_mapping.track_id = %[1]s.id
		  AND failed_source.status IN ('FAILED', 'MISSING')
	)`, trackAlias)
	ready := fmt.Sprintf(`EXISTS (
		SELECT 1
		FROM local_music_source_tracks ready_mapping
		JOIN local_music_sources ready_source ON ready_source.id = ready_mapping.source_id
		WHERE ready_mapping.track_id = %[1]s.id
		  AND ready_source.status = 'READY'
	)`, trackAlias)
	return classification(trackAlias, scanning, failed, ready)
}

func PageStatusQuery(trackAlias string) string {
	status := classification(trackAlias, "bool_or(active_scan.id IS NOT NULL)",
		"bool_or(source.status IN ('FAILED', 'MISSING'))", "COALESCE(bool_or(source.status = 'READY'), false)")
	return fmt.Sprintf(`SELECT %s AS value
		FROM local_music_source_tracks mapping
		JOIN local_music_sources source ON source.id = mapping.source_id
		LEFT JOIN library_scan_runs active_scan ON active_scan.root_id = source.root_id
		  AND active_scan.status IN ('PENDING', 'RUNNING')
		  AND source.last_seen_at < COALESCE(active_scan.started_at, active_scan.created_at)
		WHERE mapping.track_id = %s.id`, status, trackAlias)
}

func classification(trackAlias, scanning, failed, ready string) string {
	return fmt.Sprintf(`CASE
	WHEN %[1]s.status = 'ARCHIVED' THEN 'ARCHIVED'
	WHEN %[2]s THEN 'PROCESSING'
	WHEN %[1]s.status = 'FAILED' THEN 'ERROR'
	WHEN %[3]s AND NOT %[4]s THEN 'ERROR'
	WHEN %[1]s.status = 'READY'
	  AND %[1]s.published_at IS NOT NULL
	  AND %[1]s.duration_ms > 0
	  AND (
		%[4]s OR EXISTS (
			SELECT 1
			FROM media_assets ready_asset
			WHERE ready_asset.id = %[1]s.source_asset_id
			  AND ready_asset.status = 'READY'
		)
	) THEN 'READY'
	WHEN %[1]s.published_at IS NOT NULL THEN 'ERROR'
	ELSE 'PROCESSING'
END`, trackAlias, scanning, failed, ready)
}
