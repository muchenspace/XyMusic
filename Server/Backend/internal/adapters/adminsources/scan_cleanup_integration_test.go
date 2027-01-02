package adminsourcesadapter

import (
	"context"
	"errors"
	"os"
	"testing"
	"time"

	"github.com/google/uuid"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/clock"
	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/platform/libraryfs"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/libraryroot"
	"xymusic/server/internal/testsupport"
)

func TestEmptyScanRequiresCurrentConfirmationAndValidLease(t *testing.T) {
	environment := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environment == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run scan cleanup against PostgreSQL")
	}
	testsupport.RequireWriteIntegration(t)
	cfg, err := configstore.NewStore(environment).Load()
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	tx, err := pool.Pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer tx.Rollback(context.WithoutCancel(ctx))

	directory := t.TempDir()
	repository := &Repository{database: tx}
	mutation, err := libraryroot.Validate(directory, libraryfs.Probe{}, libraryroot.Spec{
		Name: "Cleanup " + uuid.NewString(), Path: directory, Mode: libraryroot.ReadOnly,
		Enabled: true, IncludePatterns: []string{}, ExcludePatterns: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	root, err := repository.CreateRoot(ctx, mutation)
	if err != nil {
		t.Fatal(err)
	}
	var actorID, trackID, sourceID string
	if err := tx.QueryRow(ctx, `SELECT id::text FROM users WHERE role = 'ADMIN' LIMIT 1`).Scan(&actorID); err != nil {
		t.Fatal(err)
	}
	if err := tx.QueryRow(ctx, `INSERT INTO tracks(title, normalized_title, duration_ms, status, published_at)
		VALUES ('Cleanup fixture', 'cleanup fixture', 1000, 'READY', now()) RETURNING id`).Scan(&trackID); err != nil {
		t.Fatal(err)
	}
	if err := tx.QueryRow(ctx, `INSERT INTO local_music_sources
		(root_id, source_path, normalized_source_path, checksum_sha256, size_bytes, modified_at, status, last_seen_at)
		VALUES ($1, 'missing.flac', 'missing.flac', '', 1, now(), 'READY', now() - interval '1 hour') RETURNING id`, root.Root.ID).Scan(&sourceID); err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, `INSERT INTO local_music_source_tracks(source_id, track_id) VALUES ($1, $2)`, sourceID, trackID); err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, `INSERT INTO favorite_tracks(user_id, track_id) VALUES ($1, $2)`, actorID, trackID); err != nil {
		t.Fatal(err)
	}
	assertCatalog := func(want bool) {
		t.Helper()
		var source, track, favorite bool
		if err := tx.QueryRow(ctx, `SELECT EXISTS (SELECT 1 FROM local_music_sources WHERE id = $1),
			EXISTS (SELECT 1 FROM tracks WHERE id = $2),
			EXISTS (SELECT 1 FROM favorite_tracks WHERE track_id = $2 AND user_id = $3)`, sourceID, trackID, actorID).Scan(&source, &track, &favorite); err != nil {
			t.Fatal(err)
		}
		if source != want || track != want || favorite != want {
			t.Fatalf("expected catalog existence %v, got source=%v track=%v favorite=%v", want, source, track, favorite)
		}
	}

	synchronizer := &ProductionSynchronizer{database: tx, now: time.Now}
	scanner, err := NewFilesystemScanner(synchronizer)
	if err != nil {
		t.Fatal(err)
	}
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Logger: &scanTestLogger{},
		Clock:  clock.System{}, Store: repository, Scanner: scanner,
		RootDirectory: directory, RootProbe: libraryfs.Probe{}, WorkerID: "cleanup-test"})
	if err != nil {
		t.Fatal(err)
	}
	first, err := repository.EnqueueScan(ctx, adminsources.EnqueueScanCommand{RootID: root.Root.ID, ActorID: &actorID})
	if err != nil {
		t.Fatal(err)
	}
	if worked, err := worker.RunNextScan(ctx); err != nil || !worked {
		t.Fatalf("empty scan worked=%v err=%v", worked, err)
	}
	failed, err := repository.FindRun(ctx, root.Root.ID, first.ID)
	if err != nil || failed.Status != adminsources.ScanStatusFailed || failed.LastErrorCode == nil || *failed.LastErrorCode != adminsources.ScanEmptyCleanupRequiredCode {
		t.Fatalf("expected protected empty scan, got %+v, err=%v", failed, err)
	}
	assertCatalog(true)

	command := adminsources.EnqueueScanCommand{RootID: root.Root.ID, ActorID: &actorID, ConfirmEmptyCleanupRunID: uuid.NewString()}
	if _, err := repository.EnqueueScan(ctx, command); !apperror.IsCode(err, apperror.CodeResourceConflict) {
		t.Fatalf("expected stale confirmation conflict, got %v", err)
	}
	command.ConfirmEmptyCleanupRunID = first.ID
	confirmed, err := repository.EnqueueScan(ctx, command)
	if err != nil || !confirmed.ConfirmEmptyCleanup {
		t.Fatalf("expected confirmed rescan, got %+v, err=%v", confirmed, err)
	}
	if _, err := repository.EnqueueScan(ctx, command); !apperror.IsCode(err, apperror.CodeResourceConflict) {
		t.Fatalf("expected consumed confirmation conflict, got %v", err)
	}

	now := time.Now().UTC()
	claim, err := repository.ClaimNextScan(ctx, "cleanup-test", now, time.Minute)
	if err != nil || claim == nil || claim.Run.ID != confirmed.ID || claim.Run.AttemptID == nil {
		t.Fatalf("confirmed claim=%+v err=%v", claim, err)
	}
	selection := MissingSourceCleanup{RootID: root.Root.ID, SeenCutoff: now, ConfirmEmptyCleanup: true,
		Lease: &adminsources.ScanLease{RunID: confirmed.ID, AttemptID: uuid.NewString(), WorkerID: "cleanup-test", RootVersion: confirmed.RootVersion}}
	if _, err := synchronizer.DeleteMissing(ctx, selection); !errors.Is(err, adminsources.ErrScanLeaseLost) {
		t.Fatalf("stale attempt could clean the catalog, err=%v", err)
	}
	assertCatalog(true)
	selection.Lease.AttemptID = *claim.Run.AttemptID
	checks := 0
	selection.VerifyRoot = func() error {
		checks++
		if checks == 2 {
			return adminsources.ErrScanRootUnavailable
		}
		return nil
	}
	if _, err := synchronizer.DeleteMissing(ctx, selection); !errors.Is(err, adminsources.ErrScanRootUnavailable) {
		t.Fatalf("changed root could clean the catalog, err=%v", err)
	}
	assertCatalog(true)

	result, err := scanner.Scan(ctx, adminsources.ScanInput{Directory: directory, RootID: root.Root.ID, ScanRunID: confirmed.ID,
		ConfirmEmptyCleanup: true, Lease: selection.Lease})
	if err != nil || result.DiscoveredFiles != 0 || result.DeletedFiles != 1 {
		t.Fatalf("confirmed cleanup result=%+v err=%v", result, err)
	}
	assertCatalog(false)
}
