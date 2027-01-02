package adminsources

import (
	"context"
	"time"

	"xymusic/server/internal/shared/libraryroot"
)

type DirectoryBrowser interface {
	List(ctx context.Context, path, after string, limit int) ([]DirectoryDTO, int, error)
}

type Store interface {
	ListRootViews(context.Context, RootQuery) ([]RootView, int, error)
	FindRootView(context.Context, string) (RootView, error)
	FindRoot(context.Context, string) (Root, error)
	CreateRoot(context.Context, libraryroot.Spec) (RootView, error)
	UpdateRoot(context.Context, UpdateRootCommand) (RootView, error)
	DeleteRoot(context.Context, DeleteRootCommand) error
	ListFiles(context.Context, string, FileQuery) ([]SourceFile, int, error)
	ProcessingSummary(context.Context, string) (ProcessingSummary, error)
	ListRuns(context.Context, string, PageQuery) ([]ScanRun, int, error)
	FindRun(context.Context, string, string) (ScanRun, error)
	ListScanFailures(context.Context, ScanFailureQuery) ([]ScanFileFailure, error)
	EnqueueScan(context.Context, EnqueueScanCommand) (ScanRun, error)
	CancelScan(context.Context, CancelScanCommand) error
}

type WorkerStore interface {
	InitializeScans(context.Context, time.Time) error
	IsDefaultRootDismissed(context.Context, string) (bool, error)
	EnsureDefaultRoot(context.Context, libraryroot.Spec) (Root, error)
	StartupRootIDs(context.Context) ([]string, error)
	EnqueueScan(context.Context, EnqueueScanCommand) (ScanRun, error)
	EnqueueScheduledScans(context.Context, time.Time) error
	ClaimNextScan(context.Context, string, time.Time, time.Duration) (*ClaimedScan, error)
	HeartbeatScan(context.Context, string, string, string, time.Time, time.Duration) (bool, error)
	ScanControl(context.Context, string, string, string) (cancelled bool, owned bool, err error)
	SaveScanUpdate(context.Context, ScanLease, ScanUpdate, time.Time) (bool, error)
}

type Scanner interface {
	Scan(context.Context, ScanInput) (ScanResult, error)
}

type ScanLogger interface {
	Warn(string, map[string]any)
}

type ScanInput struct {
	ScanRunID           string
	Lease               *ScanLease
	RootID              string
	Directory           string
	IncludePatterns     []string
	ExcludePatterns     []string
	ConfirmEmptyCleanup bool
	IsCancelled         func(context.Context) (bool, error)
	// Calls are serialized. Each failure accompanies exactly one processed
	// file, even when two progress snapshots would be written at the same time.
	OnProgress func(context.Context, ScanProgress, *ScanFileFailure) error
}

type WorkerAvailability func(context.Context) (bool, error)

type ScanExecutor interface {
	Initialize(context.Context) error
	RunNextScan(context.Context) (bool, error)
}
