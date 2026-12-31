package adminsettings

import (
	"context"

	"xymusic/server/internal/config"
	"xymusic/server/internal/shared/runtimeinfo"
	"xymusic/server/internal/shared/workerinfo"
)

type RuntimeController interface {
	ActiveConfig() (config.Config, runtimeinfo.Status, bool)
	ApplySettings(context.Context, config.Config, int, func(config.Config) error) error
}

type ConfigurationStore interface {
	Save(config.Config) error
}

// Database represents the candidate connection for one settings change.
// Each check and the idempotency operation must use that same connection.
type Database interface {
	RequireAdministrator(ctx context.Context, actorID string) error
	Migrate(ctx context.Context, directory string) error
	Idempotency(encryptionSecret string) (Idempotency, error)
	Close()
}

type DatabaseFactory interface {
	Open(context.Context, config.Database) (Database, error)
}

// Store reads the active server's operational state.
type Store interface {
	ServerVersion(context.Context) (string, error)
	MigrationInformation(context.Context) string
	QueueInformation(context.Context) (QueueDTO, error)
}

// Idempotency executes an operation behind the persistent idempotency
// contract of the administrator settings module.
type Idempotency interface {
	Execute(
		ctx context.Context,
		actorID, scope, key string,
		payload any,
		operation func() (SettingsDTO, error),
	) (IdempotentSettingsResult, error)
}

type MediaStorageFactory interface {
	Open(config.MediaStorage) (MediaStorageProbe, error)
}

type MediaStorageProbe interface {
	Probe(context.Context) error
	EnsureDirectories(context.Context) error
	Close()
}

type MediaTool interface {
	Version(context.Context, string, string) (string, error)
}

// DirectoryProbe checks directory availability without exposing host handles.
type DirectoryProbe interface {
	IsDirectory(path string) (bool, error)
	Readable(path string) error
}

type RuntimePaths interface {
	Resolve(root, value string) string
	ToolPath(directory, name string) string
	ResolveRuntime(cfg config.Config, root string) (config.Config, error)
}

type WorkerMonitor interface {
	StatusForConfig(context.Context, config.Config) workerinfo.Snapshot
}

type RuntimeMetrics interface {
	Snapshot() runtimeinfo.Snapshot
}
