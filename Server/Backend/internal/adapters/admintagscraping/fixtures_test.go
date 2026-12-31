package admintagscrapingadapter

import (
	"context"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"xymusic/server/internal/modules/admintagscraping"
	metatags "xymusic/server/internal/shared/metadata"
)

type blockingBatchProcessor struct {
	started    chan struct{}
	release    chan struct{}
	waitCancel bool
	startOnce  sync.Once
	applyCalls atomic.Int32
}

func newBlockingBatchProcessor(waitCancel bool) *blockingBatchProcessor {
	return &blockingBatchProcessor{
		started: make(chan struct{}), release: make(chan struct{}), waitCancel: waitCancel,
	}
}

func (processor *blockingBatchProcessor) TrackMetadata(context.Context, string) (admintagscraping.TrackMetadata, error) {
	return metadataFixture(1), nil
}

func (processor *blockingBatchProcessor) TrackMetadataBatch(_ context.Context, trackIDs []string) (map[string]admintagscraping.TrackMetadata, error) {
	result := make(map[string]admintagscraping.TrackMetadata, len(trackIDs))
	for _, trackID := range trackIDs {
		result[trackID] = metadataFixture(1)
	}
	return result, nil
}

func (processor *blockingBatchProcessor) Search(ctx context.Context, _ admintagscraping.SearchInput) ([]admintagscraping.Candidate, error) {
	processor.startOnce.Do(func() { close(processor.started) })
	if processor.waitCancel {
		<-ctx.Done()
		return nil, ctx.Err()
	}
	select {
	case <-processor.release:
	case <-ctx.Done():
		return nil, ctx.Err()
	}
	return []admintagscraping.Candidate{{
		ID: "candidate", Name: "Changed", Source: admintagscraping.SourceQMusic,
		TitleScore: admintagscraping.FloatPointer(2), Score: admintagscraping.FloatPointer(4),
	}}, nil
}

func (processor *blockingBatchProcessor) Apply(context.Context, string, string, admintagscraping.ApplyInput) (admintagscraping.ApplyResult, error) {
	processor.applyCalls.Add(1)
	return admintagscraping.ApplyResult{}, nil
}

func (processor *blockingBatchProcessor) ApplyWithMetadata(ctx context.Context, actorID, trackID string, input admintagscraping.ApplyInput, _ admintagscraping.TrackMetadata) (admintagscraping.ApplyResult, error) {
	return processor.Apply(ctx, actorID, trackID, input)
}

func waitForSignal(t *testing.T, signal <-chan struct{}, failure string) {
	t.Helper()
	select {
	case <-signal:
	case <-time.After(time.Second):
		t.Fatal(failure)
	}
}

func metadataFixture(version int) admintagscraping.TrackMetadata {
	return admintagscraping.TrackMetadata{
		TrackID: "track", Version: version,
		Effective: metatags.MetadataSnapshot{
			Title: "", Credits: []metatags.MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
		},
	}
}
