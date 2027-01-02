package adminsourcesadapter

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgconn"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/libraryfs"
	metatags "xymusic/server/internal/shared/metadata"
)

func TestScanFileFailureClassifiesErrorsWithoutDisclosingDiagnostics(t *testing.T) {
	const private = "密码 token=secret /mnt/private/real-source.wav"
	unreadable := &os.PathError{Op: "open", Path: private, Err: os.ErrPermission}
	probe := func(code string) error {
		return atFileStage(adminsources.StageProbe, metatags.NewWritebackError(code, private))
	}
	tests := []struct {
		name      string
		discovery bool
		err       error
		stage     adminsources.ScanFileStage
		code      adminsources.ScanFileErrorCode
	}{
		{"cannot walk", true, unreadable, adminsources.StageDiscovery, adminsources.FileAccessDenied},
		{"cannot read", false, unreadable, adminsources.StageRead, adminsources.FileAccessDenied},
		{"moved", false, fmt.Errorf("stat: %w", os.ErrNotExist), adminsources.StageRead, adminsources.FileMissing},
		{"probe unavailable", false, atFileStage(adminsources.StageProbe, exec.ErrNotFound), adminsources.StageProbe, adminsources.FileProbeUnavailable},
		{"probe timeout", false, probe("FFPROBE_TIMEOUT"), adminsources.StageProbe, adminsources.FileProbeTimeout},
		{"probe rejected", false, probe("FFPROBE_FAILED"), adminsources.StageProbe, adminsources.FileProbeFailed},
		{"probe json", false, probe("FFPROBE_INVALID_OUTPUT"), adminsources.StageProbe, adminsources.FileProbeInvalid},
		{"probe size", false, probe("FFPROBE_OUTPUT_TOO_LARGE"), adminsources.StageProbe, adminsources.FileProbeTooLarge},
		{"invalid lyrics", false, atFileStage(adminsources.StageLyrics, errors.New(private)), adminsources.StageLyrics, adminsources.FileLyricsFailed},
		{"artwork", false, atFileStage(adminsources.StageArtwork, unreadable), adminsources.StageArtwork, adminsources.FileArtworkFailed},
		{"path frozen", false, &preservedSourceFailureError{kind: preservedFailureRelocation, cause: errSourcePathFrozen}, adminsources.StageRelocation, adminsources.FilePathFrozen},
		{"catalog", false, &pgconn.PgError{Code: "23505", Detail: private}, adminsources.StageCatalog, adminsources.FileCatalogConflict},
		{"field length", false, &pgconn.PgError{Code: "22001", Detail: private}, adminsources.StageCatalog, adminsources.FileCatalogTooLong},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			file := DiscoveredFile{AudioPath: private, RelativePath: "乐队/现场（上）.flac"}
			if tt.discovery {
				file.ScanError = tt.err
			}
			detail := describeScanFileFailure(file, fmt.Errorf("wrapped: %w", tt.err))
			if detail.Path != file.RelativePath || detail.Code != tt.code || detail.Stage != tt.stage {
				t.Fatalf("wrong file failure: %+v", detail)
			}
			if message := detail.Code.Message(); message == "" || strings.Contains(message, "private") || strings.Contains(message, "secret") {
				t.Fatalf("unsafe failure message: %q", message)
			}
		})
	}
	dir := t.TempDir()
	if _, err := relativeLibraryPath(dir, filepath.Join(filepath.Dir(dir), "outside.flac")); err == nil {
		t.Fatal("absolute or parent path could be exposed as a relative path")
	}
}

type failingReadSynchronizer struct {
	fileSynchronizerStub
}

func (*failingReadSynchronizer) ProcessFile(_ context.Context, _, _ string, file DiscoveredFile, _ time.Time) error {
	return &os.PathError{Op: "read", Path: file.AudioPath, Err: os.ErrPermission}
}

func TestScanFileFailuresSurviveThrottlingAndConcurrency(t *testing.T) {
	const count = 139
	root := t.TempDir()
	for i := 0; i < count; i++ {
		writeScanFixtureFile(t, root, fmt.Sprintf("song-%03d.wav", i), "not audio")
	}
	for _, tc := range []struct {
		name string
		sync FileSynchronizer
	}{
		{"normal", &failingReadSynchronizer{}},
		{"prepared", &preparedFailureSynchronizer{}},
	} {
		t.Run(tc.name, func(t *testing.T) {
			scanner, err := NewFilesystemScannerWithOptions(FilesystemScannerOptions{Synchronizer: tc.sync, Workers: 8, CommitWorkers: 4})
			if err != nil {
				t.Fatal(err)
			}
			store, log := runScanFixtureWorker(t, root, scanner, nil)
			if store.completed.ProcessedFiles != count || store.completed.FailedFiles != count || store.progress.FailedFiles != 128 ||
				store.finalStatus != adminsources.ScanStatusFailed || store.finalError == nil || store.finalError.Code != adminsources.ScanAllFilesFailedCode ||
				len(store.failures) != count || len(log.events) != count {
				t.Fatalf("result=%+v progress=%+v failure/log counts=%d/%d", store.completed, store.progress, len(store.failures), len(log.events))
			}
			if store.progressWrites != 4 {
				t.Fatalf("got %d writes, want initial snapshot, two batches and a tail", store.progressWrites)
			}
			seen := make(map[string]bool)
			for i, item := range store.failures {
				if seen[item.Path] || item.Path == "" || item.Path != log.events[i]["path"] || log.events[i]["scanId"] != testRunID {
					t.Fatalf("duplicate, missing or mismatched diagnosis: %+v %+v", item, log.events[i])
				}
				seen[item.Path] = true
			}
			for i := 0; i < count; i++ {
				if !seen[fmt.Sprintf("song-%03d.wav", i)] {
					t.Fatalf("missing failure %d", i)
				}
			}
			data, err := json.Marshal(log.events)
			if err != nil || strings.Contains(string(data), filepath.Base(root)+`\\`) || strings.Contains(string(data), "prepared metadata failed") {
				t.Fatalf("raw diagnostics leaked to logs: %v", err)
			}
		})
	}
}

func runScanFixtureWorker(t *testing.T, dir string, scanner adminsources.Scanner, writeErr error) (*workerStoreStub, *scanTestLogger) {
	t.Helper()
	attemptID := "00000000-0000-4000-8000-000000000003"
	store := &workerStoreStub{progressErr: writeErr, claim: &adminsources.ClaimedScan{
		Run:  adminsources.ScanRun{ID: testRunID, RootID: testRootID, RootVersion: 1, Status: adminsources.ScanStatusRunning, AttemptID: &attemptID},
		Root: adminsources.Root{ID: testRootID, Path: dir, Version: 1, Enabled: true},
	}}
	log := &scanTestLogger{}
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Clock: fixedScanClock{now: time.Date(2027, 1, 1, 0, 0, 0, 0, time.UTC)}, Store: store, Scanner: scanner,
		RootDirectory: filepath.Dir(dir), RootProbe: libraryfs.Probe{}, WorkerID: "scan-failures", Logger: log,
	})
	if err != nil {
		t.Fatal(err)
	}
	if worked, err := worker.RunNextScan(context.Background()); err != nil || !worked {
		t.Fatalf("worker result: worked=%v err=%v", worked, err)
	}
	return store, log
}

func TestScanFailureFinalizationPreservesPriorFilesAndSeparatesCancellation(t *testing.T) {
	root := t.TempDir()
	for _, tc := range []struct {
		name       string
		err        error
		wantStatus adminsources.ScanStatus
	}{
		{"cancelled", adminsources.ErrScanCancelled, adminsources.ScanStatusCancelled},
		{"finalization", &adminsources.ScanTaskError{Code: adminsources.ScanFlushFailedCode, Cause: errors.New("save failed")}, adminsources.ScanStatusFailed},
	} {
		t.Run(tc.name, func(t *testing.T) {
			scanner := scannerFunc(func(ctx context.Context, input adminsources.ScanInput) (adminsources.ScanResult, error) {
				if err := input.OnProgress(ctx, adminsources.ScanProgress{}, nil); err != nil {
					return adminsources.ScanResult{}, err
				}
				if err := input.OnProgress(ctx, adminsources.ScanProgress{DiscoveredFiles: 3, ProcessedFiles: 1, FailedFiles: 1},
					&adminsources.ScanFileFailure{Path: "disc/one.mp3", Stage: adminsources.StageRead, Code: adminsources.FileMissing}); err != nil {
					return adminsources.ScanResult{}, err
				}
				return adminsources.ScanResult{}, tc.err
			})
			store, log := runScanFixtureWorker(t, root, scanner, nil)
			if store.finalStatus != tc.wantStatus || len(store.failures) != 1 || store.completed.FailedFiles != 1 ||
				store.failures[0].Path != "disc/one.mp3" {
				t.Fatalf("status=%s files=%v progress=%+v", store.finalStatus, store.failures, store.progress)
			}
			if tc.wantStatus == adminsources.ScanStatusCancelled && (store.finalError != nil || len(log.events) != 1) {
				t.Fatalf("cancellation was reported as a failure: %+v", log.events)
			}
			if tc.wantStatus == adminsources.ScanStatusFailed && (store.finalError == nil || store.finalError.Code != adminsources.ScanFlushFailedCode || len(log.events) != 2) {
				t.Fatalf("missing task failure: %+v", log.events)
			}
		})
	}
}

func TestScanTaskErrorsIdentifyTheStageWithoutInventingFileFailures(t *testing.T) {
	dir := t.TempDir()
	scanner, err := NewFilesystemScanner(&fileSynchronizerStub{})
	if err != nil {
		t.Fatal(err)
	}
	for _, tc := range []struct {
		name     string
		dir      string
		writeErr error
		code     string
	}{
		{"missing root", filepath.Join(dir, "not-mounted"), nil, adminsources.ScanRootMissingCode},
		{"progress write", dir, errors.New("write progress: postgres://user:secret@localhost"), adminsources.ScanProgressFailedCode},
	} {
		t.Run(tc.name, func(t *testing.T) {
			store, log := runScanFixtureWorker(t, tc.dir, scanner, tc.writeErr)
			if store.finalStatus != adminsources.ScanStatusFailed || store.finalError == nil || store.finalError.Code != tc.code ||
				len(store.failures) != 0 || len(log.events) != 1 || log.events[0]["code"] != tc.code || log.events[0]["scanId"] != testRunID {
				t.Fatalf("status=%s failure=%+v logs=%+v", store.finalStatus, store.finalError, log.events)
			}
		})
	}
}
