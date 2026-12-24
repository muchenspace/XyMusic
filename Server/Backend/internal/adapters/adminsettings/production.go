package adminsettingsadapter

import (
	"context"
	"fmt"
	"io"
	"net/http"
	"os"

	"xymusic/server/internal/config"
	"xymusic/server/internal/modules/adminsettings"
	"xymusic/server/internal/platform/database"
	platformidempotency "xymusic/server/internal/platform/idempotency"
	"xymusic/server/internal/platform/security"
)

// ProductionDirectoryProbe implements DirectoryProbe with the os package.
type ProductionDirectoryProbe struct{}

func (ProductionDirectoryProbe) Stat(path string) (os.FileInfo, error) { return os.Stat(path) }

func (ProductionDirectoryProbe) Open(path string) (io.Closer, error) { return os.Open(path) }

type ProductionMediaStorageFactory struct{}

func (ProductionMediaStorageFactory) Open(cfg config.MediaStorage) (adminsettings.MediaStorageProbe, error) {
	return &productionMediaStorage{assetDir: cfg.AssetDirectory}, nil
}

type productionMediaStorage struct {
	assetDir string
}

func (storage *productionMediaStorage) Probe(ctx context.Context) error {
	if fi, err := os.Stat(storage.assetDir); err != nil || !fi.IsDir() {
		return fmt.Errorf("media asset directory does not exist or is not a directory: %s", storage.assetDir)
	}
	return nil
}

func (storage *productionMediaStorage) EnsureDirectories(ctx context.Context) error {
	if err := os.MkdirAll(storage.assetDir, 0755); err != nil {
		return fmt.Errorf("create media asset directory: %w", err)
	}
	return nil
}

func (storage *productionMediaStorage) Close() {}

// ProductionDatabaseFactory adapts internal/platform/database to the settings
// DatabaseFactory port.
type ProductionDatabaseFactory struct{}

func (ProductionDatabaseFactory) Open(ctx context.Context, cfg config.Database) (adminsettings.Database, error) {
	pool, err := database.Open(ctx, cfg)
	if err != nil {
		return nil, err
	}
	return &productionSettingsDatabase{pool: pool}, nil
}

type productionSettingsDatabase struct {
	pool *database.Pool
}

func (connection *productionSettingsDatabase) Migrate(ctx context.Context, directory string) error {
	return database.RunMigrations(ctx, connection.pool.Pool, directory)
}

func (connection *productionSettingsDatabase) Close() { connection.pool.Close() }

func (connection *productionSettingsDatabase) Idempotency(encryptionSecret string) (adminsettings.Idempotency, error) {
	cipher, err := security.NewPayloadCipher(encryptionSecret)
	if err != nil {
		return nil, err
	}
	return productionIdempotency{service: platformidempotency.New(connection.pool.Pool, cipher)}, nil
}

type productionIdempotency struct {
	service *platformidempotency.Service
}

func (idempotency productionIdempotency) Execute(
	ctx context.Context,
	actorID, scope, key string,
	payload any,
	operation func() (adminsettings.SettingsDTO, error),
) (adminsettings.IdempotentSettingsResult, error) {
	result, err := platformidempotency.Execute(ctx, idempotency.service, platformidempotency.Input{
		ActorID: actorID, Scope: scope, Key: key, Payload: payload,
	}, func() (platformidempotency.HTTPResult[adminsettings.SettingsDTO], error) {
		body, applyErr := operation()
		return platformidempotency.HTTPResult[adminsettings.SettingsDTO]{Status: http.StatusOK, Body: body}, applyErr
	})
	if err != nil {
		return adminsettings.IdempotentSettingsResult{}, err
	}
	return adminsettings.IdempotentSettingsResult{Status: result.Status, Body: result.Body, Replayed: result.Replayed}, nil
}
