// Package scheduling defines the time signals used by background use cases.
package scheduling

import (
	"context"
	"time"
)

type Signal struct {
	C    <-chan time.Time
	Stop func()
}

type HeartbeatClock interface {
	Now() time.Time
	Every(time.Duration) Signal
}

type WorkerClock interface {
	HeartbeatClock
	After(time.Duration) Signal
}

// Ready waits for a poll deadline or an explicit wake, whichever comes first.
// A nil wake channel selects deadline-only polling.
func Ready(ctx context.Context, clock WorkerClock, delay time.Duration, wake <-chan struct{}) bool {
	if ctx.Err() != nil {
		return false
	}
	if delay <= 0 {
		return true
	}
	timer := clock.After(delay)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-wake:
	case <-timer.C:
	}
	return ctx.Err() == nil
}
