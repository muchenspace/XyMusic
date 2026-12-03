package adminjobs

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"time"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/httpx"
	"xymusic/server/internal/shared/operationalerror"
	"xymusic/server/internal/shared/pagination"
	"xymusic/server/internal/shared/timeformat"
)

const defaultRetryReason = "Retried by an administrator from the job center"

type Service struct {
	store    Store
	metadata MetadataMutator
	cursors  *pagination.CursorCodec
}

func NewServiceWithOptions(store Store, metadata MetadataMutator, cursors *pagination.CursorCodec) (*Service, error) {
	if store == nil {
		return nil, errors.New("admin jobs store is required")
	}
	if metadata == nil {
		return nil, errors.New("admin jobs metadata mutator is required")
	}
	return &Service{store: store, metadata: metadata, cursors: cursors}, nil
}

func (service *Service) List(ctx context.Context, input ListInput) (JobPageDTO, error) {
	search := strings.TrimSpace(input.Search)
	input.Search = search
	if httpx.JavascriptStringLength(search) > 200 || !validStatusFilter(input.Status) ||
		!validTypeFilter(input.Type) || !validSort(input.Sort) || !validOrder(input.Order) {
		return JobPageDTO{}, apperror.Validation("Job filters are invalid")
	}
	sort := input.Sort
	if sort == "" {
		sort = SortCreatedAt
	}
	order := input.Order
	if order == "" {
		order = SortDescending
	}
	if input.CursorMode {
		page, err := pagination.ParseCursor(input.Page, input.PageSize, 25)
		if err != nil {
			return JobPageDTO{}, err
		}
		if service.cursors == nil {
			return JobPageDTO{}, errors.New("admin jobs cursor codec is required")
		}
		if page.Page > 1 && input.Cursor == "" {
			return JobPageDTO{}, apperror.Validation("cursor is required for deep job pages")
		}
		scope := jobCursorScope(input, sort, order)
		after, err := decodeJobCursor(service.cursors, scope, input.Cursor, sort)
		if err != nil {
			return JobPageDTO{}, err
		}
		records, total, err := service.store.ListJobs(ctx, ListQuery{
			Search: search, Status: input.Status, Type: input.Type, Sort: sort, Order: order,
			Limit: pagination.CursorLimit(page.Page, page.PageSize), After: after, CursorMode: true, TotalHint: jobCursorTotalHint(after),
		})
		if err != nil {
			return JobPageDTO{}, err
		}
		hasNext := len(records) > page.PageSize
		if len(records) > page.PageSize {
			records = records[:page.PageSize]
		}
		items := make([]JobDTO, 0, len(records))
		for _, record := range records {
			items = append(items, presentJob(record))
		}
		result := JobPageDTO{
			Items: items, Page: page.Page, PageSize: page.PageSize, Total: total,
			TotalPages: pagination.BoundedTotalPages(total, page.PageSize),
		}
		if hasNext && len(records) > 0 {
			next, err := encodeJobCursor(service.cursors, scope, sort, records[len(records)-1], total)
			if err != nil {
				return JobPageDTO{}, err
			}
			result.NextCursor = &next
		}
		return result, nil
	}

	page, err := pagination.ParseOffset(input.Page, input.PageSize, 25)
	if err != nil {
		return JobPageDTO{}, err
	}
	records, total, err := service.store.ListJobs(ctx, ListQuery{
		Search: search, Status: input.Status, Type: input.Type, Sort: sort, Order: order,
		Limit: page.PageSize, Offset: page.Offset,
	})
	if err != nil {
		return JobPageDTO{}, err
	}
	items := make([]JobDTO, 0, len(records))
	for _, record := range records {
		items = append(items, presentJob(record))
	}
	return JobPageDTO{
		Items: items, Page: page.Page, PageSize: page.PageSize, Total: total,
		TotalPages: pagination.BoundedTotalPages(total, page.PageSize),
	}, nil
}

func (service *Service) Job(ctx context.Context, jobID string) (JobDetailDTO, error) {
	record, err := service.store.FindJob(ctx, jobID)
	if err != nil {
		return JobDetailDTO{}, err
	}
	return presentJobDetail(record), nil
}

func (service *Service) Retry(
	ctx context.Context,
	actorID, jobID string,
	reason *string,
) (JobDetailDTO, error) {
	validated, err := optionalReason(reason)
	if err != nil {
		return JobDetailDTO{}, err
	}
	version, metadataJob, err := service.store.FindMetadataVersion(ctx, jobID)
	if err != nil {
		return JobDetailDTO{}, err
	}
	if metadataJob {
		value := defaultRetryReason
		if validated != nil {
			value = *validated
		}
		if err := service.metadata.Retry(ctx, actorID, jobID, MetadataMutationInput{
			ExpectedVersion: version, Reason: value,
		}); err != nil {
			return JobDetailDTO{}, err
		}
	} else if err := service.store.RetryMediaOrScan(ctx, jobID); err != nil {
		return JobDetailDTO{}, err
	}
	return service.Job(ctx, jobID)
}

func (service *Service) Cancel(ctx context.Context, jobID string) (JobDetailDTO, error) {
	version, metadataJob, err := service.store.FindMetadataVersion(ctx, jobID)
	if err != nil {
		return JobDetailDTO{}, err
	}
	if metadataJob {
		if err := service.metadata.Cancel(ctx, jobID, MetadataCancelInput{ExpectedVersion: version}); err != nil {
			return JobDetailDTO{}, err
		}
	} else if err := service.store.CancelMediaOrScan(ctx, jobID); err != nil {
		return JobDetailDTO{}, err
	}
	return service.Job(ctx, jobID)
}

func (service *Service) EventState(ctx context.Context) (EventStateDTO, error) {
	record, err := service.store.EventState(ctx)
	if err != nil {
		return EventStateDTO{}, err
	}
	updatedAt := formatOptionalTimestamp(record.UpdatedAt)
	fingerprintTime := "-"
	if updatedAt != nil {
		fingerprintTime = *updatedAt
	}
	return EventStateDTO{
		Fingerprint: fmt.Sprintf("%s:%d", fingerprintTime, record.Active),
		UpdatedAt:   updatedAt,
		Active:      record.Active,
	}, nil
}

func presentJob(record JobRecord) JobDTO {
	var failure *JobErrorDTO
	if message := userFacingOperationalError(record.ErrorMessage, record.ErrorCode); message != nil {
		code := "JOB_FAILED"
		if record.ErrorCode != nil && *record.ErrorCode != "" {
			code = *record.ErrorCode
		}
		failure = &JobErrorDTO{Code: code, Message: *message}
	}
	return JobDTO{
		ID: record.ID, Type: record.Type, Status: record.Status, Title: record.Title,
		Progress: record.Progress, Processed: record.Processed, Total: record.Total,
		Attempts: record.Attempts, CreatedAt: formatTimestamp(record.CreatedAt),
		StartedAt:   formatOptionalTimestamp(record.StartedAt),
		CompletedAt: formatOptionalTimestamp(record.CompletedAt), Error: failure,
	}
}

func presentJobDetail(record JobRecord) JobDetailDTO {
	return JobDetailDTO{
		JobDTO: presentJob(record), UpdatedAt: formatTimestamp(record.UpdatedAt),
		MaxAttempts: record.MaxAttempts, Version: record.Version, Source: record.Source,
		TrackID: record.TrackID, SourceID: record.SourceID, SourceAssetID: record.SourceAssetID,
		CancelRequested: record.CancelRequested,
		NextAttemptAt:   formatOptionalTimestamp(record.NextAttemptAt),
		LockedUntil:     formatOptionalTimestamp(record.LockedUntil),
		HeartbeatAt:     formatOptionalTimestamp(record.HeartbeatAt),
	}
}

func optionalReason(value *string) (*string, error) {
	if value == nil {
		return nil, nil
	}
	trimmed := strings.TrimSpace(*value)
	if trimmed == "" || httpx.JavascriptStringLength(trimmed) > 500 {
		return nil, apperror.Validation("reason is invalid")
	}
	return &trimmed, nil
}

func validStatusFilter(value JobStatus) bool {
	return value == "" || value == JobStatusQueued || value == JobStatusRunning ||
		value == JobStatusSucceeded || value == JobStatusFailed || value == JobStatusCanceled
}

func validTypeFilter(value JobType) bool {
	return value == "" || value == JobTypeSourceScan || value == JobTypeTagWrite
}

func validSort(value SortField) bool {
	return value == "" || value == SortCreatedAt || value == SortUpdatedAt || value == SortStatus ||
		value == SortType || value == SortTitle
}

func validOrder(value SortOrder) bool {
	return value == "" || value == SortAscending || value == SortDescending
}

func formatTimestamp(value time.Time) string {
	return timeformat.Timestamp(value)
}

func formatOptionalTimestamp(value *time.Time) *string {
	return timeformat.OptionalTimestamp(value)
}

func userFacingOperationalError(message, code *string) *string {
	return operationalerror.Format(message, code)
}
