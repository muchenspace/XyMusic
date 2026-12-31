package admintagscraping

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"time"

	"xymusic/server/internal/shared/artworkcompletion"
)

const artworkCompletionTimeout = 2 * time.Minute

type AdminMediaArtworkApplier struct {
	media AdminMediaAPI
	newID func() string
}

var _ ArtworkApplier = (*AdminMediaArtworkApplier)(nil)

func NewAdminMediaArtworkApplier(media AdminMediaAPI, newID func() string) (*AdminMediaArtworkApplier, error) {
	if media == nil || newID == nil {
		return nil, errors.New("admin media service is required for scraped artwork")
	}
	return &AdminMediaArtworkApplier{media: media, newID: newID}, nil
}

func (adapter *AdminMediaArtworkApplier) ApplyAlbumArtwork(
	ctx context.Context,
	actorID string,
	albumID string,
	artwork DownloadedArtwork,
) error {
	digest := sha256.Sum256(artwork.Bytes)
	upload, _, err := adapter.media.CreateUpload(ctx, actorID, adapter.newID(), MediaCreateUploadInput{
		Purpose:        MediaPurposeAlbumArtwork,
		TargetID:       albumID,
		FileName:       "scraped-cover." + artwork.Extension,
		ContentType:    artwork.ContentType,
		SizeBytes:      int64(len(artwork.Bytes)),
		ChecksumSHA256: hex.EncodeToString(digest[:]),
	})
	if err != nil {
		return err
	}
	if err := adapter.media.UploadDirect(
		ctx, actorID, upload.ID, bytes.NewReader(artwork.Bytes), int64(len(artwork.Bytes)),
	); err != nil {
		return adapter.abandonAfterFailure(ctx, actorID, upload.ID, err)
	}
	completionContext, cancelCompletion := ArtworkFollowupContext(ctx)
	_, _, err = adapter.media.CompleteUpload(
		completionContext,
		actorID,
		upload.ID,
		adapter.newID(),
		MediaCompleteUploadInput{CompletionFence: &ArtworkCompletionFence{
			ExecutionContext: ctx,
			MutationFence:    completionMutationFenceFromContext(ctx),
		}},
	)
	cancelCompletion()
	if err != nil {
		return adapter.abandonAfterFailure(ctx, actorID, upload.ID, err)
	}
	return nil
}

func (adapter *AdminMediaArtworkApplier) abandonAfterFailure(
	ctx context.Context,
	actorID string,
	uploadID string,
	cause error,
) error {
	cleanupContext, cancelCleanup := ArtworkFollowupContext(ctx)
	defer cancelCleanup()
	if cleanupErr := adapter.media.AbandonUpload(cleanupContext, actorID, uploadID); cleanupErr != nil {
		return errors.Join(cause, cleanupErr)
	}
	return cause
}

func ArtworkFollowupContext(ctx context.Context) (context.Context, context.CancelFunc) {
	return context.WithTimeout(context.WithoutCancel(ctx), artworkCompletionTimeout)
}

type ArtworkCompletionFence struct {
	ExecutionContext context.Context
	MutationFence    artworkcompletion.Fence
}

func (fence *ArtworkCompletionFence) Lock(ctx context.Context, tx artworkcompletion.Transaction) error {
	if fence == nil {
		return nil
	}
	if fence.ExecutionContext != nil {
		if err := fence.ExecutionContext.Err(); err != nil {
			return err
		}
	}
	if fence.MutationFence == nil {
		return nil
	}
	return fence.MutationFence.Lock(ctx, tx)
}
