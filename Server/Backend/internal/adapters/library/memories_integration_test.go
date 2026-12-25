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
	write(uuid.NewString(), library.PlaybackEventStarted, day.AddDate(-1, 0, 0), 0)
	report, err := repo.Memories(ctx, library.MemoryWindow{UserID: owner, Zone: zone.String(), Day: day, Month: day, Year: day})
	if err != nil {
		t.Fatal(err)
	}
	if report.AllTime.Plays != 3 || report.AllTime.ListenedMS != 21000 || report.Month.Plays != 1 || report.Year.ListenedMS != 11000 ||
		len(report.Days) != 1 || report.Days[0].ListenedMS != 11000 || len(report.OnThisDay) != 1 || len(report.Timeline) != 1 {
		t.Fatalf("incorrect listening report: %#v", report)
	}
}
