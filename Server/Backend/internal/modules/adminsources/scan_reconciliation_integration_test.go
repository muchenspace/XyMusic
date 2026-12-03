package adminsources

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/config"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/platform/mediafile"
	sharedlyrics "xymusic/server/internal/shared/lyrics"
	"xymusic/server/internal/testsupport"
)

func TestScanRepairsLegacyUnicodePathInPlace(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	const rawPath = "夜曲（现场）.flac"
	const legacyPath = "夜曲(现场).flac"
	writeScanFixtureFile(t, dir, rawPath, "original audio")

	probe := scanReconciliationProbe(nil)
	scanner, synchronizer := newScanReconciliationScanner(t, tx, probe)
	scan := func(wantFiles int) {
		t.Helper()
		result, err := scanner.Scan(ctx, ScanInput{RootID: rootID, Directory: dir, ScanRunID: uuid.NewString()})
		if err != nil || result.DiscoveredFiles != wantFiles || result.ProcessedFiles != wantFiles || result.FailedFiles != 0 || result.DeletedFiles != 0 {
			t.Fatalf("scan result = %+v, %v", result, err)
		}
	}
	scan(1)
	assertSource := func(relativePath, wantSourceID, wantTrackID string) (string, string) {
		t.Helper()
		var id, trackID, storedPath string
		err := tx.QueryRow(ctx, `SELECT source.id, mapping.track_id, source.source_path
			FROM local_music_sources source JOIN local_music_source_tracks mapping ON mapping.source_id=source.id
			WHERE source.root_id=$1 AND source.normalized_source_path=$2`, rootID, sourcePathKey(relativePath)).Scan(&id, &trackID, &storedPath)
		if err != nil || storedPath != relativePath || (wantSourceID != "" && id != wantSourceID) || (wantTrackID != "" && trackID != wantTrackID) {
			t.Fatalf("source for %q = %q/%q at %q, err = %v", relativePath, id, trackID, storedPath, err)
		}
		return id, trackID
	}
	sourceID, trackID := assertSource(rawPath, "", "")
	var actorID string
	if err := tx.QueryRow(ctx, `SELECT id FROM users WHERE role='ADMIN' LIMIT 1`).Scan(&actorID); err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, `INSERT INTO favorite_tracks(user_id,track_id) VALUES ($1,$2)`, actorID, trackID); err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, `UPDATE local_music_sources SET source_path=$2,normalized_source_path=$3,source_path_exact=false,
		last_seen_at=now()-interval '1 day' WHERE id=$1`, sourceID, legacyPath, sourcePathKey(legacyPath)); err != nil {
		t.Fatal(err)
	}
	// The checksum is enough to repair the stored path. No Tag reprobe or
	// replacement of the source, library record, or user data is needed.
	synchronizer.probe = metadataProbeFailureStub{err: errors.New("unexpected reprobe")}
	scan(1)
	assertSource(rawPath, sourceID, trackID)
	var favorite bool
	if err := tx.QueryRow(ctx, `SELECT EXISTS(SELECT 1 FROM favorite_tracks WHERE user_id=$1 AND track_id=$2)`, actorID, trackID).Scan(&favorite); err != nil || !favorite {
		t.Fatalf("favorite survived path repair = %v, %v", favorite, err)
	}

	// A user may edit the source's tags between the old scan and the repair.
	// If only one discovered path can account for the old key, keep its identity
	// even though its previous checksum no longer matches.
	if _, err := tx.Exec(ctx, `UPDATE local_music_sources SET source_path=$2,normalized_source_path=$3,source_path_exact=false,
		last_seen_at=now()-interval '1 day' WHERE id=$1`, sourceID, legacyPath, sourcePathKey(legacyPath)); err != nil {
		t.Fatal(err)
	}
	synchronizer.probe = probe
	writeScanFixtureFile(t, dir, rawPath, "changed audio")
	scan(1)
	assertSource(rawPath, sourceID, trackID)

	// An identical copy at the normal-form name must receive its own row.
	writeScanFixtureFile(t, dir, legacyPath, "changed audio")
	scan(2)
	assertSource(rawPath, sourceID, trackID)
	if id, track := assertSource(legacyPath, "", ""); id == sourceID || track == trackID {
		t.Fatalf("distinct filenames share a source or track: %s/%s", id, track)
	}
}

func TestScanPreservesAmbiguousLegacyPathAndRecoversAfterDisambiguation(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	const rawPath = "音乐（现场）.flac"
	const legacyPath = "音乐(现场).flac"
	const original = "original audio"
	writeScanFixtureFile(t, dir, rawPath, original)
	scanner, _ := newScanReconciliationScanner(t, tx, scanReconciliationProbe(nil))
	scan := func(wantFailures int) {
		t.Helper()
		result, err := scanner.Scan(ctx, ScanInput{RootID: rootID, Directory: dir, ScanRunID: uuid.NewString()})
		if err != nil || result.FailedFiles != wantFailures || result.DeletedFiles != 0 {
			t.Fatalf("scan result = %+v, %v", result, err)
		}
	}
	scan(0)
	var sourceID, trackID string
	if err := tx.QueryRow(ctx, `SELECT source.id, mapping.track_id FROM local_music_sources source
		JOIN local_music_source_tracks mapping ON mapping.source_id=source.id WHERE source.root_id=$1`, rootID).Scan(&sourceID, &trackID); err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, `UPDATE local_music_sources SET source_path=$2,normalized_source_path=$2,source_path_exact=false
		WHERE id=$1`, sourceID, legacyPath); err != nil {
		t.Fatal(err)
	}
	writeScanFixtureFile(t, dir, legacyPath, original)
	scan(2)
	var exact bool
	var lastError *string
	var status string
	if err := tx.QueryRow(ctx, `SELECT source_path_exact,last_error,status FROM local_music_sources WHERE id=$1`, sourceID).Scan(&exact, &lastError, &status); err != nil {
		t.Fatal(err)
	}
	if exact || lastError == nil || status != "FAILED" {
		t.Fatalf("ambiguous source exact=%v, error=%v, status=%q", exact, lastError, status)
	}

	writeScanFixtureFile(t, dir, legacyPath, "different audio")
	scan(0)
	var storedPath, storedTrackID string
	if err := tx.QueryRow(ctx, `SELECT source.source_path, source.source_path_exact, mapping.track_id, source.status
		FROM local_music_sources source JOIN local_music_source_tracks mapping ON mapping.source_id=source.id
		WHERE source.id=$1`, sourceID).Scan(&storedPath, &exact, &storedTrackID, &status); err != nil {
		t.Fatal(err)
	}
	if storedPath != rawPath || !exact || storedTrackID != trackID || status != "READY" {
		t.Fatalf("reconciled source %q, exact=%v, track=%q (want %q), status=%q", storedPath, exact, storedTrackID, trackID, status)
	}
	var verifiedCount int
	if err := tx.QueryRow(ctx, `SELECT COUNT(*) FROM local_music_sources WHERE root_id=$1 AND source_path_exact`, rootID).Scan(&verifiedCount); err != nil || verifiedCount != 2 {
		t.Fatalf("verified sources=%d, error=%v", verifiedCount, err)
	}
}

func TestIncrementalScanReconcilesStoredLyrics(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	const content = "[00:01.00]embedded"
	probe := scanReconciliationProbe(&mediafile.MetadataLyrics{
		Content: content, Format: "LRC", Timing: sharedlyrics.TimingLine, Language: "und",
	})
	scanner, synchronizer := newScanReconciliationScanner(t, tx, probe)
	writeScanFixtureFile(t, dir, "song.flac", "original audio")
	const sidecarContent = "[00:01.00]sidecar"
	writeScanFixtureFile(t, dir, "song.lrc", sidecarContent)
	scan := func() {
		t.Helper()
		result, err := scanner.Scan(ctx, ScanInput{RootID: rootID, Directory: dir, ScanRunID: uuid.NewString()})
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
	assertLyric := func(origin, text string) (int, time.Time) {
		t.Helper()
		var gotOrigin, gotText string
		var version int
		var updatedAt time.Time
		err := tx.QueryRow(ctx, `SELECT origin,content,version,updated_at FROM lyrics
			WHERE track_id=$1 AND is_default`, trackID).Scan(&gotOrigin, &gotText, &version, &updatedAt)
		if err != nil || gotOrigin != origin || gotText != text {
			t.Fatalf("default lyric = %q/%q, want %q/%q, err = %v", gotOrigin, gotText, origin, text, err)
		}
		return version, updatedAt
	}
	originalVersion, originalUpdatedAt := assertLyric("EXTERNAL", sidecarContent)
	synchronizer.probe = metadataProbeFailureStub{err: errors.New("unchanged audio must not be re-probed")}
	scan()
	if version, updatedAt := assertLyric("EXTERNAL", sidecarContent); version != originalVersion || !updatedAt.Equal(originalUpdatedAt) {
		t.Fatalf("unchanged sidecar was written again: version %d -> %d, updatedAt %s -> %s", originalVersion, version, originalUpdatedAt, updatedAt)
	}
	if err := os.Remove(filepath.Join(dir, "song.lrc")); err != nil {
		t.Fatal(err)
	}
	scan()
	assertLyric("SCAN", content)

	// Old releases could have deleted the external and embedded projection
	// together. Another incremental scan should recover from raw_tags itself.
	if _, err := tx.Exec(ctx, `DELETE FROM lyrics WHERE track_id=$1`, trackID); err != nil {
		t.Fatal(err)
	}
	scan()
	assertLyric("SCAN", content)

	if _, err := tx.Exec(ctx, `UPDATE lyrics SET origin='MANUAL',content='my lyric' WHERE track_id=$1`, trackID); err != nil {
		t.Fatal(err)
	}
	writeScanFixtureFile(t, dir, "song.lrc", sidecarContent)
	scan()
	assertLyric("MANUAL", "my lyric")
}

func TestScanRecoversSourceAfterFirstProbeFailure(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	writeScanFixtureFile(t, dir, "new.flac", "audio")
	scanner, synchronizer := newScanReconciliationScanner(t, tx, metadataProbeFailureStub{err: errors.New("initial probe failure")})
	input := ScanInput{RootID: rootID, Directory: dir, ScanRunID: uuid.NewString()}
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
	cfg, err := config.NewStore(environment).Load()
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
	rootInput, err := validateRootInput(dir, OSRootProbe{}, RootMutation{
		Name: "Scan reconciliation", Path: dir, Mode: RootModeReadOnly, Enabled: true,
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

func scanReconciliationProbe(embedded *mediafile.MetadataLyrics) metadataProbeStub {
	duration := int64(180_000)
	return metadataProbeStub{durationMS: &duration, metadata: mediafile.MetadataSnapshot{
		Title: "Test track", Credits: []mediafile.MetadataCredit{{Name: "Test artist", Role: mediafile.CreditPrimary}},
		AlbumArtists: []string{"Test artist"}, Genres: []string{}, Lyrics: embedded,
	}}
}

func writeScanFixtureFile(t *testing.T, dir, name, content string) {
	t.Helper()
	if err := os.WriteFile(filepath.Join(dir, name), []byte(content), 0o600); err != nil {
		t.Fatal(err)
	}
}
