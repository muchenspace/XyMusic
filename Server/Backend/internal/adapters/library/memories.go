package libraryadapter

import (
	"context"
	"errors"
	"time"

	"github.com/jackc/pgx/v5"
	"xymusic/server/internal/modules/library"
	"xymusic/server/internal/shared/mediadto"
)

const noteColumns = `id, coalesce(track_id::text,''), track_title, position_ms, body, version, created_at, updated_at`

func readNote(row pgx.Row) (library.JournalRecord, error) {
	var n library.JournalRecord
	err := row.Scan(&n.ID, &n.TrackID, &n.TrackTitle, &n.PositionMS, &n.Body, &n.Version, &n.CreatedAt, &n.UpdatedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		err = library.ErrNoteConflict
	}
	return n, err
}

func (r *Repository) Journal(ctx context.Context, q library.JournalQuery) ([]library.JournalRecord, error) {
	var before *time.Time
	var id *string
	if q.After != nil {
		before = &q.After.CreatedAt
		id = &q.After.ID
	}
	rows, err := r.pool.Query(ctx, `SELECT `+noteColumns+` FROM music_journal
		WHERE user_id=$1 AND ($2='' OR track_id=nullif($2,'')::uuid)
		AND ($3='' OR strpos(lower(body),lower($3))>0 OR strpos(lower(track_title),lower($3))>0)
		AND ($4::timestamptz IS NULL OR (created_at,id)<($4,$5::uuid))
		ORDER BY created_at DESC,id DESC LIMIT $6`, q.UserID, q.TrackID, q.Search, before, id, q.Limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []library.JournalRecord
	for rows.Next() {
		n, err := readNote(rows)
		if err != nil {
			return nil, err
		}
		out = append(out, n)
	}
	return out, rows.Err()
}

func (r *Repository) SaveNote(ctx context.Context, user, id string, in library.NoteInput, title string) (library.JournalRecord, error) {
	if in.Version == 0 {
		// Retrying the same client-generated ID after a lost response is safe.
		return readNote(r.pool.QueryRow(ctx, `INSERT INTO music_journal AS n (user_id,id,track_id,track_title,position_ms,body)
			VALUES ($1,$2,$3,$4,$5,$6) ON CONFLICT(id) DO UPDATE SET body=n.body
			WHERE n.user_id=excluded.user_id AND n.version=1 AND n.track_id=excluded.track_id
			AND n.body=excluded.body AND n.position_ms IS NOT DISTINCT FROM excluded.position_ms
			RETURNING `+noteColumns, user, id, in.TrackID, title, in.PositionMS, in.Body))
	}
	return readNote(r.pool.QueryRow(ctx, `UPDATE music_journal SET body=$4,position_ms=$5,version=version+1,updated_at=now()
		WHERE user_id=$1 AND id=$2 AND version=$3
		AND ($5::bigint IS NULL OR NOT EXISTS(SELECT 1 FROM tracks WHERE tracks.id=music_journal.track_id
			AND duration_ms>0 AND duration_ms<$5))
		RETURNING `+noteColumns, user, id, in.Version, in.Body, in.PositionMS))
}

func (r *Repository) DeleteNote(ctx context.Context, user, id string, version int) error {
	result, err := r.pool.Exec(ctx, `DELETE FROM music_journal WHERE user_id=$1 AND id=$2 AND version=$3`, user, id, version)
	if err == nil && result.RowsAffected() == 0 {
		return library.ErrNoteConflict
	}
	return err
}

// Qualify each session before grouping songs, clipping ranges or limiting rows.
// A late checkpoint can make an existing session eligible without rewriting history.
const memorySessionsSQL = `
WITH sessions AS NOT MATERIALIZED (
  SELECT track_id,started_at,last_event_at,listened_ms,played,listened_ms >= $2 AS qualified
  FROM listening_sessions WHERE user_id=$1 AND started_at IS NOT NULL
)`

// Lifetime history also includes plays from before session tracking began.
// Subtract only known short starts. Merge simultaneous listening across devices.
const rankingsSQL = memorySessionsSQL + `, periods AS (
  SELECT * FROM (VALUES (0,tstzrange(NULL,NULL)),(1,tstzrange($3,$4)),(2,tstzrange($5,$6))) AS p(period,span)
), totals AS (
  SELECT p.period,s.track_id,count(*) FILTER(WHERE s.qualified AND s.started_at <@ p.span) AS plays,
         count(*) FILTER(WHERE NOT s.qualified) AS skipped,
         range_agg(s.played * tstzmultirange(p.span)) FILTER(WHERE s.qualified) AS played
  FROM sessions s CROSS JOIN periods p
  WHERE p.period=0 OR (s.qualified AND (s.started_at <@ p.span OR s.played && p.span))
  GROUP BY p.period,s.track_id
), songs AS MATERIALIZED (
  SELECT 0 AS period,h.track_id,h.play_count-coalesce(t.skipped,0) AS plays,coalesce(t.played,'{}'::tstzmultirange) AS played
  FROM play_history h LEFT JOIN totals t ON t.track_id=h.track_id AND t.period=0
  WHERE h.user_id=$1 AND h.play_count>coalesce(t.skipped,0)
  UNION ALL SELECT period,track_id,plays,played FROM totals WHERE period<>0
), ranked AS (
  SELECT period,kind,id,plays,ms,
    row_number() OVER(PARTITION BY period,kind ORDER BY plays DESC,ms DESC,label,id) AS rank
  FROM (
    SELECT period,'track' AS kind,track_id AS id,NULL::text AS label,plays,
      coalesce((SELECT round(sum(extract(epoch FROM upper(x)-lower(x)))*1000)::bigint FROM unnest(played) x),0) AS ms
    FROM songs
    UNION ALL
    SELECT s.period,'artist',a.id,a.name,sum(s.plays)::bigint,0
    FROM songs s JOIN (SELECT DISTINCT track_id,artist_id FROM track_artists WHERE role IN ('PRIMARY','FEATURED')) ta ON ta.track_id=s.track_id
    JOIN artists a ON a.id=ta.artist_id GROUP BY s.period,a.id
    UNION ALL
    SELECT s.period,'album',a.id,a.title,sum(s.plays)::bigint,0 FROM songs s
    JOIN tracks t ON t.id=s.track_id JOIN albums a ON a.id=t.album_id GROUP BY s.period,a.id
  ) entries
), results AS (
  SELECT period,kind,id::text,plays,ms,0 AS track_count,rank FROM ranked WHERE rank<=10
  UNION ALL
  SELECT period,'total','',plays::bigint,
    coalesce((SELECT round(sum(extract(epoch FROM upper(x)-lower(x)))*1000)::bigint FROM unnest(all_ranges) x),0),n,0
  FROM (SELECT period,count(*) AS n,sum(plays) AS plays,range_agg(played) AS all_ranges FROM songs GROUP BY period) summary
)
SELECT period,kind,id,plays,ms,track_count FROM results ORDER BY period,kind,rank`

const listeningDaysSQL = memorySessionsSQL + `, pieces AS (
  SELECT (started_at AT TIME ZONE $5)::date AS day,1 AS plays,NULL::tstzrange AS piece
  FROM sessions WHERE qualified AND started_at >= $3 AND started_at<$4
  UNION ALL
  SELECT date::date,0,span * tstzrange(date AT TIME ZONE $5,(date+interval '1 day') AT TIME ZONE $5)
  FROM sessions s CROSS JOIN LATERAL unnest(s.played * tstzmultirange(tstzrange($3,$4))) span
  CROSS JOIN LATERAL generate_series(date_trunc('day',lower(span) AT TIME ZONE $5),
    date_trunc('day',(upper(span)-interval '1 microsecond') AT TIME ZONE $5),interval '1 day') date
  WHERE s.qualified AND s.last_event_at >= $3 AND s.played && tstzrange($3,$4)
), days AS (SELECT day,sum(plays) AS plays,range_agg(piece) AS ranges FROM pieces GROUP BY day)
SELECT to_char(day,'YYYY-MM-DD'),plays,
  coalesce((SELECT round(sum(extract(epoch FROM upper(x)-lower(x)))*1000)::bigint FROM unnest(ranges) x),0)
FROM days ORDER BY day`

const timelineSQL = memorySessionsSQL + `, songs AS (
  SELECT track_id,started_at < $3 AS prior,max(started_at) AS latest,
         count(*) AS plays,sum(listened_ms)::bigint AS listened_ms
  FROM sessions
  WHERE qualified AND started_at < $4 AND (started_at >= $3
    OR to_char(started_at AT TIME ZONE $5,'MM-DD')=$6)
  GROUP BY track_id,started_at < $3
), ranked AS (
  SELECT *,row_number() OVER (
    PARTITION BY prior ORDER BY CASE WHEN NOT prior THEN plays END DESC,latest DESC,track_id
  ) AS ord FROM songs
)
SELECT track_id,latest,plays,listened_ms,prior FROM ranked
WHERE ord<=CASE WHEN prior THEN 20 ELSE 100 END ORDER BY prior,ord`

func (r *Repository) Memories(ctx context.Context, w library.MemoryWindow) (library.ListeningReport, error) {
	out := library.ListeningReport{Days: []library.ListeningDay{}}
	summaries := []*library.ListeningSummary{&out.AllTime, &out.Year, &out.Month}
	batch := &pgx.Batch{}
	const minimum = library.MinimumMemoryListenedMS
	batch.Queue(rankingsSQL, w.UserID, minimum, w.Year, w.Year.AddDate(1, 0, 0), w.Month, w.Month.AddDate(0, 1, 0)).Query(func(rows pgx.Rows) error {
		for rows.Next() {
			var period, trackCount int
			var kind, id string
			var plays, ms int64
			if err := rows.Scan(&period, &kind, &id, &plays, &ms, &trackCount); err != nil {
				return err
			}
			s := summaries[period]
			switch kind {
			case "artist":
				s.Artists = append(s.Artists, library.Ranking[mediadto.ArtistSummaryDTO]{ID: id, Plays: plays})
			case "album":
				s.Albums = append(s.Albums, library.Ranking[mediadto.AlbumSummaryDTO]{ID: id, Plays: plays})
			case "track":
				s.Tracks = append(s.Tracks, library.MemoryTrack{TrackID: id, Plays: plays, ListenedMS: ms})
			case "total":
				s.Plays = plays
				s.ListenedMS = ms
				s.TrackCount = trackCount
			}
		}
		return rows.Err()
	})
	batch.Queue(listeningDaysSQL, w.UserID, minimum, w.Year, w.Year.AddDate(1, 0, 0), w.Zone).Query(func(rows pgx.Rows) error {
		for rows.Next() {
			var d library.ListeningDay
			if err := rows.Scan(&d.Date, &d.Plays, &d.ListenedMS); err != nil {
				return err
			}
			out.Days = append(out.Days, d)
		}
		return rows.Err()
	})
	batch.Queue(timelineSQL, w.UserID, minimum, w.Day, w.Day.AddDate(0, 0, 1), w.Zone, w.Day.Format("01-02")).Query(func(rows pgx.Rows) error {
		for rows.Next() {
			var row library.MemoryTrack
			var prior bool
			if err := rows.Scan(&row.TrackID, &row.At, &row.Plays, &row.ListenedMS, &prior); err != nil {
				return err
			}
			if prior {
				out.OnThisDay = append(out.OnThisDay, row)
			} else {
				out.Timeline = append(out.Timeline, row)
			}
		}
		return rows.Err()
	})
	err := r.pool.SendBatch(ctx, batch).Close()
	return out, err
}
