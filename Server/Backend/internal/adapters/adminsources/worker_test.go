package adminsourcesadapter

import (
	"context"
	"errors"
	"path/filepath"
	"testing"
	"time"

	"xymusic/server/internal/config"
	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/clock"
	"xymusic/server/internal/platform/libraryfs"
	"xymusic/server/internal/shared/libraryroot"
)

func TestWorkerInitializesDefaultAndStartupSources(t *testing.T) {
	directory := t.TempDir()
	store := &workerStoreStub{startupIDs: []string{testRootID}}
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		WorkerID: "scan-test", Clock: clock.System{},
		Store: store, Scanner: scannerFunc(func(context.Context, adminsources.ScanInput) (adminsources.ScanResult, error) {
			return adminsources.ScanResult{}, nil
		}),
		RootDirectory: directory, RootProbe: libraryfs.Probe{},
		DefaultRoot: config.LocalLibrary{
			Name: "Local", Directory: directory, Mode: string(libraryroot.ReadOnly), Enabled: true,
			SyncOnStartup: true, IncludePatterns: []string{}, ExcludePatterns: []string{},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := worker.Initialize(context.Background()); err != nil {
		t.Fatal(err)
	}
	if store.initializeCalls != 1 || store.ensureCalls != 1 || store.defaultMutation.Path != directory || store.defaultMutation.Status != libraryroot.StatusUnknown {
		t.Fatalf("initialization=%d ensure=%d mutation=%+v", store.initializeCalls, store.ensureCalls, store.defaultMutation)
	}
	if len(store.enqueued) != 1 || store.enqueued[0].RootID != testRootID || !store.enqueued[0].Deduplicate {
		t.Fatalf("enqueued=%+v", store.enqueued)
	}
}

func TestWorkerInitializeSkipsDismissedDefaultRootEvenWhenDirectoryIsMissing(t *testing.T) {
	rootDirectory := t.TempDir()
	missingDirectory := filepath.Join(rootDirectory, "deleted-music")
	store := &workerStoreStub{
		dismissedPaths: map[string]bool{libraryfs.RootKey(missingDirectory): true},
		startupIDs:     []string{testRootID},
	}
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		WorkerID: "scan-test", Clock: clock.System{},
		Store: store, Scanner: scannerFunc(func(context.Context, adminsources.ScanInput) (adminsources.ScanResult, error) {
			return adminsources.ScanResult{}, nil
		}),
		RootDirectory: rootDirectory, RootProbe: libraryfs.Probe{},
		DefaultRoot: config.LocalLibrary{
			Name: "Local", Directory: "deleted-music", Mode: string(libraryroot.ReadOnly), Enabled: true,
			SyncOnStartup: true, IncludePatterns: []string{}, ExcludePatterns: []string{},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := worker.Initialize(context.Background()); err != nil {
		t.Fatal(err)
	}
	if store.ensureCalls != 0 {
		t.Fatalf("expected dismissed default root not to call EnsureDefaultRoot, got %d", store.ensureCalls)
	}
	if len(store.enqueued) != 1 || store.enqueued[0].RootID != testRootID {
		t.Fatalf("expected remaining startup roots to still enqueue, got %+v", store.enqueued)
	}
}

func TestWorkerInitializeTreatsErrDefaultRootDismissedAsNoOp(t *testing.T) {
	directory := t.TempDir()
	store := &workerStoreStub{ensureErr: adminsources.ErrDefaultRootDismissed}
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		WorkerID: "scan-test", Clock: clock.System{},
		Store: store, Scanner: scannerFunc(func(context.Context, adminsources.ScanInput) (adminsources.ScanResult, error) {
			return adminsources.ScanResult{}, nil
		}),
		RootDirectory: directory, RootProbe: libraryfs.Probe{},
		DefaultRoot: config.LocalLibrary{
			Name: "Local", Directory: directory, Mode: string(libraryroot.ReadOnly), Enabled: true,
			SyncOnStartup: true, IncludePatterns: []string{}, ExcludePatterns: []string{},
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if err := worker.Initialize(context.Background()); err != nil {
		t.Fatalf("expected ErrDefaultRootDismissed to be ignored cleanly, got %v", err)
	}
	if store.ensureCalls != 1 {
		t.Fatalf("expected EnsureDefaultRoot to be attempted once, got %d", store.ensureCalls)
	}
}

func TestWorkerExecutesClaimWithProgressAndFencing(t *testing.T) {
	now := time.Date(2026, 7, 16, 1, 2, 3, 0, time.UTC)
	attemptID := "00000000-0000-4000-8000-000000000003"
	store := &workerStoreStub{claim: &adminsources.ClaimedScan{
		Run:  adminsources.ScanRun{ID: testRunID, RootID: testRootID, RootVersion: 4, Status: adminsources.ScanStatusRunning, AttemptID: &attemptID},
		Root: adminsources.Root{ID: testRootID, Path: t.TempDir(), Version: 4, Enabled: true},
	}}
	scanner := scannerFunc(func(ctx context.Context, input adminsources.ScanInput) (adminsources.ScanResult, error) {
		if input.ScanRunID != testRunID {
			return adminsources.ScanResult{}, errors.New("scan run id was not forwarded")
		}
		cancelled, err := input.IsCancelled(ctx)
		if err != nil || cancelled {
			return adminsources.ScanResult{}, errors.New("unexpected cancellation")
		}
		if err := input.OnProgress(ctx, adminsources.ScanProgress{DiscoveredFiles: 3, ProcessedFiles: 2, FailedFiles: 1}); err != nil {
			return adminsources.ScanResult{}, err
		}
		return adminsources.ScanResult{DiscoveredFiles: 3, ProcessedFiles: 3, FailedFiles: 1, DeletedFiles: 2}, nil
	})
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Store: store, Scanner: scanner, RootDirectory: t.TempDir(), RootProbe: libraryfs.Probe{},
		WorkerID: "worker-test", Lease: time.Second, Heartbeat: 100 * time.Millisecond,
		ProgressWrite: 0, Clock: fixedScanClock{now: now},
		DefaultRoot: config.LocalLibrary{Directory: store.claim.Root.Path, Mode: string(libraryroot.ReadOnly), IncludePatterns: []string{}, ExcludePatterns: []string{}},
	})
	if err != nil {
		t.Fatal(err)
	}
	worked, err := worker.RunNextScan(context.Background())
	if err != nil || !worked {
		t.Fatalf("worked=%v err=%v", worked, err)
	}
	if store.scheduleCalls != 1 || store.progress.ProcessedFiles != 2 || store.completed.ProcessedFiles != 3 {
		t.Fatalf("schedule=%d progress=%+v completed=%+v", store.scheduleCalls, store.progress, store.completed)
	}
	if store.finalStatus != "" {
		t.Fatalf("unexpected final status=%s", store.finalStatus)
	}
}

func TestWorkerFinalizesRequestedCancellation(t *testing.T) {
	attemptID := "00000000-0000-4000-8000-000000000003"
	store := &workerStoreStub{cancelled: true, claim: &adminsources.ClaimedScan{
		Run:  adminsources.ScanRun{ID: testRunID, RootID: testRootID, RootVersion: 1, Status: adminsources.ScanStatusRunning, AttemptID: &attemptID},
		Root: adminsources.Root{ID: testRootID, Path: t.TempDir(), Version: 1, Enabled: true},
	}}
	scanner := scannerFunc(func(ctx context.Context, input adminsources.ScanInput) (adminsources.ScanResult, error) {
		cancelled, err := input.IsCancelled(ctx)
		if err != nil || !cancelled {
			return adminsources.ScanResult{}, errors.New("expected cancellation")
		}
		return adminsources.ScanResult{}, adminsources.ErrScanCancelled
	})
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Clock: clock.System{},
		Store: store, Scanner: scanner, RootDirectory: t.TempDir(), RootProbe: libraryfs.Probe{}, WorkerID: "worker-test",
		Lease: time.Second, Heartbeat: 100 * time.Millisecond,
		DefaultRoot: config.LocalLibrary{Directory: store.claim.Root.Path, Mode: string(libraryroot.ReadOnly), IncludePatterns: []string{}, ExcludePatterns: []string{}},
	})
	if err != nil {
		t.Fatal(err)
	}
	worked, err := worker.RunNextScan(context.Background())
	if err != nil || !worked {
		t.Fatalf("worked=%v err=%v", worked, err)
	}
	if store.finalStatus != adminsources.ScanStatusCancelled || store.finalError != nil {
		t.Fatalf("final status=%s error=%v", store.finalStatus, store.finalError)
	}
}

func TestWorkerStopsScannerWhenHeartbeatFails(t *testing.T) {
	attemptID := "00000000-0000-4000-8000-000000000003"
	store := &workerStoreStub{
		heartbeatErr: errors.New("heartbeat unavailable"),
		claim: &adminsources.ClaimedScan{
			Run:  adminsources.ScanRun{ID: testRunID, RootID: testRootID, RootVersion: 1, Status: adminsources.ScanStatusRunning, AttemptID: &attemptID},
			Root: adminsources.Root{ID: testRootID, Path: t.TempDir(), Version: 1, Enabled: true},
		},
	}
	scanner := scannerFunc(func(ctx context.Context, _ adminsources.ScanInput) (adminsources.ScanResult, error) {
		select {
		case <-ctx.Done():
			return adminsources.ScanResult{}, ctx.Err()
		case <-time.After(250 * time.Millisecond):
			return adminsources.ScanResult{}, nil
		}
	})
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Clock: clock.System{},
		Store: store, Scanner: scanner, RootDirectory: t.TempDir(), RootProbe: libraryfs.Probe{}, WorkerID: "worker-test",
		Lease: time.Second, Heartbeat: 10 * time.Millisecond,
		DefaultRoot: config.LocalLibrary{Directory: store.claim.Root.Path, Mode: string(libraryroot.ReadOnly), IncludePatterns: []string{}, ExcludePatterns: []string{}},
	})
	if err != nil {
		t.Fatal(err)
	}
	worked, err := worker.RunNextScan(context.Background())
	if err != nil || !worked {
		t.Fatalf("worked=%v err=%v", worked, err)
	}
	if store.finalStatus != adminsources.ScanStatusPending {
		t.Fatalf("heartbeat failure final status=%s", store.finalStatus)
	}
}

func TestWorkerStopsScannerWhenScanOwnershipIsLost(t *testing.T) {
	attemptID := "00000000-0000-4000-8000-000000000003"
	controlOwned := false
	store := &workerStoreStub{
		claim: &adminsources.ClaimedScan{
			Run:  adminsources.ScanRun{ID: testRunID, RootID: testRootID, RootVersion: 1, Status: adminsources.ScanStatusRunning, AttemptID: &attemptID},
			Root: adminsources.Root{ID: testRootID, Path: t.TempDir(), Version: 1, Enabled: true},
		},
		scanControlOwned: &controlOwned,
	}
	scanner := scannerFunc(func(ctx context.Context, input adminsources.ScanInput) (adminsources.ScanResult, error) {
		cancelled, err := input.IsCancelled(ctx)
		if err != nil || !cancelled {
			return adminsources.ScanResult{}, errors.New("expected ownership loss to cancel the scan")
		}
		return adminsources.ScanResult{}, adminsources.ErrScanCancelled
	})
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Clock: clock.System{},
		Store: store, Scanner: scanner, RootDirectory: t.TempDir(), RootProbe: libraryfs.Probe{}, WorkerID: "worker-test",
		Lease: time.Second, Heartbeat: 100 * time.Millisecond,
		DefaultRoot: config.LocalLibrary{Directory: store.claim.Root.Path, Mode: string(libraryroot.ReadOnly), IncludePatterns: []string{}, ExcludePatterns: []string{}},
	})
	if err != nil {
		t.Fatal(err)
	}
	worked, err := worker.RunNextScan(context.Background())
	if err != nil || !worked {
		t.Fatalf("worked=%v err=%v", worked, err)
	}
	if store.finalStatus != adminsources.ScanStatusPending || store.finalError != nil {
		t.Fatalf("final status=%s error=%v", store.finalStatus, store.finalError)
	}
}

type scannerFunc func(context.Context, adminsources.ScanInput) (adminsources.ScanResult, error)

func (function scannerFunc) Scan(ctx context.Context, input adminsources.ScanInput) (adminsources.ScanResult, error) {
	return function(ctx, input)
}

type workerStoreStub struct {
	initializeCalls  int
	ensureCalls      int
	scheduleCalls    int
	defaultMutation  libraryroot.Spec
	dismissedPaths   map[string]bool
	ensureErr        error
	startupIDs       []string
	enqueued         []adminsources.EnqueueScanCommand
	claim            *adminsources.ClaimedScan
	cancelled        bool
	owned            bool
	scanControlOwned *bool
	progress         adminsources.ScanProgress
	completed        adminsources.ScanResult
	finalStatus      adminsources.ScanStatus
	finalError       *adminsources.ScanFailure
	heartbeatErr     error
}

func (stub *workerStoreStub) InitializeScans(context.Context, time.Time) error {
	stub.initializeCalls++
	return nil
}

func (stub *workerStoreStub) IsDefaultRootDismissed(_ context.Context, normalizedPath string) (bool, error) {
	return stub.dismissedPaths[normalizedPath], nil
}

func (stub *workerStoreStub) EnsureDefaultRoot(_ context.Context, mutation libraryroot.Spec) (adminsources.Root, error) {
	stub.ensureCalls++
	stub.defaultMutation = mutation
	if stub.ensureErr != nil {
		return adminsources.Root{}, stub.ensureErr
	}
	return adminsources.Root{ID: testRootID}, nil
}

func (stub *workerStoreStub) StartupRootIDs(context.Context) ([]string, error) {
	return append([]string(nil), stub.startupIDs...), nil
}

func (stub *workerStoreStub) EnqueueScan(_ context.Context, command adminsources.EnqueueScanCommand) (adminsources.ScanRun, error) {
	stub.enqueued = append(stub.enqueued, command)
	return adminsources.ScanRun{ID: testRunID, RootID: command.RootID}, nil
}

func (stub *workerStoreStub) EnqueueScheduledScans(context.Context, time.Time) error {
	stub.scheduleCalls++
	return nil
}

func (stub *workerStoreStub) ClaimNextScan(context.Context, string, time.Time, time.Duration) (*adminsources.ClaimedScan, error) {
	claim := stub.claim
	stub.claim = nil
	if claim != nil {
		stub.owned = true
	}
	return claim, nil
}

func (stub *workerStoreStub) HeartbeatScan(context.Context, string, string, string, time.Time, time.Duration) (bool, error) {
	if stub.heartbeatErr != nil {
		return false, stub.heartbeatErr
	}
	return stub.owned, nil
}

func (stub *workerStoreStub) ScanControl(context.Context, string, string, string) (bool, bool, error) {
	owned := stub.owned
	if stub.scanControlOwned != nil {
		owned = *stub.scanControlOwned
	}
	return stub.cancelled, owned, nil
}

func (stub *workerStoreStub) UpdateScanProgress(_ context.Context, _, _, _ string, progress adminsources.ScanProgress, _ time.Time) (bool, error) {
	stub.progress = progress
	return stub.owned, nil
}

func (stub *workerStoreStub) CompleteScan(_ context.Context, _ adminsources.ClaimedScan, _, _ string, result adminsources.ScanResult, _ time.Time) (bool, error) {
	stub.completed = result
	return stub.owned, nil
}

func (stub *workerStoreStub) FinalizeScanFailure(_ context.Context, _ adminsources.ClaimedScan, _, _ string, status adminsources.ScanStatus, failure *adminsources.ScanFailure, _ time.Time) (bool, error) {
	stub.finalStatus, stub.finalError = status, failure
	return stub.owned, nil
}

type fixedScanClock struct {
	clock.System
	now time.Time
}

func (c fixedScanClock) Now() time.Time { return c.now }
