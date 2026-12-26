package localmedia

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/google/uuid"
	"golang.org/x/sync/singleflight"

	"xymusic/server/internal/platform/fsguard"
	"xymusic/server/internal/shared/apperror"
)

const (
	uploadBufferSize   = 64 * 1024
	writeProbeInterval = 30 * time.Second
)

var (
	ErrPathTraversal = fsguard.ErrPathTraversal
	ErrSymlinkEscape = fsguard.ErrSymlinkEscape

	uploadBufferPool = sync.Pool{
		New: func() any {
			buffer := make([]byte, uploadBufferSize)
			return &buffer
		},
	}
)

type Store struct {
	assetDir       string
	maxUploadBytes int64

	probeMu        sync.Mutex
	lastWriteProbe time.Time
	probeGroup     singleflight.Group
}

func NewStore(assetDir string, maxUploadBytes int64) (*Store, error) {
	if strings.TrimSpace(assetDir) == "" {
		return nil, errors.New("media asset directory is required")
	}
	absAssetDir, err := filepath.Abs(assetDir)
	if err != nil {
		return nil, fmt.Errorf("resolve asset directory: %w", err)
	}
	if err := os.MkdirAll(absAssetDir, 0o755); err != nil {
		return nil, fmt.Errorf("initialize asset directory: %w", err)
	}
	if maxUploadBytes <= 0 {
		maxUploadBytes = 1024 * 1024 * 1024
	}
	return &Store{
		assetDir:       filepath.Clean(absAssetDir),
		maxUploadBytes: maxUploadBytes,
	}, nil
}

func (s *Store) AssetDirectory() string {
	return s.assetDir
}

func (s *Store) Ping(ctx context.Context) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	info, err := os.Stat(s.assetDir)
	if err != nil {
		return fmt.Errorf("verify asset directory: %w", err)
	}
	if !info.IsDir() {
		return errors.New("asset directory path is not a directory")
	}
	s.probeMu.Lock()
	recent := !s.lastWriteProbe.IsZero() && time.Since(s.lastWriteProbe) < writeProbeInterval
	s.probeMu.Unlock()
	if recent {
		return nil
	}
	pending := s.probeGroup.DoChan("write-probe", func() (any, error) {
		s.probeMu.Lock()
		recent := !s.lastWriteProbe.IsZero() && time.Since(s.lastWriteProbe) < writeProbeInterval
		s.probeMu.Unlock()
		if recent {
			return nil, nil
		}
		testFile := filepath.Join(s.assetDir, ".ping_"+uuid.NewString())
		if err := os.WriteFile(testFile, []byte("ok"), 0o600); err != nil {
			_ = os.Remove(testFile)
			return nil, fmt.Errorf("verify asset directory writeability: %w", err)
		}
		if err := os.Remove(testFile); err != nil && !errors.Is(err, os.ErrNotExist) {
			return nil, fmt.Errorf("cleanup asset directory ping file: %w", err)
		}
		s.probeMu.Lock()
		s.lastWriteProbe = time.Now()
		s.probeMu.Unlock()
		return nil, nil
	})
	select {
	case result := <-pending:
		return result.Err
	case <-ctx.Done():
		return ctx.Err()
	}
}

func (s *Store) ResolveAssetPath(relativePath string) (string, error) {
	resolved, err := fsguard.ResolveContained(s.assetDir, relativePath, true)
	if errors.Is(err, fsguard.ErrEmptyPath) {
		return "", apperror.Validation("path must not be empty")
	}
	return resolved, err
}

func (s *Store) CreateTempUploadFile(prefix string) (tempPath string, file *os.File, err error) {
	tempDir := filepath.Join(s.assetDir, "temp")
	if err := os.MkdirAll(tempDir, 0o755); err != nil {
		return "", nil, fmt.Errorf("create upload temp dir: %w", err)
	}
	f, err := os.CreateTemp(tempDir, prefix+"_*.partial")
	if err != nil {
		return "", nil, fmt.Errorf("create temp upload file: %w", err)
	}
	return f.Name(), f, nil
}

// WriteUploadStream writes streaming input to a temp partial file while enforcing size limit and SHA-256 validation.
func (s *Store) WriteUploadStream(
	ctx context.Context,
	reader io.Reader,
	expectedSize int64,
	expectedSHA256 string,
	targetTempPath string,
) (int64, string, error) {
	if expectedSize > s.maxUploadBytes {
		return 0, "", apperror.PayloadTooLarge("Upload size exceeds maximum allowed limit")
	}
	parentDir := filepath.Dir(targetTempPath)
	if err := os.MkdirAll(parentDir, 0o755); err != nil {
		return 0, "", fmt.Errorf("create temp directory: %w", err)
	}
	file, err := os.OpenFile(targetTempPath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return 0, "", fmt.Errorf("open upload target: %w", err)
	}

	hasher := sha256.New()
	limitReader := io.LimitReader(reader, expectedSize+1)
	writer := io.MultiWriter(file, hasher)

	bufferPtr := uploadBufferPool.Get().(*[]byte)
	buffer := *bufferPtr
	defer uploadBufferPool.Put(bufferPtr)

	var totalWritten int64
	var streamErr error
	for {
		if err := ctx.Err(); err != nil {
			streamErr = err
			break
		}
		n, readErr := limitReader.Read(buffer)
		if n > 0 {
			wN, writeErr := writer.Write(buffer[:n])
			if writeErr != nil {
				streamErr = fmt.Errorf("write upload stream: %w", writeErr)
				break
			}
			totalWritten += int64(wN)
		}
		if readErr != nil {
			if errors.Is(readErr, io.EOF) {
				break
			}
			streamErr = fmt.Errorf("read upload stream: %w", readErr)
			break
		}
	}

	if closeErr := file.Close(); closeErr != nil && streamErr == nil {
		streamErr = fmt.Errorf("close upload stream: %w", closeErr)
	}

	if streamErr != nil {
		_ = os.Remove(targetTempPath)
		return 0, "", streamErr
	}

	if expectedSize > 0 && totalWritten != expectedSize {
		_ = os.Remove(targetTempPath)
		return 0, "", apperror.Validation("Upload size does not match expected size")
	}

	calculatedChecksum := hex.EncodeToString(hasher.Sum(nil))
	if expectedSHA256 != "" && !strings.EqualFold(calculatedChecksum, expectedSHA256) {
		_ = os.Remove(targetTempPath)
		return 0, "", apperror.Validation("Upload SHA-256 checksum does not match expected checksum")
	}

	return totalWritten, calculatedChecksum, nil
}

func (s *Store) CommitUpload(ctx context.Context, tempPath string, relativeDestPath string) (string, error) {
	if err := ctx.Err(); err != nil {
		return "", err
	}
	destPath, err := s.ResolveAssetPath(relativeDestPath)
	if err != nil {
		return "", err
	}
	destDir := filepath.Dir(destPath)
	if err := os.MkdirAll(destDir, 0o755); err != nil {
		return "", fmt.Errorf("create destination directory: %w", err)
	}
	if err := os.Rename(tempPath, destPath); err != nil {
		// Try copy if rename fails across cross-device volumes
		if copyErr := copyFileAtomic(tempPath, destPath); copyErr != nil {
			return "", fmt.Errorf("commit upload file: %w", copyErr)
		}
		_ = os.Remove(tempPath)
	}
	cleanRel, _ := filepath.Rel(s.assetDir, destPath)
	return filepath.ToSlash(cleanRel), nil
}

func copyFileAtomic(src, dst string) error {
	in, err := os.Open(src)
	if err != nil {
		return err
	}
	defer in.Close()

	destDir := filepath.Dir(dst)
	tmp, err := os.CreateTemp(destDir, ".copy-*.tmp")
	if err != nil {
		return err
	}
	tmpPath := tmp.Name()
	success := false
	defer func() {
		if !success {
			_ = os.Remove(tmpPath)
		}
	}()

	if _, err := io.Copy(tmp, in); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Sync(); err != nil {
		_ = tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	if err := os.Chmod(tmpPath, 0o644); err != nil {
		return err
	}
	if err := os.Rename(tmpPath, dst); err != nil {
		return err
	}
	success = true
	return nil
}

func (s *Store) OpenAsset(relativePath string) (*os.File, error) {
	fullPath, err := s.ResolveAssetPath(relativePath)
	if err != nil {
		return nil, err
	}
	return os.Open(fullPath)
}

func (s *Store) StatAsset(relativePath string) (os.FileInfo, error) {
	fullPath, err := s.ResolveAssetPath(relativePath)
	if err != nil {
		return nil, err
	}
	return os.Stat(fullPath)
}

func (s *Store) DeleteAsset(relativePath string) error {
	fullPath, err := s.ResolveAssetPath(relativePath)
	if err != nil {
		return err
	}
	err = os.Remove(fullPath)
	if errors.Is(err, os.ErrNotExist) {
		return nil
	}
	return err
}

func (s *Store) DownloadToFile(ctx context.Context, relativePath string, targetPath string, maxBytes int64) error {
	if err := ctx.Err(); err != nil {
		return err
	}
	fullPath, err := s.ResolveAssetPath(relativePath)
	if err != nil {
		return err
	}
	src, err := os.Open(fullPath)
	if err != nil {
		return err
	}
	defer src.Close()
	destDir := filepath.Dir(targetPath)
	if err := os.MkdirAll(destDir, 0o755); err != nil {
		return err
	}
	dst, err := os.OpenFile(targetPath, os.O_CREATE|os.O_WRONLY|os.O_TRUNC, 0o600)
	if err != nil {
		return err
	}
	closed := false
	complete := false
	defer func() {
		if !closed {
			_ = dst.Close()
		}
		if !complete {
			_ = os.Remove(targetPath)
		}
	}()
	var reader io.Reader = src
	if maxBytes > 0 {
		reader = io.LimitReader(src, maxBytes)
	}
	if _, err := io.Copy(dst, reader); err != nil {
		return err
	}
	closed = true
	if err := dst.Close(); err != nil {
		return err
	}
	complete = true
	return nil
}

// CleanupExpiredTempFiles deletes orphaned temporary upload or normalization
// artifacts older than cutoff without failing the caller if missing.
func (s *Store) CleanupExpiredTempFiles(ctx context.Context, cutoff time.Time) (int64, error) {
	tempDir := filepath.Join(s.assetDir, "temp")
	entries, err := os.ReadDir(tempDir)
	if err != nil {
		if errors.Is(err, os.ErrNotExist) {
			return 0, nil
		}
		return 0, fmt.Errorf("list local media temp directory: %w", err)
	}
	var removed int64
	for _, entry := range entries {
		if ctx.Err() != nil {
			return removed, ctx.Err()
		}
		if entry.IsDir() {
			continue
		}
		name := entry.Name()
		if !strings.HasSuffix(name, ".partial") && !strings.HasPrefix(name, "norm_") {
			continue
		}
		info, infoErr := entry.Info()
		if infoErr != nil || !info.ModTime().Before(cutoff) {
			continue
		}
		if removeErr := os.Remove(filepath.Join(tempDir, name)); removeErr == nil {
			removed++
		}
	}
	return removed, nil
}

func (s *Store) Open(ctx context.Context, relativePath string) (io.ReadCloser, error) {
	if err := ctx.Err(); err != nil {
		return nil, err
	}
	return s.OpenAsset(relativePath)
}

func (s *Store) UploadFile(ctx context.Context, relativeDestPath string, sourceFilePath string, contentType string, checksum string) (int64, error) {
	if err := ctx.Err(); err != nil {
		return 0, err
	}
	destPath, err := s.ResolveAssetPath(relativeDestPath)
	if err != nil {
		return 0, err
	}
	if err := os.MkdirAll(filepath.Dir(destPath), 0o755); err != nil {
		return 0, fmt.Errorf("create dest directory: %w", err)
	}
	if err := copyFileAtomic(sourceFilePath, destPath); err != nil {
		return 0, fmt.Errorf("upload local file: %w", err)
	}
	fi, err := os.Stat(destPath)
	if err != nil {
		return 0, err
	}
	return fi.Size(), nil
}
