package adminsourcesadapter

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"

	"xymusic/server/internal/modules/adminsources"
)

type sourceScanSnapshot struct {
	rootPath              string
	sourcesByPath         map[string]*localSourceRecord
	renameCandidates      map[string][]*localSourceRecord
	assetsByID            map[string]sourceScanAsset
	lyricSyncSources      map[string]struct{}
	missingArtworkTracks  map[string]struct{}
	missingArtworkSources map[string]struct{}
	seenSourcesMu         sync.Mutex
	seenSourceIDs         map[string]struct{}
	renameClaimedIDs      map[string]struct{}
	sidecarsMu            sync.Mutex
	sidecarsByDir         map[string]*sidecarDirectoryState
	catalogMu             sync.RWMutex
	artworkMu             sync.Mutex
	artworkByChecksum     map[string]*stagedArtwork
	artworkPathReferences map[string]int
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
		renameCandidates:      make(map[string][]*localSourceRecord),
		assetsByID:            make(map[string]sourceScanAsset),
		lyricSyncSources:      make(map[string]struct{}),
		missingArtworkTracks:  make(map[string]struct{}),
		missingArtworkSources: make(map[string]struct{}),
		seenSourceIDs:         make(map[string]struct{}),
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
		snapshot.sourcesByPath[source.NormalizedPath] = &sourceCopy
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
	snapshot.assetsByID = nil
	snapshot.renameCandidates = nil
	snapshot.lyricSyncSources = nil
	snapshot.missingArtworkTracks = nil
	snapshot.missingArtworkSources = nil
	snapshot.seenSourceIDs = nil
	snapshot.renameClaimedIDs = nil
	snapshot.sidecarsByDir = nil
	snapshot.artworkByChecksum = nil
	snapshot.artworkPathReferences = nil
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

func (snapshot *sourceScanSnapshot) findSource(pathKey string) (localSourceRecord, bool) {
	if source := snapshot.sourcesByPath[pathKey]; source != nil {
		return *source, true
	}
	return localSourceRecord{}, false
}

func (snapshot *sourceScanSnapshot) markSourceSeen(sourceID string) {
	if snapshot == nil || sourceID == "" {
		return
	}
	snapshot.seenSourcesMu.Lock()
	snapshot.seenSourceIDs[sourceID] = struct{}{}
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
	stem = adminsources.SourcePathKey(stem)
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
				fileStem := adminsources.SourcePathKey(strings.TrimSuffix(name, filepath.Ext(name)))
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

// forgetArtwork removes only the matching entry, and reports whether a worker
// still holds a staged cover for the same path under another source checksum.
func (snapshot *sourceScanSnapshot) forgetArtwork(artwork *stagedArtwork) bool {
	snapshot.artworkMu.Lock()
	defer snapshot.artworkMu.Unlock()
	if snapshot.artworkByChecksum[artwork.SourceChecksum] == artwork {
		delete(snapshot.artworkByChecksum, artwork.SourceChecksum)
		snapshot.removeArtworkPath(artwork.StoragePath)
	}
	return snapshot.artworkPathReferences[artwork.StoragePath] > 0
}

func (snapshot *sourceScanSnapshot) rememberArtwork(checksum string, artwork *stagedArtwork) {
	if snapshot == nil || strings.TrimSpace(checksum) == "" || artwork == nil {
		return
	}
	snapshot.artworkMu.Lock()
	if snapshot.artworkByChecksum == nil {
		snapshot.artworkByChecksum = make(map[string]*stagedArtwork)
	}
	if snapshot.artworkPathReferences == nil {
		snapshot.artworkPathReferences = make(map[string]int)
	}
	if previous := snapshot.artworkByChecksum[checksum]; previous != nil {
		snapshot.removeArtworkPath(previous.StoragePath)
	}
	snapshot.artworkByChecksum[checksum] = artwork
	snapshot.artworkPathReferences[artwork.StoragePath]++
	snapshot.artworkMu.Unlock()
}

func (snapshot *sourceScanSnapshot) removeArtworkPath(path string) {
	if snapshot.artworkPathReferences[path] <= 1 {
		delete(snapshot.artworkPathReferences, path)
	} else {
		snapshot.artworkPathReferences[path]--
	}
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
