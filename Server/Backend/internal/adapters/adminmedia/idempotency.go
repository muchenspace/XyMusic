package adminmediaadapter

import (
	"context"
	"errors"
	"time"

	"xymusic/server/internal/modules/adminmedia"
	platformidempotency "xymusic/server/internal/platform/idempotency"
	"xymusic/server/internal/shared/idempotencyport"
)

type PersistentIdempotency struct {
	service *platformidempotency.Service
}

var _ adminmedia.Idempotency = (*PersistentIdempotency)(nil)

func NewPersistentIdempotency(service *platformidempotency.Service) *PersistentIdempotency {
	return &PersistentIdempotency{service: service}
}

func (adapter *PersistentIdempotency) ExecuteReservation(
	ctx context.Context,
	input idempotencyport.Input,
	operation func() (adminmedia.UploadReservationDTO, error),
) (adminmedia.UploadReservationDTO, bool, error) {
	if adapter == nil || adapter.service == nil {
		return adminmedia.UploadReservationDTO{}, false, errors.New("admin media idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, adapter.service, platformidempotency.Input{
		ActorID: input.ActorID,
		Scope:   input.Scope,
		Key:     input.Key,
		Payload: input.Payload,
		TTL:     24 * time.Hour,
	}, func() (platformidempotency.HTTPResult[adminmedia.UploadReservationDTO], error) {
		body, operationErr := operation()
		return platformidempotency.HTTPResult[adminmedia.UploadReservationDTO]{
			Status: 201,
			Body:   body,
		}, operationErr
	})
	if err != nil {
		return adminmedia.UploadReservationDTO{}, false, err
	}
	return result.Body, result.Replayed, nil
}

func (adapter *PersistentIdempotency) ExecuteCompletion(
	ctx context.Context,
	input idempotencyport.Input,
	operation func() (adminmedia.UploadCompletionDTO, error),
) (adminmedia.UploadCompletionDTO, bool, error) {
	if adapter == nil || adapter.service == nil {
		return adminmedia.UploadCompletionDTO{}, false, errors.New("admin media idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, adapter.service, platformidempotency.Input{
		ActorID: input.ActorID,
		Scope:   input.Scope,
		Key:     input.Key,
		Payload: input.Payload,
		TTL:     24 * time.Hour,
	}, func() (platformidempotency.HTTPResult[adminmedia.UploadCompletionDTO], error) {
		body, operationErr := operation()
		return platformidempotency.HTTPResult[adminmedia.UploadCompletionDTO]{
			Status: 200,
			Body:   body,
		}, operationErr
	})
	if err != nil {
		return adminmedia.UploadCompletionDTO{}, false, err
	}
	return result.Body, result.Replayed, nil
}
