package playback

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"xymusic/server/internal/platform/localmedia"
	"xymusic/server/internal/shared/apperror"
)

const (
	resolvedSourceCacheTTL     = 3 * time.Second
	resolvedSourceCacheMaxSize = 4096
)

type cachedResolvedSource struct {
	source      ResolvedAudioSource
	expectedMod time.Time
	expiresAt   time.Time
}

type ResolvedAudioSource struct {
	TrackID        string
	SourcePath     string
	DurationMs     int64
	SizeBytes      int64
	ChecksumSHA256 string
	SourceKind     string
	Bitrate        int
	SampleRate     *int
}

type SourceResolver interface {
	ResolveSource(ctx context.Context, trackID string) (*ResolvedAudioSource, error)
	PublishedTrackExists(ctx context.Context, trackID string) (bool, error)
}

type PlaybackSourceResolver struct {
	pool       *pgxpool.Pool
	localMedia *localmedia.Store
	cacheMu    sync.RWMutex
	cache      map[string]cachedResolvedSource
}

func NewPlaybackSourceResolver(pool *pgxpool.Pool, localMedia *localmedia.Store) *PlaybackSourceResolver {
	return &PlaybackSourceResolver{
		pool:       pool,
		localMedia: localMedia,
		cache:      make(map[string]cachedResolvedSource),
	}
}

func (r *PlaybackSourceResolver) PublishedTrackExists(ctx context.Context, trackID string) (bool, error) {
	var exists bool
	err := r.pool.QueryRow(ctx, `
		SELECT EXISTS(
			SELECT 1 FROM tracks
			WHERE id = $1 AND status = 'READY' AND published_at IS NOT NULL
		)`, trackID).Scan(&exists)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, fmt.Errorf("check playable track: %w", err)
	}
	return exists, nil
}

func (r *PlaybackSourceResolver) ResolveSource(ctx context.Context, trackID string) (*ResolvedAudioSource, error) {
	if cached, ok := r.cachedSource(trackID); ok {
		return cached, nil
	}

	resolved, expectedMod, err := r.resolveSourceUncached(ctx, trackID)
	if err != nil {
		return nil, err
	}
	r.storeCachedSource(trackID, *resolved, expectedMod)
	return resolved, nil
}

func (r *PlaybackSourceResolver) cachedSource(trackID string) (*ResolvedAudioSource, bool) {
	r.cacheMu.RLock()
	entry, exists := r.cache[trackID]
	r.cacheMu.RUnlock()
	if !exists || !entry.expiresAt.After(time.Now()) {
		if exists {
			r.cacheMu.Lock()
			if current, ok := r.cache[trackID]; ok && !current.expiresAt.After(time.Now()) {
				delete(r.cache, trackID)
			}
			r.cacheMu.Unlock()
		}
		return nil, false
	}
	info, err := os.Stat(entry.source.SourcePath)
	if err != nil || info.IsDir() || info.Size() != entry.source.SizeBytes ||
		(!entry.expectedMod.IsZero() && info.ModTime().UnixMilli() != entry.expectedMod.UnixMilli()) {
		r.cacheMu.Lock()
		delete(r.cache, trackID)
		r.cacheMu.Unlock()
		return nil, false
	}
	copyValue := entry.source
	return &copyValue, true
}

func (r *PlaybackSourceResolver) storeCachedSource(trackID string, source ResolvedAudioSource, expectedMod time.Time) {
	now := time.Now()
	r.cacheMu.Lock()
	if r.cache == nil {
		r.cache = make(map[string]cachedResolvedSource)
	}
	if len(r.cache) >= resolvedSourceCacheMaxSize {
		for key, entry := range r.cache {
			if !entry.expiresAt.After(now) {
				delete(r.cache, key)
			}
		}
		if len(r.cache) >= resolvedSourceCacheMaxSize {
			for key := range r.cache {
				delete(r.cache, key)
				break
			}
		}
	}
	r.cache[trackID] = cachedResolvedSource{
		source:      source,
		expectedMod: expectedMod,
		expiresAt:   now.Add(resolvedSourceCacheTTL),
	}
	r.cacheMu.Unlock()
}

func (r *PlaybackSourceResolver) resolveSourceUncached(ctx context.Context, trackID string) (*ResolvedAudioSource, time.Time, error) {
	// 1. Try local music scan source
	var (
		sourceRelPath string
		rootPath      string
		checksum      string
		expectedSize  int64
		expectedMod   time.Time
		durationMs    int64
	)
	scanErr := r.pool.QueryRow(ctx, `
		SELECT s.source_path, r.path,
		       s.checksum_sha256, s.size_bytes, s.modified_at, t.duration_ms
		FROM tracks t
		JOIN local_music_source_tracks st ON st.track_id = t.id
		JOIN local_music_sources s ON s.id = st.source_id
		JOIN library_roots r ON r.id = s.root_id
		LEFT JOIN track_metadata m ON m.track_id = t.id
		WHERE t.id = $1 AND t.status = 'READY' AND t.published_at IS NOT NULL
		  AND s.status = 'READY' AND r.enabled = true
		ORDER BY CASE WHEN s.id = m.source_id THEN 0 ELSE 1 END, s.updated_at DESC, s.id ASC
		LIMIT 1`, trackID).Scan(
		&sourceRelPath,
		&rootPath,
		&checksum,
		&expectedSize,
		&expectedMod,
		&durationMs,
	)

	if scanErr == nil {
		realPath, err := secureSourcePath(rootPath, sourceRelPath)
		if err != nil {
			return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "Audio source path is invalid", nil)
		}
		info, err := os.Stat(realPath)
		if err != nil || info.IsDir() {
			return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "Audio source file is unavailable", nil)
		}
		if info.Size() != expectedSize || (!expectedMod.IsZero() && info.ModTime().UnixMilli() != expectedMod.UnixMilli()) {
			return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "Audio source file has changed", nil)
		}
		if durationMs <= 0 || expectedSize <= 0 {
			return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "Audio source metadata is incomplete", nil)
		}
		return &ResolvedAudioSource{
			TrackID:        trackID,
			SourcePath:     realPath,
			DurationMs:     durationMs,
			SizeBytes:      expectedSize,
			ChecksumSHA256: checksum,
			SourceKind:     "SCAN",
			Bitrate:        estimateBitrate(expectedSize, durationMs),
		}, expectedMod, nil
	}

	if !errors.Is(scanErr, pgx.ErrNoRows) {
		return nil, time.Time{}, fmt.Errorf("query local scan source: %w", scanErr)
	}

	// 2. Try uploaded media asset source
	var (
		storageRelPath string
		assetChecksum  *string
		assetSize      int64
		trackDuration  int64
	)
	uploadErr := r.pool.QueryRow(ctx, `
		SELECT a.storage_path, a.checksum_sha256, a.size_bytes, t.duration_ms
		FROM tracks t
		JOIN media_assets a ON a.id = t.source_asset_id
		WHERE t.id = $1 AND t.status = 'READY' AND t.published_at IS NOT NULL
		  AND a.status = 'READY' AND a.kind = 'AUDIO_SOURCE'
		ORDER BY a.updated_at DESC, a.id ASC
		LIMIT 1`, trackID).Scan(
		&storageRelPath,
		&assetChecksum,
		&assetSize,
		&trackDuration,
	)

	if uploadErr == nil {
		realPath, err := r.localMedia.ResolveAssetPath(storageRelPath)
		if err != nil {
			return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "Audio asset path is invalid", nil)
		}
		info, err := os.Stat(realPath)
		if err != nil || info.IsDir() {
			return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "Audio asset file is unavailable", nil)
		}
		if info.Size() != assetSize {
			return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "Audio asset file has changed", nil)
		}
		if trackDuration <= 0 || assetSize <= 0 {
			return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "Audio asset metadata is incomplete", nil)
		}
		return &ResolvedAudioSource{
			TrackID:        trackID,
			SourcePath:     realPath,
			DurationMs:     trackDuration,
			SizeBytes:      assetSize,
			ChecksumSHA256: pointerStringValue(assetChecksum),
			SourceKind:     "UPLOAD",
			Bitrate:        estimateBitrate(assetSize, trackDuration),
		}, time.Time{}, nil
	}

	if !errors.Is(uploadErr, pgx.ErrNoRows) {
		return nil, time.Time{}, fmt.Errorf("query uploaded source asset: %w", uploadErr)
	}

	exists, err := r.PublishedTrackExists(ctx, trackID)
	if err != nil {
		return nil, time.Time{}, err
	}
	if !exists {
		return nil, time.Time{}, apperror.NotFound("Track was not found")
	}
	return nil, time.Time{}, apperror.Unprocessable(apperror.CodeTrackNotPlayable, "No playable audio source is available", nil)
}

func estimateBitrate(sizeBytes, durationMs int64) int {
	if sizeBytes <= 0 || durationMs <= 0 {
		return 0
	}
	return max(1, int((sizeBytes*8*1000)/durationMs))
}

func pointerStringValue(value *string) string {
	if value == nil {
		return ""
	}
	return *value
}

func secureSourcePath(rootPath, sourcePath string) (string, error) {
	root, err := filepath.Abs(rootPath)
	if err != nil {
		return "", err
	}
	if filepath.IsAbs(sourcePath) {
		return "", errors.New("source path must be relative")
	}
	candidate, err := filepath.Abs(filepath.Join(root, filepath.FromSlash(sourcePath)))
	if err != nil {
		return "", err
	}
	relative, err := filepath.Rel(root, candidate)
	if err != nil || relative == ".." || strings.HasPrefix(relative, ".."+string(filepath.Separator)) {
		return "", errors.New("source path escapes root")
	}
	realRoot, err := filepath.EvalSymlinks(root)
	if err != nil {
		return "", err
	}
	realCandidate, err := filepath.EvalSymlinks(candidate)
	if err != nil {
		return "", err
	}
	realRelative, err := filepath.Rel(realRoot, realCandidate)
	if err != nil || realRelative == ".." || strings.HasPrefix(realRelative, ".."+string(filepath.Separator)) {
		return "", errors.New("source path symlink escapes root")
	}
	return candidate, nil
}
