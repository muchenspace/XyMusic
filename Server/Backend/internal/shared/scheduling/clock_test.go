package scheduling

import (
	"context"
	"testing"
	"time"
)

type pollClock struct {
	started, stopped int
	ch               chan time.Time
}

func (*pollClock) Now() time.Time             { return time.Time{} }
func (*pollClock) Every(time.Duration) Signal { panic("unexpected heartbeat") }
func (c *pollClock) After(time.Duration) Signal {
	c.started++
	return Signal{C: c.ch, Stop: func() { c.stopped++ }}
}

func TestReadyOwnsEachScheduledDeadline(t *testing.T) {
	clock := &pollClock{ch: make(chan time.Time, 1)}
	ctx, cancel := context.WithCancel(t.Context())
	defer cancel()
	if !Ready(ctx, clock, 0, nil) || clock.started != 0 {
		t.Fatal("immediate work scheduled an idle timer")
	}
	wake := make(chan struct{}, 1)
	wake <- struct{}{}
	if !Ready(ctx, clock, time.Hour, wake) || clock.stopped != 1 {
		t.Fatal("wake left an idle timer running")
	}
	clock.ch <- time.Time{}
	if !Ready(ctx, clock, time.Hour, nil) || clock.stopped != 2 {
		t.Fatal("deadline did not release the timer")
	}
	cancel()
	if Ready(ctx, clock, time.Hour, wake) || clock.started != 2 || clock.stopped != 2 {
		t.Fatal("canceled worker scheduled another timer")
	}
}
