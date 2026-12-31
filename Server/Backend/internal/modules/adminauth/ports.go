package adminauth

import (
	"context"

	"xymusic/server/internal/shared/identitycontract"
)

// Identity is the administrator authentication contract consumed by the
// routes layer. It is declared here so the transport file stays focused on the
// HTTP contract.
type Identity interface {
	Login(context.Context, identitycontract.LoginInput) (identitycontract.AuthSessionDTO, error)
	Refresh(context.Context, string, string) (identitycontract.RefreshResult, error)
	Authenticate(context.Context, string) (identitycontract.AuthenticatedActor, error)
	Logout(context.Context, identitycontract.AuthenticatedActor) error
	GetAuthenticatedUser(context.Context, identitycontract.AuthenticatedActor) (identitycontract.CurrentUserDTO, error)
}
