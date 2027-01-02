package adminsources

import (
	"context"
	"errors"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/pagination"
)

type ScanFileErrorCode string

const (
	FileAccessDenied       ScanFileErrorCode = "FILE_ACCESS_DENIED"
	FileMissing            ScanFileErrorCode = "FILE_NOT_FOUND"
	FileReadFailed         ScanFileErrorCode = "FILE_READ_FAILED"
	FileDiscoveryFailed    ScanFileErrorCode = "FILE_DISCOVERY_FAILED"
	FileProbeUnavailable   ScanFileErrorCode = "FFPROBE_UNAVAILABLE"
	FileProbeFailed        ScanFileErrorCode = "FFPROBE_FAILED"
	FileProbeTimeout       ScanFileErrorCode = "FFPROBE_TIMEOUT"
	FileProbeInvalid       ScanFileErrorCode = "FFPROBE_INVALID_OUTPUT"
	FileProbeTooLarge      ScanFileErrorCode = "FFPROBE_OUTPUT_TOO_LARGE"
	FileInvalidAudio       ScanFileErrorCode = "INVALID_AUDIO_DATA"
	FileLyricsFailed       ScanFileErrorCode = "LYRICS_READ_FAILED"
	FileArtworkFailed      ScanFileErrorCode = "ARTWORK_PROCESSING_FAILED"
	FilePathFrozen         ScanFileErrorCode = "SOURCE_PATH_FROZEN"
	FileRelocationFailed   ScanFileErrorCode = "SOURCE_RELOCATION_FAILED"
	FileCatalogConflict    ScanFileErrorCode = "CATALOG_CONFLICT"
	FileCatalogTooLong     ScanFileErrorCode = "CATALOG_VALUE_TOO_LONG"
	FileCatalogFailed      ScanFileErrorCode = "CATALOG_WRITE_FAILED"
	FileProcessingTimedOut ScanFileErrorCode = "FILE_PROCESSING_TIMEOUT"
)

// Only these messages cross the administrator boundary. Tool stderr, file
// system errors and driver diagnostics can contain server paths or secrets.
func (code ScanFileErrorCode) Message() string {
	switch code {
	case FileAccessDenied:
		return "服务端没有读取权限，请检查文件和上级目录的访问权限。"
	case FileMissing:
		return "扫描时文件或目录已不存在，请检查是否被移动或删除。"
	case FileReadFailed:
		return "无法读取文件内容或属性，请检查文件是否被占用及磁盘状态。"
	case FileDiscoveryFailed:
		return "无法枚举目录或读取文件属性，请检查挂载和目录权限。"
	case FileProbeUnavailable:
		return "无法启动 FFprobe，请检查程序路径及执行权限。"
	case FileProbeTimeout:
		return "FFprobe 解析超时，请检查文件可读性及存储响应速度。"
	case FileProbeInvalid:
		return "FFprobe 返回的元数据格式无效，请检查 FFprobe 版本和文件标签。"
	case FileProbeTooLarge:
		return "FFprobe 返回的元数据超出大小限制，请检查文件标签。"
	case FileInvalidAudio:
		return "FFprobe 无法识别音频数据，请检查文件是否完整、格式是否正确。"
	case FileProbeFailed:
		return "无法解析音频元数据，请检查文件格式和标签。"
	case FileLyricsFailed:
		return "无法解析歌词，请检查同名歌词文件的格式和时间偏移。"
	case FileArtworkFailed:
		return "无法处理内嵌封面，请检查封面数据和媒体存储。"
	case FilePathFrozen:
		return "标签正在写回，暂时无法更新文件路径，请在写回完成后重扫。"
	case FileRelocationFailed:
		return "无法将文件与原有路径关联，请检查文件是否被移动或重命名。"
	case FileCatalogConflict:
		return "文件与已有曲库记录冲突，请检查重复路径或重复的元数据。"
	case FileCatalogTooLong:
		return "文件路径或标签内容超过曲库字段长度限制。"
	case FileCatalogFailed:
		return "无法读写曲库记录，请检查数据库状态。"
	case FileProcessingTimedOut:
		return "文件处理超时，请检查存储和相关服务的响应速度。"
	default:
		return "文件处理失败，请使用扫描 ID 查阅服务端日志。"
	}
}

// ScanTaskError identifies an operation that prevented the entire run from
// finishing. A task error need not refer to a specific file.
type ScanTaskError struct {
	Code  string
	Cause error
}

func (e *ScanTaskError) Error() string { return e.Cause.Error() }
func (e *ScanTaskError) Unwrap() error { return e.Cause }

func taskFailureCode(err error) string {
	var task *ScanTaskError
	switch {
	case errors.Is(err, ErrEmptyScanCleanupRequiresConfirmation):
		return ScanEmptyCleanupRequiredCode
	case errors.As(err, &task):
		return task.Code
	case errors.Is(err, ErrScanRootUnavailable):
		return scanRootUnavailableCode
	default:
		return scanFailedCode
	}
}

func (service *Service) ListScanFailures(ctx context.Context, rootID, runID string, query PageQuery) (ScanFileFailurePageDTO, error) {
	page, err := pagination.ParseCursor(query.Page, query.PageSize, 25)
	if err != nil {
		return ScanFileFailurePageDTO{}, err
	}
	if service.cursors == nil {
		return ScanFileFailurePageDTO{}, errors.New("administrator source cursor codec is required")
	}
	if page.Page > 1 && query.Cursor == "" {
		return ScanFileFailurePageDTO{}, apperror.Validation("cursor is required for deep scan failure pages")
	}
	run, err := service.store.FindRun(ctx, rootID, runID)
	if err != nil {
		return ScanFileFailurePageDTO{}, err
	}
	attemptID := ""
	if run.AttemptID != nil {
		attemptID = *run.AttemptID
	}
	scope := scanFailureCursorScope(rootID, runID, attemptID)
	after, err := decodeFailureCursor(service.cursors, scope, query.Cursor)
	if err != nil {
		return ScanFileFailurePageDTO{}, err
	}
	result := ScanFileFailurePageDTO{Items: []ScanFileFailureDTO{}, Page: page.Page, PageSize: page.PageSize}
	if run.FailedFiles == 0 || attemptID == "" {
		return result, nil
	}
	// Counters and failure ordinals are published atomically. Bound this page
	// to the observed counter, even when the worker is still appending items.
	files, err := service.store.ListScanFailures(ctx, ScanFailureQuery{
		RunID: run.ID, AttemptID: attemptID, After: after, Through: run.FailedFiles, Limit: page.PageSize,
	})
	if err != nil {
		return ScanFileFailurePageDTO{}, err
	}
	if len(files) == 0 {
		return result, nil
	}
	result.Total = run.FailedFiles
	result.TotalPages = pagination.TotalPages(result.Total, page.PageSize)
	for _, file := range files {
		result.Items = append(result.Items, ScanFileFailureDTO{
			Path: file.Path, Stage: file.Stage, Code: file.Code, Message: file.Code.Message(),
		})
	}
	if last := after + len(files); last < result.Total {
		next, err := pagination.EncodeCursor(service.cursors, scope, last)
		if err != nil {
			return ScanFileFailurePageDTO{}, err
		}
		result.NextCursor = &next
	}
	return result, nil
}
