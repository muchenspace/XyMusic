package app

import (
	"context"
	"errors"
	"sync"
	"time"

	"golang.org/x/sync/singleflight"

	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/platform/localmedia"
)

const readinessCacheTTL = 1500 * time.Millisecond

// dependencyReadiness checks the runtime dependencies needed to serve traffic.
type dependencyReadiness struct {
	database   *database.Pool
	localMedia *localmedia.Store

	mu        sync.Mutex
	checkedAt time.Time
	cachedErr error
	group     singleflight.Group
}

func (check *dependencyReadiness) Check(ctx context.Context) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	check.mu.Lock()
	if !check.checkedAt.IsZero() && time.Since(check.checkedAt) < readinessCacheTTL {
		err := check.cachedErr
		check.mu.Unlock()
		return err
	}
	check.mu.Unlock()

	pending := check.group.DoChan("ready", func() (any, error) {
		check.mu.Lock()
		if !check.checkedAt.IsZero() && time.Since(check.checkedAt) < readinessCacheTTL {
			err := check.cachedErr
			check.mu.Unlock()
			return nil, err
		}
		check.mu.Unlock()

		probeCtx, cancel := context.WithTimeout(context.WithoutCancel(ctx), 5*time.Second)
		defer cancel()
		errorsChannel := make(chan error, 2)
		go func() { errorsChannel <- check.database.Ping(probeCtx) }()
		go func() { errorsChannel <- check.localMedia.Ping(probeCtx) }()
		var probeErr error
		for range 2 {
			if err := <-errorsChannel; err != nil {
				probeErr = errors.Join(errors.New("runtime dependency is unavailable"), err)
				break
			}
		}
		check.mu.Lock()
		check.checkedAt = time.Now()
		check.cachedErr = probeErr
		check.mu.Unlock()
		return nil, probeErr
	})
	select {
	case result := <-pending:
		return result.Err
	case <-ctx.Done():
		return ctx.Err()
	}
}
