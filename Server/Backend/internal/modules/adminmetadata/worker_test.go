package adminmetadata

import (
	"context"
	"testing"
	"time"

	metatags "xymusic/server/internal/shared/metadata"
	"xymusic/server/internal/shared/scheduling"
)

type cancelledStore struct {
	WorkerStore
	cancellationChecks int
}

func (s *cancelledStore) WritebackCancellationRequested(context.Context, string, string, string) (bool, error) {
	s.cancellationChecks++
	return true, nil
}

func TestWritebackHeartbeatCancelsOwnedJobPromptly(t *testing.T) {
	store := &cancelledStore{}
	clock := &heartbeatClock{}
	worker := &WritebackWorker{store: store, logger: NoopLogger{}, clock: clock}
	ctx, cancel := context.WithCancelCause(context.Background())
	done := make(chan struct{})
	heartbeatDone := make(chan struct{})
	go func() {
		worker.heartbeat(ctx, cancel, done, "job", "worker", "attempt", true)
		close(heartbeatDone)
	}()
	select {
	case <-heartbeatDone:
	case <-time.After(writebackCancellationPoll + time.Second):
		close(done)
		t.Fatal("heartbeat did not observe cancellation promptly")
	}
	if metatags.WritebackErrorCode(context.Cause(ctx)) != "WRITEBACK_CANCELLED" {
		t.Fatalf("cancellation cause=%v", context.Cause(ctx))
	}
	if clock.started != 2 || clock.stopped != clock.started {
		t.Fatalf("clock usage: %+v", clock)
	}
	if store.cancellationChecks == 0 {
		t.Fatal("heartbeat did not query cancellation state")
	}
}

type heartbeatClock struct{ started, stopped int }

func (*heartbeatClock) Now() time.Time                        { return time.Now() }
func (*heartbeatClock) After(time.Duration) scheduling.Signal { panic("unexpected deadline") }
func (c *heartbeatClock) Every(period time.Duration) scheduling.Signal {
	c.started++
	ticker := time.NewTicker(period)
	return scheduling.Signal{C: ticker.C, Stop: func() { ticker.Stop(); c.stopped++ }}
}

func TestHeartbeatDoesNotPollForUncancellableJobs(t *testing.T) {
	done := make(chan struct{})
	close(done)
	clock := &heartbeatClock{}
	worker := &WritebackWorker{clock: clock}
	ctx, cancel := context.WithCancelCause(t.Context())
	defer cancel(nil)
	worker.heartbeat(ctx, cancel, done, "job", "worker", "attempt", false)
	if clock.started != 1 || clock.stopped != 1 {
		t.Fatalf("clock usage: %+v", clock)
	}
}
