package adminsourcesadapter

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"runtime"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"golang.org/x/text/unicode/norm"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/libraryfs"
	"xymusic/server/internal/shared/libraryroot"
)

var supportedAudioExtensions = map[string]struct{}{
	".aac": {}, ".aif": {}, ".aiff": {}, ".ape": {}, ".caf": {}, ".flac": {},
	".m4a": {}, ".mka": {}, ".mp3": {}, ".mp4": {}, ".ogg": {}, ".opus": {},
	".wav": {}, ".webm": {}, ".wma": {},
}

const (
	defaultScanFinalizeTimeout = 5 * time.Minute
	// A short fill window lets fast preparation workers form useful database
	// batches without adding noticeable latency to a small scan.
	scanCommitBatchWait = 2 * time.Millisecond
)

type DiscoveredFile struct {
	AudioPath    string
	RelativePath string
	FileInfo     os.FileInfo
	ScanError    error
}

type FileSynchronizer interface {
	ProcessFile(context.Context, string, string, DiscoveredFile, time.Time) error
	DeleteMissing(context.Context, MissingSourceCleanup) (int, error)
}

// MissingSourceCleanup describes the completed discovery. VerifyRoot is an
// additional filesystem check the synchronizer can run before committing.
type MissingSourceCleanup struct {
	RootID              string
	Lease               *adminsources.ScanLease
	SeenCutoff          time.Time
	DiscoveredFiles     int
	ConfirmEmptyCleanup bool
	VerifyRoot          func() error
}

// ScanPipeline separates read-heavy preparation from the bounded database and
// object-storage commit stage. Implementations may return handled=false for
// file types that are cheaper or safer to process through ProcessFile.
type ScanPipeline interface {
	PrepareFile(context.Context, string, string, DiscoveredFile, time.Time) (prepared any, handled bool, err error)
	ProcessPreparedFile(context.Context, string, string, DiscoveredFile, time.Time, any) error
	HandlePreparedFileFailure(context.Context, string, string, DiscoveredFile, time.Time, error) error
}

// PreparedScanBatchFile is a successfully prepared file that can be committed
// by a batch-aware pipeline. The batch processor must return one error per
// input item, preserving order.
type PreparedScanBatchFile struct {
	File     DiscoveredFile
	Prepared any
}

// PreparedScanBatchPipeline is an optional optimization for synchronizers
// whose database commit can use one transaction for several independent
// prepared files. Implementations must isolate item failures themselves.
type PreparedScanBatchPipeline interface {
	ProcessPreparedFileBatch(context.Context, string, string, []PreparedScanBatchFile, time.Time) []error
}

// ScanPreparer lets a synchronizer load immutable, scan-scoped state before
// the file workers start. The returned context is passed to every ProcessFile
// call and the cleanup function runs when the scan exits.
type ScanPreparer interface {
	PrepareScan(context.Context, string, string) (context.Context, func(), error)
}

// ScanFinalizer lets a synchronizer persist scan-scoped bookkeeping after all
// file workers finish and before missing source records are deleted.
type ScanFinalizer interface {
	FlushScan(context.Context, string, time.Time) error
}

type FilesystemScanner struct {
	synchronizer    FileSynchronizer
	workers         int
	commitWorkers   int
	commitBatchSize int
	finalizeTimeout time.Duration
	now             func() time.Time
}

type FilesystemScannerOptions struct {
	Synchronizer    FileSynchronizer
	Workers         int
	CommitWorkers   int
	CommitBatchSize int
	FinalizeTimeout time.Duration
}

func NewFilesystemScanner(synchronizer FileSynchronizer) (*FilesystemScanner, error) {
	return NewFilesystemScannerWithOptions(FilesystemScannerOptions{Synchronizer: synchronizer})
}

func NewFilesystemScannerWithOptions(options FilesystemScannerOptions) (*FilesystemScanner, error) {
	synchronizer := options.Synchronizer
	if synchronizer == nil {
		return nil, errors.New("local library file synchronizer is required")
	}
	workers := options.Workers
	if workers <= 0 {
		workers = max(8, min(128, runtime.GOMAXPROCS(0)*4))
	}
	if workers > 256 {
		return nil, errors.New("local library scanner worker count must not exceed 256")
	}
	commitWorkers := options.CommitWorkers
	if commitWorkers <= 0 {
		commitWorkers = max(4, min(16, runtime.GOMAXPROCS(0)*2))
	}
	if commitWorkers > 64 {
		return nil, errors.New("local library scanner commit worker count must not exceed 64")
	}
	commitBatchSize := options.CommitBatchSize
	if commitBatchSize <= 0 {
		commitBatchSize = max(1, min(32, commitWorkers*4))
	}
	if commitBatchSize > 64 {
		return nil, errors.New("local library scanner commit batch size must not exceed 64")
	}
	finalizeTimeout := options.FinalizeTimeout
	if finalizeTimeout == 0 {
		finalizeTimeout = defaultScanFinalizeTimeout
	}
	if finalizeTimeout < 0 {
		return nil, errors.New("local library scanner finalization timeout is invalid")
	}
	return &FilesystemScanner{
		synchronizer: synchronizer, workers: workers, commitWorkers: commitWorkers,
		commitBatchSize: commitBatchSize, finalizeTimeout: finalizeTimeout,
		now: func() time.Time { return time.Now().UTC() },
	}, nil
}

type libraryDiscoveryResult struct {
	count int
	err   error
}

func startLibraryFileDiscovery(
	ctx context.Context,
	root string,
	include, exclude []*regexp.Regexp,
) (<-chan DiscoveredFile, <-chan libraryDiscoveryResult) {
	// Keep filesystem enumeration a few hundred entries ahead of the CPU/DB
	// stages without materializing the whole library in memory.
	files := make(chan DiscoveredFile, 256)
	done := make(chan libraryDiscoveryResult, 1)
	go func() {
		count, err := discoverLibraryFilesStream(ctx, root, include, exclude, func(file DiscoveredFile) error {
			select {
			case files <- file:
				return nil
			case <-ctx.Done():
				return ctx.Err()
			}
		})
		close(files)
		done <- libraryDiscoveryResult{count: count, err: err}
	}()
	return files, done
}

func (scanner *FilesystemScanner) Scan(ctx context.Context, input adminsources.ScanInput) (adminsources.ScanResult, error) {
	root, err := openScanRoot(input.Directory)
	if err != nil {
		return adminsources.ScanResult{}, scanRootError(err)
	}
	include, err := compilePatterns(input.IncludePatterns)
	if err != nil {
		return adminsources.ScanResult{}, &adminsources.ScanTaskError{Code: adminsources.ScanPatternFailedCode, Cause: err}
	}
	exclude, err := compilePatterns(input.ExcludePatterns)
	if err != nil {
		return adminsources.ScanResult{}, &adminsources.ScanTaskError{Code: adminsources.ScanPatternFailedCode, Cause: err}
	}
	startedAt := scanner.now()
	progress := adminsources.ScanProgress{}
	if input.OnProgress != nil {
		if err := input.OnProgress(ctx, progress, nil); err != nil {
			return adminsources.ScanResult{}, err
		}
	}
	scanContext, cancel := context.WithCancel(ctx)
	defer cancel()
	var cancellationMu sync.Mutex
	checkCancelled := func(callbackContext context.Context) (bool, error) {
		cancellationMu.Lock()
		defer cancellationMu.Unlock()
		return scanCancelled(callbackContext, input.IsCancelled)
	}
	if cancelled, err := checkCancelled(scanContext); err != nil {
		return adminsources.ScanResult{}, err
	} else if cancelled {
		return adminsources.ScanResult{}, adminsources.ErrScanCancelled
	}

	discovered, discoveryDone := startLibraryFileDiscovery(
		scanContext, root.resolvedPath, include, exclude,
	)
	firstFile, hasFile := <-discovered
	if !hasFile {
		result := <-discoveryDone
		if result.err != nil {
			if errors.Is(result.err, context.Canceled) || errors.Is(result.err, context.DeadlineExceeded) {
				return adminsources.ScanResult{}, adminsources.ErrScanCancelled
			}
			return adminsources.ScanResult{}, &adminsources.ScanTaskError{Code: adminsources.ScanDiscoveryFailedCode, Cause: result.err}
		}
		if result.count != 0 {
			return adminsources.ScanResult{}, errors.New("library discovery reported files without emitting them")
		}
		if cancelled, err := checkCancelled(ctx); err != nil {
			return adminsources.ScanResult{}, err
		} else if cancelled {
			return adminsources.ScanResult{}, adminsources.ErrScanCancelled
		}
		return scanner.finalizeScan(ctx, input, startedAt, progress, nil, root.verify)
	}

	if cancelled, err := checkCancelled(scanContext); err != nil {
		cancel()
		<-discoveryDone
		return adminsources.ScanResult{}, err
	} else if cancelled {
		cancel()
		<-discoveryDone
		return adminsources.ScanResult{}, adminsources.ErrScanCancelled
	}
	if preparer, ok := scanner.synchronizer.(ScanPreparer); ok {
		preparedContext, cleanup, err := preparer.PrepareScan(scanContext, input.RootID, input.ScanRunID)
		if err != nil {
			cancel()
			<-discoveryDone
			return adminsources.ScanResult{}, &adminsources.ScanTaskError{Code: adminsources.ScanPrepareFailedCode, Cause: err}
		}
		if preparedContext != nil {
			scanContext = preparedContext
		}
		if cleanup != nil {
			defer cleanup()
		}
		if cancelled, err := checkCancelled(scanContext); err != nil {
			cancel()
			<-discoveryDone
			return adminsources.ScanResult{}, err
		} else if cancelled {
			cancel()
			<-discoveryDone
			return adminsources.ScanResult{}, adminsources.ErrScanCancelled
		}
	}
	scanSnapshot := sourceScanSnapshotFromContext(scanContext)
	progress, err = scanner.runFileStream(
		scanContext, cancel, ctx, input, firstFile, discovered, discoveryDone,
		startedAt, checkCancelled,
	)
	if err != nil {
		return adminsources.ScanResult{}, err
	}
	return scanner.finalizeScan(ctx, input, startedAt, progress, scanSnapshot, root.verify)
}

type scanFileReporter func(DiscoveredFile, error)

// Both processing modes report through one bounded queue. The reader assigns
// counters in delivery order, so a batch failure cannot be paired with another
// worker's file or published before that file has actually been reported.
func (scanner *FilesystemScanner) runFileStream(
	scanContext context.Context,
	cancel context.CancelFunc,
	callbackContext context.Context,
	input adminsources.ScanInput,
	firstFile DiscoveredFile,
	discovered <-chan DiscoveredFile,
	discoveryDone <-chan libraryDiscoveryResult,
	startedAt time.Time,
	checkCancelled func(context.Context) (bool, error),
) (adminsources.ScanProgress, error) {
	jobs := make(chan DiscoveredFile, max(64, scanner.workers*2))
	results := make(chan *adminsources.ScanFileFailure, 2*max(scanner.workers, scanner.commitWorkers))
	var discoveredCount atomic.Int64
	var group sync.WaitGroup
	var controlErr error
	if input.IsCancelled != nil {
		group.Add(1)
		go func() {
			defer group.Done()
			controlErr = pollScanControl(scanContext, checkCancelled)
			if controlErr != nil {
				cancel()
			}
		}()
	}
	group.Add(1)
	go func() {
		defer group.Done()
		defer close(jobs)
		for file := firstFile; ; {
			discoveredCount.Add(1)
			select {
			case jobs <- file:
			case <-scanContext.Done():
				return
			}
			next, ok := <-discovered
			if !ok {
				return
			}
			file = next
		}
	}()

	report := func(file DiscoveredFile, err error) {
		if errors.Is(err, adminsources.ErrScanCancelled) || errors.Is(err, context.Canceled) {
			cancel()
			return
		}
		if file.ScanError != nil && err == nil {
			err = file.ScanError
		}
		var failure *adminsources.ScanFileFailure
		if err != nil {
			detail := describeScanFileFailure(file, err)
			failure = &detail
		}
		results <- failure
	}
	go func() {
		defer close(results)
		if pipeline, ok := scanner.synchronizer.(ScanPipeline); ok {
			scanner.processPipeline(scanContext, input, jobs, startedAt, pipeline, report)
			return
		}
		scanner.processFiles(scanContext, input, jobs, startedAt, report)
	}()

	var progress adminsources.ScanProgress
	var progressErr error
	for failure := range results {
		if progressErr != nil {
			continue // Drain workers that were already committing when the callback failed.
		}
		progress.DiscoveredFiles = int(discoveredCount.Load())
		progress.ProcessedFiles++
		if failure != nil {
			progress.FailedFiles++
		}
		if input.OnProgress != nil {
			progressErr = input.OnProgress(callbackContext, progress, failure)
			if progressErr != nil {
				cancel()
			}
		}
	}
	interrupted := scanContext.Err() != nil
	cancel()
	group.Wait()
	discovery := <-discoveryDone
	if progressErr != nil {
		return adminsources.ScanProgress{}, progressErr
	}
	if controlErr != nil {
		return adminsources.ScanProgress{}, controlErr
	}
	if discovery.err != nil && !errors.Is(discovery.err, context.Canceled) &&
		!errors.Is(discovery.err, context.DeadlineExceeded) {
		return adminsources.ScanProgress{}, &adminsources.ScanTaskError{Code: adminsources.ScanDiscoveryFailedCode, Cause: discovery.err}
	}
	if interrupted || callbackContext.Err() != nil {
		return adminsources.ScanProgress{}, adminsources.ErrScanCancelled
	}
	progress.DiscoveredFiles = discovery.count
	return progress, nil
}

func pollScanControl(ctx context.Context, check func(context.Context) (bool, error)) error {
	ticker := time.NewTicker(adminsources.ScanControlPoll)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-ticker.C:
			cancelled, err := check(ctx)
			if ctx.Err() != nil {
				return nil
			}
			if err != nil {
				return err
			}
			if cancelled {
				return adminsources.ErrScanCancelled
			}
		}
	}
}

func (scanner *FilesystemScanner) processFiles(
	ctx context.Context, input adminsources.ScanInput, jobs <-chan DiscoveredFile, startedAt time.Time, report scanFileReporter,
) {
	var group sync.WaitGroup
	for i := 0; i < scanner.workers; i++ {
		group.Add(1)
		go func() {
			defer group.Done()
			for file := range jobs {
				if ctx.Err() != nil {
					return
				}
				report(file, scanner.synchronizer.ProcessFile(ctx, input.RootID, input.ScanRunID, file, startedAt))
			}
		}()
	}
	group.Wait()
}

type streamPreparedScanFileResult struct {
	file     DiscoveredFile
	prepared any
	handled  bool
	err      error
}

func (scanner *FilesystemScanner) processPipeline(
	scanContext context.Context,
	input adminsources.ScanInput,
	jobs <-chan DiscoveredFile,
	startedAt time.Time,
	pipeline ScanPipeline,
	report scanFileReporter,
) {
	prepared := make(chan streamPreparedScanFileResult, max(1, scanner.commitWorkers*4))
	var prepareGroup sync.WaitGroup
	for workerIndex := 0; workerIndex < scanner.workers; workerIndex++ {
		prepareGroup.Add(1)
		go func() {
			defer prepareGroup.Done()
			for file := range jobs {
				if scanContext.Err() != nil {
					return
				}
				preparedFile, handled, err := pipeline.PrepareFile(
					scanContext, input.RootID, input.ScanRunID, file, startedAt,
				)
				result := streamPreparedScanFileResult{
					file: file, prepared: preparedFile, handled: handled, err: err,
				}
				select {
				case prepared <- result:
				case <-scanContext.Done():
					return
				}
			}
		}()
	}
	committer := scanCommitter{
		pipeline: pipeline, syncer: scanner.synchronizer,
		rootID: input.RootID, runID: input.ScanRunID, startedAt: startedAt, report: report,
	}
	if batch, ok := scanner.synchronizer.(PreparedScanBatchPipeline); ok {
		committer.batch = batch
	}
	var commitGroup sync.WaitGroup
	for i := 0; i < scanner.commitWorkers; i++ {
		commitGroup.Add(1)
		go func() {
			defer commitGroup.Done()
			committer.consume(scanContext, prepared, scanner.commitBatchSize)
		}()
	}
	prepareGroup.Wait()
	close(prepared)
	commitGroup.Wait()
}

type scanCommitter struct {
	pipeline  ScanPipeline
	batch     PreparedScanBatchPipeline
	syncer    FileSynchronizer
	rootID    string
	runID     string
	startedAt time.Time
	report    scanFileReporter
}

func (c scanCommitter) processOne(ctx context.Context, result streamPreparedScanFileResult) error {
	file := result.file
	if result.err == nil {
		if result.handled {
			return c.pipeline.ProcessPreparedFile(ctx, c.rootID, c.runID, file, c.startedAt, result.prepared)
		}
		return c.syncer.ProcessFile(ctx, c.rootID, c.runID, file, c.startedAt)
	}
	if ctx.Err() != nil || errors.Is(result.err, context.Canceled) || errors.Is(result.err, adminsources.ErrScanCancelled) {
		return result.err
	}
	recordErr := c.pipeline.HandlePreparedFileFailure(ctx, c.rootID, c.runID, file, c.startedAt, result.err)
	if recordErr == nil {
		return result.err
	}
	if errors.Is(recordErr, result.err) {
		return recordErr
	}
	return errors.Join(result.err, recordErr)
}

func (c scanCommitter) processBatch(ctx context.Context, batch []PreparedScanBatchFile) {
	failures := c.batch.ProcessPreparedFileBatch(ctx, c.rootID, c.runID, batch, c.startedAt)
	if len(failures) != len(batch) {
		err := fmt.Errorf("prepared scan batch returned %d errors for %d files", len(failures), len(batch))
		for _, item := range batch {
			c.report(item.File, err)
		}
		return
	}
	for i, item := range batch {
		c.report(item.File, failures[i])
	}
}

func (c scanCommitter) consume(ctx context.Context, prepared <-chan streamPreparedScanFileResult, batchSize int) {
	// A preparation failure or an individually handled file ends the current
	// batch. Only successfully prepared files can share the transaction.
	var batch []PreparedScanBatchFile
	var timer *time.Timer
	var deadline <-chan time.Time
	flush := func() {
		if len(batch) == 0 {
			return
		}
		if timer != nil {
			timer.Stop()
			deadline = nil
		}
		c.processBatch(ctx, batch)
		clear(batch)
		batch = batch[:0]
	}
	defer func() {
		if timer != nil {
			timer.Stop()
		}
	}()
	for {
		select {
		case <-ctx.Done():
			return
		case <-deadline:
			flush()
		case result, ok := <-prepared:
			if !ok {
				flush()
				return
			}
			if c.batch == nil || result.err != nil || !result.handled {
				flush()
				c.report(result.file, c.processOne(ctx, result))
				continue
			}
			batch = append(batch, PreparedScanBatchFile{File: result.file, Prepared: result.prepared})
			if len(batch) == batchSize {
				flush()
			} else if len(batch) == 1 {
				if timer == nil {
					timer = time.NewTimer(scanCommitBatchWait)
				} else {
					timer.Reset(scanCommitBatchWait)
				}
				deadline = timer.C
			}
		}
	}
}

func (scanner *FilesystemScanner) finalizeScan(
	ctx context.Context,
	input adminsources.ScanInput,
	startedAt time.Time,
	progress adminsources.ScanProgress,
	scanSnapshot *sourceScanSnapshot,
	verifyRoot func() error,
) (adminsources.ScanResult, error) {
	finalizeContext := ctx
	cancel := func() {}
	if scanner.finalizeTimeout > 0 {
		finalizeContext, cancel = context.WithTimeout(ctx, scanner.finalizeTimeout)
	}
	defer cancel()
	if cancelled, err := scanCancelled(finalizeContext, input.IsCancelled); err != nil {
		return adminsources.ScanResult{}, err
	} else if cancelled {
		return adminsources.ScanResult{}, adminsources.ErrScanCancelled
	}
	if err := verifyRoot(); err != nil {
		return adminsources.ScanResult{}, scanRootError(err)
	}
	if finalizer, ok := scanner.synchronizer.(ScanFinalizer); ok {
		finalizerContext := finalizeContext
		if scanSnapshot != nil {
			finalizerContext = context.WithValue(finalizeContext, sourceScanSnapshotContextKey{}, scanSnapshot)
		}
		if err := finalizer.FlushScan(finalizerContext, input.RootID, startedAt); err != nil {
			return adminsources.ScanResult{}, &adminsources.ScanTaskError{Code: adminsources.ScanFlushFailedCode, Cause: err}
		}
	}
	deleted, err := scanner.synchronizer.DeleteMissing(finalizeContext, MissingSourceCleanup{
		RootID: input.RootID, Lease: input.Lease, SeenCutoff: startedAt, DiscoveredFiles: progress.DiscoveredFiles,
		ConfirmEmptyCleanup: input.ConfirmEmptyCleanup, VerifyRoot: verifyRoot,
	})
	if err != nil {
		if errors.Is(err, adminsources.ErrScanRootUnavailable) {
			return adminsources.ScanResult{}, scanRootError(err)
		}
		return adminsources.ScanResult{}, &adminsources.ScanTaskError{Code: adminsources.ScanCleanupFailedCode, Cause: err}
	}
	return adminsources.ScanResult{
		DiscoveredFiles: progress.DiscoveredFiles, ProcessedFiles: progress.ProcessedFiles,
		FailedFiles: progress.FailedFiles, DeletedFiles: deleted,
	}, nil
}

// discoverLibraryFiles is retained as a materializing helper for callers and
// tests that need a deterministic snapshot. The scanner itself uses the
// streaming form below so a large audio directory is never duplicated into a
// complete in-memory work queue.
func discoverLibraryFiles(root string, include, exclude []*regexp.Regexp) ([]DiscoveredFile, error) {
	files := make([]DiscoveredFile, 0)
	_, err := discoverLibraryFilesStream(context.Background(), root, include, exclude, func(file DiscoveredFile) error {
		files = append(files, file)
		return nil
	})
	if err != nil {
		return nil, err
	}
	sort.SliceStable(files, func(i, j int) bool { return files[i].RelativePath < files[j].RelativePath })
	return files, nil
}

// discoverLibraryFilesStream walks the library once and emits supported audio
// files directly to the bounded scanner queue. Files with unsupported
// extensions, including metadata/control files, are ignored.
func discoverLibraryFilesStream(
	ctx context.Context,
	root string,
	include, exclude []*regexp.Regexp,
	emit func(DiscoveredFile) error,
) (int, error) {
	if emit == nil {
		return 0, errors.New("library discovery emit function is required")
	}
	count := 0
	walk := func(path string, entry os.DirEntry, walkErr error) error {
		if err := ctx.Err(); err != nil {
			return err
		}
		if walkErr != nil {
			if path == root {
				return walkErr
			}
			relativePath, err := relativeLibraryPath(root, path)
			if err != nil {
				return err
			}
			file := DiscoveredFile{
				AudioPath:    path,
				RelativePath: relativePath,
				ScanError:    walkErr,
			}
			if err := emit(file); err != nil {
				return err
			}
			count++
			if entry != nil && entry.IsDir() {
				return filepath.SkipDir
			}
			return nil
		}
		if entry.Type()&os.ModeSymlink != 0 {
			if entry.IsDir() {
				return filepath.SkipDir
			}
			return nil
		}
		if entry.IsDir() {
			return nil
		}
		extension := strings.ToLower(filepath.Ext(entry.Name()))
		if _, supported := supportedAudioExtensions[extension]; !supported {
			return nil
		}
		relativePath, err := relativeLibraryPath(root, path)
		if err != nil {
			return err
		}
		relative := normalizePlatformPath(relativePath)
		if !matchesPatterns(relative, include, exclude) {
			return nil
		}
		file := DiscoveredFile{AudioPath: path, RelativePath: relativePath}
		if info, infoErr := entry.Info(); infoErr == nil {
			file.FileInfo = info
		} else {
			file.ScanError = infoErr
		}
		if err := emit(file); err != nil {
			return err
		}
		count++
		return nil
	}
	if err := filepath.WalkDir(root, walk); err != nil {
		return count, err
	}
	return count, nil
}

func compilePatterns(values []string) ([]*regexp.Regexp, error) {
	patterns := make([]*regexp.Regexp, 0, len(values))
	for _, value := range values {
		pattern, err := libraryroot.CompileGlob(value)
		if err != nil {
			return nil, err
		}
		patterns = append(patterns, pattern)
	}
	return patterns, nil
}

func matchesPatterns(path string, include, exclude []*regexp.Regexp) bool {
	included := len(include) == 0
	for _, pattern := range include {
		if pattern.MatchString(path) {
			included = true
			break
		}
	}
	if !included {
		return false
	}
	for _, pattern := range exclude {
		if pattern.MatchString(path) {
			return false
		}
	}
	return true
}

func scanCancelled(ctx context.Context, callback func(context.Context) (bool, error)) (bool, error) {
	if ctx.Err() != nil {
		return true, nil
	}
	if callback == nil {
		return false, nil
	}
	return callback(ctx)
}

func relativeLibraryPath(root, path string) (string, error) {
	value, err := filepath.Rel(root, path)
	if err != nil {
		return "", fmt.Errorf("resolve source relative path: %w", err)
	}
	if !filepath.IsLocal(value) {
		return "", errors.New("discovered path is outside the source directory")
	}
	return filepath.ToSlash(value), nil
}

// normalizePlatformPath normalizes relative file paths for glob include/exclude pattern matching.
func normalizePlatformPath(path string) string {
	return libraryfs.SourcePathKey(norm.NFKC.String(path))
}
