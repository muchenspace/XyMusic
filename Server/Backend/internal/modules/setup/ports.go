package setup

import (
	"context"
	"io/fs"

	"xymusic/server/internal/config"
)

const (
	RuntimeSourceSetup   = "setup"
	RuntimeSourceManaged = "managed"
	RuntimePhaseReady    = "READY"
)

type RuntimeSnapshot struct {
	Phase      string
	Source     string
	Generation int
	StartedAt  *string
	LastError  *string
}

type RuntimeController interface {
	Status() RuntimeSnapshot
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
	Source        ValidatedSource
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

type SourceValidator interface {
	Validate(context.Context, SourceInput, string) (ValidatedSource, error)
}

type PasswordHasher interface {
	Hash(string) (string, error)
}

// MigrationProbe validates that a directory contains readable database
// migration files.
type MigrationProbe interface {
	Validate(directory string) error
}

// ExecutableLocator resolves the running executable path when the service
// root is not supplied explicitly.
type ExecutableLocator interface {
	Executable() (string, error)
}

// FileProbe performs the read-only filesystem checks used while validating
// setup paths. It mirrors os.Stat for the metadata the service inspects.
type FileProbe interface {
	Stat(string) (fs.FileInfo, error)
}

type ValidatedSource struct {
	Name                string
	Path                string
	NormalizedPath      string
	Mode                string
	Enabled             bool
	ScanOnStartup       bool
	ScanIntervalMinutes *int
	IncludePatterns     []string
	ExcludePatterns     []string
	Status              string
}
