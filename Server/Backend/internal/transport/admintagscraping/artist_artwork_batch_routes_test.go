package admintagscrapinghttp

import (
	"context"
	"time"

	"xymusic/server/internal/modules/admintagscraping"
)

type artistArtworkBatchAPIStub struct {
	create       func(context.Context, string, admintagscraping.CreateArtistArtworkBatchInput) (admintagscraping.ArtistArtworkBatchCreateResult, error)
	job          func(context.Context, string, *time.Time) (admintagscraping.ArtistArtworkBatchJobDTO, error)
	cancel       func(context.Context, string) (admintagscraping.ArtistArtworkBatchJobDTO, error)
	retry        func(context.Context, string) (admintagscraping.ArtistArtworkBatchJobDTO, error)
	createCalls  int
	jobCalls     int
	cancelCalls  int
	retryCalls   int
	updatedAfter *time.Time
}

func (stub *artistArtworkBatchAPIStub) Create(ctx context.Context, actorID string, input admintagscraping.CreateArtistArtworkBatchInput) (admintagscraping.ArtistArtworkBatchCreateResult, error) {
	stub.createCalls++
	if stub.create != nil {
		return stub.create(ctx, actorID, input)
	}
	return admintagscraping.ArtistArtworkBatchCreateResult{}, nil
}

func (stub *artistArtworkBatchAPIStub) Job(ctx context.Context, jobID string, updatedAfter *time.Time) (admintagscraping.ArtistArtworkBatchJobDTO, error) {
	stub.jobCalls++
	stub.updatedAfter = updatedAfter
	if stub.job != nil {
		return stub.job(ctx, jobID, updatedAfter)
	}
	return admintagscraping.ArtistArtworkBatchJobDTO{}, nil
}

func (stub *artistArtworkBatchAPIStub) Cancel(ctx context.Context, jobID string) (admintagscraping.ArtistArtworkBatchJobDTO, error) {
	stub.cancelCalls++
	if stub.cancel != nil {
		return stub.cancel(ctx, jobID)
	}
	return admintagscraping.ArtistArtworkBatchJobDTO{}, nil
}

func (stub *artistArtworkBatchAPIStub) Retry(ctx context.Context, jobID string) (admintagscraping.ArtistArtworkBatchJobDTO, error) {
	stub.retryCalls++
	if stub.retry != nil {
		return stub.retry(ctx, jobID)
	}
	return admintagscraping.ArtistArtworkBatchJobDTO{}, nil
}
