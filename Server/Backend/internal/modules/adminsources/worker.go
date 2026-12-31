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
	"xymusic/server/internal/shared/scheduling"
)

var (
	ErrScanCancelled = errors.New("library scan was cancelled")
	ErrScanLeaseLost = errors.New("library scan lost its lease before cleanup")
)

const ScanControlPoll = 500 * time.Millisecond

type WorkerOptions struct {
	Store         WorkerStore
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
		store: options.Store, scanner: options.Scanner, rootDirectory: location.Path,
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

	var lastProgress atomic.Int64
	var controlMu sync.Mutex
	var lastControlAt time.Time
	var cachedCancelled, cachedOwned bool
	result, scanErr := worker.scanner.Scan(scanContext, ScanInput{
		ScanRunID: claim.Run.ID, RootID: claim.Root.ID, Directory: claim.Root.Path,
		Lease:               &ScanLease{RunID: claim.Run.ID, AttemptID: attemptID, WorkerID: worker.workerID, RootVersion: claim.Run.RootVersion},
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
				return false, err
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
		OnProgress: func(callbackContext context.Context, progress ScanProgress) error {
			now := worker.clock.Now().UTC()
			last := lastProgress.Load()
			if last != 0 && worker.progressWrite > 0 && now.UnixNano()-last < worker.progressWrite.Nanoseconds() {
				return nil
			}
			lastProgress.Store(now.UnixNano())
			owned, err := worker.store.UpdateScanProgress(
				callbackContext, claim.Run.ID, attemptID, worker.workerID, progress, now,
			)
			if err == nil && !owned {
				ownershipLost.Store(true)
			}
			return err
		},
	})

	finalContext, cancelFinal := context.WithTimeout(context.WithoutCancel(ctx), 15*time.Second)
	defer cancelFinal()
	interrupted := ctx.Err() != nil || ownershipLost.Load() || errors.Is(scanErr, ErrScanLeaseLost)
	if scanErr == nil && !interrupted {
		_, err := worker.store.CompleteScan(finalContext, *claim, attemptID, worker.workerID, result, worker.clock.Now().UTC())
		return true, err
	}
	status := ScanStatusFailed
	var failure *ScanFailure
	if interrupted {
		status = ScanStatusPending
	} else if errors.Is(scanErr, ErrScanCancelled) || cancellationSeen.Load() {
		status = ScanStatusCancelled
	} else {
		code := scanFailedCode
		switch {
		case errors.Is(scanErr, ErrScanRootUnavailable):
			code = scanRootUnavailableCode
		case errors.Is(scanErr, ErrEmptyScanCleanupRequiresConfirmation):
			code = ScanEmptyCleanupRequiredCode
		}
		failure = &ScanFailure{Code: code, Detail: truncateError(scanErr)}
	}
	_, finalizeErr := worker.store.FinalizeScanFailure(
		finalContext, *claim, attemptID, worker.workerID, status, failure, worker.clock.Now().UTC(),
	)
	if finalizeErr != nil {
		return true, finalizeErr
	}
	return true, nil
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
