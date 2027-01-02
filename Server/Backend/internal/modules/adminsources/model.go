package adminsources

import (
	"time"

	"xymusic/server/internal/shared/libraryroot"
)

type ScanStatus string

const (
	ScanStatusPending   ScanStatus = "PENDING"
	ScanStatusRunning   ScanStatus = "RUNNING"
	ScanStatusCompleted ScanStatus = "COMPLETED"
	ScanStatusFailed    ScanStatus = "FAILED"
	ScanStatusCancelled ScanStatus = "CANCELLED"
)

type SourceFileStatus string

const (
	SourceFilePending    SourceFileStatus = "PENDING"
	SourceFileProcessing SourceFileStatus = "PROCESSING"
	SourceFileReady      SourceFileStatus = "READY"
	SourceFileFailed     SourceFileStatus = "FAILED"
	SourceFileMissing    SourceFileStatus = "MISSING"
)

type Root struct {
	ID             string
	Name           string
	Path           string
	NormalizedPath string
	Mode           libraryroot.Mode
	// ConfigurationManaged is true for the default root created from
	// LOCAL_MUSIC_* settings. Roots created or edited through the admin source
	// API are database-owned and must not be overwritten when the runtime is
	// rebuilt for an unrelated settings change.
	ConfigurationManaged bool
	Enabled              bool
	ScanOnStartup        bool
	ScanIntervalMinutes  *int
	IncludePatterns      []string
	ExcludePatterns      []string
	Status               libraryroot.Status
	LastScanAt           *time.Time
	LastError            *string
	Version              int
	CreatedAt            time.Time
	UpdatedAt            time.Time
}

type RootCounts struct {
	FileCount       int
	FailedFileCount int
	TrackCount      int
}

type RootView struct {
	Root       Root
	Counts     RootCounts
	LatestRun  *ScanRun
	ScanActive bool
}

type ScanRun struct {
	ID                  string
	RootID              string
	RootVersion         int
	TriggeredBy         *string
	Status              ScanStatus
	DiscoveredFiles     int
	ProcessedFiles      int
	FailedFiles         int
	CancelRequested     bool
	ConfirmEmptyCleanup bool
	AttemptID           *string
	LockedBy            *string
	LockedUntil         *time.Time
	HeartbeatAt         *time.Time
	StartedAt           *time.Time
	CompletedAt         *time.Time
	LastError           *string
	LastErrorCode       *string
	CreatedAt           time.Time
	UpdatedAt           time.Time
}

type SourceFile struct {
	ID          string
	Path        string
	Status      SourceFileStatus
	LastError   *string
	SizeBytes   int64
	ModifiedAt  time.Time
	TrackID     string
	TrackTitle  string
	TrackStatus string
	TrackCount  int
}

type ProcessingJob struct {
	ID            string
	Status        string
	Title         string
	Attempts      int
	MaxAttempts   int
	LastError     *string
	LastErrorCode *string
	CreatedAt     time.Time
	UpdatedAt     time.Time
}

type ProcessingSummary struct {
	Queued     int
	Processing int
	Completed  int
	Failed     int
	Cancelled  int
	UpdatedAt  *time.Time
	Jobs       []ProcessingJob
}

type UpdateRootCommand struct {
	RootID          string
	ExpectedVersion int
	Mutation        libraryroot.Spec
}

type DeleteRootCommand struct {
	RootID          string
	ExpectedVersion int
}

type EnqueueScanCommand struct {
	RootID                   string
	ActorID                  *string
	Deduplicate              bool
	ConfirmEmptyCleanupRunID string
}

type CancelScanCommand struct {
	RootID string
	RunID  string
}

type FileQuery struct {
	Page      int
	PageSize  int
	Limit     int
	Query     string
	Status    SourceFileStatus
	Cursor    string
	After     *SourceFileCursor
	TotalHint *int
}

type PageQuery struct {
	Page           int
	PageSize       int
	Limit          int
	Cursor         string
	After          *ScanCursor
	DirectoryAfter *DirectoryCursor
	TotalHint      *int
}

type RootQuery struct {
	Limit     int
	After     *RootCursor
	TotalHint *int
}

type RootCursor struct {
	Name  string
	ID    string
	Total *int
}

type SourceFileCursor struct {
	Path  string
	ID    string
	Total *int
}

type ScanCursor struct {
	CreatedAt string
	ID        string
	Total     *int
}

type DirectoryCursor struct {
	Name  string
	Total *int
}

type ClaimedScan struct {
	Run  ScanRun
	Root Root
}

// ScanLease identifies the attempt authorized to finalize a source scan.
type ScanLease struct {
	RunID       string
	AttemptID   string
	WorkerID    string
	RootVersion int
}

type ScanProgress struct {
	DiscoveredFiles int
	ProcessedFiles  int
	FailedFiles     int
}

type ScanFileStage string

const (
	StageDiscovery  ScanFileStage = "DISCOVERY"
	StageRead       ScanFileStage = "READ"
	StageProbe      ScanFileStage = "PROBE"
	StageLyrics     ScanFileStage = "LYRICS"
	StageArtwork    ScanFileStage = "ARTWORK"
	StageRelocation ScanFileStage = "RELOCATION"
	StageCatalog    ScanFileStage = "CATALOG"
)

// ScanFileFailure identifies the path actually encountered in this attempt.
// The current catalog entry may have a different path or no track at all.
type ScanFileFailure struct {
	Path  string
	Stage ScanFileStage
	Code  ScanFileErrorCode
}

type ScanFailureQuery struct {
	RunID     string
	AttemptID string
	After     int
	Through   int
	Limit     int
}

type ScanResult struct {
	DiscoveredFiles int
	ProcessedFiles  int
	FailedFiles     int
	DeletedFiles    int
}

const (
	scanFailedCode               = "LIBRARY_SCAN_FAILED"
	scanRootUnavailableCode      = "LIBRARY_SCAN_ROOT_UNAVAILABLE"
	ScanPartialFailureCode       = "LIBRARY_SCAN_PARTIAL_FAILURE"
	ScanAllFilesFailedCode       = "LIBRARY_SCAN_ALL_FILES_FAILED"
	ScanEmptyCleanupRequiredCode = "EMPTY_SCAN_CLEANUP_REQUIRES_CONFIRMATION"
	ScanRootMissingCode          = "LIBRARY_SCAN_ROOT_MISSING"
	ScanRootDeniedCode           = "LIBRARY_SCAN_ROOT_DENIED"
	ScanPatternFailedCode        = "LIBRARY_SCAN_PATTERN_FAILED"
	ScanDiscoveryFailedCode      = "LIBRARY_SCAN_DISCOVERY_FAILED"
	ScanPrepareFailedCode        = "LIBRARY_SCAN_PREPARE_FAILED"
	ScanFlushFailedCode          = "LIBRARY_SCAN_FLUSH_FAILED"
	ScanCleanupFailedCode        = "LIBRARY_SCAN_CLEANUP_FAILED"
	ScanProgressFailedCode       = "LIBRARY_SCAN_PROGRESS_FAILED"
	ScanControlFailedCode        = "LIBRARY_SCAN_CONTROL_FAILED"
)

type ScanFailure struct {
	Code   string
	Detail string
}

// ScanUpdate publishes counters together with just the new file failures.
// The last batch also settles the run and the source in a single commit.
type ScanUpdate struct {
	Status       ScanStatus
	Progress     ScanProgress
	FileFailures []ScanFileFailure
	Failure      *ScanFailure
}

func (result ScanResult) Outcome(files []ScanFileFailure) ScanUpdate {
	update := ScanUpdate{
		Status: ScanStatusCompleted,
		Progress: ScanProgress{
			DiscoveredFiles: result.DiscoveredFiles, ProcessedFiles: result.ProcessedFiles, FailedFiles: result.FailedFiles,
		},
		FileFailures: files,
	}
	switch {
	case result.FailedFiles == 0:
		return update
	case result.ProcessedFiles == result.FailedFiles:
		update.Status = ScanStatusFailed
		update.Failure = &ScanFailure{Code: ScanAllFilesFailedCode, Detail: "Every scanned file failed"}
	default:
		update.Failure = &ScanFailure{Code: ScanPartialFailureCode, Detail: "Some scanned files failed"}
	}
	return update
}
