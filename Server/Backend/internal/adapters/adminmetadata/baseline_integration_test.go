package adminmetadataadapter

import (
	"context"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"xymusic/server/internal/modules/adminmetadata"
	"xymusic/server/internal/platform/configstore"
	metatags "xymusic/server/internal/shared/metadata"
	"xymusic/server/internal/testsupport"
)

type baselineTrace struct{ statements atomic.Int64 }

func (trace *baselineTrace) TraceQueryStart(ctx context.Context, _ *pgx.Conn, _ pgx.TraceQueryStartData) context.Context {
	trace.statements.Add(1)
	return ctx
}

func (*baselineTrace) TraceQueryEnd(context.Context, *pgx.Conn, pgx.TraceQueryEndData) {}

func TestCatalogBaselineBatch(t *testing.T) {
	testsupport.RequireWriteIntegration(t)
	env := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if env == "" {
		t.Skip("requires an isolated PostgreSQL database")
	}
	cfg, err := configstore.NewStore(env).Load()
	if err != nil {
		t.Fatal(err)
	}
	settings, err := pgxpool.ParseConfig(cfg.Database.URL)
	if err != nil {
		t.Fatal(err)
	}
	trace := &baselineTrace{}
	settings.ConnConfig.Tracer = trace
	ctx, cancel := context.WithTimeout(context.Background(), 35*time.Second)
	defer cancel()
	pool, err := pgxpool.NewWithConfig(ctx, settings)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	repo := NewRepository(pool)
	ids := make([]string, 200)
	for i := range ids {
		ids[i] = uuid.NewString()
	}
	artist := uuid.NewString()
	album := uuid.NewString()
	newAlbum := "Changed " + album
	newArtist := "Batch Credit " + artist
	defer func() {
		for _, cleanup := range []struct {
			sql string
			id  any
		}{
			{`DELETE FROM tracks WHERE id=ANY($1::uuid[])`, ids},
			{`DELETE FROM albums WHERE id=$1`, album},
			{`DELETE FROM albums WHERE normalized_title=$1`, metatags.NormalizeLookup(newAlbum)},
			{`DELETE FROM artists WHERE normalized_name=$1`, metatags.NormalizeLookup(newArtist)},
			{`DELETE FROM artists WHERE id=$1`, artist},
		} {
			if _, err := pool.Exec(context.WithoutCancel(ctx), cleanup.sql, cleanup.id); err != nil {
				t.Error(err)
			}
		}
	}()
	exec := func(sql string, args ...any) {
		t.Helper()
		if _, err := pool.Exec(ctx, sql, args...); err != nil {
			t.Fatal(err)
		}
	}
	exec(`INSERT INTO artists(id,name,normalized_name) VALUES ($1,'Batch artist',$2)`, artist, artist)
	exec(`INSERT INTO albums(id,title,normalized_title,release_date) VALUES ($1,'Batch album',$2,'2025-01-01')`, album, album)
	exec(`INSERT INTO album_artists(album_id,artist_id,role,sort_order) VALUES ($1,$2,'PRIMARY',0)`, album, artist)
	exec(`INSERT INTO tracks(id,title,normalized_title,album_id,duration_ms,status)
        SELECT id,'Baseline','baseline',$2,85000,'READY' FROM unnest($1::uuid[]) id`, ids, album)
	exec(`INSERT INTO track_artists(track_id,artist_id,role,sort_order)
        SELECT id,$2,'PRIMARY',0 FROM unnest($1::uuid[]) id`, ids, artist)
	exec(`INSERT INTO lyrics(track_id,format,language,content,timing,is_default,offset_tenths,translation,romanization)
        VALUES ($1,'LRC','en','[00:01]A','LINE',false,0,null,null),
        ($1,'LRC','zh','[00:01]B','LINE',true,3,'[00:01]translation','[00:01]romanized')`, ids[0])

	trace.statements.Store(0)
	started := time.Now()
	if err := repo.EnsureMetadata(ctx, ids); err != nil {
		t.Fatal(err)
	}
	queries := trace.statements.Load()
	t.Logf("200 missing tracks: %d statements in %s", queries, time.Since(started))
	if queries > 2 {
		t.Errorf("baseline query count should not grow with batch size, got %d", queries)
	}
	var count int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM track_metadata WHERE track_id=ANY($1::uuid[])`, ids).Scan(&count); err != nil || count != len(ids) {
		t.Fatalf("count=%d error=%v", count, err)
	}
	before, err := repo.FindMetadata(ctx, ids[0])
	if err != nil {
		t.Fatal(err)
	}
	snapshot, err := metatags.DecodeSnapshot(before.Raw)
	if err != nil {
		t.Fatal(err)
	}
	if snapshot.Lyrics == nil || snapshot.Lyrics.OffsetTenths != 3 || snapshot.Lyrics.Language != "zh" || snapshot.Lyrics.Translation == nil || snapshot.Lyrics.Romanization == nil ||
		snapshot.Album == nil || *snapshot.Album != "Batch album" || len(snapshot.AlbumArtists) != 1 || snapshot.AlbumArtists[0] != "Batch artist" || len(snapshot.Credits) != 1 || snapshot.Credits[0].Name != "Batch artist" {
		t.Fatalf("snapshot=%+v", snapshot)
	}
	exec(`UPDATE tracks SET title='Edited' WHERE id=$1`, ids[0])
	trace.statements.Store(0)
	if err := repo.EnsureMetadata(ctx, append(ids, "", ids[0], strings.ToUpper(ids[0]))); err != nil {
		t.Fatal(err)
	}
	if n := trace.statements.Load(); n != 1 {
		t.Errorf("warm baseline statements=%d", n)
	}
	after, err := repo.FindMetadata(ctx, ids[0])
	if err != nil || after.Version != before.Version || string(after.Raw) != string(before.Raw) {
		t.Fatalf("baseline changed: %v", err)
	}
	var actor string
	if err := pool.QueryRow(ctx, `SELECT id::text FROM users WHERE role='ADMIN' ORDER BY id LIMIT 1`).Scan(&actor); err != nil {
		t.Fatal(err)
	}
	items := make([]adminmetadata.BatchMutationItem, len(ids))
	for index, id := range ids {
		items[index] = adminmetadata.BatchMutationItem{TrackID: id, ExpectedVersion: 1}
	}
	apply := func(patch map[string]any, limit int) {
		t.Helper()
		trace.statements.Store(0)
		started := time.Now()
		changed, err := repo.BatchUpdateMetadata(ctx, actor, adminmetadata.BatchMetadataMutationInput{Items: items, Patch: patch})
		if err != nil {
			t.Fatal(err)
		}
		n := trace.statements.Load()
		t.Logf("%d tracks, %d fields: %d statements in %s", len(items), len(patch), n, time.Since(started))
		if n > int64(limit) || len(changed) != len(items) {
			t.Fatalf("queries=%d, changes=%d", n, len(changed))
		}
		for i, record := range changed {
			if record.TrackID != items[i].TrackID || record.Version != items[i].ExpectedVersion+1 {
				t.Fatalf("changed[%d] = %+v", i, record)
			}
			items[i].ExpectedVersion = record.Version
		}
	}
	apply(map[string]any{"comment": "first batch"}, 4)
	var title, origin string
	var version int
	if err := pool.QueryRow(ctx, `SELECT t.title,l.origin::text,l.version FROM tracks t JOIN lyrics l ON t.id=l.track_id
        WHERE t.id=$1 AND l.is_default`, ids[0]).Scan(&title, &origin, &version); err != nil {
		t.Fatal(err)
	}
	if title != "Edited" || origin != "SCAN" || version != 1 {
		t.Fatalf("unrelated catalog data rewritten: %s %s %d", title, origin, version)
	}

	apply(map[string]any{
		"album": newAlbum, "albumArtists": []string{newArtist}, "releaseDate": "2026-04",
		"credits": []metatags.MetadataCredit{{Name: newArtist, Role: metatags.CreditPrimary}},
	}, 11)
	var moved, linked int
	var release string
	if err := pool.QueryRow(ctx, `SELECT COUNT(DISTINCT t.album_id),COUNT(*),min(a.release_date)::text
        FROM tracks t JOIN albums a ON a.id=t.album_id JOIN track_artists ta ON ta.track_id=t.id
        JOIN album_artists aa ON aa.album_id=a.id AND aa.artist_id=ta.artist_id
        JOIN artists names ON names.id=aa.artist_id
        WHERE t.id=ANY($1::uuid[]) AND names.name=$2 AND a.title=$3`, ids, newArtist, newAlbum).Scan(&moved, &linked, &release); err != nil {
		t.Fatal(err)
	}
	if moved != 1 || linked != len(ids) || release != "2026-04-01" {
		t.Fatalf("albums=%d, linked=%d, date=%s", moved, linked, release)
	}
	apply(map[string]any{"releaseDate": "2027-03-02"}, 9)
	if err := pool.QueryRow(ctx, `SELECT release_date::text FROM albums WHERE normalized_title=$1`, metatags.NormalizeLookup(newAlbum)).Scan(&release); err != nil || release != "2027-03-02" {
		t.Fatalf("release=%s err=%v", release, err)
	}

	items = items[:20]
	sample := metatags.MetadataLyrics{Language: "fr", Format: "LRC", Timing: "LINE", Content: "[00:01]Sample", OffsetTenths: 4,
		Translation: new("[00:01]Translated"), Romanization: new("[00:01]Romanized")}
	apply(map[string]any{"lyrics": sample}, 7)
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM lyrics WHERE track_id=ANY($1::uuid[]) AND language='fr'
        AND is_default AND version=1 AND offset_tenths=4 AND translation=$2 AND romanization=$3 AND origin='MANUAL'`,
		ids[:20], sample.Translation, sample.Romanization).Scan(&count); err != nil || count != 20 {
		t.Fatalf("new lyric count=%d err=%v", count, err)
	}
	// A separate editor owns the newer translation. Changing the imported
	// language must not delete their edit, or the independent English row.
	exec(`UPDATE lyrics SET translation='[00:01]Independent' WHERE track_id=$1 AND language='fr'`, ids[0])
	sample.Language = "de"
	apply(map[string]any{"lyrics": sample}, 7)
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM lyrics WHERE track_id=ANY($1::uuid[]) AND NOT is_default
        AND (language='en' OR translation='[00:01]Independent')`, ids[:20]).Scan(&count); err != nil || count != 2 {
		t.Fatalf("independent lyrics count=%d err=%v", count, err)
	}
	sample.OffsetTenths = -2
	apply(map[string]any{"lyrics": sample}, 6)
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM lyrics WHERE track_id=ANY($1::uuid[]) AND is_default
        AND version=2 AND language='de' AND offset_tenths=-2`, ids[:20]).Scan(&count); err != nil || count != 20 {
		t.Fatalf("updated lyric count=%d err=%v", count, err)
	}
	apply(map[string]any{"lyrics": nil}, 7)
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM lyrics WHERE track_id=ANY($1::uuid[]) AND is_default AND track_id=$2 AND language='en'`, ids[:20], ids[0]).Scan(&count); err != nil || count != 1 {
		t.Fatalf("remaining default count=%d err=%v", count, err)
	}
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM lyrics WHERE track_id=ANY($1::uuid[])`, ids[:20]).Scan(&count); err != nil || count != 2 {
		t.Fatalf("remaining lyric count=%d err=%v", count, err)
	}

	items[1].ExpectedVersion--
	if _, err := repo.BatchUpdateMetadata(ctx, actor, adminmetadata.BatchMetadataMutationInput{Items: items, Patch: map[string]any{"comment": "must roll back"}}); err == nil {
		t.Fatal("stale batch accepted")
	}
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM track_metadata WHERE track_id=ANY($1::uuid[]) AND overrides->>'comment'='first batch'`, ids).Scan(&count); err != nil || count != len(ids) {
		t.Fatalf("rollback count=%d err=%v", count, err)
	}
	exec(`DELETE FROM track_metadata WHERE track_id=$1`, ids[1])
	if err := repo.EnsureMetadata(ctx, []string{ids[1], uuid.NewString()}); err == nil {
		t.Fatal("missing member accepted")
	}
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM track_metadata WHERE track_id=$1`, ids[1]).Scan(&count); err != nil || count != 0 {
		t.Fatalf("partially initialized: count=%d err=%v", count, err)
	}
}
