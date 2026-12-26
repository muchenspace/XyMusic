package admintagscraping

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"

	"github.com/google/uuid"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/artworkcompletion"
)

func (adapter *AdminMediaArtworkApplier) ApplyArtistArtwork(
	ctx context.Context,
	actorID string,
	artistID string,
	expectedVersion int,
	overwrite bool,
	artwork DownloadedArtwork,
) error {
	details := artistArtworkDetailsFromContext(ctx)
	details.reason = NormalizeText(details.reason)
	if expectedVersion < 1 || (details.reason != "" && (javascriptLength(details.reason) < 2 || javascriptLength(details.reason) > 500)) ||
		ValidateArtistCandidate(details.candidate) != nil {
		return apperror.Validation("Artist artwork apply context is invalid")
	}
	digest := sha256.Sum256(artwork.Bytes)
	upload, _, err := adapter.media.CreateUpload(ctx, actorID, uuid.NewString(), MediaCreateUploadInput{
		Purpose:        MediaPurposeArtistArtwork,
		TargetID:       artistID,
		FileName:       "scraped-artist." + artwork.Extension,
		ContentType:    artwork.ContentType,
		SizeBytes:      int64(len(artwork.Bytes)),
		ChecksumSHA256: hex.EncodeToString(digest[:]),
	})
	if err != nil {
		return err
	}
	if err := adapter.media.UploadDirect(
		ctx,
		actorID,
		upload.ID,
		bytes.NewReader(artwork.Bytes),
		int64(len(artwork.Bytes)),
	); err != nil {
		return adapter.abandonAfterFailure(ctx, actorID, upload.ID, err)
	}
	completionContext, cancelCompletion := ArtworkFollowupContext(ctx)
	_, _, err = adapter.media.CompleteUpload(
		completionContext,
		actorID,
		upload.ID,
		uuid.NewString(),
		MediaCompleteUploadInput{CompletionFence: &ArtistArtworkCompletionFence{
			executionContext: ctx,
			MutationFence:    completionMutationFenceFromContext(ctx),
			ArtistID:         artistID,
			ExpectedVersion:  expectedVersion,
			Overwrite:        overwrite,
			reason:           details.reason,
			Candidate:        details.candidate,
		}},
	)
	cancelCompletion()
	if err != nil {
		return adapter.abandonAfterFailure(ctx, actorID, upload.ID, err)
	}
	return nil
}

type ArtistArtworkCompletionFence struct {
	executionContext context.Context
	MutationFence    artworkMutationFence
	ArtistID         string
	ExpectedVersion  int
	Overwrite        bool
	reason           string
	Candidate        ArtistCandidate
}

func (fence *ArtistArtworkCompletionFence) Lock(ctx context.Context, tx artworkcompletion.Transaction) error {
	if fence == nil {
		return nil
	}
	if fence.executionContext != nil {
		if err := fence.executionContext.Err(); err != nil {
			return err
		}
	}
	if fence.MutationFence != nil {
		if err := fence.MutationFence.Lock(ctx, tx); err != nil {
			return err
		}
	}
	if fence.ArtistID == "" || fence.ExpectedVersion < 1 {
		return apperror.Validation("Artist artwork completion fence is invalid")
	}
	target, err := tx.LockArtistArtworkTarget(ctx, fence.ArtistID)
	if err != nil {
		return err
	}
	if target == nil {
		return apperror.NotFound("Artist was not found")
	}
	if target.Version != fence.ExpectedVersion {
		return apperror.Conflict(apperror.CodeVersionConflict, "Artist version is stale", map[string]any{
			"expectedVersion": fence.ExpectedVersion,
			"currentVersion":  target.Version,
		})
	}
	if target.HasArtwork && !fence.Overwrite {
		return apperror.Conflict(
			apperror.CodeResourceConflict,
			"Artist already has artwork; enable overwrite to replace it",
			map[string]any{"artistId": fence.ArtistID},
		)
	}
	if successFence, ok := fence.MutationFence.(artistArtworkSuccessFence); ok {
		if err := successFence.CommitSuccess(ctx, tx, fence.Candidate); err != nil {
			return err
		}
	}
	return nil
}

var _ MediaCompletionFence = (*ArtistArtworkCompletionFence)(nil)
