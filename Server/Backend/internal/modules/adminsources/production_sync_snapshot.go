package adminsources

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
)

type sourceScanSnapshot struct {
	rootPath              string
	sourcesByPath         map[string]*localSourceRecord
	legacySourcesByPath   map[string]*localSourceRecord
	renameCandidates      map[string][]*localSourceRecord
	legacyPathsOnce       sync.Once
	legacyPaths           map[string][]string
	legacyPathsErr        error
	assetsByID            map[string]sourceScanAsset
	lyricSyncSources      map[string]struct{}
	missingArtworkTracks  map[string]struct{}
	missingArtworkSources map[string]struct{}
	seenSourcesMu         sync.Mutex
	seenSourceIDs         map[string]bool
	renameClaimedIDs      map[string]struct{}
	sidecarsMu            sync.Mutex
	sidecarsByDir         map[string]*sidecarDirectoryState
	catalogMu             sync.RWMutex
	artworkMu             sync.Mutex
	artworkByChecksum     map[string]*stagedArtwork
	artistIDsByName       map[string]string
	albumIDsByKey         map[string]string
}

type sourceScanAsset struct {
	storagePath string
	sizeBytes   int64
	checksum    *string
	ready       bool
}

type sidecarDirectoryState struct {
	once   sync.Once
	byStem map[string][]string
	err    error
}

type sourceScanSnapshotContextKey struct{}

func (synchronizer *ProductionSynchronizer) PrepareScan(
	ctx context.Context,
	rootID string,
	_ string,
) (context.Context, func(), error) {
	snapshot, err := synchronizer.loadSourceScanSnapshot(ctx, rootID)
	if err != nil {
		return nil, nil, err
	}
	return context.WithValue(ctx, sourceScanSnapshotContextKey{}, snapshot), snapshot.release, nil
}

func (synchronizer *ProductionSynchronizer) loadSourceScanSnapshot(
	ctx context.Context,
	rootID string,
) (*sourceScanSnapshot, error) {
	rootPath, err := synchronizer.rootPath(ctx, rootID)
	if err != nil {
		return nil, err
	}
	snapshot := &sourceScanSnapshot{
		rootPath:              rootPath,
		sourcesByPath:         make(map[string]*localSourceRecord),
		legacySourcesByPath:   make(map[string]*localSourceRecord),
		renameCandidates:      make(map[string][]*localSourceRecord),
		assetsByID:            make(map[string]sourceScanAsset),
		lyricSyncSources:      make(map[string]struct{}),
		missingArtworkTracks:  make(map[string]struct{}),
		missingArtworkSources: make(map[string]struct{}),
		seenSourceIDs:         make(map[string]bool),
		renameClaimedIDs:      make(map[string]struct{}),
		sidecarsByDir:         make(map[string]*sidecarDirectoryState),
		artistIDsByName:       make(map[string]string),
		albumIDsByKey:         make(map[string]string),
		artworkByChecksum:     make(map[string]*stagedArtwork),
	}

	sourceRows, err := synchronizer.database.Query(ctx, `
		SELECT `+localSourceColumnsWithTrack+`
		FROM local_music_sources source
		LEFT JOIN LATERAL (
			SELECT track_id
			FROM local_music_source_tracks
			WHERE source_id = source.id
			ORDER BY track_id
			LIMIT 1
		) track_link ON true
		WHERE source.root_id = $1`, rootID)
	if err != nil {
		return nil, fmt.Errorf("preload local library sources: %w", err)
	}
	for sourceRows.Next() {
		source, scanErr := scanLocalSourceWithTrack(sourceRows)
		if scanErr != nil {
			sourceRows.Close()
			return nil, fmt.Errorf("read preloaded local library source: %w", scanErr)
		}
		sourceCopy := source
		if source.PathExact {
			snapshot.sourcesByPath[source.NormalizedPath] = &sourceCopy
		} else {
			snapshot.legacySourcesByPath[source.NormalizedPath] = &sourceCopy
		}
		snapshot.renameCandidates[source.Checksum] = append(snapshot.renameCandidates[source.Checksum], &sourceCopy)
	}
	if err := sourceRows.Err(); err != nil {
		sourceRows.Close()
		return nil, fmt.Errorf("iterate preloaded local library sources: %w", err)
	}
	sourceRows.Close()

	lyricRows, err := synchronizer.database.Query(ctx, `
		SELECT source.id
		FROM local_music_sources source
		WHERE source.root_id = $1 AND `+sourceNeedsLyricSyncSQL, rootID)
	if err != nil {
		return nil, fmt.Errorf("preload local library lyric sync state: %w", err)
	}
	for lyricRows.Next() {
		var sourceID string
		if scanErr := lyricRows.Scan(&sourceID); scanErr != nil {
			lyricRows.Close()
			return nil, fmt.Errorf("read preloaded local library lyric sync state: %w", scanErr)
		}
		snapshot.lyricSyncSources[sourceID] = struct{}{}
	}

	if err := lyricRows.Err(); err != nil {
		lyricRows.Close()
		return nil, fmt.Errorf("iterate preloaded local library lyric sync state: %w", err)
	}
	lyricRows.Close()

	if synchronizer.artworkEnabled() {
		artworkRows, err := synchronizer.database.Query(ctx, `
			SELECT DISTINCT mapping.source_id, mapping.track_id
			FROM local_music_source_tracks mapping
			JOIN local_music_sources source ON source.id = mapping.source_id
			JOIN tracks track ON track.id = mapping.track_id
			JOIN track_metadata metadata ON metadata.track_id = track.id
			JOIN albums album ON album.id = track.album_id
			LEFT JOIN media_assets asset
				ON asset.id = album.cover_asset_id AND asset.status = 'READY'
			WHERE source.root_id = $1
			  AND metadata.raw_tags->>'hasArtwork' = 'true'
			  AND asset.id IS NULL`, rootID)
		if err != nil {
			return nil, fmt.Errorf("preload local library missing artwork state: %w", err)
		}
		for artworkRows.Next() {
			var sourceID, trackID string
			if scanErr := artworkRows.Scan(&sourceID, &trackID); scanErr != nil {
				artworkRows.Close()
				return nil, fmt.Errorf("read preloaded local library missing artwork state: %w", scanErr)
			}
			snapshot.missingArtworkTracks[trackID] = struct{}{}
			snapshot.missingArtworkSources[sourceID] = struct{}{}
		}
		if err := artworkRows.Err(); err != nil {
			artworkRows.Close()
			return nil, fmt.Errorf("iterate preloaded local library missing artwork state: %w", err)
		}
		artworkRows.Close()
	}

	return snapshot, nil
}

func (snapshot *sourceScanSnapshot) release() {
	if snapshot == nil {
		return
	}
	snapshot.sourcesByPath = nil
	snapshot.legacySourcesByPath = nil
	snapshot.assetsByID = nil
	snapshot.renameCandidates = nil
	snapshot.legacyPaths = nil
	snapshot.lyricSyncSources = nil
	snapshot.missingArtworkTracks = nil
	snapshot.missingArtworkSources = nil
	snapshot.seenSourceIDs = nil
	snapshot.renameClaimedIDs = nil
	snapshot.sidecarsByDir = nil
	snapshot.artworkByChecksum = nil
	snapshot.artistIDsByName = nil
	snapshot.albumIDsByKey = nil
}

func sourceScanSnapshotFromContext(ctx context.Context) *sourceScanSnapshot {
	if ctx == nil {
		return nil
	}
	value := ctx.Value(sourceScanSnapshotContextKey{})
	snapshot, _ := value.(*sourceScanSnapshot)
	return snapshot
}

func (snapshot *sourceScanSnapshot) needsArtwork(trackID string) bool {
	if snapshot == nil || trackID == "" {
		return false
	}
	_, exists := snapshot.missingArtworkTracks[trackID]
	return exists
}

func (snapshot *sourceScanSnapshot) needsArtworkForSource(sourceID string) bool {
	if snapshot == nil || sourceID == "" {
		return false
	}
	_, exists := snapshot.missingArtworkSources[sourceID]
	return exists
}

func (snapshot *sourceScanSnapshot) findSource(pathKey string, exact bool) (localSourceRecord, bool) {
	sources := snapshot.sourcesByPath
	if !exact {
		sources = snapshot.legacySourcesByPath
	}
	if source := sources[pathKey]; source != nil {
		return *source, true
	}
	return localSourceRecord{}, false
}

func (snapshot *sourceScanSnapshot) hasLegacySources() bool {
	return snapshot != nil && len(snapshot.legacySourcesByPath) > 0
}

func (snapshot *sourceScanSnapshot) setPrecollectedLegacyPaths(paths map[string][]string, err error) {
	if snapshot == nil {
		return
	}
	snapshot.legacyPathsOnce.Do(func() {
		snapshot.legacyPaths = paths
		snapshot.legacyPathsErr = err
	})
}

func (snapshot *sourceScanSnapshot) legacyPathsFor(ctx context.Context, key string) ([]string, error) {
	if len(snapshot.legacySourcesByPath) == 0 {
		return nil, nil
	}
	// Run once per scan, and only when a file may have a legacy path and was not
	// already pre-indexed during single-pass discovery. Keep candidate names
	// only for keys that already have a catalog record.
	snapshot.legacyPathsOnce.Do(func() {
		snapshot.legacyPaths, snapshot.legacyPathsErr = collectLegacyPaths(ctx, snapshot.rootPath, func(key string) bool {
			_, exists := snapshot.legacySourcesByPath[key]
			return exists
		})
	})
	return snapshot.legacyPaths[key], snapshot.legacyPathsErr
}

func (snapshot *sourceScanSnapshot) markSourceSeen(sourceID string, verifyPath bool) {
	if snapshot == nil || sourceID == "" {
		return
	}
	snapshot.seenSourcesMu.Lock()
	snapshot.seenSourceIDs[sourceID] = snapshot.seenSourceIDs[sourceID] || verifyPath
	snapshot.seenSourcesMu.Unlock()
}

func (snapshot *sourceScanSnapshot) claimRenameCandidate(sourceID string) bool {
	if snapshot == nil || sourceID == "" {
		return true
	}
	snapshot.seenSourcesMu.Lock()
	defer snapshot.seenSourcesMu.Unlock()
	if _, claimed := snapshot.renameClaimedIDs[sourceID]; claimed {
		return false
	}
	if _, seen := snapshot.seenSourceIDs[sourceID]; seen {
		return false
	}
	snapshot.renameClaimedIDs[sourceID] = struct{}{}
	return true
}

func (snapshot *sourceScanSnapshot) releaseRenameCandidate(sourceID string) {
	if snapshot == nil || sourceID == "" {
		return
	}
	snapshot.seenSourcesMu.Lock()
	delete(snapshot.renameClaimedIDs, sourceID)
	snapshot.seenSourcesMu.Unlock()
}

func (snapshot *sourceScanSnapshot) sidecarNamesForStem(directory string, stem string) ([]string, error) {
	if snapshot == nil {
		return nil, errors.New("snapshot is required")
	}
	directory = filepath.Clean(directory)
	stem = sourcePathKey(stem)
	snapshot.sidecarsMu.Lock()
	state, exists := snapshot.sidecarsByDir[directory]
	if !exists {
		state = &sidecarDirectoryState{}
		snapshot.sidecarsByDir[directory] = state
	}
	snapshot.sidecarsMu.Unlock()

	state.once.Do(func() {
		entries, err := os.ReadDir(directory)
		if err != nil {
			state.err = err
			return
		}
		byStem := make(map[string][]string)
		for _, entry := range entries {
			if entry.IsDir() {
				continue
			}
			name := entry.Name()
			ext := strings.ToLower(filepath.Ext(name))
			if ext == ".lrc" || ext == ".txt" {
				fileStem := sourcePathKey(strings.TrimSuffix(name, filepath.Ext(name)))
				byStem[fileStem] = append(byStem[fileStem], name)
				// A localized sidecar is named <audio-stem>.<language>.<ext>.
				// Index it under the base stem too, otherwise the snapshot fast
				// path silently misses translated lyrics.
				if separator := strings.LastIndex(fileStem, "."); separator > 0 {
					byStem[fileStem[:separator]] = append(byStem[fileStem[:separator]], name)
				}
			}
		}
		state.byStem = byStem
	})

	if state.err != nil {
		return nil, state.err
	}
	return append([]string(nil), state.byStem[stem]...), nil
}

func (snapshot *sourceScanSnapshot) sourceSeen(sourceID string) bool {
	if snapshot == nil || sourceID == "" {
		return false
	}
	snapshot.seenSourcesMu.Lock()
	defer snapshot.seenSourcesMu.Unlock()
	_, seen := snapshot.seenSourceIDs[sourceID]
	return seen
}

func (snapshot *sourceScanSnapshot) artworkForChecksum(checksum string) (*stagedArtwork, bool) {
	if snapshot == nil || strings.TrimSpace(checksum) == "" {
		return nil, false
	}
	snapshot.artworkMu.Lock()
	defer snapshot.artworkMu.Unlock()
	artwork, exists := snapshot.artworkByChecksum[checksum]
	return artwork, exists
}

func (snapshot *sourceScanSnapshot) forgetArtwork(checksum string) {
	if snapshot == nil || strings.TrimSpace(checksum) == "" {
		return
	}
	snapshot.artworkMu.Lock()
	delete(snapshot.artworkByChecksum, checksum)
	snapshot.artworkMu.Unlock()
}

func (snapshot *sourceScanSnapshot) hasArtworkPath(storagePath string) bool {
	if snapshot == nil || strings.TrimSpace(storagePath) == "" {
		return false
	}
	snapshot.artworkMu.Lock()
	defer snapshot.artworkMu.Unlock()
	for _, artwork := range snapshot.artworkByChecksum {
		if artwork != nil && artwork.StoragePath == storagePath {
			return true
		}
	}
	return false
}

func (snapshot *sourceScanSnapshot) rememberArtwork(checksum string, artwork *stagedArtwork) {
	if snapshot == nil || strings.TrimSpace(checksum) == "" || artwork == nil {
		return
	}
	snapshot.artworkMu.Lock()
	if snapshot.artworkByChecksum == nil {
		snapshot.artworkByChecksum = make(map[string]*stagedArtwork)
	}
	snapshot.artworkByChecksum[checksum] = artwork
	snapshot.artworkMu.Unlock()
}

func (snapshot *sourceScanSnapshot) catalogArtist(name string) (string, bool) {
	if snapshot == nil {
		return "", false
	}
	snapshot.catalogMu.RLock()
	defer snapshot.catalogMu.RUnlock()
	id, ok := snapshot.artistIDsByName[name]
	return id, ok
}

func (snapshot *sourceScanSnapshot) catalogAlbum(key string) (string, bool) {
	if snapshot == nil {
		return "", false
	}
	snapshot.catalogMu.RLock()
	defer snapshot.catalogMu.RUnlock()
	id, ok := snapshot.albumIDsByKey[key]
	return id, ok
}

func (snapshot *sourceScanSnapshot) rememberCatalog(cache *scanCatalogCache) {
	if snapshot == nil || cache == nil {
		return
	}
	snapshot.catalogMu.Lock()
	defer snapshot.catalogMu.Unlock()
	for name, id := range cache.artistIDs {
		snapshot.artistIDsByName[name] = id
	}
	for key, id := range cache.albumIDs {
		snapshot.albumIDsByKey[key] = id
	}
}

func (snapshot *sourceScanSnapshot) forgetAlbum(albumID string) {
	if snapshot == nil {
		return
	}
	snapshot.catalogMu.Lock()
	defer snapshot.catalogMu.Unlock()
	for key, id := range snapshot.albumIDsByKey {
		if id == albumID {
			delete(snapshot.albumIDsByKey, key)
		}
	}
}
