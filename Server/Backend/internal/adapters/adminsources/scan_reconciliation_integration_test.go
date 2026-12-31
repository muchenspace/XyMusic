package adminsourcesadapter

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/platform/libraryfs"
	"xymusic/server/internal/shared/libraryroot"
	sharedlyrics "xymusic/server/internal/shared/lyrics"
	metatags "xymusic/server/internal/shared/metadata"
	"xymusic/server/internal/testsupport"
)

func TestScanKeepsDistinctNormalizedUnicodePathsSeparate(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	const rawPath = "夜曲（现场）.flac"
	const asciiCopyPath = "夜曲(现场).flac"
	writeScanFixtureFile(t, dir, rawPath, "original audio")

	probe := scanReconciliationProbe(nil)
	scanner, _ := newScanReconciliationScanner(t, tx, probe)
	scan := func(wantFiles int) {
		t.Helper()
		result, err := scanner.Scan(ctx, adminsources.ScanInput{RootID: rootID, Directory: dir, ScanRunID: uuid.NewString()})
		if err != nil || result.DiscoveredFiles != wantFiles || result.ProcessedFiles != wantFiles || result.FailedFiles != 0 || result.DeletedFiles != 0 {
			t.Fatalf("scan result = %+v, %v", result, err)
		}
	}
	scan(1)
	assertSource := func(relativePath string) (string, string) {
		t.Helper()
		var id, trackID, storedPath string
		err := tx.QueryRow(ctx, `SELECT source.id, mapping.track_id, source.source_path
			FROM local_music_sources source JOIN local_music_source_tracks mapping ON mapping.source_id=source.id
			WHERE source.root_id=$1 AND source.normalized_source_path=$2`, rootID, libraryfs.SourcePathKey(relativePath)).Scan(&id, &trackID, &storedPath)
		if err != nil || storedPath != relativePath {
			t.Fatalf("source for %q = %q/%q at %q, err = %v", relativePath, id, trackID, storedPath, err)
		}
		return id, trackID
	}
	sourceID, trackID := assertSource(rawPath)

	// An identical copy at the NFKC-equivalent spelling must receive its own row.
	writeScanFixtureFile(t, dir, asciiCopyPath, "original audio")
	scan(2)
	if id, _ := assertSource(rawPath); id != sourceID {
		t.Fatalf("raw path source changed = %q, want %q", id, sourceID)
	}
	if id, track := assertSource(asciiCopyPath); id == sourceID || track == trackID {
		t.Fatalf("distinct filenames share a source or track: %s/%s", id, track)
	}
}

func TestIncrementalScanReconcilesStoredLyrics(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	const content = "[00:01.00]embedded"
	probe := scanReconciliationProbe(&metatags.MetadataLyrics{
		Content: content, Format: "LRC", Timing: sharedlyrics.TimingLine, Language: "und", OffsetTenths: 5008,
	})
	scanner, synchronizer := newScanReconciliationScanner(t, tx, probe)
	writeScanFixtureFile(t, dir, "song.flac", "original audio")
	const sidecarContent = "[00:01.00]sidecar"
	writeScanFixtureFile(t, dir, "song.lrc", "[offset:-150]\n"+sidecarContent)
	scan := func() {
		t.Helper()
		result, err := scanner.Scan(ctx, adminsources.ScanInput{RootID: rootID, Directory: dir, ScanRunID: uuid.NewString()})
		if err != nil || result.ProcessedFiles != 1 || result.FailedFiles != 0 {
			t.Fatalf("scan result = %+v, %v", result, err)
		}
	}
	scan()
	var trackID string
	if err := tx.QueryRow(ctx, `SELECT mapping.track_id FROM local_music_source_tracks mapping
		JOIN local_music_sources source ON source.id=mapping.source_id WHERE source.root_id=$1`, rootID).Scan(&trackID); err != nil {
		t.Fatal(err)
	}
	assertLyric := func(origin, text string, offset int64) (int, time.Time) {
		t.Helper()
		var gotOrigin, gotText string
		var gotOffset int64
		var version int
		var updatedAt time.Time
		err := tx.QueryRow(ctx, `SELECT origin,content,offset_tenths,version,updated_at FROM lyrics
			WHERE track_id=$1 AND is_default`, trackID).Scan(&gotOrigin, &gotText, &gotOffset, &version, &updatedAt)
		if err != nil || gotOrigin != origin || gotText != text || gotOffset != offset {
			t.Fatalf("default lyric = %q/%q/%d, want %q/%q/%d, err = %v", gotOrigin, gotText, gotOffset, origin, text, offset, err)
		}
		return version, updatedAt
	}
	originalVersion, originalUpdatedAt := assertLyric("EXTERNAL", sidecarContent, -2)
	synchronizer.probe = metadataProbeFailureStub{err: errors.New("unchanged audio must not be re-probed")}
	scan()
	if version, updatedAt := assertLyric("EXTERNAL", sidecarContent, -2); version != originalVersion || !updatedAt.Equal(originalUpdatedAt) {
		t.Fatalf("unchanged sidecar was written again: version %d -> %d, updatedAt %s -> %s", originalVersion, version, originalUpdatedAt, updatedAt)
	}
	writeScanFixtureFile(t, dir, "song.lrc", "[offset:320100]\n"+sidecarContent)
	scan()
	if version, _ := assertLyric("EXTERNAL", sidecarContent, 3201); version != originalVersion+1 {
		t.Fatalf("offset-only edit did not advance version: %d", version)
	}
	if err := os.Remove(filepath.Join(dir, "song.lrc")); err != nil {
		t.Fatal(err)
	}
	scan()
	assertLyric("SCAN", content, 5008)

	// Old releases could have deleted the external and embedded projection
	// together. Another incremental scan should recover from raw_tags itself.
	if _, err := tx.Exec(ctx, `DELETE FROM lyrics WHERE track_id=$1`, trackID); err != nil {
		t.Fatal(err)
	}
	scan()
	assertLyric("SCAN", content, 5008)

	if _, err := tx.Exec(ctx, `UPDATE lyrics SET origin='MANUAL',content='my lyric' WHERE track_id=$1`, trackID); err != nil {
		t.Fatal(err)
	}
	writeScanFixtureFile(t, dir, "song.lrc", sidecarContent)
	scan()
	assertLyric("MANUAL", "my lyric", 5008)
}

func TestScanRecoversSourceAfterFirstProbeFailure(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	writeScanFixtureFile(t, dir, "new.flac", "audio")
	scanner, synchronizer := newScanReconciliationScanner(t, tx, metadataProbeFailureStub{err: errors.New("initial probe failure")})
	input := adminsources.ScanInput{RootID: rootID, Directory: dir, ScanRunID: uuid.NewString()}
	if result, err := scanner.Scan(ctx, input); err != nil || result.FailedFiles != 1 {
		t.Fatalf("first scan result = %+v, %v", result, err)
	}
	var sourceID string
	if err := tx.QueryRow(ctx, `SELECT id FROM local_music_sources WHERE root_id=$1 AND status='FAILED'`, rootID).Scan(&sourceID); err != nil {
		t.Fatal(err)
	}
	synchronizer.probe = scanReconciliationProbe(nil)
	input.ScanRunID = uuid.NewString()
	if result, err := scanner.Scan(ctx, input); err != nil || result.ProcessedFiles != 1 || result.FailedFiles != 0 {
		t.Fatalf("retry scan result = %+v, %v", result, err)
	}
	var readyTrackID string
	if err := tx.QueryRow(ctx, `SELECT track.id FROM tracks track
		JOIN local_music_source_tracks mapping ON mapping.track_id=track.id
		JOIN local_music_sources source ON source.id=mapping.source_id
		WHERE source.id=$1 AND source.status='READY' AND track.status='READY'`, sourceID).Scan(&readyTrackID); err != nil {
		t.Fatalf("retry did not publish a track for the same source: %v", err)
	}
}

func newScanReconciliationFixture(t *testing.T) (context.Context, pgx.Tx, string, string) {
	t.Helper()
	environment := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environment == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run scan reconciliation against PostgreSQL")
	}
	testsupport.RequireWriteIntegration(t)
	cfg, err := configstore.NewStore(environment).Load()
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	t.Cleanup(cancel)
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)
	tx, err := pool.Pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = tx.Rollback(context.WithoutCancel(ctx)) })
	dir := t.TempDir()
	rootInput, err := libraryroot.Validate(dir, libraryfs.Probe{}, libraryroot.Spec{
		Name: "Scan reconciliation", Path: dir, Mode: libraryroot.ReadOnly, Enabled: true,
		IncludePatterns: []string{}, ExcludePatterns: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	root, err := (&Repository{database: tx}).CreateRoot(ctx, rootInput)
	if err != nil {
		t.Fatal(err)
	}
	return ctx, tx, dir, root.Root.ID
}

func newScanReconciliationScanner(t *testing.T, tx pgx.Tx, probe SourceMetadataProbe) (*FilesystemScanner, *ProductionSynchronizer) {
	t.Helper()
	synchronizer := &ProductionSynchronizer{database: tx, probe: probe, now: time.Now}
	scanner, err := NewFilesystemScannerWithOptions(FilesystemScannerOptions{
		Synchronizer: synchronizer, Workers: 1, CommitWorkers: 1, CommitBatchSize: 1,
	})
	if err != nil {
		t.Fatal(err)
	}
	return scanner, synchronizer
}

func scanReconciliationProbe(embedded *metatags.MetadataLyrics) metadataProbeStub {
	duration := int64(180_000)
	return metadataProbeStub{durationMS: &duration, metadata: metatags.MetadataSnapshot{
		Title: "Test track", Credits: []metatags.MetadataCredit{{Name: "Test artist", Role: metatags.CreditPrimary}},
		AlbumArtists: []string{"Test artist"}, Genres: []string{}, Lyrics: embedded,
	}}
}

func writeScanFixtureFile(t *testing.T, dir, name, content string) {
	t.Helper()
	if err := os.WriteFile(filepath.Join(dir, name), []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
}
