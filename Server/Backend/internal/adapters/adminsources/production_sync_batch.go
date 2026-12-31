package adminsourcesadapter

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/libraryfs"
)

func (synchronizer *ProductionSynchronizer) ProcessPreparedFileBatch(
	ctx context.Context,
	rootID string,
	scanRunID string,
	batch []PreparedScanBatchFile,
	seenAt time.Time,
) []error {
	result := make([]error, len(batch))
	if len(batch) == 0 {
		return result
	}

	// Only stable, non-reusable standard files share a transaction.
	// Mixed batches partition out reusable/changed items instead of
	// forcing the entire batch back onto per-file transactions.
	batchIndices, preparedFiles, individualIndices := synchronizer.partitionPreparedBatchItems(batch)
	if len(batchIndices) <= 1 {
		return synchronizer.processPreparedFilesIndividually(ctx, rootID, scanRunID, batch, seenAt)
	}
	synchronizer.commitPreparedBatchSlice(ctx, rootID, scanRunID, batch, batchIndices, preparedFiles, seenAt, result)
	for _, index := range individualIndices {
		item := batch[index]
		result[index] = synchronizer.ProcessPreparedFile(ctx, rootID, scanRunID, item.File, seenAt, item.Prepared)
	}
	return result
}

func (synchronizer *ProductionSynchronizer) partitionPreparedBatchItems(
	batch []PreparedScanBatchFile,
) (batchIndices []int, preparedFiles []*preparedStandardFile, individualIndices []int) {
	batchIndices = make([]int, 0, len(batch))
	preparedFiles = make([]*preparedStandardFile, 0, len(batch))
	for index, item := range batch {
		prepared, ok := item.Prepared.(*preparedStandardFile)
		if !ok || prepared == nil || prepared.UnchangedReady || prepared.Probed == nil ||
			(prepared.ExistingFound && prepared.Existing.NormalizedPath != libraryfs.SourcePathKey(item.File.RelativePath)) {
			individualIndices = append(individualIndices, index)
			continue
		}
		stable, err := synchronizer.preparedFileStillStable(item.File, prepared)
		if err != nil || !stable {
			individualIndices = append(individualIndices, index)
			continue
		}
		batchIndices = append(batchIndices, index)
		preparedFiles = append(preparedFiles, prepared)
	}
	return batchIndices, preparedFiles, individualIndices
}

func (synchronizer *ProductionSynchronizer) commitPreparedBatchSlice(
	ctx context.Context,
	rootID string,
	scanRunID string,
	batch []PreparedScanBatchFile,
	batchIndices []int,
	preparedFiles []*preparedStandardFile,
	seenAt time.Time,
	result []error,
) {
	transaction, err := synchronizer.database.Begin(ctx)
	if err != nil {
		for _, index := range batchIndices {
			item := batch[index]
			result[index] = synchronizer.ProcessPreparedFile(ctx, rootID, scanRunID, item.File, seenAt, item.Prepared)
		}
		return
	}
	defer transaction.Rollback(context.WithoutCancel(ctx))
	batchCatalog := newScanCatalogCache()
	batchContext := withPreparedStabilityChecked(withScanBatchCatalog(withScanTransaction(ctx, transaction), batchCatalog))

	for batchPos, index := range batchIndices {
		item := batch[index]
		if err := ctx.Err(); err != nil {
			synchronizer.abortPreparedFileBatch(ctx, rootID, batch, batchIndices, seenAt, transaction, result, err)
			return
		}
		// A savepoint isolates one bad file while allowing the remaining files
		// to share the transaction and its catalog/index work.
		savepoint := fmt.Sprintf("xymusic_scan_file_%d", batchPos)
		if _, err := transaction.Exec(batchContext, "SAVEPOINT "+savepoint); err != nil {
			batchErr := fmt.Errorf("create prepared local library scan savepoint: %w", err)
			synchronizer.abortPreparedFileBatch(ctx, rootID, batch, batchIndices, seenAt, transaction, result, batchErr)
			return
		}
		result[index] = synchronizer.ProcessPreparedFile(
			batchContext, rootID, scanRunID, item.File, seenAt, preparedFiles[batchPos],
		)
		if result[index] != nil {
			if rollbackErr := rollbackScanSavepoint(batchContext, transaction, savepoint); rollbackErr != nil {
				batchErr := errors.Join(result[index], rollbackErr)
				synchronizer.abortPreparedFileBatch(ctx, rootID, batch, batchIndices, seenAt, transaction, result, batchErr)
				return
			}
			continue
		}
		if _, releaseErr := transaction.Exec(batchContext, "RELEASE SAVEPOINT "+savepoint); releaseErr != nil {
			result[index] = releaseErr
			if rollbackErr := rollbackScanSavepoint(batchContext, transaction, savepoint); rollbackErr != nil {
				batchErr := errors.Join(result[index], rollbackErr)
				synchronizer.abortPreparedFileBatch(ctx, rootID, batch, batchIndices, seenAt, transaction, result, batchErr)
				return
			}
		}
	}
	if err := transaction.Commit(ctx); err != nil {
		batchErr := fmt.Errorf("commit prepared local library scan batch: %w", err)
		synchronizer.abortPreparedFileBatch(ctx, rootID, batch, batchIndices, seenAt, transaction, result, batchErr)
		return
	}
	if snapshot := sourceScanSnapshotFromContext(ctx); snapshot != nil {
		snapshot.rememberCatalog(batchCatalog)
	}
	for _, index := range batchIndices {
		item := batch[index]
		if result[index] != nil && !errors.Is(result[index], context.Canceled) && !errors.Is(result[index], adminsources.ErrScanCancelled) {
			result[index] = synchronizer.finishPreparedFileError(ctx, rootID, item.File, seenAt, result[index])
		}
	}
}

func (synchronizer *ProductionSynchronizer) abortPreparedFileBatch(
	ctx context.Context,
	rootID string,
	batch []PreparedScanBatchFile,
	indices []int,
	seenAt time.Time,
	transaction pgx.Tx,
	result []error,
	batchErr error,
) []error {
	fillUncommittedBatchErrors(result, indices, batchErr)
	cleanupContext := context.WithoutCancel(ctx)
	_ = transaction.Rollback(cleanupContext)
	for _, index := range indices {
		item := batch[index]
		if result[index] == nil || errors.Is(result[index], context.Canceled) || errors.Is(result[index], adminsources.ErrScanCancelled) {
			continue
		}
		result[index] = synchronizer.finishPreparedFileError(cleanupContext, rootID, item.File, seenAt, result[index])
	}
	return result
}

func fillUncommittedBatchErrors(result []error, indices []int, err error) {
	for _, index := range indices {
		if result[index] == nil {
			result[index] = err
		}
	}
}

func rollbackScanSavepoint(ctx context.Context, transaction pgx.Tx, savepoint string) error {
	cleanupContext := context.WithoutCancel(ctx)
	if _, err := transaction.Exec(cleanupContext, "ROLLBACK TO SAVEPOINT "+savepoint); err != nil {
		return err
	}
	_, err := transaction.Exec(cleanupContext, "RELEASE SAVEPOINT "+savepoint)
	return err
}

func (synchronizer *ProductionSynchronizer) processPreparedFilesIndividually(
	ctx context.Context,
	rootID string,
	scanRunID string,
	batch []PreparedScanBatchFile,
	seenAt time.Time,
) []error {
	result := make([]error, len(batch))
	for index, item := range batch {
		result[index] = synchronizer.ProcessPreparedFile(ctx, rootID, scanRunID, item.File, seenAt, item.Prepared)
	}
	return result
}
