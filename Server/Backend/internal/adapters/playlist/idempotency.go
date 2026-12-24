package playlistadapter

import (
	"context"
	"errors"
	"time"

	"xymusic/server/internal/modules/playlist"
	platformidempotency "xymusic/server/internal/platform/idempotency"
)

type PersistentIdempotency struct {
	service *platformidempotency.Service
}

func NewPersistentIdempotency(service *platformidempotency.Service) *PersistentIdempotency {
	return &PersistentIdempotency{service: service}
}

func (adapter *PersistentIdempotency) Execute(
	ctx context.Context,
	input playlist.IdempotencyInput,
	operation func() (playlist.IdempotencyResponse, error),
) (playlist.IdempotencyResult, error) {
	if adapter == nil || adapter.service == nil {
		return playlist.IdempotencyResult{}, errors.New("playlist idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, adapter.service, platformidempotency.Input{
		ActorID: input.ActorID,
		Scope:   input.Scope,
		Key:     input.Key,
		Payload: input.Payload,
		TTL:     24 * time.Hour,
	}, func() (platformidempotency.HTTPResult[jsonRawMessage], error) {
		response, err := operation()
		return platformidempotency.HTTPResult[jsonRawMessage]{
			Status: response.Status,
			Body:   jsonRawMessage(response.Body),
		}, err
	})
	if err != nil {
		return playlist.IdempotencyResult{}, err
	}
	return playlist.IdempotencyResult{
		Status:   result.Status,
		Body:     append([]byte(nil), result.Body...),
		Replayed: result.Replayed,
	}, nil
}

// A named byte slice preserves json.RawMessage's marshal/unmarshal behavior
// through the generic shared idempotency service without exposing it there.
type jsonRawMessage []byte

func (message jsonRawMessage) MarshalJSON() ([]byte, error) {
	if len(message) == 0 {
		return []byte("null"), nil
	}
	return message, nil
}

func (message *jsonRawMessage) UnmarshalJSON(raw []byte) error {
	*message = append((*message)[:0], raw...)
	return nil
}
