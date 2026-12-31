package adminsettings

import (
	"context"
	"errors"
	"reflect"
	"strings"
	"time"

	"xymusic/server/internal/config"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/runtimeinfo"
	"xymusic/server/internal/shared/workerinfo"
)

type ServiceDependencies struct {
	Host               config.Host
	Paths              RuntimePaths
	DataDirectory      string
	Databases          DatabaseFactory
	Runtime            RuntimeController
	Store              Store
	Configuration      ConfigurationStore
	Storage            MediaStorageFactory
	MediaTool          MediaTool
	Worker             WorkerMonitor
	Metrics            RuntimeMetrics
	DirectoryProbe     DirectoryProbe
	RootDirectory      string
	ConfigurationPath  string
	Listener           ListenerDTO
	ApplicationVersion string
	StartedAt          time.Time
	Now                func() time.Time
}

type Service struct {
	policy             settingsPolicy
	paths              RuntimePaths
	dataDirectory      string
	databases          DatabaseFactory
	runtime            RuntimeController
	store              Store
	configuration      ConfigurationStore
	storage            MediaStorageFactory
	mediaTool          MediaTool
	worker             WorkerMonitor
	metrics            RuntimeMetrics
	directoryProbe     DirectoryProbe
	rootDirectory      string
	configurationPath  string
	listener           ListenerDTO
	applicationVersion string
	startedAt          time.Time
	now                func() time.Time
}

func NewService(dependencies ServiceDependencies) (*Service, error) {
	if dependencies.Databases == nil || dependencies.Runtime == nil ||
		dependencies.Store == nil || dependencies.Configuration == nil ||
		dependencies.Storage == nil || dependencies.MediaTool == nil || dependencies.Worker == nil ||
		dependencies.Metrics == nil || dependencies.DirectoryProbe == nil ||
		dependencies.Paths == nil || dependencies.Now == nil || dependencies.Host.Processors < 1 ||
		dependencies.RootDirectory == "" || dependencies.ConfigurationPath == "" || dependencies.DataDirectory == "" {
		return nil, errors.New("admin settings dependencies are required")
	}
	now := dependencies.Now
	startedAt := dependencies.StartedAt
	if startedAt.IsZero() {
		startedAt = now()
	}
	version := strings.TrimSpace(dependencies.ApplicationVersion)
	if version == "" {
		version = "development"
	}
	return &Service{
		policy:        settingsPolicy{host: dependencies.Host, toolPath: dependencies.Paths.ToolPath},
		paths:         dependencies.Paths,
		dataDirectory: dependencies.DataDirectory,
		databases:     dependencies.Databases,
		runtime:       dependencies.Runtime, store: dependencies.Store,
		configuration: dependencies.Configuration,
		storage:       dependencies.Storage, mediaTool: dependencies.MediaTool, worker: dependencies.Worker,
		metrics:        dependencies.Metrics,
		directoryProbe: dependencies.DirectoryProbe,
		rootDirectory:  dependencies.RootDirectory, configurationPath: dependencies.ConfigurationPath, listener: dependencies.Listener,
		applicationVersion: version, startedAt: startedAt, now: now,
	}, nil
}

func (service *Service) Settings() (SettingsDTO, error) {
	active, status, err := service.activeConfig()
	if err != nil {
		return SettingsDTO{}, err
	}
	return presentSettings(active, status.Generation, status.Source, service.listener)
}

func (service *Service) TestDatabase(ctx context.Context, input DatabaseInput) (TestResponse, error) {
	current, _, err := service.activeConfig()
	if err != nil {
		return TestResponse{}, err
	}
	candidate, err := service.policy.mergeDatabase(current, input)
	if err != nil {
		return TestResponse{}, err
	}
	started := service.now()
	pool, err := service.databases.Open(ctx, candidate.Database)
	if err != nil {
		return TestResponse{}, apperror.DependencyUnavailable("Database connection test failed")
	}
	pool.Close()
	latency := elapsedMilliseconds(service.now().Sub(started))
	return TestResponse{OK: true, Message: "Database connection succeeded", LatencyMS: &latency}, nil
}

func (service *Service) TestStorage(ctx context.Context, input StorageInput) (StorageTestResponse, error) {
	current, _, err := service.activeConfig()
	if err != nil {
		return StorageTestResponse{}, err
	}
	candidate, err := service.policy.mergeStorage(current, input)
	if err != nil {
		return StorageTestResponse{}, err
	}
	started := service.now()
	resolved, err := service.paths.ResolveRuntime(candidate, service.rootDirectory)
	if err != nil {
		return StorageTestResponse{}, validation(err.Error())
	}
	mediaStorage, err := service.storage.Open(resolved.MediaStorage)
	if err != nil {
		return StorageTestResponse{}, err
	}
	defer mediaStorage.Close()
	if err := mediaStorage.EnsureDirectories(ctx); err != nil {
		return StorageTestResponse{}, err
	}
	if err := mediaStorage.Probe(ctx); err != nil {
		return StorageTestResponse{}, err
	}
	return StorageTestResponse{
		OK:                   true,
		Message:              "Media storage directories are accessible",
		AssetDirectoryExists: true,
		LatencyMS:            elapsedMilliseconds(service.now().Sub(started)),
	}, nil
}

func (service *Service) TestMediaTools(ctx context.Context, input MediaToolsInput) (TestResponse, error) {
	current, _, err := service.activeConfig()
	if err != nil {
		return TestResponse{}, err
	}
	candidate, err := service.policy.mergeMediaTools(current, input)
	if err != nil {
		return TestResponse{}, err
	}
	resolved, err := service.paths.ResolveRuntime(candidate, service.rootDirectory)
	if err != nil {
		return TestResponse{}, validation(err.Error())
	}
	ffmpeg, err := service.mediaTool.Version(ctx, resolved.Media.FFmpegPath, "ffmpeg")
	if err != nil {
		return TestResponse{}, err
	}
	ffprobe, err := service.mediaTool.Version(ctx, resolved.Media.FFprobePath, "ffprobe")
	if err != nil {
		return TestResponse{}, err
	}
	return TestResponse{
		OK: true, Message: "FFmpeg tools are available", Details: []string{ffmpeg, ffprobe},
		Paths: map[string]string{"ffmpegPath": resolved.Media.FFmpegPath, "ffprobePath": resolved.Media.FFprobePath},
	}, nil
}

func (service *Service) TestLocalLibrary(_ context.Context, directory *string) (LocalLibraryTestResponse, error) {
	current, _, err := service.activeConfig()
	if err != nil {
		return LocalLibraryTestResponse{}, err
	}
	value := current.LocalLibrary.Directory
	if directory != nil {
		value = *directory
	}
	value, err = requiredText(value, 4000, "directory")
	if err != nil {
		return LocalLibraryTestResponse{}, err
	}
	value = service.paths.Resolve(service.rootDirectory, value)
	if err := service.requireDirectory(value); err != nil {
		return LocalLibraryTestResponse{}, err
	}
	return LocalLibraryTestResponse{OK: true, Message: "Music directory is readable", NormalizedPath: value}, nil
}

func (service *Service) ApplyIdempotently(
	ctx context.Context,
	actorID, key string,
	input UpdateInput,
) (IdempotentSettingsResult, error) {
	current, status, err := service.activeConfig()
	if err != nil {
		return IdempotentSettingsResult{}, err
	}
	candidate, err := service.policy.mergeSettings(current, input)
	if err != nil {
		return IdempotentSettingsResult{}, err
	}
	candidatePool, err := service.databases.Open(ctx, candidate.Database)
	if err != nil {
		return IdempotentSettingsResult{}, err
	}
	defer candidatePool.Close()
	if err := candidatePool.RequireAdministrator(ctx, actorID); err != nil {
		return IdempotentSettingsResult{}, err
	}
	resolved, err := service.paths.ResolveRuntime(candidate, service.rootDirectory)
	if err != nil {
		return IdempotentSettingsResult{}, validation(err.Error())
	}
	if !reflect.DeepEqual(current.Database, candidate.Database) {
		if err := candidatePool.Migrate(ctx, resolved.Paths.MigrationsDirectory); err != nil {
			return IdempotentSettingsResult{}, normalizeConfigurationError(err)
		}
	}
	idempotency, err := candidatePool.Idempotency(candidate.Security.IdempotencyEncryptionSecret)
	if err != nil {
		return IdempotentSettingsResult{}, err
	}
	result, err := idempotency.Execute(ctx, actorID, "admin.system.settings.apply", key, input,
		func() (SettingsDTO, error) {
			return service.apply(ctx, current, candidate, resolved, status, input.ExpectedVersion)
		})
	if err != nil {
		return IdempotentSettingsResult{}, err
	}
	return IdempotentSettingsResult{Status: result.Status, Body: result.Body, Replayed: result.Replayed}, nil
}

func (service *Service) apply(ctx context.Context, previous, candidate, resolved config.Config, status runtimeinfo.Status, expected int) (SettingsDTO, error) {
	if expected < 1 || expected != status.Generation {
		return SettingsDTO{}, apperror.Conflict(apperror.CodeVersionConflict, "System settings version is stale", map[string]any{
			"expectedVersion": expected, "currentVersion": status.Generation,
		})
	}
	changed := changedFields(previous, candidate)
	if len(changed) == 0 {
		return SettingsDTO{}, validation("At least one system setting must change")
	}
	result, err := presentSettings(candidate, expected+1, runtimeinfo.SourceManaged, service.listener)
	if err != nil {
		return SettingsDTO{}, normalizeConfigurationError(err)
	}
	if err := service.validateAffectedDependencies(ctx, previous, candidate, resolved); err != nil {
		return SettingsDTO{}, normalizeConfigurationError(err)
	}
	if err := service.runtime.ApplySettings(ctx, candidate, expected, service.configuration.Save); err != nil {
		return SettingsDTO{}, normalizeConfigurationError(err)
	}
	result.AppliedFields = changed
	return result, nil
}

func (service *Service) SystemInformation(ctx context.Context) (SystemInformationDTO, error) {
	cfg, status, err := service.activeConfig()
	if err != nil {
		return SystemInformationDTO{}, err
	}
	resolved, err := service.paths.ResolveRuntime(cfg, service.rootDirectory)
	if err != nil {
		return SystemInformationDTO{}, err
	}
	databaseVersion, err := service.store.ServerVersion(ctx)
	if err != nil {
		return SystemInformationDTO{}, err
	}
	migration := service.store.MigrationInformation(ctx)
	queues, err := service.store.QueueInformation(ctx)
	if err != nil {
		return SystemInformationDTO{}, err
	}
	var ffmpegVersion *string
	if value, versionErr := service.mediaTool.Version(ctx, resolved.Media.FFmpegPath, "ffmpeg"); versionErr == nil {
		ffmpegVersion = &value
	}
	worker := service.worker.StatusForConfig(ctx, cfg)
	return service.systemInformationDTO(status, databaseVersion, migration, ffmpegVersion, worker, queues), nil
}

func (service *Service) systemInformationDTO(
	status runtimeinfo.Status,
	databaseVersion string,
	migrationVersion string,
	ffmpegVersion *string,
	worker workerinfo.Snapshot,
	queues QueueDTO,
) SystemInformationDTO {
	uptime := service.now().Sub(service.startedAt)
	if uptime < 0 {
		uptime = 0
	}
	return SystemInformationDTO{
		ApplicationVersion: service.applicationVersion, RuntimeVersion: service.policy.host.Version,
		Platform: service.policy.host.Platform, Architecture: service.policy.host.Architecture, UptimeSeconds: int64(uptime / time.Second),
		DatabaseVersion: databaseVersion, MigrationVersion: migrationVersion, FFmpegVersion: ffmpegVersion,
		DataDirectory: service.dataDirectory, ConfigurationFile: service.configurationPath,
		ConfigurationSource: status.Source, Worker: worker, Metrics: service.metrics.Snapshot(), Queues: queues,
	}
}

func (service *Service) activeConfig() (config.Config, runtimeinfo.Status, error) {
	active, status, ok := service.runtime.ActiveConfig()
	if !ok {
		return config.Config{}, runtimeinfo.Status{}, apperror.DependencyUnavailable("The managed runtime is not available")
	}
	return active, status, nil
}

func (service *Service) validateAffectedDependencies(
	ctx context.Context,
	previous, candidate, resolved config.Config,
) error {
	if !reflect.DeepEqual(previous.MediaStorage, candidate.MediaStorage) {
		mediaStorage, err := service.storage.Open(resolved.MediaStorage)
		if err != nil {
			return err
		}
		defer mediaStorage.Close()
		if err := mediaStorage.EnsureDirectories(ctx); err != nil {
			return err
		}
		if err := mediaStorage.Probe(ctx); err != nil {
			return err
		}
	}
	if !reflect.DeepEqual(previous.Media, candidate.Media) || previous.Paths.MediaToolsDirectory != candidate.Paths.MediaToolsDirectory {
		if _, err := service.mediaTool.Version(ctx, resolved.Media.FFmpegPath, "ffmpeg"); err != nil {
			return err
		}
		if _, err := service.mediaTool.Version(ctx, resolved.Media.FFprobePath, "ffprobe"); err != nil {
			return err
		}
	}
	if previous.LocalLibrary.Directory != candidate.LocalLibrary.Directory {
		if err := service.requireDirectory(resolved.LocalLibrary.Directory); err != nil {
			return err
		}
	}
	return nil
}

func (service *Service) requireDirectory(path string) error {
	isDir, err := service.directoryProbe.IsDirectory(path)
	if err != nil || !isDir {
		return validation("Music directory is not readable")
	}
	if err := service.directoryProbe.Readable(path); err != nil {
		return validation("Music directory is not readable by the service process")
	}
	return nil
}

func normalizeConfigurationError(err error) error {
	if _, ok := apperror.As(err); ok {
		return err
	}
	return apperror.New(
		apperror.CodeDependencyUnavailable,
		"The candidate configuration could not be applied",
		apperror.WithCause(err),
	)
}

func elapsedMilliseconds(value time.Duration) int64 {
	if value < 0 {
		return 0
	}
	return value.Milliseconds()
}
