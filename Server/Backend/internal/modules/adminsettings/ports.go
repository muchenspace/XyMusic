package adminsettings

import (
	"context"
	"io"
	"io/fs"

	"xymusic/server/internal/config"
	"xymusic/server/internal/modules/setup"
	"xymusic/server/internal/shared/runtimeinfo"
	"xymusic/server/internal/shared/workerinfo"
)

type RuntimeController interface {
	Status() setup.RuntimeSnapshot
	ActiveConfig() (config.Config, bool)
	Initialize(context.Context, config.Config, string) error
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

// DirectoryProbe performs the read-only filesystem checks used to validate
// the local library directory.
type DirectoryProbe interface {
	Stat(string) (fs.FileInfo, error)
	Open(string) (io.Closer, error)
}

type WorkerMonitor interface {
	StatusForConfig(context.Context, config.Config) workerinfo.Snapshot
}

type RuntimeMetrics interface {
	Snapshot() runtimeinfo.Snapshot
}
