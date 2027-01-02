package adminsourcesadapter

import (
	"context"
	"errors"
	"os"
	"sync"
	"time"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/mediafile"
)

func (synchronizer *ProductionSynchronizer) PrepareFile(
	ctx context.Context,
	rootID string,
	_ string,
	file DiscoveredFile,
	seenAt time.Time,
) (any, bool, error) {
	if file.ScanError != nil {
		return nil, false, nil
	}
	metadata := file.FileInfo
	var err error
	if metadata == nil {
		metadata, err = os.Stat(file.AudioPath)
		if err != nil {
			return nil, true, err
		}
	}
	existing, found, err := synchronizer.findDiscoveredSource(ctx, rootID, file.RelativePath)
	if err != nil {
		return nil, true, err
	}
	unchanged := found && existing.matchesDiscoveredFile(file, metadata)
	needsArtwork, err := synchronizer.needsArtworkForTrack(ctx, existing.TrackID)
	if err != nil {
		return nil, true, preserveSourceAnalysisFailure(ctx, existing, file.RelativePath, err)
	}
	if unchanged && existing.Status == adminsources.SourceFileReady && existing.TrackID != nil && !needsArtwork {
		if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil {
			snapshot.markSourceSeen(existing.ID)
		}
		sidecars, needsLyricSync, err := synchronizer.prepareReusedLyrics(ctx, existing.ID, file.AudioPath)
		if err != nil {
			return nil, true, preserveSourceAnalysisFailure(ctx, existing, file.RelativePath, err)
		}
		return &preparedStandardFile{
			Metadata: metadata, Sidecars: sidecars, SidecarsReady: true,
			Existing: existing, ExistingFound: true, UnchangedReady: true,
			NeedsSidecarSync: needsLyricSync,
		}, true, nil
	}
	checksum, err := fileSHA256(file.AudioPath)
	if err != nil {
		return nil, true, preserveSourceAnalysisFailure(ctx, existing, file.RelativePath, atFileStage(adminsources.StageRead, err))
	}
	if !found {
		existing, found, err = synchronizer.findRenameCandidate(ctx, rootID, file.RelativePath, checksum, seenAt)
		if err != nil {
			return nil, true, err
		}
		needsArtwork, err = synchronizer.needsArtworkForTrack(ctx, existing.TrackID)
		if err != nil {
			return nil, true, preserveSourceAnalysisFailure(ctx, existing, file.RelativePath, err)
		}
	}
	if found && existing.Checksum == checksum && existing.Status == adminsources.SourceFileReady && existing.TrackID != nil && !needsArtwork {
		return &preparedStandardFile{Metadata: metadata, Checksum: checksum, Existing: existing, ExistingFound: true}, true, nil
	}
	probed, sidecars, err := synchronizer.prepareMetadataReads(ctx, file.AudioPath)
	if err != nil {
		return nil, true, preserveSourceAnalysisFailure(ctx, existing, file.RelativePath, err)
	}
	return &preparedStandardFile{
		Metadata: metadata, Checksum: checksum, Probed: &probed,
		Sidecars: sidecars, SidecarsReady: true,
		Existing: existing, ExistingFound: found,
	}, true, nil
}

func (synchronizer *ProductionSynchronizer) prepareReusedLyrics(ctx context.Context, sourceID, audioPath string) ([]scannedLyric, bool, error) {
	sidecars, err := readSidecarLyricsCached(sourceScanSnapshotFromContext(ctx), audioPath)
	if err != nil {
		return nil, false, atFileStage(adminsources.StageLyrics, err)
	}
	if len(sidecars) != 0 {
		return sidecars, true, nil
	}
	needsSync, err := synchronizer.sourceNeedsLyricSync(ctx, sourceID)
	return sidecars, needsSync, err
}

func (synchronizer *ProductionSynchronizer) prepareMetadataReads(
	ctx context.Context,
	path string,
) (mediafile.ProbedMetadataFile, []scannedLyric, error) {
	readContext, cancel := context.WithCancel(ctx)
	defer cancel()
	var group sync.WaitGroup
	var resultMu sync.Mutex
	var firstErr error
	var probed mediafile.ProbedMetadataFile
	var sidecars []scannedLyric
	recordError := func(err error) {
		if err == nil {
			return
		}
		resultMu.Lock()
		if firstErr == nil {
			firstErr = err
			cancel()
		}
		resultMu.Unlock()
	}
	group.Add(2)
	go func() {
		defer group.Done()
		value, err := synchronizer.probeFile(readContext, path)
		if err != nil {
			recordError(err)
			return
		}
		resultMu.Lock()
		probed = value
		resultMu.Unlock()
	}()
	go func() {
		defer group.Done()
		value, err := readSidecarLyricsCached(sourceScanSnapshotFromContext(readContext), path)
		if err != nil {
			recordError(atFileStage(adminsources.StageLyrics, err))
			return
		}
		resultMu.Lock()
		sidecars = value
		resultMu.Unlock()
	}()
	group.Wait()
	resultMu.Lock()
	err := firstErr
	resultMu.Unlock()
	if err != nil {
		return mediafile.ProbedMetadataFile{}, nil, err
	}
	return probed, sidecars, nil
}

func (synchronizer *ProductionSynchronizer) ProcessPreparedFile(
	ctx context.Context,
	rootID string,
	scanRunID string,
	file DiscoveredFile,
	seenAt time.Time,
	prepared any,
) error {
	value, ok := prepared.(*preparedStandardFile)
	if !ok || value == nil {
		return errors.New("local library prepared file has an invalid type")
	}
	stable := true
	var err error
	if !preparedStabilityWasChecked(ctx) {
		stable, err = synchronizer.preparedFileStillStable(file, value)
		if err != nil {
			err = preserveSourceAnalysisFailure(ctx, value.Existing, file.RelativePath, err)
			if scanTransactionFromContext(ctx) != nil {
				return err
			}
			return synchronizer.finishPreparedFileError(ctx, rootID, file, seenAt, err)
		}
	}
	if !stable {
		return synchronizer.ProcessFile(ctx, rootID, scanRunID, file, seenAt)
	}
	if value.UnchangedReady {
		if !value.ExistingFound {
			return errors.New("local library reusable source is missing its source record")
		}
		if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil && !value.NeedsSidecarSync {
			snapshot.markSourceSeen(value.Existing.ID)
			return nil
		}
		err := synchronizer.syncUnchangedSidecars(ctx, value.Existing, value.Sidecars, value.NeedsSidecarSync, seenAt)
		err = preserveSourceAnalysisFailure(ctx, value.Existing, file.RelativePath, err)
		return synchronizer.finishPreparedFileError(ctx, rootID, file, seenAt, err)
	}
	if scanTransactionFromContext(ctx) != nil {
		_, err := synchronizer.syncStandardFileWithOptions(ctx, rootID, scanRunID, file, seenAt, standardSyncOptions{
			Metadata: value.Metadata, Probed: value.Probed, Checksum: value.Checksum,
			Sidecars: value.Sidecars, SidecarsReady: value.SidecarsReady,
		})
		return err
	}
	return synchronizer.processStablePreparedFile(ctx, rootID, scanRunID, file, seenAt, value)
}

func (synchronizer *ProductionSynchronizer) HandlePreparedFileFailure(
	ctx context.Context,
	rootID string,
	_ string,
	file DiscoveredFile,
	seenAt time.Time,
	failure error,
) error {
	return synchronizer.finishPreparedFileError(ctx, rootID, file, seenAt, failure)
}

func (synchronizer *ProductionSynchronizer) preparedFileStillStable(
	file DiscoveredFile,
	prepared *preparedStandardFile,
) (bool, error) {
	if prepared == nil || prepared.Metadata == nil {
		return true, nil
	}
	current, err := os.Stat(file.AudioPath)
	if err != nil {
		return false, err
	}
	return current.Size() == prepared.Metadata.Size() &&
		current.ModTime().UnixMilli() == prepared.Metadata.ModTime().UnixMilli(), nil
}

func (synchronizer *ProductionSynchronizer) processStablePreparedFile(
	ctx context.Context,
	rootID string,
	scanRunID string,
	file DiscoveredFile,
	seenAt time.Time,
	prepared *preparedStandardFile,
) error {
	_, err := synchronizer.syncStandardFileWithOptions(ctx, rootID, scanRunID, file, seenAt, standardSyncOptions{
		Metadata: prepared.Metadata, Probed: prepared.Probed, Checksum: prepared.Checksum,
		Sidecars: prepared.Sidecars, SidecarsReady: prepared.SidecarsReady,
	})
	return synchronizer.finishPreparedFileError(ctx, rootID, file, seenAt, err)
}

func (synchronizer *ProductionSynchronizer) finishPreparedFileError(
	ctx context.Context,
	rootID string,
	file DiscoveredFile,
	seenAt time.Time,
	err error,
) error {
	if err == nil || errors.Is(err, context.Canceled) || errors.Is(err, adminsources.ErrScanCancelled) {
		return err
	}
	var preserved *preservedSourceFailureError
	if !errors.As(err, &preserved) {
		// A file can become unreadable before preparation has resolved its
		// catalog row. Resolve it before creating a separate failure record.
		path := sourceFailurePath(file)
		source, _, lookupErr := synchronizer.findDiscoveredSource(ctx, rootID, path)
		if lookupErr != nil {
			err = errors.Join(err, lookupErr)
		}
		if !errors.As(err, &preserved) && source.ID != "" && source.SourcePath != path {
			err = preserveSourceAnalysisFailure(ctx, source, path, err)
		}
	}
	detail := describeScanFileFailure(file, err)
	var recordErr error
	if errors.As(err, &preserved) {
		recordErr = synchronizer.recordPreservedSourceFailure(ctx, rootID, detail, preserved, seenAt)
	} else {
		recordErr = synchronizer.markSourceFailed(ctx, rootID, detail, seenAt)
	}
	return &scanFileError{detail: detail, cause: errors.Join(err, recordErr)}
}
