package profileadapter

import (
	"context"
	"errors"
	"time"

	"xymusic/server/internal/modules/profile"
	platformidempotency "xymusic/server/internal/platform/idempotency"
	"xymusic/server/internal/shared/idempotencyport"
	"xymusic/server/internal/shared/identitycontract"
	"xymusic/server/internal/shared/mutationresult"
)

// PersistentIdempotency reuses the encrypted PostgreSQL idempotency store and
// keeps typed replay payloads for both profile and avatar mutations.
type PersistentIdempotency struct {
	service *platformidempotency.Service
}

var _ profile.Idempotency = (*PersistentIdempotency)(nil)

func NewPersistentIdempotency(service *platformidempotency.Service) *PersistentIdempotency {
	return &PersistentIdempotency{service: service}
}

func (adapter *PersistentIdempotency) ExecuteCurrentUser(
	ctx context.Context,
	input idempotencyport.Input,
	status int,
	operation func() (identitycontract.CurrentUserDTO, error),
) (mutationresult.Result[identitycontract.CurrentUserDTO], error) {
	if adapter == nil || adapter.service == nil {
		return mutationresult.Result[identitycontract.CurrentUserDTO]{}, errors.New("profile idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, adapter.service, platformidempotency.Input{
		ActorID: input.ActorID,
		Scope:   input.Scope,
		Key:     input.Key,
		Payload: input.Payload,
		TTL:     24 * time.Hour,
	}, func() (platformidempotency.HTTPResult[identitycontract.CurrentUserDTO], error) {
		body, err := operation()
		return platformidempotency.HTTPResult[identitycontract.CurrentUserDTO]{Status: status, Body: body}, err
	})
	if err != nil {
		return mutationresult.Result[identitycontract.CurrentUserDTO]{}, err
	}
	return mutationresult.Result[identitycontract.CurrentUserDTO]{Body: result.Body, Replayed: result.Replayed}, nil
}

func (adapter *PersistentIdempotency) ExecuteAvatarUpload(
	ctx context.Context,
	input idempotencyport.Input,
	status int,
	operation func() (profile.AvatarUploadDTO, error),
) (mutationresult.Result[profile.AvatarUploadDTO], error) {
	if adapter == nil || adapter.service == nil {
		return mutationresult.Result[profile.AvatarUploadDTO]{}, errors.New("profile idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, adapter.service, platformidempotency.Input{
		ActorID: input.ActorID,
		Scope:   input.Scope,
		Key:     input.Key,
		Payload: input.Payload,
		TTL:     24 * time.Hour,
	}, func() (platformidempotency.HTTPResult[profile.AvatarUploadDTO], error) {
		body, err := operation()
		return platformidempotency.HTTPResult[profile.AvatarUploadDTO]{Status: status, Body: body}, err
	})
	if err != nil {
		return mutationresult.Result[profile.AvatarUploadDTO]{}, err
	}
	return mutationresult.Result[profile.AvatarUploadDTO]{Body: result.Body, Replayed: result.Replayed}, nil
}
