package adminsourcesadapter

import (
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgconn"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/clock"
	"xymusic/server/internal/platform/libraryfs"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identitycontract"
	"xymusic/server/internal/shared/pagination"
	"xymusic/server/internal/transport/adminsources"
	"xymusic/server/internal/transport/sse"
)

func failureTestService(t *testing.T, repo *Repository, dir string) *adminsources.Service {
	t.Helper()
	service, err := adminsources.NewServiceWithOptions(adminsources.ServiceDependencies{
		Store: repo, RootDirectory: dir, DirectoryBrowser: OSDirectoryBrowser{}, RootProbe: libraryfs.Probe{},
	}, pagination.NewCursorCodec(uuid.NewString()))
	if err != nil {
		t.Fatal(err)
	}
	return service
}

func TestScanFailureHistoryWithRealAudioAndRescan(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is required for the real scan fixture")
	}
	ffmpeg, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg is required to generate audio")
	}
	probe, err := NewFFprobeMetadataProbe(ffprobe, nil)
	if err != nil {
		t.Fatal(err)
	}
	scanner, _ := newScanReconciliationScanner(t, tx, probe)
	repo := &Repository{database: tx}
	log := &scanTestLogger{}
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Store: repo, Scanner: scanner, RootDirectory: dir, RootProbe: libraryfs.Probe{}, WorkerID: "diagnostic-test",
		Clock: clock.System{}, ProgressWrite: time.Minute, Logger: log,
	})
	if err != nil {
		t.Fatal(err)
	}
	createAudio := func(name string) {
		t.Helper()
		cmd := exec.CommandContext(ctx, ffmpeg, "-nostdin", "-v", "error", "-y", "-f", "lavfi",
			"-i", "sine=frequency=440:duration=0.25", "-c:a", "pcm_s16le", filepath.Join(dir, name))
		if output, err := cmd.CombinedOutput(); err != nil {
			t.Fatalf("create audio: %s %v", output, err)
		}
	}
	createAudio("正常.wav")
	const broken = "专辑/同名.wav"
	const other = "另一张专辑/同名.wav"
	for _, path := range []string{broken, other} {
		if err := os.Mkdir(filepath.Dir(filepath.Join(dir, path)), 0700); err != nil {
			t.Fatal(err)
		}
		writeScanFixtureFile(t, dir, path, "not a WAV file")
	}
	scan := func() adminsources.ScanRun {
		t.Helper()
		run, err := repo.EnqueueScan(ctx, adminsources.EnqueueScanCommand{RootID: rootID})
		if err != nil {
			t.Fatal(err)
		}
		if worked, err := worker.RunNextScan(ctx); !worked || err != nil {
			t.Fatalf("worker result: worked=%v err=%v", worked, err)
		}
		final, err := repo.FindRun(ctx, rootID, run.ID)
		if err != nil || final.Status != adminsources.ScanStatusCompleted || final.ProcessedFiles != 3 {
			t.Fatalf("unexpected completed scan: %+v %v", final, err)
		}
		return final
	}
	first := scan()
	if first.FailedFiles != 2 || first.LastErrorCode == nil || *first.LastErrorCode != adminsources.ScanPartialFailureCode || len(log.events) != 2 {
		t.Fatalf("expected two file failures, scan=%+v log=%v", first, log.events)
	}
	for _, event := range log.events {
		if event["scanId"] != first.ID || event["stage"] != adminsources.StageProbe ||
			event["code"] != adminsources.FileInvalidAudio || (event["path"] != broken && event["path"] != other) {
			t.Fatalf("wrong file failure in worker log: %+v", event)
		}
	}
	service := failureTestService(t, repo, dir)
	current, err := service.ListFiles(ctx, rootID, adminsources.FileQuery{Status: adminsources.SourceFileFailed})
	if err != nil || current.Total != 2 || len(current.Items) != 2 {
		t.Fatalf("current failures: %+v %v", current, err)
	}
	for _, item := range current.Items {
		if item.LastError == nil || !strings.Contains(*item.LastError, "FFprobe") || strings.Contains(*item.LastError, dir) {
			t.Fatalf("current file diagnostics for %s: %v", item.Path, item.LastError)
		}
	}
	createAudio(broken)
	createAudio(other)
	second := scan()
	if second.FailedFiles != 0 || second.LastErrorCode != nil || second.LastError != nil {
		t.Fatalf("rescan failed: %+v", second)
	}
	current, err = service.ListFiles(ctx, rootID, adminsources.FileQuery{Status: adminsources.SourceFileFailed})
	if err != nil || current.Total != 0 {
		t.Fatalf("current failures survived repair: %+v %v", current, err)
	}

	// Exercise the same administrator routes used by the UI. Old failures
	// remain available after both current source rows have recovered.
	gin.SetMode(gin.TestMode)
	events := sse.MustNew(sse.Options{})
	defer events.Close()
	identity := &sourceIdentityStub{actor: identitycontract.AuthenticatedActor{UserID: testRootID, Role: identitycontract.RoleAdmin}}
	routes, err := adminsourceshttp.NewRoutes(service, identity, &sourceIdempotencyStub{}, events)
	if err != nil {
		t.Fatal(err)
	}
	engine := gin.New()
	routes.Register(engine)
	read := func(runID, query string, want int) adminsources.ScanFileFailurePageDTO {
		t.Helper()
		request := httptest.NewRequest(http.MethodGet, "/api/v1/admin/sources/"+rootID+"/scans/"+runID+"/failures?"+query, nil)
		request.Header.Set("Authorization", "Bearer test-admin")
		response := httptest.NewRecorder()
		engine.ServeHTTP(response, request)
		if response.Code != want {
			t.Fatalf("failure route HTTP %d, want %d: %s", response.Code, want, response.Body)
		}
		var page adminsources.ScanFileFailurePageDTO
		if want == http.StatusOK {
			if err := json.Unmarshal(response.Body.Bytes(), &page); err != nil {
				t.Fatal(err)
			}
		}
		return page
	}
	page := read(first.ID, "pageSize=1", http.StatusOK)
	if page.Total != 2 || page.TotalPages != 2 || len(page.Items) != 1 || page.NextCursor == nil {
		t.Fatalf("history page 1: %+v", page)
	}
	query := "page=2&pageSize=1&cursor=" + url.QueryEscape(*page.NextCursor)
	next := read(first.ID, query, http.StatusOK)
	if len(next.Items) != 1 || next.NextCursor != nil || next.Items[0].Path == page.Items[0].Path {
		t.Fatalf("history page 2: %+v", next)
	}
	for _, item := range []adminsources.ScanFileFailureDTO{page.Items[0], next.Items[0]} {
		if (item.Path != broken && item.Path != other) || item.Stage != adminsources.StageProbe ||
			item.Code != adminsources.FileInvalidAudio || item.Message != item.Code.Message() {
			t.Fatalf("unexpected historical item: %+v", item)
		}
	}
	read(second.ID, query, http.StatusBadRequest)
	read(first.ID, "page=2", http.StatusBadRequest)
	read(uuid.NewString(), "page=1", http.StatusNotFound)
	identity.actor.Role = identitycontract.RoleUser
	read(first.ID, "page=1", http.StatusForbidden)
	identity.actor.Role = identitycontract.RoleAdmin
	if clean := read(second.ID, "page=1", http.StatusOK); clean.Total != 0 || len(clean.Items) > 0 {
		t.Fatalf("cross-run failure leak: %+v", clean)
	}
	if _, err := service.ListScanFailures(ctx, uuid.NewString(), first.ID, adminsources.PageQuery{}); !apperror.IsCode(err, apperror.CodeResourceNotFound) {
		t.Fatalf("wrong root read scan failures: %v", err)
	}
}

func TestScanImportsWordLyricsDespiteLineTagsWithoutFileFailures(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	ffmpeg, err := exec.LookPath("ffmpeg")
	if err != nil {
		t.Skip("ffmpeg is required for the FLAC fixture")
	}
	ffprobe, err := exec.LookPath("ffprobe")
	if err != nil {
		t.Skip("ffprobe is required for the FLAC fixture")
	}
	const content = "[00:00.00]<00:00.00>甲<00:00.20>乙\n[00:00.40]<00:00.40>丙"
	path := filepath.Join(dir, "内嵌歌词.flac")
	cmd := exec.CommandContext(ctx, ffmpeg, "-nostdin", "-v", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=0.6",
		"-c:a", "flac", "-metadata", "title=样例", "-metadata", "lyrics_format=LRC", "-metadata", "lyrics_timing=LINE",
		"-metadata", "lyrics-timing=LINE", "-metadata", "syncedlyrics="+content, "-metadata", "lyrics="+content, path)
	if out, err := cmd.CombinedOutput(); err != nil {
		t.Fatalf("FLAC fixture: %v %s", err, out)
	}
	before, err := fileSHA256(path)
	if err != nil {
		t.Fatal(err)
	}
	probe, err := NewFFprobeMetadataProbe(ffprobe, nil)
	if err != nil {
		t.Fatal(err)
	}
	scanner, _ := newScanReconciliationScanner(t, tx, probe)
	repo := &Repository{database: tx}
	log := &scanTestLogger{}
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Store: repo, Scanner: scanner, Logger: log, RootDirectory: dir, RootProbe: libraryfs.Probe{}, Clock: clock.System{}, WorkerID: "word-lyrics",
	})
	if err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 2; i++ {
		run, err := repo.EnqueueScan(ctx, adminsources.EnqueueScanCommand{RootID: rootID})
		if err != nil {
			t.Fatal(err)
		}
		if worked, err := worker.RunNextScan(ctx); err != nil || !worked {
			t.Fatalf("worked=%v err=%v", worked, err)
		}
		ended, err := repo.FindRun(ctx, rootID, run.ID)
		if err != nil || ended.Status != adminsources.ScanStatusCompleted || ended.ProcessedFiles != 1 || ended.FailedFiles != 0 ||
			ended.LastError != nil || ended.LastErrorCode != nil || len(log.events) > 0 {
			t.Fatalf("run=%+v events=%v err=%v", ended, log.events, err)
		}
		var ready bool
		if err := tx.QueryRow(ctx, `SELECT s.status='READY' AND s.last_error IS NULL AND t.status='READY' AND t.duration_ms>0
			AND m.raw_tags->'lyrics'->>'timing'='WORD' AND l.timing='WORD' AND l.content=$2 AND l.is_default
			FROM local_music_sources s JOIN track_metadata m ON m.source_id=s.id JOIN tracks t ON t.id=m.track_id
			JOIN lyrics l ON l.track_id=t.id WHERE s.root_id=$1`, rootID, content).Scan(&ready); err != nil || !ready {
			t.Fatalf("word lyric not available: %v", err)
		}
	}
	if after, err := fileSHA256(path); err != nil || after != before {
		t.Fatalf("scan changed FLAC: %v", err)
	}
}

func TestWorkerReportsAllFailedAndMissingDirectorySeparately(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	repo := &Repository{database: tx}
	service := failureTestService(t, repo, dir)
	const name = "未发布的曲目.flac"
	writeScanFixtureFile(t, dir, name, "test input")
	probe := metadataProbeFailureStub{err: &os.PathError{Op: "exec", Path: "/private/ffprobe", Err: os.ErrNotExist}}
	scanner, _ := newScanReconciliationScanner(t, tx, probe)
	log := &scanTestLogger{}
	worker, err := adminsources.NewWorker(adminsources.WorkerOptions{
		Store: repo, Scanner: scanner, RootDirectory: filepath.Dir(dir), RootProbe: libraryfs.Probe{},
		WorkerID: "diagnostic-test", Clock: clock.System{}, Logger: log,
	})
	if err != nil {
		t.Fatal(err)
	}
	scan := func(wantCode string, failed int) adminsources.ScanRunDTO {
		t.Helper()
		run, err := repo.EnqueueScan(ctx, adminsources.EnqueueScanCommand{RootID: rootID})
		if err != nil {
			t.Fatal(err)
		}
		if worked, err := worker.RunNextScan(ctx); !worked || err != nil {
			t.Fatalf("worker result: worked=%v err=%v", worked, err)
		}
		got, err := service.ScanRun(ctx, rootID, run.ID)
		if err != nil || got.Status != adminsources.ScanStatusFailed || got.LastErrorCode == nil ||
			*got.LastErrorCode != wantCode || got.LastError == nil || got.FailedFiles != failed ||
			strings.Contains(*got.LastError, dir) || strings.Contains(*got.LastError, "/private") {
			t.Fatalf("unexpected failed scan: %+v err=%v", got, err)
		}
		root, err := service.Root(ctx, rootID)
		if err != nil || root.Status != "ERROR" || root.LastError == nil || *root.LastError != *got.LastError {
			t.Fatalf("root status inconsistent with its latest run: %+v %v", root, err)
		}
		return got
	}
	allFailed := scan(adminsources.ScanAllFilesFailedCode, 1)
	files, err := service.ListScanFailures(ctx, rootID, allFailed.ID, adminsources.PageQuery{})
	if err != nil || len(files.Items) != 1 || files.Items[0].Code != adminsources.FileProbeUnavailable ||
		files.Items[0].Path != name || files.Items[0].Stage != adminsources.StageProbe {
		t.Fatalf("missing FFprobe attributed to the wrong file or cause: %+v %v", files, err)
	}
	if err := os.Remove(filepath.Join(dir, name)); err != nil {
		t.Fatal(err)
	}
	if err := os.Remove(dir); err != nil {
		t.Fatal(err)
	}
	missing := scan(adminsources.ScanRootMissingCode, 0)
	files, err = service.ListScanFailures(ctx, rootID, missing.ID, adminsources.PageQuery{})
	if err != nil || len(files.Items) != 0 || !strings.Contains(*missing.LastError, "目录不存在") {
		t.Fatalf("missing root created a file error: %+v %v", files, err)
	}
}

func TestFailureProgressIsAtomicAndFencedByAttempt(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	repo := &Repository{database: tx}
	service := failureTestService(t, repo, dir)
	run, err := repo.EnqueueScan(ctx, adminsources.EnqueueScanCommand{RootID: rootID})
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC()
	claim := func(worker string, when time.Time) adminsources.ScanLease {
		t.Helper()
		item, err := repo.ClaimNextScan(ctx, worker, when, time.Minute)
		if err != nil || item == nil || item.Run.ID != run.ID || item.Run.AttemptID == nil {
			t.Fatalf("claim=%+v, err=%v", item, err)
		}
		return adminsources.ScanLease{RunID: run.ID, WorkerID: worker, AttemptID: *item.Run.AttemptID}
	}
	old := claim("first", now)
	progress := adminsources.ScanProgress{DiscoveredFiles: 4, ProcessedFiles: 2, FailedFiles: 2}
	files := []adminsources.ScanFileFailure{
		{Path: "disc/a.mp3", Stage: adminsources.StageRead, Code: adminsources.FileAccessDenied},
		{Path: "disc/b.mp3", Stage: adminsources.StageLyrics, Code: adminsources.FileLyricsFailed},
	}
	if ok, err := repo.SaveScanUpdate(ctx, old, adminsources.ScanUpdate{Status: adminsources.ScanStatusRunning, Progress: progress, FileFailures: files}, now); err != nil || !ok {
		t.Fatalf("initial batch owned=%v err=%v", ok, err)
	}
	page, err := service.ListScanFailures(ctx, rootID, run.ID, adminsources.PageQuery{PageSize: 1})
	if err != nil || page.NextCursor == nil || page.Total != 2 || len(page.Items) != 1 || page.Items[0].Path != files[0].Path {
		t.Fatalf("initial batch page=%+v err=%v", page, err)
	}
	tail := adminsources.ScanFileFailure{Path: "later.wav", Stage: adminsources.StageProbe, Code: adminsources.FileProbeTimeout}
	later := adminsources.ScanProgress{DiscoveredFiles: 4, ProcessedFiles: 4, FailedFiles: 3}
	if ok, err := repo.SaveScanUpdate(ctx, old, adminsources.ScanUpdate{Status: adminsources.ScanStatusRunning, Progress: later, FileFailures: []adminsources.ScanFileFailure{tail}}, now.Add(time.Second)); err != nil || !ok {
		t.Fatalf("append after the first page: owned=%v err=%v", ok, err)
	}
	next, err := service.ListScanFailures(ctx, rootID, run.ID, adminsources.PageQuery{Page: 2, PageSize: 2, Cursor: *page.NextCursor})
	if err != nil || next.Total != 3 || len(next.Items) != 2 || next.Items[0].Path != files[1].Path || next.Items[1].Path != tail.Path || next.NextCursor != nil {
		t.Fatalf("live cursor skipped or repeated items: %+v %v", next, err)
	}
	current := claim("second", now.Add(2*time.Minute))
	if ok, err := repo.SaveScanUpdate(ctx, old, adminsources.ScanUpdate{Status: adminsources.ScanStatusRunning, Progress: progress, FileFailures: files}, now); err != nil || ok {
		t.Fatalf("expired attempt wrote failures: owned=%v err=%v", ok, err)
	}
	if _, err := service.ListScanFailures(ctx, rootID, run.ID, adminsources.PageQuery{Cursor: *page.NextCursor}); err == nil {
		t.Fatal("cursor from previous attempt was accepted")
	}
	invalid := append([]adminsources.ScanFileFailure(nil), files...)
	invalid[1].Path = ""
	badCompletion := adminsources.ScanResult{DiscoveredFiles: 4, ProcessedFiles: 4, FailedFiles: 2}.Outcome(invalid)
	var constraint *pgconn.PgError
	if _, err := repo.SaveScanUpdate(ctx, current, badCompletion, now); !errors.As(err, &constraint) || constraint.Code != "23514" {
		t.Fatalf("expected the empty path to violate the failure table constraint, got %v", err)
	}
	claimed, err := repo.FindRun(ctx, rootID, run.ID)
	if err != nil || claimed.Status != adminsources.ScanStatusRunning || claimed.LockedBy == nil ||
		*claimed.LockedBy != current.WorkerID || claimed.FailedFiles != 0 || claimed.ProcessedFiles != 0 {
		t.Fatalf("invalid batch changed the published counters: %+v, err=%v", claimed, err)
	}
	var partial int
	if err := tx.QueryRow(ctx, "SELECT count(*) FROM library_scan_file_failures WHERE run_id=$1 AND attempt_id=$2", run.ID, current.AttemptID).Scan(&partial); err != nil || partial != 0 {
		t.Fatalf("invalid batch partially committed files: %d %v", partial, err)
	}
	root, err := repo.FindRoot(ctx, rootID)
	if err != nil || root.Status != "SCANNING" {
		t.Fatalf("aborted update settled the root: %+v %v", root, err)
	}
	files[0].Path = "current.mp3"
	if ok, err := repo.SaveScanUpdate(ctx, current, adminsources.ScanUpdate{Status: adminsources.ScanStatusRunning, Progress: progress, FileFailures: files}, now); err != nil || !ok {
		t.Fatalf("reclaimed batch owned=%v err=%v", ok, err)
	}
	reclaimed, err := service.ListScanFailures(ctx, rootID, run.ID, adminsources.PageQuery{})
	if err != nil || len(reclaimed.Items) != 2 || reclaimed.Items[0].Path != files[0].Path {
		t.Fatalf("wrong attempt returned: %+v %v", reclaimed, err)
	}
	if ok, err := repo.SaveScanUpdate(ctx, current, adminsources.ScanUpdate{Status: adminsources.ScanStatusRunning, Progress: progress, FileFailures: files}, now); err != nil || ok {
		t.Fatalf("replayed failure batch was accepted: %v %v", ok, err)
	}
	unrecorded := adminsources.ScanResult{DiscoveredFiles: 4, ProcessedFiles: 4, FailedFiles: 3}.Outcome(nil)
	if ok, err := repo.SaveScanUpdate(ctx, current, unrecorded, now); err != nil || ok {
		t.Fatalf("published a failure count without a corresponding file: %v %v", ok, err)
	}
	if _, err := tx.Exec(ctx, "DELETE FROM library_scan_runs WHERE id=$1", run.ID); err != nil {
		t.Fatal(err)
	}
	var count int
	if err := tx.QueryRow(ctx, "SELECT count(*) FROM library_scan_file_failures WHERE run_id=$1", run.ID).Scan(&count); err != nil || count != 0 {
		t.Fatalf("retention left %d orphan failures: %v", count, err)
	}
}

func TestScanWithOnlyHistoricalCountsNeverReturnsCurrentFiles(t *testing.T) {
	ctx, tx, dir, rootID := newScanReconciliationFixture(t)
	repo := &Repository{database: tx}
	service := failureTestService(t, repo, dir)
	var runID string
	if err := tx.QueryRow(ctx, `INSERT INTO library_scan_runs(root_id,status,attempt_id,discovered_files,processed_files,failed_files)
		VALUES($1,'COMPLETED',gen_random_uuid(),1,1,1) RETURNING id`, rootID).Scan(&runID); err != nil {
		t.Fatal(err)
	}
	if _, err := tx.Exec(ctx, `INSERT INTO local_music_sources(root_id,source_path,normalized_source_path,checksum_sha256,size_bytes,modified_at,status,last_error)
		VALUES($1,'different.wav','different.wav','',1,now(),'FAILED','无法读取此文件')`, rootID); err != nil {
		t.Fatal(err)
	}
	page, err := service.ListScanFailures(ctx, rootID, runID, adminsources.PageQuery{})
	if err != nil || page.Items == nil || page.Total != 0 || len(page.Items) != 0 || page.NextCursor != nil {
		t.Fatalf("incorrectly attributed a current failure to a historical run: %+v %v", page, err)
	}
	current, err := service.ListFiles(ctx, rootID, adminsources.FileQuery{Status: adminsources.SourceFileFailed})
	if err != nil || len(current.Items) != 1 || current.Items[0].Path != "different.wav" {
		t.Fatalf("missing current file: %+v %v", current, err)
	}
}
