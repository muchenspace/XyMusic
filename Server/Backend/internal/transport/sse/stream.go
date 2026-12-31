package sse

import (
	"context"
	"errors"
	"net/http"
	"time"
)

// Stream owns the client connection. The shared poller never captures the
// request or a specific response writer.
func (b *Broadcaster) Stream(ctx context.Context, writer http.ResponseWriter, key string, options TopicOptions, check func() error) error {
	flusher, ok := writer.(http.Flusher)
	if !ok {
		return errors.New("HTTP response writer does not support streaming")
	}
	subscription, err := b.Subscribe(ctx, key, options)
	if err != nil {
		return err
	}
	defer subscription.Close()
	headers := writer.Header()
	headers.Set("Content-Type", "text/event-stream; charset=utf-8")
	headers.Set("Cache-Control", "no-cache, no-transform")
	headers.Set("Connection", "keep-alive")
	headers.Set("X-Accel-Buffering", "no")
	writer.WriteHeader(http.StatusOK)
	if _, err := writer.Write(b.RetryFrame()); err != nil {
		return nil
	}
	flusher.Flush()
	ticker := time.NewTicker(15 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-ticker.C:
			if check() != nil {
				return nil
			}
		case frame, open := <-subscription.Frames():
			if !open {
				return nil
			}
			if _, err := writer.Write(frame); err != nil {
				return nil
			}
			flusher.Flush()
		}
	}
}
