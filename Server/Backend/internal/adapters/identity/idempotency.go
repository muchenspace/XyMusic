package identityadapter

import (
	"context"
	"errors"

	"xymusic/server/internal/modules/identity"
	platformidempotency "xymusic/server/internal/platform/idempotency"
	"xymusic/server/internal/shared/identitycontract"
)

// PersistentRefreshIdempotency adapts the shared encrypted PostgreSQL
// idempotency service to the identity module's narrow refresh-token boundary.
type PersistentRefreshIdempotency struct {
	service *platformidempotency.Service
}

var _ identity.RefreshIdempotency = (*PersistentRefreshIdempotency)(nil)

func NewPersistentRefreshIdempotency(service *platformidempotency.Service) *PersistentRefreshIdempotency {
	return &PersistentRefreshIdempotency{service: service}
}

func (p *PersistentRefreshIdempotency) ExecuteRefresh(
	ctx context.Context,
	input identity.RefreshIdempotencyInput,
	operation identity.RefreshOperation,
) (identitycontract.AuthSessionDTO, bool, error) {
	if p == nil || p.service == nil {
		return identitycontract.AuthSessionDTO{}, false, errors.New("persistent refresh idempotency service is required")
	}
	result, err := platformidempotency.Execute(ctx, p.service, platformidempotency.Input{
		ActorID: input.ActorID,
		Scope:   input.Scope,
		Key:     input.Key,
		Payload: input.Payload,
	}, func() (platformidempotency.HTTPResult[identitycontract.AuthSessionDTO], error) {
		session, err := operation(ctx)
		if err != nil {
			return platformidempotency.HTTPResult[identitycontract.AuthSessionDTO]{}, err
		}
		return platformidempotency.HTTPResult[identitycontract.AuthSessionDTO]{Status: 200, Body: session}, nil
	})
	if err != nil {
		return identitycontract.AuthSessionDTO{}, false, err
	}
	return result.Body, result.Replayed, nil
}
