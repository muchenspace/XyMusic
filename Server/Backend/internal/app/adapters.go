package app

import (
	"context"
	"io"

	"github.com/gin-gonic/gin"

	"xymusic/server/internal/modules/adminjobs"
	"xymusic/server/internal/modules/adminmedia"
	"xymusic/server/internal/modules/adminmetadata"
	"xymusic/server/internal/modules/admintagscraping"
	"xymusic/server/internal/modules/identity"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/requestdto"
)

// This file holds the composition-root adapters that translate between module
// contracts. They intentionally contain no behavior of their own.

// adminTagScrapingMediaAdapter lets the tag scraping module depend on its own
// media upload contract while the composition root delegates to adminmedia.
type adminTagScrapingMediaAdapter struct {
	media *adminmedia.Service
}

func (adapter adminTagScrapingMediaAdapter) CreateUpload(
	ctx context.Context,
	actorID string,
	idempotencyKey string,
	input admintagscraping.MediaCreateUploadInput,
) (admintagscraping.MediaUploadReservation, bool, error) {
	reservation, replayed, err := adapter.media.CreateUpload(ctx, actorID, idempotencyKey, adminmedia.CreateUploadInput{
		Purpose:        adminmedia.UploadPurpose(input.Purpose),
		TargetID:       input.TargetID,
		FileName:       input.FileName,
		ContentType:    input.ContentType,
		SizeBytes:      input.SizeBytes,
		ChecksumSHA256: input.ChecksumSHA256,
	})
	if err != nil {
		return admintagscraping.MediaUploadReservation{}, false, err
	}
	return admintagscraping.MediaUploadReservation{ID: reservation.ID}, replayed, nil
}

func (adapter adminTagScrapingMediaAdapter) UploadDirect(
	ctx context.Context,
	actorID string,
	uploadID string,
	body io.Reader,
	contentLength int64,
) error {
	return adapter.media.UploadDirect(ctx, actorID, uploadID, body, contentLength)
}

func (adapter adminTagScrapingMediaAdapter) CompleteUpload(
	ctx context.Context,
	actorID string,
	uploadID string,
	idempotencyKey string,
	input admintagscraping.MediaCompleteUploadInput,
) (admintagscraping.MediaUploadCompletion, bool, error) {
	completion, replayed, err := adapter.media.CompleteUpload(ctx, actorID, uploadID, idempotencyKey, adminmedia.CompleteUploadInput{
		CompletionFence: input.CompletionFence,
	})
	if err != nil {
		return admintagscraping.MediaUploadCompletion{}, false, err
	}
	return admintagscraping.MediaUploadCompletion{
		UploadID: completion.UploadID,
		AssetID:  completion.AssetID,
	}, replayed, nil
}

func (adapter adminTagScrapingMediaAdapter) AbandonUpload(
	ctx context.Context,
	actorID string,
	uploadID string,
) error {
	return adapter.media.AbandonUpload(ctx, actorID, uploadID)
}

type playbackIdentityAdapter struct {
	identity *identity.Service
}

func (a *playbackIdentityAdapter) CurrentUserID(c *gin.Context) (string, error) {
	authHeader := c.GetHeader("Authorization")
	if authHeader == "" {
		return "", apperror.Unauthorized(apperror.CodeAuthenticationRequired, "Authentication is required")
	}
	actor, err := a.identity.Authenticate(c.Request.Context(), authHeader)
	if err != nil {
		return "", err
	}
	return actor.UserID, nil
}

type metadataJobsAdapter struct {
	service interface {
		RetryWriteback(context.Context, string, string, adminmetadata.VersionReasonInput) (adminmetadata.WritebackJobDTO, error)
		CancelWriteback(context.Context, string, requestdto.VersionInput) (adminmetadata.WritebackJobDTO, error)
	}
}

var _ adminjobs.MetadataMutator = metadataJobsAdapter{}

func (adapter metadataJobsAdapter) Retry(
	ctx context.Context,
	actorID, jobID string,
	input adminjobs.MetadataMutationInput,
) error {
	_, err := adapter.service.RetryWriteback(ctx, actorID, jobID, adminmetadata.VersionReasonInput{
		ExpectedVersion: input.ExpectedVersion,
		Reason:          input.Reason,
	})
	return err
}

func (adapter metadataJobsAdapter) Cancel(
	ctx context.Context,
	jobID string,
	input adminjobs.MetadataCancelInput,
) error {
	_, err := adapter.service.CancelWriteback(ctx, jobID, requestdto.VersionInput{ExpectedVersion: input.ExpectedVersion})
	return err
}
