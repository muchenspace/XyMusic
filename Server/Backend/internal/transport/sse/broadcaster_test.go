package sse

import (
	"context"
	"errors"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"xymusic/server/internal/shared/apperror"
)

func TestBroadcasterSharesPollerAndReplaysLatestFrame(t *testing.T) {
	broadcaster := MustNew(Options{MaxTopics: 1})
	defer broadcaster.Close()
	var loads atomic.Int32
	options := TopicOptions{
		Load: func(context.Context) (Snapshot, error) {
			loads.Add(1)
			return Snapshot{Payload: map[string]any{"active": 2}, Fingerprint: "state-1"}, nil
		},

		PollInterval: time.Second,
	}
	first, err := broadcaster.Subscribe(context.Background(), "jobs", options)
	if err != nil {
		t.Fatal(err)
	}
	defer first.Close()
	firstFrame := receiveFrame(t, first.Frames())
	if string(firstFrame) != "data: {\"active\":2}\n\n" {
		t.Fatalf("first frame=%q", firstFrame)
	}
	second, err := broadcaster.Subscribe(context.Background(), "jobs", options)
	if err != nil {
		t.Fatal(err)
	}
	defer second.Close()
	secondFrame := receiveFrame(t, second.Frames())
	if string(secondFrame) != string(firstFrame) {
		t.Fatalf("replayed frame=%q", secondFrame)
	}
	if loads.Load() != 1 {
		t.Fatalf("loads=%d", loads.Load())
	}
}

func TestBroadcasterTurnsPollingFailureIntoSSEErrorFrame(t *testing.T) {
	broadcaster := MustNew(Options{MaxTopics: 1})
	defer broadcaster.Close()
	subscription, err := broadcaster.Subscribe(context.Background(), "jobs", TopicOptions{
		Load: func(context.Context) (Snapshot, error) { return Snapshot{}, errors.New("database unavailable") },

		PollInterval: 100 * time.Millisecond,
	})
	if err != nil {
		t.Fatal(err)
	}
	defer subscription.Close()
	frame := string(receiveFrame(t, subscription.Frames()))
	if !strings.HasPrefix(frame, "event: error\ndata: ") || !strings.Contains(frame, `"retrying":true`) {
		t.Fatalf("error frame=%q", frame)
	}
}

func TestBroadcasterCapacityReturnsRetryableDependencyError(t *testing.T) {
	broadcaster := MustNew(Options{MaxSubscribers: 1, MaxTopics: 1})
	defer broadcaster.Close()
	options := TopicOptions{
		Load: func(context.Context) (Snapshot, error) {
			return Snapshot{Payload: 1, Fingerprint: "one"}, nil
		},

		PollInterval: time.Second,
	}
	first, err := broadcaster.Subscribe(context.Background(), "jobs", options)
	if err != nil {
		t.Fatal(err)
	}
	defer first.Close()
	_, err = broadcaster.Subscribe(context.Background(), "jobs", options)
	applicationError, ok := apperror.As(err)
	if !ok || applicationError.Code != apperror.CodeDependencyUnavailable ||
		applicationError.Metadata["retryAfterSeconds"] != 5 {
		t.Fatalf("capacity error=%#v", err)
	}
}

func receiveFrame(t *testing.T, frames <-chan []byte) []byte {
	t.Helper()
	select {
	case frame, open := <-frames:
		if !open {
			t.Fatal("SSE subscription closed before a frame was delivered")
		}
		return frame
	case <-time.After(time.Second):
		t.Fatal("timed out waiting for SSE frame")
		return nil
	}
}

func TestCancellationReleasesCapacityAndStopsLastPoller(t *testing.T) {
	events := MustNew(Options{MaxTopics: 1, MaxSubscribers: 1})
	defer events.Close()
	ctx, cancel := context.WithCancel(t.Context())
	started := make(chan struct{})
	stopped := make(chan struct{})
	subscription, err := events.Subscribe(ctx, "scan", TopicOptions{Load: func(ctx context.Context) (Snapshot, error) {
		close(started)
		<-ctx.Done()
		close(stopped)
		return Snapshot{}, ctx.Err()
	}})
	if err != nil {
		t.Fatal(err)
	}
	select {
	case <-started:
	case <-time.After(time.Second):
		t.Fatal("poller did not start")
	}
	cancel()
	select {
	case <-stopped:
	case <-time.After(time.Second):
		t.Fatal("poller did not cancel")
	}
	if _, open := <-subscription.Frames(); open {
		t.Fatal("client left registered")
	}
	subscription.Close()
	second, err := events.Subscribe(t.Context(), "next", TopicOptions{Load: func(context.Context) (Snapshot, error) {
		return Snapshot{Payload: 1, Terminal: true}, nil
	}})
	if err != nil {
		t.Fatal(err)
	}
	defer second.Close()
	if frame := string(receiveFrame(t, second.Frames())); frame != "data: 1\n\n" {
		t.Fatalf("frame=%q", frame)
	}
}

func TestRepeatedCloseWaitsForTheSameDrain(t *testing.T) {
	events := MustNew(Options{})
	started := make(chan struct{})
	release := make(chan struct{})
	_, err := events.Subscribe(t.Context(), "pending", TopicOptions{Load: func(context.Context) (Snapshot, error) {
		close(started)
		<-release
		return Snapshot{Payload: "complete", Terminal: true}, nil
	}})
	if err != nil {
		t.Fatal(err)
	}
	<-started
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	for range 3 {
		if err := events.CloseContext(ctx); !errors.Is(err, context.Canceled) {
			t.Fatalf("close error=%v", err)
		}
	}
	close(release)
	events.Close()
	select {
	case <-events.drained:
	default:
		t.Fatal("poller did not drain")
	}
}
