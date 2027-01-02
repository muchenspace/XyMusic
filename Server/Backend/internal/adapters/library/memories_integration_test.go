package libraryadapter

import (
	"context"
	"errors"
	"os"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgxpool"
	"xymusic/server/internal/modules/library"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/testsupport"
)

func TestMusicMemoriesPostgres(t *testing.T) {
	testsupport.RequireWriteIntegration(t)
	url := os.Getenv("XYMUSIC_MIGRATION_TEST_DATABASE_URL")
	if url == "" {
		t.Skip("requires a disposable database")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	pool, err := pgxpool.New(ctx, url)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	if pool.Config().ConnConfig.Database != "xy_memories_test" {
		t.Fatal("expected isolated music memories database")
	}
	for range 2 {
		if err := database.RunMigrations(ctx, pool, "../../../migrations"); err != nil {
			t.Fatal(err)
		}
	}
	repo := NewRepository(pool)
	owner, other, track := uuid.NewString(), uuid.NewString(), uuid.NewString()
	for _, id := range []string{owner, other} {
		if _, err := pool.Exec(ctx, `INSERT INTO users(id,username,normalized_username,password_hash,role,status,auth_version,version)
			VALUES ($1,$2,$2,'fixture','USER','ACTIVE',1,1)`, id, "mem_"+id[:10]); err != nil {
			t.Fatal(err)
		}
		defer pool.Exec(ctx, "DELETE FROM users WHERE id=$1", id)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO tracks(id,title,normalized_title,duration_ms,status,published_at)
		VALUES ($1,'Memory','memory',240000,'READY',now())`, track); err != nil {
		t.Fatal(err)
	}
	defer pool.Exec(ctx, "DELETE FROM tracks WHERE id=$1", track)
	noteID := uuid.NewString()
	at := int64(51000)
	input := library.NoteInput{TrackID: track, Body: "雪后的街灯", PositionMS: &at}
	for range 2 {
		note, err := repo.SaveNote(ctx, owner, noteID, input, "Memory")
		if err != nil || note.Version != 1 || note.PositionMS == nil || *note.PositionMS != at {
			t.Fatalf("note: %#v %v", note, err)
		}
	}
	if rows, err := repo.Journal(ctx, library.JournalQuery{UserID: other, Limit: 20}); err != nil || len(rows) != 0 {
		t.Fatalf("other user's notes: %v %v", rows, err)
	}
	if err := repo.DeleteNote(ctx, other, noteID, 1); !errors.Is(err, library.ErrNoteConflict) {
		t.Fatal(err)
	}
	input.Version = 1
	input.Body = "雪后的街灯和晚风"
	if _, err := repo.SaveNote(ctx, other, noteID, input, ""); !errors.Is(err, library.ErrNoteConflict) {
		t.Fatal(err)
	}
	if note, err := repo.SaveNote(ctx, owner, noteID, input, ""); err != nil || note.Version != 2 {
		t.Fatalf("update: %#v %v", note, err)
	}
	if _, err := repo.SaveNote(ctx, owner, noteID, input, ""); !errors.Is(err, library.ErrNoteConflict) {
		t.Fatal(err)
	}
	if rows, err := repo.Journal(ctx, library.JournalQuery{UserID: owner, TrackID: track, Search: "晚风", Limit: 2}); err != nil || len(rows) != 1 {
		t.Fatalf("search: %v %v", rows, err)
	}
	if err := repo.DeleteNote(ctx, owner, noteID, 2); err != nil {
		t.Fatal(err)
	}

	zone, err := time.LoadLocation("Asia/Shanghai")
	if err != nil {
		t.Fatal(err)
	}
	day := time.Date(2026, 1, 1, 0, 0, 0, 0, zone)
	write := func(id string, event library.PlaybackEvent, at time.Time, elapsed int64) {
		t.Helper()
		_, err := repo.UpsertPlayback(ctx, library.PlaybackWrite{
			UserID: owner, TrackID: track, PlaybackSessionID: id, Event: event, OccurredAt: at, UpdatedAt: at, PositionMS: 180000, ListenedMS: elapsed,
		})
		if err != nil {
			t.Fatal(err)
		}
	}
	a, b := uuid.NewString(), uuid.NewString()
	write(a, library.PlaybackEventStarted, day.Add(-10*time.Second), 0)
	write(a, library.PlaybackEventProgress, day.Add(10*time.Second), 20000)
	write(b, library.PlaybackEventStarted, day, 0)
	write(b, library.PlaybackEventPaused, day.Add(5*time.Second), 5000)
	write(a, library.PlaybackEventProgress, day.Add(10*time.Second), 20000)
	write(a, library.PlaybackEventProgress, day.Add(8*time.Second), 18000)
	write(a, library.PlaybackEventStarted, day.Add(20*time.Minute), 20000)
	write(a, library.PlaybackEventCompleted, day.Add(20*time.Minute+time.Second), 21000)
	prior := uuid.NewString()
	priorDay := day.AddDate(-1, 0, 0)
	write(prior, library.PlaybackEventStarted, priorDay, 0)
	read := func() library.ListeningReport {
		t.Helper()
		report, err := repo.Memories(ctx, library.MemoryWindow{
			UserID: owner, Zone: zone.String(), Day: day, Month: day, Year: day,
		})
		if err != nil {
			t.Fatal(err)
		}
		return report
	}
	report := read()
	if report.AllTime.Plays != 2 || report.AllTime.ListenedMS != 21000 || report.Month.Plays != 1 || report.Year.ListenedMS != 11000 ||
		len(report.Days) != 1 || report.Days[0].ListenedMS != 11000 || len(report.OnThisDay) != 0 || len(report.Timeline) != 1 {
		t.Fatalf("incorrect listening report: %#v", report)
	}

	start := day.Add(time.Hour)
	write(prior, library.PlaybackEventPaused, priorDay.Add(time.Second), 1000)
	write(uuid.NewString(), library.PlaybackEventStarted, day.AddDate(-2, 0, 0).Add(2*time.Second), 2000)
	replay := uuid.NewString()
	write(replay, library.PlaybackEventStarted, start, 0)
	write(replay, library.PlaybackEventPaused, start.Add(999*time.Millisecond), 999)
	write(uuid.NewString(), library.PlaybackEventStarted, start.Add(10*time.Second), 0)
	report = read()
	if report.AllTime.Plays != 4 || report.AllTime.ListenedMS != 24000 ||
		report.Month.Plays != 1 || report.Month.ListenedMS != 11000 ||
		len(report.Days) != 1 || report.Days[0].Plays != 1 || report.Days[0].ListenedMS != 11000 {
		t.Fatalf("short sessions inflated totals: %#v", report)
	}
	checkSong := func(rows []library.MemoryTrack, latest time.Time, plays, ms int64) {
		t.Helper()
		if len(rows) != 1 || rows[0].TrackID != track || rows[0].At == nil || !rows[0].At.Equal(latest) ||
			rows[0].Plays != plays || rows[0].ListenedMS != ms {
			t.Fatalf("wanted one song at %v with %d plays and %dms, got %#v", latest, plays, ms, rows)
		}
	}
	checkSong(report.OnThisDay, priorDay, 2, 3000)
	checkSong(report.Timeline, day, 1, 5000)

	// A late checkpoint can qualify the original session, but a retry cannot count it again.
	write(replay, library.PlaybackEventProgress, start.Add(time.Second), 1000)
	write(replay, library.PlaybackEventProgress, start.Add(time.Second), 1000)
	write(replay, library.PlaybackEventPaused, start.Add(500*time.Millisecond), 500)
	report = read()
	checkSong(report.Timeline, start, 2, 6000)
	if report.Month.Plays != 2 || report.Year.Plays != 2 || report.AllTime.Plays != 5 ||
		report.Month.ListenedMS != 12000 || report.AllTime.ListenedMS != 25000 ||
		len(report.Days) != 1 || report.Days[0].Plays != 2 || report.Days[0].ListenedMS != 12000 ||
		len(report.Month.Tracks) != 1 || report.Month.Tracks[0].Plays != 2 {
		t.Fatalf("inconsistent qualified plays: %#v", report)
	}

	testMemorySongLimits(t, ctx, pool, repo, other, track, day)
}

func testMemorySongLimits(t *testing.T, ctx context.Context, pool *pgxpool.Pool, repo *Repository, user, track string, day time.Time) {
	t.Helper()
	otherTrack, skipped := uuid.NewString(), uuid.NewString()
	for _, id := range []string{otherTrack, skipped} {
		if _, err := pool.Exec(ctx, `INSERT INTO tracks(id,title,normalized_title,duration_ms,status,published_at)
			VALUES ($1,'Memory','memory',240000,'READY',now())`, id); err != nil {
			t.Fatal(err)
		}
		defer pool.Exec(ctx, "DELETE FROM tracks WHERE id=$1", id)
	}
	// The lifetime history predates listening sessions for this song.
	if _, err := pool.Exec(ctx, `INSERT INTO play_history(user_id,track_id,play_count,last_playback_session_id,last_played_at)
		VALUES ($1,$2,7,gen_random_uuid(),$3)`, user, otherTrack, day.AddDate(-3, 0, 0)); err != nil {
		t.Fatal(err)
	}
	play := func(id string, at time.Time, ms int64) {
		t.Helper()
		if _, err := repo.UpsertPlayback(ctx, library.PlaybackWrite{
			UserID: user, TrackID: id, PlaybackSessionID: uuid.NewString(), Event: library.PlaybackEventStarted,
			OccurredAt: at, UpdatedAt: at, ListenedMS: ms,
		}); err != nil {
			t.Fatal(err)
		}
	}
	play(otherTrack, day.Add(time.Hour), 1000)
	for i := 2; i <= 102; i++ {
		play(track, day.Add(time.Duration(i)*time.Second), 1000)
	}
	play(skipped, day.Add(2*time.Hour), 999)
	play(skipped, day.Add(3*time.Hour), 0)
	play(otherTrack, day.Add(4*time.Hour), 999)
	report, err := repo.Memories(ctx, library.MemoryWindow{UserID: user, Zone: day.Location().String(), Day: day, Month: day, Year: day})
	if err != nil {
		t.Fatal(err)
	}
	if len(report.Timeline) != 2 || report.Timeline[0].TrackID != track || report.Timeline[0].Plays != 101 ||
		report.Timeline[0].ListenedMS != 101000 || report.Timeline[1].TrackID != otherTrack ||
		report.Timeline[1].Plays != 1 || report.Timeline[1].ListenedMS != 1000 {
		t.Fatalf("replays crowded out another song with the same title: %#v", report.Timeline)
	}
	for _, summary := range []library.ListeningSummary{report.Month, report.Year, report.AllTime} {
		if summary.TrackCount != 2 || len(summary.Tracks) != 2 || summary.ListenedMS != 102000 {
			t.Fatalf("skips changed rankings: %#v", summary)
		}
	}
	if report.Month.Plays != 102 || report.Year.Plays != 102 || report.AllTime.Plays != 109 ||
		report.AllTime.Tracks[1].Plays != 8 || len(report.Days) != 1 || report.Days[0].Plays != 102 {
		t.Fatalf("lifetime count or daily count changed incorrectly: %#v", report)
	}

	prior := day.AddDate(-1, 0, 0)
	play(track, prior, 1000)
	play(track, prior.Add(time.Minute), 1000)
	play(otherTrack, prior.Add(time.Hour), 1000)
	testRankedDay(t, ctx, pool, repo, user, track, otherTrack, day)
}

func testRankedDay(t *testing.T, ctx context.Context, pool *pgxpool.Pool, repo *Repository, user, frequent, recent string, day time.Time) {
	t.Helper()
	artist, namesake, album := uuid.NewString(), uuid.NewString(), uuid.NewString()
	if _, err := pool.Exec(ctx, `INSERT INTO artists(id,name,normalized_name)
		VALUES ($1,'Echo','echo'),($2,'Echo','echo')`, artist, namesake); err != nil {
		t.Fatal(err)
	}
	defer pool.Exec(ctx, "DELETE FROM artists WHERE id IN ($1,$2)", artist, namesake)
	if _, err := pool.Exec(ctx, `INSERT INTO track_artists(track_id,artist_id,role,sort_order)
		VALUES ($1,$2,'PRIMARY',0), ($1,$2,'FEATURED',0), ($3,$4,'PRIMARY',0)`, frequent, artist, recent, namesake); err != nil {
		t.Fatal(err)
	}
	defer pool.Exec(ctx, "DELETE FROM track_artists WHERE artist_id IN ($1,$2)", artist, namesake)
	if _, err := pool.Exec(ctx, "INSERT INTO albums(id,title,normalized_title) VALUES ($1,'Memory','memory')", album); err != nil {
		t.Fatal(err)
	}
	defer pool.Exec(ctx, "DELETE FROM albums WHERE id=$1", album)
	if _, err := pool.Exec(ctx, "UPDATE tracks SET album_id=$1 WHERE id IN ($2,$3)", album, frequent, recent); err != nil {
		t.Fatal(err)
	}

	// All of these one-off listens are newer than the most played song.
	ids := make([]string, 101)
	for i := range ids {
		ids[i] = uuid.NewString()
	}
	if _, err := pool.Exec(ctx, `INSERT INTO tracks(id,title,normalized_title,status,published_at)
		SELECT id,'Once','once','READY',now() FROM unnest($1::uuid[]) id`, ids); err != nil {
		t.Fatal(err)
	}
	defer pool.Exec(ctx, "DELETE FROM tracks WHERE id=ANY($1::uuid[])", ids)
	if _, err := pool.Exec(ctx, `INSERT INTO listening_sessions(user_id,track_id,session_id,started_at,last_event_at,listened_ms)
		SELECT $1,id,gen_random_uuid(),at,at + interval '1 second',1000
		FROM (SELECT id,$3::timestamptz + n * interval '1 second' AS at
		    FROM unnest($2::uuid[]) WITH ORDINALITY AS s(id,n)) starts`, user, ids, day.Add(5*time.Hour)); err != nil {
		t.Fatal(err)
	}
	report, err := repo.Memories(ctx, library.MemoryWindow{UserID: user, Zone: day.Location().String(), Day: day, Month: day, Year: day})
	if err != nil {
		t.Fatal(err)
	}
	rows := report.Timeline
	if len(rows) != 100 || rows[0].TrackID != frequent || rows[0].Plays != 101 {
		t.Fatalf("most played song lost before limit: %+v", rows)
	}
	for i, row := range rows[1:] {
		if row.TrackID != ids[len(ids)-1-i] || row.Plays != 1 {
			t.Fatalf("equal play counts must use the latest start first: row %d = %+v", i+1, row)
		}
	}
	past := report.OnThisDay
	if len(past) != 2 || past[0].TrackID != recent || past[1].TrackID != frequent || past[1].Plays != 2 {
		t.Fatalf("prior years lost chronological order: %+v", past)
	}
	artists, albums := report.Month.Artists, report.Month.Albums
	if len(artists) != 2 || artists[0].ID != artist || artists[0].Plays != 101 || artists[1].ID != namesake ||
		len(albums) != 1 || albums[0].ID != album || albums[0].Plays != 102 {
		t.Fatalf("ranking identities or counts lost: artists=%+v albums=%+v", artists, albums)
	}
}
