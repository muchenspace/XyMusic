// Package idempotencyport defines the contract shared by commands that return an encoded response.
package idempotencyport

import (
	"context"
	"encoding/json"
)

type Executor interface {
	Execute(context.Context, Input, func() (Response, error)) (Result, error)
}

// Input is the request context for one idempotent operation.
type Input struct {
	ActorID string
	Scope   string
	Key     string
	Payload any
}

// Response is an encoded operation result.
type Response struct {
	Status int
	Body   json.RawMessage
}

// Result is the stored or freshly produced operation result.
type Result struct {
	Status   int
	Body     json.RawMessage
	Replayed bool
}
