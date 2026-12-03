// Package tagwriteback owns the shared eligibility rules for writing metadata
// back to managed local music sources.
package tagwriteback

import (
	"path/filepath"
	"strings"

	"xymusic/server/internal/shared/apperror"
)

type BlockReason string

const (
	BlockNone              BlockReason = ""
	BlockNoSource          BlockReason = "NO_SOURCE"
	BlockTrackArchived     BlockReason = "TRACK_ARCHIVED"
	BlockSharedSource      BlockReason = "SHARED_SOURCE"
	BlockReadOnly          BlockReason = "READ_ONLY"
	BlockRootDisabled         BlockReason = "ROOT_DISABLED"
	BlockScanActive           BlockReason = "SCAN_ACTIVE"
	BlockSourceNotReady       BlockReason = "SOURCE_NOT_READY"
	BlockSourcePathUnverified BlockReason = "SOURCE_PATH_UNVERIFIED"
	BlockUnsupportedFormat    BlockReason = "UNSUPPORTED_FORMAT"
)

type SourceContext struct {
	HasSource       bool
	TrackStatus     string
	RootMode        string
	RootEnabled     bool
	ScanActive      bool
	SourceStatus    string
	SourcePathExact bool
	SourcePath      string
	MappingCount    int
}

type Decision struct {
	CanWriteBack bool
	BlockReason  BlockReason
}

func Evaluate(source SourceContext) Decision {
	switch {
	case !source.HasSource:
		return blocked(BlockNoSource)
	case source.TrackStatus == "ARCHIVED":
		return blocked(BlockTrackArchived)
	case source.MappingCount > 1:
		return blocked(BlockSharedSource)
	case source.RootMode != "READ_WRITE":
		return blocked(BlockReadOnly)
	case !source.RootEnabled:
		return blocked(BlockRootDisabled)
	case source.ScanActive:
		return blocked(BlockScanActive)
	case source.SourceStatus != "READY":
		return blocked(BlockSourceNotReady)
	case !source.SourcePathExact:
		return blocked(BlockSourcePathUnverified)
	case source.SourcePath != "" && !Supports(source.SourcePath):
		return blocked(BlockUnsupportedFormat)
	default:
		return Decision{CanWriteBack: true}
	}
}

func Supports(path string) bool {
	switch strings.ToLower(filepath.Ext(path)) {
	case ".flac", ".mp3", ".m4a", ".mp4", ".ogg", ".opus":
		return true
	default:
		return false
	}
}

func (decision Decision) Message() string {
	switch decision.BlockReason {
	case BlockNoSource:
		return "A writable local source for this track was not found"
	case BlockTrackArchived:
		return "Archived tracks cannot start Tag writeback"
	case BlockSharedSource:
		return "Tag writeback is unavailable for shared physical sources"
	case BlockReadOnly:
		return "The music source is read-only"
	case BlockRootDisabled:
		return "The music source is disabled"
	case BlockScanActive:
		return "The music source is currently being scanned"
	case BlockSourceNotReady:
		return "The source file must be ready before writing tags"
	case BlockSourcePathUnverified:
		return "Rescan the music source to verify its file path before Tag writeback"
	case BlockUnsupportedFormat:
		return "This source container does not support safe Tag writeback"
	default:
		return ""
	}
}

func (decision Decision) MessagePointer() *string {
	if decision.CanWriteBack {
		return nil
	}
	message := decision.Message()
	return &message
}

func (decision Decision) Error(trackID string) error {
	if decision.CanWriteBack {
		return nil
	}
	metadata := map[string]any{}
	if trackID != "" {
		metadata["trackId"] = trackID
	}
	switch decision.BlockReason {
	case BlockNoSource:
		return apperror.New(apperror.CodeResourceNotFound, decision.Message(), apperror.WithMetadata(metadata))
	case BlockReadOnly:
		return apperror.New(apperror.CodeForbidden, decision.Message(), apperror.WithMetadata(metadata))
	case BlockSharedSource, BlockUnsupportedFormat:
		return apperror.New(apperror.CodeValidationError, decision.Message(), apperror.WithMetadata(metadata))
	default:
		return apperror.New(apperror.CodeInvalidStateTransition, decision.Message(), apperror.WithMetadata(metadata))
	}
}

func blocked(reason BlockReason) Decision {
	return Decision{BlockReason: reason}
}
