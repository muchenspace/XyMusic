package libraryadapter

import (
	"context"
	"errors"
	"time"

	"xymusic/server/internal/modules/library"
	platformidempotency "xymusic/server/internal/platform/idempotency"
	"xymusic/server/internal/shared/mutationresult"
)

type PersistentIdempotency struct {
	service *platformidempotency.Service
}

var _ library.Idempotency = (*PersistentIdempotency)(nil)

func NewPersistentIdempotency(service *platformidempotency.Service) *PersistentIdempotency {
	return &PersistentIdempotency{service: service}
}

func (adapter *PersistentIdempotency) ExecutePlayback(
	ctx context.Context,
	input library.IdempotencyInput,
	operation func() (library.HistoryItemDTO, error),
) (mutationresult.Result[library.HistoryItemDTO], error) {
	if adapter == nil || adapter.service == nil {
		return mutationresult.Result[library.HistoryItemDTO]{}, errors.New("library idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, adapter.service, platformidempotency.Input{
		ActorID: input.ActorID,
		Scope:   input.Scope,
		Key:     input.Key,
		Payload: input.Payload,
		TTL:     24 * time.Hour,
	}, func() (platformidempotency.HTTPResult[library.HistoryItemDTO], error) {
		body, err := operation()
		return platformidempotency.HTTPResult[library.HistoryItemDTO]{Status: 200, Body: body}, err
	})
	if err != nil {
		return mutationresult.Result[library.HistoryItemDTO]{}, err
	}
	return mutationresult.Result[library.HistoryItemDTO]{Body: result.Body, Replayed: result.Replayed}, nil
}
