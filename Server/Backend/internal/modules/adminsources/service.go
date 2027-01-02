package adminsources

import (
	"context"
	"errors"
	"strings"
	"time"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/libraryroot"
	"xymusic/server/internal/shared/operationalerror"
	"xymusic/server/internal/shared/pagination"
	"xymusic/server/internal/shared/timeformat"
)

type ServiceDependencies struct {
	Store              Store
	RootDirectory      string
	WorkerAvailability WorkerAvailability
	DirectoryBrowser   DirectoryBrowser
	RootProbe          libraryroot.Probe
}

type Service struct {
	store              Store
	rootDirectory      string
	workerAvailability WorkerAvailability
	cursors            *pagination.CursorCodec
	browser            DirectoryBrowser
	probe              libraryroot.Probe
}

func NewServiceWithOptions(dependencies ServiceDependencies, cursors *pagination.CursorCodec) (*Service, error) {
	if dependencies.Store == nil {
		return nil, errors.New("administrator source store is required")
	}
	root := strings.TrimSpace(dependencies.RootDirectory)
	if root == "" {
		return nil, errors.New("administrator source executable root is required")
	}
	if dependencies.DirectoryBrowser == nil {
		return nil, errors.New("administrator source directory browser is required")
	}
	if dependencies.RootProbe == nil {
		return nil, errors.New("administrator source root probe is required")
	}
	location, err := dependencies.RootProbe.Resolve(root, "")
	if err != nil {
		return nil, errors.New("resolve administrator source executable root: " + err.Error())
	}
	return &Service{
		store: dependencies.Store, rootDirectory: location.Path,
		workerAvailability: dependencies.WorkerAvailability, cursors: cursors,
		browser: dependencies.DirectoryBrowser, probe: dependencies.RootProbe,
	}, nil
}

func (service *Service) Browse(ctx context.Context, path string, query PageQuery) (BrowseDTO, error) {
	page, err := pagination.ParseCursor(query.Page, query.PageSize, 100)
	if err != nil {
		return BrowseDTO{}, err
	}
	if service.cursors == nil {
		return BrowseDTO{}, errors.New("administrator source cursor codec is required")
	}
	if page.Page > 1 && query.Cursor == "" {
		return BrowseDTO{}, apperror.Validation("cursor is required for deep directory pages")
	}
	location, err := service.probe.Resolve(service.rootDirectory, strings.TrimSpace(path))
	if err != nil {
		return BrowseDTO{}, apperror.Validation("Browse path is not a directory")
	}
	resolvedPath := location.Path
	scope := directoryCursorScope(resolvedPath)
	after, err := decodeDirectoryCursor(service.cursors, scope, query.Cursor)
	if err != nil {
		return BrowseDTO{}, err
	}
	afterName := ""
	if after != nil {
		afterName = after.Name
	}
	cursorLimit := pagination.CursorLimit(page.Page, page.PageSize)
	directories, total, err := service.browser.List(ctx, resolvedPath, afterName, cursorLimit)
	if err != nil {
		if ctx.Err() != nil {
			return BrowseDTO{}, ctx.Err()
		}
		return BrowseDTO{}, apperror.New(apperror.CodeValidationError, "Browse path is not a directory", apperror.WithCause(err))
	}
	if hint := directoryCursorTotalHint(after); hint != nil {
		total = *hint
	}
	pageLimit := min(page.PageSize, cursorLimit)
	hasNext := cursorLimit > page.PageSize && len(directories) > page.PageSize
	if len(directories) > pageLimit {
		directories = directories[:pageLimit]
	}
	result := BrowseDTO{Path: resolvedPath, Directories: directories, Page: page.Page, PageSize: page.PageSize, Total: total, TotalPages: pagination.TotalPages(total, page.PageSize)}
	if hasNext && len(directories) > 0 {
		next, err := encodeDirectoryCursor(service.cursors, scope, directories[len(directories)-1], total)
		if err != nil {
			return BrowseDTO{}, err
		}
		result.NextCursor = &next
	}
	return result, nil
}

func (service *Service) ListRoots(ctx context.Context, query PageQuery) (RootListDTO, error) {
	page, err := pagination.ParseCursor(query.Page, query.PageSize, 25)
	if err != nil {
		return RootListDTO{}, err
	}
	if service.cursors == nil {
		return RootListDTO{}, errors.New("administrator source cursor codec is required")
	}
	if page.Page > 1 && query.Cursor == "" {
		return RootListDTO{}, apperror.Validation("cursor is required for deep source pages")
	}
	scope := rootCursorScope()
	after, err := decodeRootCursor(service.cursors, scope, query.Cursor)
	if err != nil {
		return RootListDTO{}, err
	}
	views, total, err := service.store.ListRootViews(ctx, RootQuery{Limit: pagination.CursorLimit(page.Page, page.PageSize), After: after, TotalHint: rootCursorTotalHint(after)})
	if err != nil {
		return RootListDTO{}, err
	}
	hasNext := len(views) > page.PageSize
	if len(views) > page.PageSize {
		views = views[:page.PageSize]
	}
	items := make([]RootDTO, 0, len(views))
	for _, view := range views {
		items = append(items, PresentRoot(view))
	}
	result := RootListDTO{Items: items, Page: page.Page, PageSize: page.PageSize, Total: total, TotalPages: pagination.TotalPages(total, page.PageSize)}
	if hasNext && len(views) > 0 {
		next, err := encodeRootCursor(service.cursors, scope, views[len(views)-1].Root, total)
		if err != nil {
			return RootListDTO{}, err
		}
		result.NextCursor = &next
	}
	return result, nil
}

func (service *Service) Root(ctx context.Context, rootID string) (RootDTO, error) {
	view, err := service.store.FindRootView(ctx, rootID)
	if err != nil {
		return RootDTO{}, err
	}
	return PresentRoot(view), nil
}

func (service *Service) CreateRoot(
	ctx context.Context,
	input CreateRootInput,
) (RootDTO, error) {
	if input.Enabled == nil || input.ScanOnStartup == nil || input.IncludePatterns == nil || input.ExcludePatterns == nil {
		return RootDTO{}, contractValidationError()
	}
	mutation, err := libraryroot.Validate(service.rootDirectory, service.probe, libraryroot.Spec{
		Name: input.Name, Path: input.Path, Mode: input.Mode,
		Enabled: *input.Enabled, ScanOnStartup: *input.ScanOnStartup,
		ScanIntervalMinutes: cloneJSONInt(input.ScanIntervalMinutes),
		IncludePatterns:     cloneStrings(input.IncludePatterns),
		ExcludePatterns:     cloneStrings(input.ExcludePatterns),
	})
	if err != nil {
		return RootDTO{}, err
	}
	view, err := service.store.CreateRoot(ctx, mutation)
	if err != nil {
		return RootDTO{}, err
	}
	return PresentRoot(view), nil
}

func (service *Service) UpdateRoot(
	ctx context.Context,
	rootID string,
	input UpdateRootInput,
) (RootDTO, error) {
	expectedVersion := int(input.ExpectedVersion)
	if expectedVersion < 1 {
		return RootDTO{}, contractValidationError()
	}
	current, err := service.store.FindRoot(ctx, rootID)
	if err != nil {
		return RootDTO{}, err
	}
	if current.Version != expectedVersion {
		return RootDTO{}, VersionConflict(expectedVersion, current.Version)
	}
	mutation := libraryroot.Spec{
		Name: current.Name, Path: current.Path, Mode: current.Mode,
		Enabled: current.Enabled, ScanOnStartup: current.ScanOnStartup,
		ScanIntervalMinutes: cloneInt(current.ScanIntervalMinutes),
		IncludePatterns:     cloneStrings(current.IncludePatterns),
		ExcludePatterns:     cloneStrings(current.ExcludePatterns),
	}
	if input.Name.Set {
		mutation.Name = input.Name.Value
	}
	if input.Path.Set {
		mutation.Path = input.Path.Value
	}
	if input.Mode.Set {
		mutation.Mode = input.Mode.Value
	}
	if input.Enabled.Set {
		mutation.Enabled = input.Enabled.Value
	}
	if input.ScanOnStartup.Set {
		mutation.ScanOnStartup = input.ScanOnStartup.Value
	}
	if input.ScanIntervalMinutes.Set {
		mutation.ScanIntervalMinutes = cloneInt(input.ScanIntervalMinutes.Value)
	}
	if input.IncludePatterns.Set {
		mutation.IncludePatterns = cloneStrings(input.IncludePatterns.Value)
	}
	if input.ExcludePatterns.Set {
		mutation.ExcludePatterns = cloneStrings(input.ExcludePatterns.Value)
	}
	mutation, err = libraryroot.Validate(service.rootDirectory, service.probe, mutation)
	if err != nil {
		return RootDTO{}, err
	}
	view, err := service.store.UpdateRoot(ctx, UpdateRootCommand{
		RootID: rootID, ExpectedVersion: expectedVersion, Mutation: mutation,
	})
	if err != nil {
		return RootDTO{}, err
	}
	return PresentRoot(view), nil
}

func (service *Service) DeleteRoot(
	ctx context.Context,
	rootID string,
	input DeleteRootInput,
) (DeletedDTO, error) {
	expectedVersion := int(input.ExpectedVersion)
	if expectedVersion < 1 {
		return DeletedDTO{}, contractValidationError()
	}
	err := service.store.DeleteRoot(ctx, DeleteRootCommand{
		RootID: rootID, ExpectedVersion: expectedVersion,
	})
	if err != nil {
		return DeletedDTO{}, err
	}
	return DeletedDTO{Deleted: true}, nil
}

func (service *Service) ListFiles(ctx context.Context, rootID string, query FileQuery) (SourceFilePageDTO, error) {
	query.Query = strings.TrimSpace(query.Query)
	page, err := pagination.ParseCursor(query.Page, query.PageSize, 25)
	if err != nil {
		return SourceFilePageDTO{}, err
	}
	if service.cursors == nil {
		return SourceFilePageDTO{}, errors.New("administrator source cursor codec is required")
	}
	if page.Page > 1 && query.Cursor == "" {
		return SourceFilePageDTO{}, apperror.Validation("cursor is required for deep source-file pages")
	}
	query.Page, query.PageSize = page.Page, page.PageSize
	scope := fileCursorScope(rootID, query)
	after, err := decodeFileCursor(service.cursors, scope, query.Cursor)
	if err != nil {
		return SourceFilePageDTO{}, err
	}
	query.Limit = pagination.CursorLimit(page.Page, page.PageSize)
	query.After, query.TotalHint = after, fileCursorTotalHint(after)
	files, total, err := service.store.ListFiles(ctx, rootID, query)
	if err != nil {
		return SourceFilePageDTO{}, err
	}
	hasNext := len(files) > page.PageSize
	if len(files) > page.PageSize {
		files = files[:page.PageSize]
	}
	items := presentSourceFiles(files)
	result := SourceFilePageDTO{Items: items, Page: page.Page, PageSize: page.PageSize, Total: total, TotalPages: pagination.TotalPages(total, page.PageSize)}
	if hasNext && len(files) > 0 {
		next, err := encodeFileCursor(service.cursors, scope, files[len(files)-1], total)
		if err != nil {
			return SourceFilePageDTO{}, err
		}
		result.NextCursor = &next
	}
	return result, nil
}

func presentSourceFiles(files []SourceFile) []SourceFileDTO {
	items := make([]SourceFileDTO, 0, len(files))
	for _, file := range files {
		items = append(items, SourceFileDTO{
			ID: file.ID, Path: file.Path, Status: file.Status,
			LastError: userFacingOperationalError(file.LastError, nil), SizeBytes: file.SizeBytes,
			ModifiedAt: formatTimestamp(file.ModifiedAt),
			Track:      TrackSummaryDTO{ID: file.TrackID, Title: file.TrackTitle, Status: file.TrackStatus},
			TrackCount: file.TrackCount,
		})
	}
	return items
}

func (service *Service) ProcessingSummary(ctx context.Context, rootID string) (ProcessingSummaryDTO, error) {
	summary, err := service.store.ProcessingSummary(ctx, rootID)
	if err != nil {
		return ProcessingSummaryDTO{}, err
	}
	jobs := make([]ProcessingJobDTO, 0, len(summary.Jobs))
	for _, job := range summary.Jobs {
		jobs = append(jobs, ProcessingJobDTO{
			ID: job.ID, Status: job.Status, Title: job.Title,
			Attempts: job.Attempts, MaxAttempts: job.MaxAttempts,
			LastError: userFacingOperationalError(job.LastError, job.LastErrorCode), LastErrorCode: job.LastErrorCode,
			CreatedAt: formatTimestamp(job.CreatedAt), UpdatedAt: formatTimestamp(job.UpdatedAt),
		})
	}
	active := summary.Queued + summary.Processing
	total := active + summary.Completed + summary.Failed + summary.Cancelled
	return ProcessingSummaryDTO{
		Queued: summary.Queued, Processing: summary.Processing, Completed: summary.Completed,
		Failed: summary.Failed, Cancelled: summary.Cancelled, Active: active, Total: total,
		UpdatedAt: formatOptionalTimestamp(summary.UpdatedAt), Jobs: jobs,
	}, nil
}

func (service *Service) ListRuns(ctx context.Context, rootID string, query PageQuery) (ScanRunPageDTO, error) {
	page, err := pagination.ParseCursor(query.Page, query.PageSize, 25)
	if err != nil {
		return ScanRunPageDTO{}, err
	}
	if service.cursors == nil {
		return ScanRunPageDTO{}, errors.New("administrator source cursor codec is required")
	}
	if page.Page > 1 && query.Cursor == "" {
		return ScanRunPageDTO{}, apperror.Validation("cursor is required for deep scan pages")
	}
	scope := runCursorScope(rootID)
	after, err := decodeRunCursor(service.cursors, scope, query.Cursor)
	if err != nil {
		return ScanRunPageDTO{}, err
	}
	query.Page, query.PageSize, query.Limit, query.After, query.TotalHint = page.Page, page.PageSize, page.PageSize+1, after, runCursorTotalHint(after)
	runs, total, err := service.store.ListRuns(ctx, rootID, query)
	if err != nil {
		return ScanRunPageDTO{}, err
	}
	hasNext := len(runs) > page.PageSize
	if len(runs) > page.PageSize {
		runs = runs[:page.PageSize]
	}
	items := make([]ScanRunDTO, 0, len(runs))
	for _, run := range runs {
		items = append(items, presentRun(run))
	}
	result := ScanRunPageDTO{Items: items, Page: page.Page, PageSize: page.PageSize, Total: total, TotalPages: pagination.TotalPages(total, page.PageSize)}
	if hasNext && len(runs) > 0 {
		next, err := encodeRunCursor(service.cursors, scope, runs[len(runs)-1], total)
		if err != nil {
			return ScanRunPageDTO{}, err
		}
		result.NextCursor = &next
	}
	return result, nil
}

func (service *Service) EnqueueScan(
	ctx context.Context,
	rootID, actorID string,
	input EnqueueScanInput,
) (ScanRunDTO, error) {
	if service.workerAvailability != nil {
		available, err := service.workerAvailability(ctx)
		if err != nil {
			return ScanRunDTO{}, err
		}
		if !available {
			return ScanRunDTO{}, apperror.DependencyUnavailable("The background worker is unavailable or has not synchronized the active configuration")
		}
	}
	run, err := service.store.EnqueueScan(ctx, EnqueueScanCommand{
		RootID: rootID, ActorID: &actorID, ConfirmEmptyCleanupRunID: input.ConfirmEmptyCleanupRunID,
	})
	if err != nil {
		return ScanRunDTO{}, err
	}
	return presentRun(run), nil
}

func (service *Service) ScanRun(ctx context.Context, rootID, runID string) (ScanRunDTO, error) {
	run, err := service.store.FindRun(ctx, rootID, runID)
	if err != nil {
		return ScanRunDTO{}, err
	}
	return presentRun(run), nil
}

func (service *Service) CancelScan(
	ctx context.Context,
	rootID, runID string,
) (CancelledDTO, error) {
	err := service.store.CancelScan(ctx, CancelScanCommand{RootID: rootID, RunID: runID})
	if err != nil {
		return CancelledDTO{}, err
	}
	return CancelledDTO{Cancelled: true}, nil
}

func PresentRoot(view RootView) RootDTO {
	root := view.Root
	root.Status, root.LastScanAt, root.LastError = effectiveRootState(root, view.LatestRun, view.ScanActive)
	var latest *ScanRunDTO
	if view.LatestRun != nil {
		value := presentRun(*view.LatestRun)
		latest = &value
	}
	lastError := userFacingOperationalError(root.LastError, nil)
	if root.Status == libraryroot.StatusError && root.LastError != nil && latest != nil && view.LatestRun.RootVersion == root.Version && latest.Status == ScanStatusFailed {
		lastError = latest.LastError
	}
	return RootDTO{
		ID: root.ID, Name: root.Name, Path: root.Path, Mode: root.Mode,
		Enabled: root.Enabled, ScanOnStartup: root.ScanOnStartup,
		ScanIntervalMinutes: cloneInt(root.ScanIntervalMinutes),
		IncludePatterns:     NonNilStrings(root.IncludePatterns), ExcludePatterns: NonNilStrings(root.ExcludePatterns),
		Status: root.Status, LastScanAt: formatOptionalTimestamp(root.LastScanAt),
		LastError: lastError,
		FileCount: view.Counts.FileCount, FailedFileCount: view.Counts.FailedFileCount,
		TrackCount: view.Counts.TrackCount,
		LatestRun:  latest, Version: root.Version,
		CreatedAt: formatTimestamp(root.CreatedAt), UpdatedAt: formatTimestamp(root.UpdatedAt),
	}
}

func effectiveRootState(root Root, latest *ScanRun, scanActive bool) (libraryroot.Status, *time.Time, *string) {
	if !root.Enabled {
		return libraryroot.StatusDisabled, root.LastScanAt, root.LastError
	}
	// The active-run query is the authority for busy state. Root.Status and
	// LatestRun are persisted/display snapshots and can be stale across the
	// separate list queries or after an older failed run is retried.
	if scanActive {
		return libraryroot.StatusScanning, root.LastScanAt, nil
	}
	settled := func() libraryroot.Status {
		if root.LastError != nil {
			return libraryroot.StatusError
		}
		if root.LastScanAt != nil {
			return libraryroot.StatusReady
		}
		return libraryroot.StatusUnknown
	}
	status, lastScanAt, lastError := root.Status, root.LastScanAt, root.LastError
	if latest == nil {
		if status == libraryroot.StatusScanning {
			status = settled()
		}
		return status, lastScanAt, lastError
	}
	if latest.RootVersion != root.Version {
		return libraryroot.StatusUnknown, lastScanAt, nil
	}
	switch latest.Status {
	case ScanStatusCompleted:
		completedAt := latest.UpdatedAt
		if latest.CompletedAt != nil {
			completedAt = *latest.CompletedAt
		}
		return libraryroot.StatusReady, &completedAt, nil
	case ScanStatusFailed:
		completedAt := latest.UpdatedAt
		if latest.CompletedAt != nil {
			completedAt = *latest.CompletedAt
		}
		return libraryroot.StatusError, &completedAt, latest.LastError
	case ScanStatusPending, ScanStatusRunning, ScanStatusCancelled:
		// scanActive=false means these values are either a stale read or a
		// terminal/requeued transition observed between repository queries.
		if status == libraryroot.StatusScanning {
			status = settled()
		}
	}
	return status, lastScanAt, lastError
}

func presentRun(run ScanRun) ScanRunDTO {
	code := run.LastErrorCode
	if code == nil && run.Status == ScanStatusFailed && run.LastError != nil {
		value := scanFailedCode
		code = &value
	}
	return ScanRunDTO{
		ID: run.ID, RootID: run.RootID, Status: run.Status,
		DiscoveredFiles: run.DiscoveredFiles, ProcessedFiles: run.ProcessedFiles,
		FailedFiles: run.FailedFiles, CancelRequested: run.CancelRequested,
		StartedAt: formatOptionalTimestamp(run.StartedAt), CompletedAt: formatOptionalTimestamp(run.CompletedAt),
		LastError: operationalerror.FormatByCode(run.LastError, code), LastErrorCode: code,
		CreatedAt: formatTimestamp(run.CreatedAt), UpdatedAt: formatTimestamp(run.UpdatedAt),
	}
}

func formatTimestamp(value time.Time) string {
	return timeformat.Timestamp(value)
}

func formatOptionalTimestamp(value *time.Time) *string {
	return timeformat.OptionalTimestamp(value)
}

func cloneInt(value *int) *int {
	if value == nil {
		return nil
	}
	cloned := *value
	return &cloned
}

func cloneJSONInt(value *JSONInteger) *int {
	if value == nil {
		return nil
	}
	cloned := int(*value)
	return &cloned
}

func NonNilStrings(values []string) []string {
	if len(values) == 0 {
		return []string{}
	}
	return append([]string{}, values...)
}

func cloneStrings(values []string) []string {
	if values == nil {
		return nil
	}
	return append([]string{}, values...)
}

func VersionConflict(expected, current int) error {
	return apperror.Conflict(apperror.CodeVersionConflict, "Music source version is stale", map[string]any{
		"expectedVersion": expected, "currentVersion": current,
	})
}

func contractValidationError() error {
	return apperror.Validation("\u8bf7\u6c42\u53c2\u6570\u4e0d\u7b26\u5408\u63a5\u53e3\u8981\u6c42")
}

func userFacingOperationalError(message, code *string) *string {
	return operationalerror.Format(message, code)
}
