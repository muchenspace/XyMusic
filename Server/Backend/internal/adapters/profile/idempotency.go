package profileadapter

import (
	"context"
	"errors"
	"time"

	"xymusic/server/internal/modules/identity"
	"xymusic/server/internal/modules/profile"
	platformidempotency "xymusic/server/internal/platform/idempotency"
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
	input profile.IdempotencyInput,
	status int,
	operation func() (identity.CurrentUserDTO, error),
) (profile.MutationResult[identity.CurrentUserDTO], error) {
	if adapter == nil || adapter.service == nil {
		return profile.MutationResult[identity.CurrentUserDTO]{}, errors.New("profile idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, adapter.service, platformidempotency.Input{
		ActorID: input.ActorID,
		Scope:   input.Scope,
		Key:     input.Key,
		Payload: input.Payload,
		TTL:     24 * time.Hour,
	}, func() (platformidempotency.HTTPResult[identity.CurrentUserDTO], error) {
		body, err := operation()
		return platformidempotency.HTTPResult[identity.CurrentUserDTO]{Status: status, Body: body}, err
	})
	if err != nil {
		return profile.MutationResult[identity.CurrentUserDTO]{}, err
	}
	return profile.MutationResult[identity.CurrentUserDTO]{Body: result.Body, Replayed: result.Replayed}, nil
}

func (adapter *PersistentIdempotency) ExecuteAvatarUpload(
	ctx context.Context,
	input profile.IdempotencyInput,
	status int,
	operation func() (profile.AvatarUploadDTO, error),
) (profile.MutationResult[profile.AvatarUploadDTO], error) {
	if adapter == nil || adapter.service == nil {
		return profile.MutationResult[profile.AvatarUploadDTO]{}, errors.New("profile idempotency service is required")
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
		return profile.MutationResult[profile.AvatarUploadDTO]{}, err
	}
	return profile.MutationResult[profile.AvatarUploadDTO]{Body: result.Body, Replayed: result.Replayed}, nil
}
