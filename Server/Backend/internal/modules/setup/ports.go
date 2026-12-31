package setup

import (
	"context"

	"xymusic/server/internal/config"
	"xymusic/server/internal/shared/libraryroot"
	"xymusic/server/internal/shared/runtimeinfo"
)

type RuntimeController interface {
	Status() runtimeinfo.Status
	Initialize(context.Context, config.Config, string) error
	Close(context.Context) error
}

type ConfigurationRepository interface {
	Load(context.Context) (config.Config, bool, error)
	Save(context.Context, config.Config) error
	Clear(context.Context) error
}

type DatabaseFailures interface {
	Connection(error) error
	PermissionCheck(error) error
	PermissionDenied(error) error
	Inspection(error) error
	Migration(error) error
}

type DatabaseFactory interface {
	Open(context.Context, config.Database) (InstallationDatabase, error)
}

type InstallationDatabase interface {
	Ping(context.Context) error
	CanCreateInCurrentSchema(context.Context) (bool, error)
	RunMigrations(context.Context, string) error
	Inspect(context.Context, string) (InstallationInspection, error)
	Reset(context.Context) error
	Provision(context.Context, ProvisionInput) (ProvisionedInstallation, error)
	Compensate(context.Context, ProvisionedInstallation) error
	Close()
}

type ProvisionInput struct {
	Administrator AdministratorRecord
	Source        libraryroot.Spec
}

type AdministratorRecord struct {
	Username           string
	NormalizedUsername string
	DisplayName        string
	PasswordHash       string
}

type ProvisionedInstallation struct {
	AdministratorID      string
	LibraryRootID        string
	CreatedAdministrator bool
	CreatedLibraryRoot   bool
}

type MediaStorageFactory interface {
	Open(config.MediaStorage) (SetupMediaStorage, error)
}

type SetupMediaStorage interface {
	Probe(context.Context) error
	Inspect(context.Context) (StorageInspection, error)
	EnsureDirectories(context.Context) error
	VerifyReadWrite(context.Context) error
	Clear(context.Context) error
	Close()
}

type MediaTool interface {
	Version(context.Context, string, string) (string, error)
}

type ListenerProbe interface {
	Check(context.Context, string, int) error
}

type PasswordHasher interface {
	Hash(string) (string, error)
}

// MigrationProbe validates that a directory contains readable database
// migration files.
type MigrationProbe interface {
	Validate(directory string) error
}

// InstallationFiles owns platform-specific path and executable resolution.
type InstallationFiles interface {
	Resolve(root, value string) string
	ResolveExecutable(root, value string) string
	IndexAvailable(directory string) error
	IsDirectory(path string) (bool, error)
	FindTool(directory, name string) (string, error)
	ConfiguredTool(directory, detected string) string
}
