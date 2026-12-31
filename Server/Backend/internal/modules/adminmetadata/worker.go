package adminmetadata

import (
	"context"
	"errors"
	"strings"
	"sync"
	"time"

	metatags "xymusic/server/internal/shared/metadata"
	"xymusic/server/internal/shared/scheduling"
)

const (
	WritebackLease              = 120 * time.Second
	writebackHeartbeat          = 30 * time.Second
	writebackCancellationPoll   = 2 * time.Second
	defaultWritebackIdleDelay   = time.Second
	writebackFailureSaveTimeout = 15 * time.Second
)

type NoopLogger struct{}

func (NoopLogger) Info(string, map[string]any) {}

func (NoopLogger) Warn(string, map[string]any) {}

func (NoopLogger) Error(string, map[string]any) {}

// WritebackProcessor performs one owned attempt, including recovery of interrupted file transactions.
type WritebackProcessor interface {
	Process(ctx context.Context, jobID, workerID, attemptID string) error
}

type WritebackWorker struct {
	store     WorkerStore
	processor WritebackProcessor
	logger    Logger
	clock     scheduling.WorkerClock
}

func NewWritebackWorker(store WorkerStore, processor WritebackProcessor, logger Logger, timer scheduling.WorkerClock) (*WritebackWorker, error) {
	if store == nil || processor == nil {
		return nil, errors.New("metadata writeback needs a store and a processor")
	}
	if logger == nil {
		logger = NoopLogger{}
	}
	if timer == nil {
		return nil, errors.New("metadata worker clock is required")
	}
	return &WritebackWorker{store: store, processor: processor, logger: logger, clock: timer}, nil
}

func (worker *WritebackWorker) Run(ctx context.Context, workerID string, idleDelay time.Duration) error {
	if strings.TrimSpace(workerID) == "" {
		return errors.New("metadata writeback worker id is required")
	}
	if idleDelay <= 0 {
		idleDelay = defaultWritebackIdleDelay
	}
	for {
		if err := ctx.Err(); err != nil {
			return nil
		}
		worked, err := worker.RunNext(ctx, workerID)
		if err != nil {
			return err
		}
		if worked {
			continue
		}
		if !scheduling.Ready(ctx, worker.clock, idleDelay, nil) {
			return nil
		}
	}
}

func (worker *WritebackWorker) RunNext(ctx context.Context, workerID string) (bool, error) {
	if err := ctx.Err(); err != nil {
		return false, nil
	}
	if strings.TrimSpace(workerID) == "" {
		return false, errors.New("metadata writeback worker id is required")
	}
	job, err := worker.store.ClaimWriteback(ctx, workerID, WritebackLease)
	if err != nil {
		return false, err
	}
	if job == nil {
		return false, nil
	}
	if job.Status == WritebackCancelled {
		return true, nil
	}
	if job.AttemptID == nil {
		return true, metatags.NewWritebackError("WRITEBACK_LEASE_LOST", "Claimed writeback has no attempt id")
	}
	attemptID := *job.AttemptID
	recovering := NeedsReconciliation(*job)
	processContext, cancel := context.WithCancelCause(context.WithoutCancel(ctx))
	done := make(chan struct{})
	var background sync.WaitGroup
	background.Add(2)
	go func() {
		defer background.Done()
		select {
		case <-ctx.Done():
			cancel(metatags.NewWritebackError("WORKER_STOPPED", "Metadata writeback worker is stopping"))
		case <-done:
		}
	}()
	go func() {
		defer background.Done()
		worker.heartbeat(processContext, cancel, done, job.ID, workerID, attemptID, !recovering)
	}()
	processErr := worker.processor.Process(processContext, job.ID, workerID, attemptID)
	close(done)
	cancel(nil)
	background.Wait()
	if processErr == nil {
		worker.logger.Info("metadata.writeback.completed", map[string]any{
			"jobId": job.ID, "trackId": job.TrackID,
		})
		return true, nil
	}
	failureContext, failureCancel := context.WithTimeout(context.WithoutCancel(ctx), writebackFailureSaveTimeout)
	var failErr error
	if job.Stage == StageCommitted {
		failErr = worker.store.ReleaseCommittedRollback(
			failureContext, job.ID, workerID, attemptID, processErr, time.Minute,
		)
	} else if recovering {
		failErr = worker.store.ReleaseTransientRollback(
			failureContext, job.ID, workerID, attemptID, processErr, time.Minute,
		)
	} else {
		failErr = worker.store.FailWriteback(
			failureContext, job.ID, workerID, attemptID, processErr, worker.clock.Now(),
		)
	}
	failureCancel()
	worker.logger.Warn("metadata.writeback.failed", map[string]any{
		"jobId": job.ID, "trackId": job.TrackID,
		"code": metatags.WritebackErrorCode(processErr), "message": metatags.SafeWritebackError(processErr),
	})
	if failErr != nil {
		return true, failErr
	}
	return true, nil
}

func (worker *WritebackWorker) heartbeat(
	ctx context.Context,
	cancel context.CancelCauseFunc,
	done <-chan struct{},
	jobID, workerID, attemptID string,
	allowCancellation bool,
) {
	heartbeatTicker := worker.clock.Every(writebackHeartbeat)
	defer heartbeatTicker.Stop()
	var checkCancellation <-chan time.Time
	if allowCancellation {
		ticker := worker.clock.Every(writebackCancellationPoll)
		defer ticker.Stop()
		checkCancellation = ticker.C
	}
	for {
		select {
		case <-ctx.Done():
			return
		case <-done:
			return
		case <-checkCancellation:
			requested, err := worker.store.WritebackCancellationRequested(
				ctx, jobID, workerID, attemptID,
			)
			if err != nil {
				worker.logger.Warn("metadata.writeback.cancellation_check_failed", map[string]any{
					"jobId": jobID, "message": metatags.SafeWritebackError(err),
				})
				cancel(err)
				return
			}
			if requested {
				cancel(metatags.NewWritebackError("WRITEBACK_CANCELLED", "Metadata writeback was cancelled"))
				return
			}
		case <-heartbeatTicker.C:
			if err := worker.store.RenewWritebackLease(
				ctx, jobID, workerID, attemptID, WritebackLease,
			); err != nil {
				worker.logger.Warn("metadata.writeback.heartbeat_failed", map[string]any{
					"jobId": jobID, "message": metatags.SafeWritebackError(err),
				})
				cancel(err)
				return
			}
		}
	}
}

func NeedsTransientRecovery(job WritebackJob) bool {
	return NeedsReconciliation(job) &&
		(job.Stage == StagePrepared || job.Stage == StageFileReplaced)
}

func NeedsReconciliation(job WritebackJob) bool {
	return job.Status == WritebackProcessing && job.AttemptID != nil &&
		job.OutputChecksumSHA256 != nil &&
		(job.Stage == StagePrepared || job.Stage == StageFileReplaced || job.Stage == StageCommitted)
}
