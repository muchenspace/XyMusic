package adminsourcesadapter

import (
	"context"
	"errors"
	"os"
	"os/exec"
	"strings"

	"github.com/jackc/pgx/v5/pgconn"

	"xymusic/server/internal/modules/adminsources"
	metatags "xymusic/server/internal/shared/metadata"
)

var errSourcePathFrozen = errors.New("Tag writeback keeps the local source path frozen")

func scanRootError(err error) error {
	switch {
	case errors.Is(err, os.ErrNotExist):
		return &adminsources.ScanTaskError{Code: adminsources.ScanRootMissingCode, Cause: err}
	case errors.Is(err, os.ErrPermission):
		return &adminsources.ScanTaskError{Code: adminsources.ScanRootDeniedCode, Cause: err}
	default:
		return err
	}
}

type fileOperationError struct {
	stage adminsources.ScanFileStage
	cause error
}

func (e *fileOperationError) Error() string { return e.cause.Error() }
func (e *fileOperationError) Unwrap() error { return e.cause }

func atFileStage(stage adminsources.ScanFileStage, err error) error {
	if err == nil {
		return nil
	}
	return &fileOperationError{stage: stage, cause: err}
}

// Keep the same diagnosis for the current catalog row and the immutable
// run history, even if persisting the catalog row produced a second error.
type scanFileError struct {
	detail adminsources.ScanFileFailure
	cause  error
}

func (e *scanFileError) Error() string { return e.cause.Error() }
func (e *scanFileError) Unwrap() error { return e.cause }

// A source can retain its previous catalog path after a failed move. Capture
// the path from discovery, never from the old row or an error string.
func describeScanFileFailure(file DiscoveredFile, err error) adminsources.ScanFileFailure {
	var diagnosed *scanFileError
	if errors.As(err, &diagnosed) {
		return diagnosed.detail
	}
	var preserved *preservedSourceFailureError
	var operation *fileOperationError
	var pathErr *os.PathError
	var probe *metatags.WritebackError
	stage := adminsources.StageCatalog
	switch {
	case file.ScanError != nil:
		stage, err = adminsources.StageDiscovery, file.ScanError
	case errors.As(err, &preserved) && preserved.kind == preservedFailureRelocation:
		stage = adminsources.StageRelocation
	case errors.As(err, &operation):
		stage = operation.stage
	case errors.As(err, &probe):
		stage = adminsources.StageProbe
	case errors.As(err, &pathErr) || errors.Is(err, os.ErrPermission) || errors.Is(err, os.ErrNotExist):
		stage = adminsources.StageRead
	}
	return adminsources.ScanFileFailure{
		Path: sourceFailurePath(file), Stage: stage, Code: scanFileErrorCode(stage, err),
	}
}

func scanFileErrorCode(stage adminsources.ScanFileStage, err error) adminsources.ScanFileErrorCode {
	var dbErr *pgconn.PgError
	switch {
	case errors.Is(err, context.DeadlineExceeded):
		return adminsources.FileProcessingTimedOut
	case stage == adminsources.StageProbe:
		return probeErrorCode(err)
	case stage == adminsources.StageArtwork:
		return adminsources.FileArtworkFailed
	case errors.Is(err, os.ErrPermission):
		return adminsources.FileAccessDenied
	case errors.Is(err, os.ErrNotExist):
		return adminsources.FileMissing
	case errors.Is(err, errSourcePathFrozen):
		return adminsources.FilePathFrozen
	case errors.As(err, &dbErr):
		switch dbErr.Code {
		case "23505":
			return adminsources.FileCatalogConflict
		case "22001":
			return adminsources.FileCatalogTooLong
		}
		return adminsources.FileCatalogFailed
	}
	switch stage {
	case adminsources.StageDiscovery:
		return adminsources.FileDiscoveryFailed
	case adminsources.StageRead:
		return adminsources.FileReadFailed
	case adminsources.StageLyrics:
		return adminsources.FileLyricsFailed
	case adminsources.StageRelocation:
		return adminsources.FileRelocationFailed
	default:
		return adminsources.FileCatalogFailed
	}
}

func probeErrorCode(err error) adminsources.ScanFileErrorCode {
	var probe *metatags.WritebackError
	if !errors.As(err, &probe) {
		if errors.Is(err, exec.ErrNotFound) || errors.Is(err, os.ErrNotExist) || errors.Is(err, os.ErrPermission) {
			return adminsources.FileProbeUnavailable
		}
		return adminsources.FileProbeFailed
	}
	switch adminsources.ScanFileErrorCode(probe.Code) {
	case adminsources.FileProbeTimeout, adminsources.FileProbeInvalid, adminsources.FileProbeTooLarge:
		return adminsources.ScanFileErrorCode(probe.Code)
	case adminsources.FileProbeFailed:
		// FFprobe returns a shared exit code. Translate known diagnostics, never
		// copy its free-form output (which usually includes the absolute path).
		message := strings.ToLower(probe.Message)
		switch {
		case strings.Contains(message, "invalid data found when processing input"):
			return adminsources.FileInvalidAudio
		case strings.Contains(message, "permission denied"):
			return adminsources.FileAccessDenied
		case strings.Contains(message, "no such file or directory"):
			return adminsources.FileMissing
		}
	}
	return adminsources.FileProbeFailed
}
