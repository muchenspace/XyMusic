package config

import (
	"encoding/json"
	"errors"
	"strconv"
	"strings"
)

var ErrNotConfigured = errors.New("xymusic is not configured")

// ApplyEnvironment applies environment overrides on top of the environment
// representation of cfg and parses the result. It is equivalent to
// Parse(ToEnvironment(cfg)) with the override keys replaced.
func (h Host) ApplyEnvironment(cfg Config, overrides map[string]string) (Config, error) {
	environment := h.ToEnvironment(cfg)
	for key, value := range overrides {
		environment[key] = value
	}
	return h.Parse(environment)
}

func (h Host) ToEnvironment(cfg Config) map[string]string {
	scanInterval := ""
	if cfg.LocalLibrary.ScanIntervalMinutes != nil {
		scanInterval = strconv.Itoa(*cfg.LocalLibrary.ScanIntervalMinutes)
	}
	scanWorkers := cfg.LocalLibrary.ScanWorkers
	if scanWorkers <= 0 {
		scanWorkers = h.defaultScanWorkers()
	}
	scanCommitWorkers := cfg.LocalLibrary.ScanCommitWorkers
	if scanCommitWorkers <= 0 {
		scanCommitWorkers = h.defaultScanCommitWorkers()
	}
	scanCommitBatchSize := cfg.LocalLibrary.ScanCommitBatchSize
	if scanCommitBatchSize <= 0 {
		scanCommitBatchSize = 32
	}
	scanProbeWorkers := cfg.LocalLibrary.ScanProbeWorkers
	if scanProbeWorkers <= 0 {
		scanProbeWorkers = h.defaultScanProbeWorkers()
	}
	batchWorkers := cfg.Scraping.BatchWorkers
	if batchWorkers <= 0 {
		batchWorkers = 8
	}
	batchClaimWindow := cfg.Scraping.BatchClaimWindow
	if batchClaimWindow < batchWorkers {
		batchClaimWindow = defaultScrapingClaimWindow(batchWorkers)
	}
	requestWorkers := cfg.Scraping.RequestWorkers
	if requestWorkers <= 0 {
		requestWorkers = 6
	}
	artworkWorkers := cfg.Scraping.ArtworkWorkers
	if artworkWorkers <= 0 {
		artworkWorkers = 2
	}
	writebackWorkers := cfg.Scraping.WritebackWorkers
	if writebackWorkers <= 0 {
		writebackWorkers = 2
	}
	artworkClaimWindow := cfg.Scraping.ArtworkClaimWindow
	if artworkClaimWindow < artworkWorkers {
		artworkClaimWindow = defaultScrapingClaimWindow(artworkWorkers)
	}
	databaseMaxConnections := int(cfg.Database.MaxConnections)
	if databaseMaxConnections <= 0 {
		databaseMaxConnections = defaultDatabaseConnections(
			scanCommitWorkers, batchWorkers, artworkWorkers, writebackWorkers,
		)
	}
	uploadTTL := cfg.MediaStorage.UploadTTLSeconds
	if uploadTTL <= 0 {
		uploadTTL = 300
	}
	streamTTL := cfg.MediaStorage.StreamTTLSeconds
	if streamTTL <= 0 {
		streamTTL = 900
	}
	include, _ := jsonStringArray(cfg.LocalLibrary.IncludePatterns)
	exclude, _ := jsonStringArray(cfg.LocalLibrary.ExcludePatterns)
	return map[string]string{
		"APP_ENV":                            string(cfg.Environment),
		"MIGRATIONS_DIRECTORY":               cfg.Paths.MigrationsDirectory,
		"ADMIN_WEB_DIRECTORY":                cfg.Paths.AdminWebDirectory,
		"MEDIA_TOOLS_DIRECTORY":              cfg.Paths.MediaToolsDirectory,
		"MEDIA_TOOLS_MODE":                   cfg.Media.Mode,
		"LOCAL_MUSIC_DIRECTORY":              cfg.Paths.LocalMusicDirectory,
		"MEDIA_ASSET_DIRECTORY":              cfg.Paths.MediaAssetDirectory,
		"HTTP_IPV4_HOST":                     cfg.HTTP.IPv4Host,
		"HTTP_IPV4_PORT":                     strconv.Itoa(cfg.HTTP.IPv4Port),
		"HTTP_IPV6_HOST":                     cfg.HTTP.IPv6Host,
		"HTTP_IPV6_PORT":                     strconv.Itoa(cfg.HTTP.IPv6Port),
		"HTTP_TRUSTED_PROXY_ADDRESSES":       strings.Join(cfg.HTTP.TrustedProxyAddresses, ","),
		"CORS_ALLOWED_ORIGINS":               strings.Join(cfg.HTTP.CORSAllowedOrigins, ","),
		"DATABASE_URL":                       cfg.Database.URL,
		"DATABASE_MAX_CONNECTIONS":           strconv.Itoa(databaseMaxConnections),
		"ACCESS_TOKEN_SECRET":                cfg.Security.AccessTokenSecret,
		"IDEMPOTENCY_ENCRYPTION_SECRET":      cfg.Security.IdempotencyEncryptionSecret,
		"CURSOR_SIGNING_SECRET":              cfg.Security.CursorSigningSecret,
		"PLAYBACK_TICKET_SECRET":             cfg.Security.PlaybackTicketSecret,
		"ACCESS_TOKEN_TTL_SECONDS":           strconv.Itoa(cfg.Security.AccessTokenTTLSeconds),
		"REFRESH_TOKEN_TTL_SECONDS":          strconv.Itoa(cfg.Security.RefreshTokenTTLSeconds),
		"MEDIA_UPLOAD_TTL_SECONDS":           strconv.Itoa(uploadTTL),
		"MEDIA_STREAM_TTL_SECONDS":           strconv.Itoa(streamTTL),
		"MEDIA_MAX_UPLOAD_BYTES":             strconv.FormatInt(cfg.MediaStorage.MaxUploadBytes, 10),
		"FFMPEG_PATH":                        cfg.Media.FFmpegPath,
		"FFPROBE_PATH":                       cfg.Media.FFprobePath,
		"LOCAL_MUSIC_SOURCE_NAME":            cfg.LocalLibrary.Name,
		"LOCAL_MUSIC_SOURCE_MODE":            cfg.LocalLibrary.Mode,
		"LOCAL_MUSIC_SOURCE_ENABLED":         strconv.FormatBool(cfg.LocalLibrary.Enabled),
		"LOCAL_MUSIC_SYNC_ON_STARTUP":        strconv.FormatBool(cfg.LocalLibrary.SyncOnStartup),
		"LOCAL_MUSIC_SCAN_INTERVAL_MINUTES":  scanInterval,
		"LOCAL_MUSIC_INCLUDE_PATTERNS":       include,
		"LOCAL_MUSIC_EXCLUDE_PATTERNS":       exclude,
		"LOCAL_MUSIC_SCAN_WORKERS":           strconv.Itoa(scanWorkers),
		"LOCAL_MUSIC_SCAN_COMMIT_WORKERS":    strconv.Itoa(scanCommitWorkers),
		"LOCAL_MUSIC_SCAN_COMMIT_BATCH_SIZE": strconv.Itoa(scanCommitBatchSize),
		"LOCAL_MUSIC_SCAN_PROBE_WORKERS":     strconv.Itoa(scanProbeWorkers),
		"TAG_SCRAPING_WORKERS":               strconv.Itoa(batchWorkers),
		"TAG_SCRAPING_CLAIM_WINDOW":          strconv.Itoa(batchClaimWindow),
		"TAG_SCRAPING_REQUEST_WORKERS":       strconv.Itoa(requestWorkers),
		"TAG_SCRAPING_ARTWORK_WORKERS":       strconv.Itoa(artworkWorkers),
		"TAG_SCRAPING_ARTWORK_CLAIM_WINDOW":  strconv.Itoa(artworkClaimWindow),
		"TAG_WRITEBACK_WORKERS":              strconv.Itoa(writebackWorkers),
		"REGISTRATION_ENABLED":               strconv.FormatBool(cfg.Registration.Enabled),
	}
}

func jsonStringArray(values []string) (string, error) {
	bytes, err := json.Marshal(values)
	return string(bytes), err
}
