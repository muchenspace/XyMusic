package configstore

import (
	"bufio"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"xymusic/server/internal/config"
)

type Store struct {
	Path string
}

func NewStore(path string) *Store { return &Store{Path: path} }

// Recover completes or rolls back an interrupted atomic configuration write
// and re-applies sensitive-file permissions to an existing valid file.
func (s *Store) Recover() error {
	next := s.Path + ".next"
	backup := s.Path + ".backup"
	if validConfigurationFile(s.Path) {
		_ = os.Remove(next)
		_ = os.Remove(backup)
		return protectSensitiveFile(s.Path)
	}
	replacement := ""
	if validConfigurationFile(next) {
		replacement = next
	} else if validConfigurationFile(backup) {
		replacement = backup
	}
	if replacement == "" {
		return nil
	}
	if err := protectSensitiveFile(replacement); err != nil {
		return err
	}
	_ = os.Remove(s.Path)
	if err := os.Rename(replacement, s.Path); err != nil {
		return err
	}
	_ = os.Remove(next)
	_ = os.Remove(backup)
	return protectSensitiveFile(s.Path)
}

func (s *Store) Clear() error {
	var failures []error
	for _, path := range []string{s.Path, s.Path + ".next", s.Path + ".backup"} {
		if err := os.Remove(path); err != nil && !errors.Is(err, os.ErrNotExist) {
			failures = append(failures, err)
		}
	}
	return errors.Join(failures...)
}

func (s *Store) Load() (config.Config, error) {
	values, err := ReadEnvironmentFile(s.Path)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return config.Config{}, config.ErrNotConfigured
		}
		return config.Config{}, fmt.Errorf("read backend configuration: %w", err)
	}
	if len(values) == 0 {
		return config.Config{}, config.ErrNotConfigured
	}
	if strings.TrimSpace(values["DATABASE_URL"]) == "" {
		return config.Config{}, errors.New("backend .env must contain DATABASE_URL")
	}
	cfg, err := config.Parse(values)
	if err != nil {
		return config.Config{}, fmt.Errorf("backend .env is invalid: %w", err)
	}
	return cfg, nil
}

func ReadEnvironmentFile(path string) (map[string]string, error) {
	file, err := os.Open(path)
	if err != nil {
		return nil, err
	}
	defer file.Close()

	result := make(map[string]string)
	scanner := bufio.NewScanner(file)
	buffer := make([]byte, 64*1024)
	scanner.Buffer(buffer, 1024*1024)
	lineNumber := 0
	for scanner.Scan() {
		lineNumber++
		line := strings.TrimSpace(strings.TrimPrefix(scanner.Text(), "\ufeff"))
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		line = strings.TrimSpace(strings.TrimPrefix(line, "export "))
		separator := strings.IndexByte(line, '=')
		if separator <= 0 {
			return nil, fmt.Errorf("backend .env line %d is invalid", lineNumber)
		}
		key := strings.TrimSpace(line[:separator])
		if !validEnvironmentKey(key) {
			return nil, fmt.Errorf("backend .env line %d is invalid", lineNumber)
		}
		parsed, err := parseEnvironmentValue(strings.TrimSpace(line[separator+1:]), lineNumber)
		if err != nil {
			return nil, err
		}
		result[key] = parsed
	}
	if err := scanner.Err(); err != nil {
		return nil, err
	}
	return result, nil
}

func (s *Store) Save(cfg config.Config) error {
	values := config.ToEnvironment(cfg)
	keys := []string{
		"APP_ENV", "MIGRATIONS_DIRECTORY", "ADMIN_WEB_DIRECTORY", "MEDIA_TOOLS_DIRECTORY",
		"MEDIA_TOOLS_MODE", "LOCAL_MUSIC_DIRECTORY", "MEDIA_ASSET_DIRECTORY",
		"HTTP_IPV4_HOST", "HTTP_IPV4_PORT", "HTTP_IPV6_HOST", "HTTP_IPV6_PORT",
		"HTTP_TRUSTED_PROXY_ADDRESSES", "DATABASE_URL", "DATABASE_MAX_CONNECTIONS",
		"ACCESS_TOKEN_SECRET", "IDEMPOTENCY_ENCRYPTION_SECRET", "CURSOR_SIGNING_SECRET", "PLAYBACK_TICKET_SECRET",
		"ACCESS_TOKEN_TTL_SECONDS", "REFRESH_TOKEN_TTL_SECONDS",
		"MEDIA_UPLOAD_TTL_SECONDS", "MEDIA_STREAM_TTL_SECONDS", "MEDIA_MAX_UPLOAD_BYTES",
		"FFMPEG_PATH", "FFPROBE_PATH",
		"LOCAL_MUSIC_SOURCE_NAME", "LOCAL_MUSIC_SOURCE_MODE", "LOCAL_MUSIC_SOURCE_ENABLED",
		"LOCAL_MUSIC_SYNC_ON_STARTUP", "LOCAL_MUSIC_SCAN_INTERVAL_MINUTES",
		"LOCAL_MUSIC_INCLUDE_PATTERNS", "LOCAL_MUSIC_EXCLUDE_PATTERNS",
		"LOCAL_MUSIC_SCAN_WORKERS", "LOCAL_MUSIC_SCAN_COMMIT_WORKERS",
		"LOCAL_MUSIC_SCAN_COMMIT_BATCH_SIZE", "LOCAL_MUSIC_SCAN_PROBE_WORKERS",
		"TAG_SCRAPING_WORKERS", "TAG_SCRAPING_REQUEST_WORKERS", "TAG_SCRAPING_CLAIM_WINDOW",
		"TAG_SCRAPING_ARTWORK_WORKERS", "TAG_SCRAPING_ARTWORK_CLAIM_WINDOW", "TAG_WRITEBACK_WORKERS",
		"REGISTRATION_ENABLED",
	}
	var content strings.Builder
	for _, key := range keys {
		content.WriteString(key)
		content.WriteByte('=')
		content.WriteString(strconv.Quote(values[key]))
		content.WriteByte('\n')
	}
	return atomicWrite(s.Path, []byte(content.String()))
}

func parseEnvironmentValue(value string, line int) (string, error) {
	if strings.HasPrefix(value, "\"") {
		parsed, err := strconv.Unquote(value)
		if err != nil {
			return "", fmt.Errorf("backend .env line %d contains an invalid quoted value", line)
		}
		return parsed, nil
	}
	if strings.HasPrefix(value, "'") {
		if len(value) < 2 || !strings.HasSuffix(value, "'") {
			return "", fmt.Errorf("backend .env line %d contains an invalid quoted value", line)
		}
		return value[1 : len(value)-1], nil
	}
	if comment := strings.Index(value, " #"); comment >= 0 {
		value = value[:comment]
	}
	return strings.TrimSpace(value), nil
}

func validEnvironmentKey(key string) bool {
	if key == "" || !((key[0] >= 'A' && key[0] <= 'Z') || (key[0] >= 'a' && key[0] <= 'z') || key[0] == '_') {
		return false
	}
	for index := 1; index < len(key); index++ {
		character := key[index]
		if !((character >= 'A' && character <= 'Z') || (character >= 'a' && character <= 'z') || (character >= '0' && character <= '9') || character == '_') {
			return false
		}
	}
	return true
}

func atomicWrite(path string, content []byte) error {
	directory := filepath.Dir(path)
	if err := os.MkdirAll(directory, 0o755); err != nil {
		return err
	}
	next := path + ".next"
	backup := path + ".backup"
	_ = os.Remove(next)
	file, err := os.OpenFile(next, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0o600)
	if err != nil {
		return err
	}
	if _, err = file.Write(content); err == nil {
		err = file.Sync()
	}
	closeErr := file.Close()
	if err == nil {
		err = closeErr
	}
	if err != nil {
		_ = os.Remove(next)
		return err
	}
	if err := protectSensitiveFile(next); err != nil {
		_ = os.Remove(next)
		return err
	}
	_, statErr := os.Stat(path)
	exists := statErr == nil
	if exists {
		_ = os.Remove(backup)
		if err := os.Rename(path, backup); err != nil {
			_ = os.Remove(next)
			return err
		}
	}
	if err := os.Rename(next, path); err != nil {
		if exists {
			_ = os.Rename(backup, path)
		}
		_ = os.Remove(next)
		return err
	}
	_ = os.Remove(backup)
	return nil
}

func validConfigurationFile(path string) bool {
	values, err := ReadEnvironmentFile(path)
	if err != nil || len(values) == 0 || strings.TrimSpace(values["DATABASE_URL"]) == "" {
		return false
	}
	_, err = config.Parse(values)
	return err == nil
}
