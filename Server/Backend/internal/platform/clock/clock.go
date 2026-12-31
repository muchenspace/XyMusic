// Package clock provides the production wall-clock implementation shared by
// modules that define their own narrow Clock ports.
package clock

import (
	"context"
	"time"

	"xymusic/server/internal/shared/scheduling"
)

// System is a Clock backed by time.Now. It is stateless so the zero value is
// ready to use.
type System struct{}

func (System) Now() time.Time { return time.Now() }

func (System) Sleep(ctx context.Context, duration time.Duration) error {
	timer := time.NewTimer(duration)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return ctx.Err()
	case <-timer.C:
		return nil
	}
}

func (System) Every(period time.Duration) scheduling.Signal {
	ticker := time.NewTicker(period)
	return scheduling.Signal{C: ticker.C, Stop: ticker.Stop}
}

func (System) After(delay time.Duration) scheduling.Signal {
	timer := time.NewTimer(delay)
	return scheduling.Signal{C: timer.C, Stop: func() { timer.Stop() }}
}
