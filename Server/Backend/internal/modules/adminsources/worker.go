package adminsources

import (
	"context"
	"errors"
	"strings"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf8"

	"xymusic/server/internal/config"
	"xymusic/server/internal/shared/libraryroot"
	"xymusic/server/internal/shared/operationalerror"
	"xymusic/server/internal/shared/scheduling"
)

var (
	ErrScanCancelled = errors.New("library scan was cancelled")
	ErrScanLeaseLost = errors.New("library scan lost its lease before cleanup")
)

const ScanControlPoll = 500 * time.Millisecond

type WorkerOptions struct {
	Store         WorkerStore
	Logger        ScanLogger
	Scanner       Scanner
	RootDirectory string
	DefaultRoot   config.LocalLibrary
	RootProbe     libraryroot.Probe
	WorkerID      string
	Lease         time.Duration
	Heartbeat     time.Duration
	ProgressWrite time.Duration
	Clock         scheduling.HeartbeatClock
}

type Worker struct {
	store         WorkerStore
	logger        ScanLogger
	scanner       Scanner
	rootDirectory string
	defaultRoot   config.LocalLibrary
	rootProbe     libraryroot.Probe
	workerID      string
	lease         time.Duration
	heartbeat     time.Duration
	progressWrite time.Duration
	clock         scheduling.HeartbeatClock
}

var _ ScanExecutor = (*Worker)(nil)

func NewWorker(options WorkerOptions) (*Worker, error) {
	if options.Store == nil {
		return nil, errors.New("music source scan worker store is required")
	}
	if options.Logger == nil {
		return nil, errors.New("music source scan logger is required")
	}
	if options.Scanner == nil {
		return nil, errors.New("music source scanner is required")
	}
	root := strings.TrimSpace(options.RootDirectory)
	if root == "" {
		return nil, errors.New("music source scan executable root is required")
	}
	if options.RootProbe == nil {
		return nil, errors.New("music source scan root probe is required")
	}
	location, err := options.RootProbe.Resolve(root, "")
	if err != nil {
		return nil, errors.New("resolve music source scan executable root: " + err.Error())
	}
	if options.WorkerID == "" {
		return nil, errors.New("worker ID is required")
	}
	if options.Lease == 0 {
		options.Lease = 120 * time.Second
	}
	if options.Heartbeat == 0 {
		options.Heartbeat = 30 * time.Second
	}
	if options.ProgressWrite == 0 {
		options.ProgressWrite = 500 * time.Millisecond
	}
	if options.Lease < time.Second || options.Heartbeat < 10*time.Millisecond || options.Heartbeat >= options.Lease {
		return nil, errors.New("music source scan lease and heartbeat intervals are invalid")
	}
	if options.ProgressWrite < 0 {
		return nil, errors.New("music source scan progress interval is invalid")
	}
	if options.Clock == nil {
		return nil, errors.New("scan clock is required")
	}
	return &Worker{
		store: options.Store, logger: options.Logger, scanner: options.Scanner, rootDirectory: location.Path,
		defaultRoot: options.DefaultRoot, rootProbe: options.RootProbe,
		workerID: options.WorkerID, lease: options.Lease,
		heartbeat: options.Heartbeat, progressWrite: options.ProgressWrite, clock: options.Clock,
	}, nil
}

func (worker *Worker) Initialize(ctx context.Context) error {
	now := worker.clock.Now().UTC()
	if err := worker.store.InitializeScans(ctx, now); err != nil {
		return err
	}
	directory := strings.TrimSpace(worker.defaultRoot.Directory)
	location, err := worker.rootProbe.Resolve(worker.rootDirectory, directory)
	if err != nil {
		return err
	}
	dismissed := false
	if directory != "" {
		dismissed, err = worker.store.IsDefaultRootDismissed(ctx, location.Key)
		if err != nil {
			return err
		}
	}
	if !dismissed {
		name := worker.defaultRoot.Name
		if strings.TrimSpace(name) == "" {
			name = location.Name
			if name == "" {
				name = "Music"
			}
		}
		mutation, err := libraryroot.Validate(worker.rootDirectory, worker.rootProbe, libraryroot.Spec{
			Name: name, Path: directory, Mode: libraryroot.Mode(worker.defaultRoot.Mode),
			Enabled: worker.defaultRoot.Enabled, ScanOnStartup: worker.defaultRoot.SyncOnStartup,
			ScanIntervalMinutes: cloneInt(worker.defaultRoot.ScanIntervalMinutes),
			IncludePatterns:     cloneStrings(worker.defaultRoot.IncludePatterns),
			ExcludePatterns:     cloneStrings(worker.defaultRoot.ExcludePatterns),
		})
		if err != nil {
			return err
		}
		if _, err := worker.store.EnsureDefaultRoot(ctx, mutation); err != nil && !errors.Is(err, ErrDefaultRootDismissed) {
			return err
		}
	}
	rootIDs, err := worker.store.StartupRootIDs(ctx)
	if err != nil {
		return err
	}
	for _, rootID := range rootIDs {
		if _, err := worker.store.EnqueueScan(ctx, EnqueueScanCommand{RootID: rootID, Deduplicate: true}); err != nil {
			return err
		}
	}
	return nil
}

func (worker *Worker) RunNextScan(ctx context.Context) (bool, error) {
	if err := worker.store.EnqueueScheduledScans(ctx, worker.clock.Now().UTC()); err != nil {
		return false, err
	}
	claim, err := worker.store.ClaimNextScan(ctx, worker.workerID, worker.clock.Now().UTC(), worker.lease)
	if err != nil || claim == nil {
		return false, err
	}
	if claim.Run.Status == ScanStatusCancelled {
		return true, nil
	}
	if claim.Run.AttemptID == nil {
		return true, errors.New("claimed music source scan has no attempt id")
	}
	attemptID := *claim.Run.AttemptID
	var ownershipLost atomic.Bool
	var cancellationSeen atomic.Bool
	scanContext, cancelScan := context.WithCancel(ctx)
	defer cancelScan()
	heartbeatContext, stopHeartbeat := context.WithCancel(context.WithoutCancel(ctx))
	heartbeatDone := make(chan struct{})
	go func() {
		defer close(heartbeatDone)
		ticker := worker.clock.Every(worker.heartbeat)
		defer ticker.Stop()
		for {
			select {
			case <-heartbeatContext.Done():
				return
			case <-ticker.C:
				beatContext, cancel := context.WithTimeout(heartbeatContext, min(worker.heartbeat, 10*time.Second))
				owned, beatErr := worker.store.HeartbeatScan(
					beatContext, claim.Run.ID, attemptID, worker.workerID, worker.clock.Now().UTC(), worker.lease,
				)
				cancel()
				if beatErr != nil || !owned {
					ownershipLost.Store(true)
					cancelScan()
					return
				}
			}
		}
	}()
	defer func() {
		stopHeartbeat()
		<-heartbeatDone
	}()

	lease := ScanLease{RunID: claim.Run.ID, AttemptID: attemptID, WorkerID: worker.workerID, RootVersion: claim.Run.RootVersion}
	progress := scanProgressWriter{worker: worker, lease: lease, rootID: claim.Root.ID}
	var controlMu sync.Mutex
	var lastControlAt time.Time
	var cachedCancelled, cachedOwned bool
	result, scanErr := worker.scanner.Scan(scanContext, ScanInput{
		ScanRunID: claim.Run.ID, RootID: claim.Root.ID, Directory: claim.Root.Path,
		Lease:               &lease,
		IncludePatterns:     cloneStrings(claim.Root.IncludePatterns),
		ExcludePatterns:     cloneStrings(claim.Root.ExcludePatterns),
		ConfirmEmptyCleanup: claim.Run.ConfirmEmptyCleanup,
		IsCancelled: func(callbackContext context.Context) (bool, error) {
			if scanContext.Err() != nil || ownershipLost.Load() {
				return true, nil
			}
			now := worker.clock.Now().UTC()
			controlMu.Lock()
			if !lastControlAt.IsZero() && now.Sub(lastControlAt) < ScanControlPoll {
				cancelled, owned := cachedCancelled, cachedOwned
				controlMu.Unlock()
				if !owned {
					ownershipLost.Store(true)
				}
				if cancelled && owned {
					cancellationSeen.Store(true)
				}
				return cancelled || !owned, nil
			}
			controlMu.Unlock()
			cancelled, owned, err := worker.store.ScanControl(
				callbackContext, claim.Run.ID, attemptID, worker.workerID,
			)
			if err != nil {
				return false, &ScanTaskError{Code: ScanControlFailedCode, Cause: err}
			}
			controlMu.Lock()
			lastControlAt, cachedCancelled, cachedOwned = now, cancelled, owned
			controlMu.Unlock()
			if !owned {
				ownershipLost.Store(true)
			}
			if cancelled && owned {
				cancellationSeen.Store(true)
			}
			return cancelled || !owned, nil
		},
		OnProgress: progress.report,
	})

	finalContext, cancelFinal := context.WithTimeout(context.WithoutCancel(ctx), 15*time.Second)
	defer cancelFinal()
	interrupted := ctx.Err() != nil || ownershipLost.Load() || errors.Is(scanErr, ErrScanLeaseLost)
	outcome := progress.finish(result, scanErr, interrupted, cancellationSeen.Load())
	_, err = worker.store.SaveScanUpdate(finalContext, lease, outcome, worker.clock.Now().UTC())
	if err != nil {
		worker.logger.Warn("library.scan.finalization_failed", map[string]any{
			"rootId": claim.Root.ID, "scanId": lease.RunID, "attemptId": lease.AttemptID, "code": ScanProgressFailedCode,
		})
	}
	return true, err
}

func truncateError(err error) string {
	if err == nil {
		return "Library scan failed"
	}
	value := err.Error()
	if utf8.RuneCountInString(value) <= 4000 {
		return value
	}
	return string([]rune(value)[:4000])
}

const scanFailureBatchSize = 64

// The scanner publishes one result at a time. Buffer every failure before
// coalescing progress writes, then flush the tail even on a terminal error.
type scanProgressWriter struct {
	worker   *Worker
	lease    ScanLease
	rootID   string
	latest   ScanProgress
	written  ScanProgress
	pending  []ScanFileFailure
	last     time.Time
	writeErr error
}

func (p *scanProgressWriter) report(ctx context.Context, progress ScanProgress, failure *ScanFileFailure) error {
	if p.writeErr != nil {
		return p.writeErr
	}
	if failure != nil {
		p.pending = append(p.pending, *failure)
		p.worker.logger.Warn("library.scan.file_failed", map[string]any{
			"rootId": p.rootID, "scanId": p.lease.RunID, "attemptId": p.lease.AttemptID,
			"path": failure.Path, "stage": failure.Stage, "code": failure.Code, "reason": failure.Code.Message(),
		})
	}
	if progress.FailedFiles != p.written.FailedFiles+len(p.pending) {
		p.writeErr = &ScanTaskError{Code: ScanProgressFailedCode, Cause: errors.New("inconsistent file failure progress")}
		return p.writeErr
	}
	p.latest = progress
	now := p.worker.clock.Now().UTC()
	if len(p.pending) < scanFailureBatchSize && !p.last.IsZero() && now.Sub(p.last) < p.worker.progressWrite {
		return nil
	}
	update := ScanUpdate{Status: ScanStatusRunning, Progress: progress, FileFailures: p.pending}
	owned, err := p.worker.store.SaveScanUpdate(ctx, p.lease, update, now)
	switch {
	case err != nil:
		p.writeErr = &ScanTaskError{Code: ScanProgressFailedCode, Cause: err}
	case !owned:
		p.writeErr = ErrScanLeaseLost
	default:
		p.written, p.last = p.latest, now
		clear(p.pending)
		p.pending = p.pending[:0]
	}
	return p.writeErr
}

func (p *scanProgressWriter) finish(result ScanResult, scanErr error, interrupted, cancelled bool) ScanUpdate {
	if interrupted || errors.Is(p.writeErr, ErrScanLeaseLost) {
		return ScanUpdate{Status: ScanStatusPending, Progress: p.written}
	}
	update := ScanUpdate{Progress: p.latest, FileFailures: p.pending}
	if p.writeErr != nil {
		// A rejected batch must not reappear as a larger persisted count.
		update = ScanUpdate{Progress: p.written}
		scanErr = p.writeErr
	}
	if cancelled || errors.Is(scanErr, ErrScanCancelled) {
		update.Status = ScanStatusCancelled
		return update
	}
	if scanErr == nil && result.FailedFiles != p.latest.FailedFiles {
		scanErr = &ScanTaskError{Code: ScanProgressFailedCode, Cause: errors.New("scan failure count does not match reported files")}
	}
	if scanErr == nil {
		return result.Outcome(p.pending)
	}
	update.Status = ScanStatusFailed
	update.Failure = &ScanFailure{Code: taskFailureCode(scanErr), Detail: truncateError(scanErr)}
	p.worker.logger.Warn("library.scan.failed", map[string]any{
		"rootId": p.rootID, "scanId": p.lease.RunID, "attemptId": p.lease.AttemptID, "code": update.Failure.Code,
		"reason": operationalerror.FormatByCode(&update.Failure.Detail, &update.Failure.Code),
	})
	return update
}
