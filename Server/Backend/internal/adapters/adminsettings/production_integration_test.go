package adminsettingsadapter

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	"xymusic/server/internal/adapters/setup"
	"xymusic/server/internal/config"
	"xymusic/server/internal/modules/adminsettings"
	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/platform/libraryfs"
	"xymusic/server/internal/platform/runtimemetrics"
	"xymusic/server/internal/platform/workerstatus"
	"xymusic/server/internal/shared/runtimeinfo"
)

func TestProductionSettingsReadAndDependencyProbes(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production settings probes")
	}
	absolute, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolute).Load()
	if err != nil {
		t.Fatal(err)
	}
	resolved, err := (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolute))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, resolved.Database)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	monitor, err := workerstatus.New(workerstatus.Options{Path: absolute + ".worker-status"})
	if err != nil {
		t.Fatal(err)
	}
	runtime := &productionSettingsRuntime{
		config: cfg,
		status: runtimeinfo.Status{Phase: runtimeinfo.PhaseReady, Source: runtimeinfo.SourceManaged, Generation: 1},
	}
	metrics, err := runtimemetrics.New(runtimemetrics.Options{})
	if err != nil {
		t.Fatal(err)
	}
	defer metrics.Close()
	service, err := adminsettings.NewService(adminsettings.ServiceDependencies{
		Databases: ProductionDatabaseFactory{},
		Runtime:   runtime, Store: NewRepository(pool), Configuration: productionNoopStore{},
		Storage: ProductionMediaStorageFactory{}, MediaTool: setupadapter.CommandMediaTool{}, Worker: monitor,
		Metrics:        metrics,
		DirectoryProbe: libraryfs.Probe{}, Paths: configstore.Paths{}, Host: configstore.Host(), Now: time.Now, DataDirectory: filepath.Dir(absolute),
		RootDirectory: filepath.Dir(absolute), ConfigurationPath: absolute,
		Listener: adminsettings.ListenerDTO{
			IPv4: adminsettings.ListenerAddressDTO{Host: cfg.HTTP.IPv4Host, Port: cfg.HTTP.IPv4Port},
			IPv6: adminsettings.ListenerAddressDTO{Host: cfg.HTTP.IPv6Host, Port: cfg.HTTP.IPv6Port},
		}, ApplicationVersion: "integration",
	})
	if err != nil {
		t.Fatal(err)
	}
	if settings, err := service.Settings(); err != nil || settings.Version != 1 || !settings.Database.PasswordConfigured {
		t.Fatalf("Settings() = %#v, %v", settings, err)
	}
	if result, err := service.TestDatabase(ctx, adminsettings.DatabaseInput{}); err != nil || !result.OK {
		t.Fatalf("TestDatabase() = %#v, %v", result, err)
	}
	if result, err := service.TestStorage(ctx, adminsettings.StorageInput{}); err != nil || !result.OK || !result.AssetDirectoryExists {
		t.Fatalf("TestStorage() = %#v, %v", result, err)
	}
	if result, err := service.TestMediaTools(ctx, adminsettings.MediaToolsInput{}); err != nil || !result.OK || len(result.Details) != 2 {
		t.Fatalf("TestMediaTools() = %#v, %v", result, err)
	}
	if result, err := service.TestLocalLibrary(ctx, nil); err != nil || !result.OK {
		t.Fatalf("TestLocalLibrary() = %#v, %v", result, err)
	}
	if result, err := service.SystemInformation(ctx); err != nil || result.DatabaseVersion == "" ||
		result.Queues.Total < 0 || result.Metrics.CollectedSince == "" || result.Metrics.Memory.RSSBytes == 0 {
		t.Fatalf("SystemInformation() = %#v, %v", result, err)
	}
}

type productionSettingsRuntime struct {
	config config.Config
	status runtimeinfo.Status
}

func (runtime *productionSettingsRuntime) ActiveConfig() (config.Config, runtimeinfo.Status, bool) {
	return runtime.config, runtime.status, true
}

func (runtime *productionSettingsRuntime) ApplySettings(_ context.Context, candidate config.Config, expected int, save func(config.Config) error) error {
	if runtime.status.Generation != expected {
		return errors.New("stale revision")
	}
	if err := save(candidate); err != nil {
		return err
	}
	runtime.config = candidate
	runtime.status.Source = runtimeinfo.SourceManaged
	runtime.status.Generation++
	return nil
}

type productionNoopStore struct{}

func (productionNoopStore) Save(config.Config) error { return nil }
