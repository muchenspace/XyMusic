// Package sse provides shared polling for server-sent event topics. One poller
// is used per topic regardless of the number of connected HTTP clients.
package sse

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"sync"
	"time"

	"xymusic/server/internal/shared/apperror"
)

type Options struct {
	RetryInterval     time.Duration
	HeartbeatInterval time.Duration
	MaxSubscribers    int
	MaxTopics         int
}

// Snapshot describes one poll. When the data source has no cheap change
// token, the encoded payload itself serves as its identity.
type Snapshot struct {
	Payload     any
	Fingerprint string
	Terminal    bool
}

type TopicOptions struct {
	Load         func(context.Context) (Snapshot, error)
	Event        string
	PollInterval time.Duration
}

type client struct {
	frames chan []byte
	stop   func() bool
}

type Broadcaster struct {
	mu                sync.Mutex
	wg                sync.WaitGroup
	topics            map[string]*topic
	subscribers       int
	nextClientID      uint64
	retryInterval     time.Duration
	heartbeatInterval time.Duration
	maxSubscribers    int
	maxTopics         int
	closed            bool
	drained           chan struct{}
}

type topic struct {
	key             string
	options         TopicOptions
	context         context.Context
	cancel          context.CancelFunc
	clients         map[uint64]*client
	lastFingerprint string
	hasFingerprint  bool
	lastFrame       []byte
	lastHeartbeatAt time.Time
}

type Subscription struct {
	broadcaster *Broadcaster
	topic       *topic
	clientID    uint64
	frames      <-chan []byte
	once        sync.Once
}

func New(options Options) (*Broadcaster, error) {
	retryInterval := options.RetryInterval
	if retryInterval == 0 {
		retryInterval = 3 * time.Second
	}
	heartbeatInterval := options.HeartbeatInterval
	if heartbeatInterval == 0 {
		heartbeatInterval = 15 * time.Second
	}
	maxSubscribers := options.MaxSubscribers
	if maxSubscribers == 0 {
		maxSubscribers = 100
	}
	maxTopics := options.MaxTopics
	if maxTopics == 0 {
		maxTopics = 100
	}
	if err := validateDuration(retryInterval, 250*time.Millisecond, time.Minute, "retry interval"); err != nil {
		return nil, err
	}
	if err := validateDuration(heartbeatInterval, time.Second, time.Minute, "heartbeat interval"); err != nil {
		return nil, err
	}
	if maxSubscribers < 1 || maxSubscribers > 10_000 {
		return nil, errors.New("SSE maximum subscribers must be from 1 to 10000")
	}
	if maxTopics < 1 || maxTopics > 10_000 {
		return nil, errors.New("SSE maximum topics must be from 1 to 10000")
	}
	return &Broadcaster{
		topics: make(map[string]*topic), drained: make(chan struct{}), retryInterval: retryInterval,
		heartbeatInterval: heartbeatInterval, maxSubscribers: maxSubscribers, maxTopics: maxTopics,
	}, nil
}

func MustNew(options Options) *Broadcaster {
	broadcaster, err := New(options)
	if err != nil {
		panic(err)
	}
	return broadcaster
}

func (broadcaster *Broadcaster) Subscribe(
	requestContext context.Context,
	key string,
	options TopicOptions,
) (*Subscription, error) {
	if requestContext == nil || requestContext.Err() != nil {
		return nil, unavailable("The event stream request was cancelled; reconnect to continue")
	}
	if key == "" || options.Load == nil {
		return nil, errors.New("SSE topic key and loader are required")
	}
	pollInterval := options.PollInterval
	if pollInterval == 0 {
		pollInterval = 2 * time.Second
	}
	if err := validateDuration(pollInterval, 100*time.Millisecond, time.Minute, "poll interval"); err != nil {
		return nil, err
	}
	options.PollInterval = pollInterval

	broadcaster.mu.Lock()
	if broadcaster.closed {
		broadcaster.mu.Unlock()
		return nil, unavailable("The event stream service is stopping; reconnect later")
	}
	current := broadcaster.topics[key]
	if current == nil && len(broadcaster.topics) >= broadcaster.maxTopics {
		broadcaster.mu.Unlock()
		return nil, unavailable("The event stream service is busy; retry later")
	}
	if broadcaster.subscribers >= broadcaster.maxSubscribers {
		broadcaster.mu.Unlock()
		return nil, unavailable("The event stream subscriber limit was reached; retry later")
	}
	created := false
	if current == nil {
		topicContext, cancel := context.WithCancel(context.Background())
		current = &topic{
			key: key, options: options, context: topicContext, cancel: cancel,
			clients: make(map[uint64]*client), lastHeartbeatAt: time.Now(),
		}
		broadcaster.topics[key] = current
		created = true
	}
	broadcaster.nextClientID++
	clientID := broadcaster.nextClientID
	frames := make(chan []byte, 16)
	current.clients[clientID] = &client{
		frames: frames,
		stop:   context.AfterFunc(requestContext, func() { broadcaster.remove(current, clientID) }),
	}
	broadcaster.subscribers++
	if len(current.lastFrame) > 0 {
		frames <- current.lastFrame
	}
	if created {
		broadcaster.wg.Add(1)
	}
	broadcaster.mu.Unlock()

	if created {
		go broadcaster.run(current)
	}
	return &Subscription{
		broadcaster: broadcaster, topic: current, clientID: clientID, frames: frames,
	}, nil
}

func (subscription *Subscription) Frames() <-chan []byte {
	if subscription == nil {
		return nil
	}
	return subscription.frames
}

func (subscription *Subscription) Close() {
	if subscription == nil || subscription.broadcaster == nil {
		return
	}
	subscription.once.Do(func() {
		subscription.broadcaster.remove(subscription.topic, subscription.clientID)
	})
}

func (broadcaster *Broadcaster) RetryFrame() []byte {
	return []byte(fmt.Sprintf("retry: %d\n\n", broadcaster.retryInterval.Milliseconds()))
}

func (broadcaster *Broadcaster) Close() {
	_ = broadcaster.CloseContext(context.Background())
}

func (broadcaster *Broadcaster) CloseContext(ctx context.Context) error {
	if broadcaster == nil {
		return nil
	}
	broadcaster.mu.Lock()
	if !broadcaster.closed {
		broadcaster.closed = true
		for _, current := range broadcaster.topics {
			broadcaster.finishLocked(current)
		}
		go func() {
			broadcaster.wg.Wait()
			close(broadcaster.drained)
		}()
	}
	broadcaster.mu.Unlock()
	select {
	case <-broadcaster.drained:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func (broadcaster *Broadcaster) publish(current *topic, snapshot Snapshot) error {
	fingerprint := snapshot.Fingerprint
	now := time.Now()
	var payload []byte
	if fingerprint == "" || !current.hasFingerprint || fingerprint != current.lastFingerprint {
		encoded, err := json.Marshal(snapshot.Payload)
		if err != nil {
			return err
		}
		payload = encoded
		if fingerprint == "" {
			fingerprint = string(encoded)
		}
	}
	if !current.hasFingerprint || fingerprint != current.lastFingerprint {
		current.lastFingerprint = fingerprint
		current.hasFingerprint = true
		current.lastHeartbeatAt = now
		broadcaster.broadcast(current, eventFrame(current.options.Event, payload), true)
	} else if now.Sub(current.lastHeartbeatAt) >= broadcaster.heartbeatInterval {
		current.lastHeartbeatAt = now
		broadcaster.broadcast(current, []byte(fmt.Sprintf(": heartbeat %d\n\n", now.UnixMilli())), false)
	}
	return nil
}

func (broadcaster *Broadcaster) run(current *topic) {
	defer broadcaster.wg.Done()
	defer broadcaster.finish(current)
	failures := 0
	for current.context.Err() == nil {
		snapshot, err := current.options.Load(current.context)
		if err == nil {
			err = broadcaster.publish(current, snapshot)
		}
		delay := current.options.PollInterval
		if err != nil {
			failures++
			broadcaster.broadcast(current, eventFrame("error", []byte(`{"message":"事件流状态暂时不可用，正在重试。","retrying":true}`)), false)
			delay = min(30*time.Second, delay*time.Duration(1<<min(6, failures-1)))
		} else {
			if snapshot.Terminal {
				return
			}
			failures = 0
		}
		if !wait(current.context, delay) {
			return
		}
	}
}

func (broadcaster *Broadcaster) broadcast(current *topic, frame []byte, cache bool) {
	broadcaster.mu.Lock()
	defer broadcaster.mu.Unlock()
	if broadcaster.topics[current.key] != current {
		return
	}
	if cache {
		current.lastFrame = frame
	}
	for clientID, client := range current.clients {
		select {
		case client.frames <- frame:
		default:
			broadcaster.removeLocked(current, clientID)
		}
	}
}

func (broadcaster *Broadcaster) remove(current *topic, clientID uint64) {
	broadcaster.mu.Lock()
	defer broadcaster.mu.Unlock()
	broadcaster.removeLocked(current, clientID)
}

func (broadcaster *Broadcaster) removeLocked(current *topic, clientID uint64) {
	client, exists := current.clients[clientID]
	if !exists {
		return
	}
	delete(current.clients, clientID)
	client.stop()
	close(client.frames)
	broadcaster.subscribers--
	if len(current.clients) == 0 {
		broadcaster.closeTopicLocked(current)
	}
}

func (broadcaster *Broadcaster) closeTopicLocked(current *topic) {
	if broadcaster.topics[current.key] == current {
		delete(broadcaster.topics, current.key)
		current.cancel()
	}
}

func (broadcaster *Broadcaster) finish(current *topic) {
	broadcaster.mu.Lock()
	defer broadcaster.mu.Unlock()
	broadcaster.finishLocked(current)
}

func (broadcaster *Broadcaster) finishLocked(current *topic) {
	for id := range current.clients {
		broadcaster.removeLocked(current, id)
	}
}

func eventFrame(event string, payload []byte) []byte {
	frame := make([]byte, 0, len(payload)+len(event)+len("event: \ndata: \n\n"))
	if event != "" {
		frame = append(frame, "event: "...)
		frame = append(frame, event...)
		frame = append(frame, '\n')
	}
	frame = append(frame, "data: "...)
	frame = append(frame, payload...)
	return append(frame, '\n', '\n')
}

func unavailable(detail string) error {
	return apperror.New(
		apperror.CodeDependencyUnavailable,
		detail,
		apperror.WithMetadata(map[string]any{"retryAfterSeconds": 5}),
	)
}

func wait(ctx context.Context, duration time.Duration) bool {
	timer := time.NewTimer(duration)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return false
	case <-timer.C:
		return true
	}
}

func validateDuration(value, minimum, maximum time.Duration, label string) error {
	if value < minimum || value > maximum {
		return fmt.Errorf("SSE %s must be between %s and %s", label, minimum, maximum)
	}
	return nil
}
