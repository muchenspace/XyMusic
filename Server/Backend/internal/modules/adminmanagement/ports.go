package adminmanagement

import (
	"context"

	"xymusic/server/internal/shared/mediadto"
)

type Store interface {
	Dashboard(context.Context) (DashboardCounts, error)
	ListUsers(context.Context, ListUsersQuery) ([]UserRecord, int, error)
	FindUser(context.Context, string, SessionQuery) (UserRecord, []SessionRecord, int, error)
	CreateUser(context.Context, CreateUserParams) (string, error)
	UpdateUser(context.Context, UpdateUserParams) error
	ResetPassword(context.Context, string, int, string) error
	RevokeSession(context.Context, string, string) error
	UpdateStatus(context.Context, string, string, int, UserStatus) error
}

type ArtworkPresenter interface {
	Artworks(context.Context, []string) (map[string]mediadto.ArtworkDTO, error)
}
