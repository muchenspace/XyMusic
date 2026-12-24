package adminmutationadapter

import (
	"context"
	"errors"
	"time"

	"xymusic/server/internal/modules/adminmutation"
	platformidempotency "xymusic/server/internal/platform/idempotency"
)

type PersistentIdempotency struct{ service *platformidempotency.Service }

func NewPersistentIdempotency(service *platformidempotency.Service) *PersistentIdempotency {
	return &PersistentIdempotency{service: service}
}

func (adapter *PersistentIdempotency) Execute(
	ctx context.Context,
	input adminmutation.IdempotencyInput,
	operation func() (adminmutation.IdempotencyResponse, error),
) (adminmutation.IdempotencyResult, error) {
	if adapter == nil || adapter.service == nil {
		return adminmutation.IdempotencyResult{}, errors.New("admin mutation idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, adapter.service, platformidempotency.Input{
		ActorID: input.ActorID, Scope: input.Scope, Key: input.Key, Payload: input.Payload, TTL: 24 * time.Hour,
	}, func() (platformidempotency.HTTPResult[rawJSON], error) {
		response, err := operation()
		return platformidempotency.HTTPResult[rawJSON]{Status: response.Status, Body: rawJSON(response.Body)}, err
	})
	if err != nil {
		return adminmutation.IdempotencyResult{}, err
	}
	return adminmutation.IdempotencyResult{Status: result.Status, Body: append([]byte(nil), result.Body...), Replayed: result.Replayed}, nil
}

type rawJSON []byte

func (message rawJSON) MarshalJSON() ([]byte, error) {
	if len(message) == 0 {
		return []byte("null"), nil
	}
	return message, nil
}

func (message *rawJSON) UnmarshalJSON(raw []byte) error {
	*message = append((*message)[:0], raw...)
	return nil
}
