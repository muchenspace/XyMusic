package adminmetadata

import (
	"context"
	"testing"
	"time"

	metatags "xymusic/server/internal/shared/metadata"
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
	worker := &WritebackWorker{store: store, logger: NoopLogger{}}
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
	if store.cancellationChecks == 0 {
		t.Fatal("heartbeat did not query cancellation state")
	}
}
