package idempotency

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"

	"xymusic/server/internal/shared/idempotencyport"
)

var _ idempotencyport.Executor = (*Service)(nil)

// Execute preserves the encoded response and replay status across all JSON routes.
// The operation's buffer belongs to the caller and may be reused after it returns.
func (service *Service) Execute(
	ctx context.Context,
	input idempotencyport.Input,
	operation func() (idempotencyport.Response, error),
) (idempotencyport.Result, error) {
	if service == nil || operation == nil {
		return idempotencyport.Result{}, errors.New("idempotency service and operation are required")
	}
	result, err := Execute(ctx, service, Input{
		ActorID: input.ActorID, Scope: input.Scope, Key: input.Key, Payload: input.Payload,
	}, func() (HTTPResult[json.RawMessage], error) {
		response, err := operation()
		if len(response.Body) == 0 {
			response.Body = nil
		}
		return HTTPResult[json.RawMessage]{Status: response.Status, Body: response.Body}, err
	})
	if err != nil {
		return idempotencyport.Result{}, err
	}
	return idempotencyport.Result{Status: result.Status, Body: bytes.Clone(result.Body), Replayed: result.Replayed}, nil
}
