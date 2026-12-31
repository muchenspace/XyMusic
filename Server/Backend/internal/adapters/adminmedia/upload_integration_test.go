package adminmediaadapter

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"xymusic/server/internal/modules/adminmedia"
	"xymusic/server/internal/platform/clock"
	"xymusic/server/internal/platform/localmedia"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/idempotencyport"
)

type mediaStoreStub struct {
	createUpload           func(context.Context, adminmedia.UploadReservation) error
	findUpload             func(context.Context, string) (adminmedia.UploadReservation, error)
	claimUploadCompletion  func(context.Context, string, string, time.Time, time.Duration) (adminmedia.CompletionClaim, error)
	uploadCompletionStatus func(context.Context, string) (string, error)
	finalizeUpload         func(context.Context, adminmedia.FinalizeUploadParams) error
	failUploadCompletion   func(context.Context, string, string, bool, string, time.Time) error
}

func (stub *mediaStoreStub) CreateUpload(ctx context.Context, upload adminmedia.UploadReservation) error {
	if stub.createUpload == nil {
		return nil
	}
	return stub.createUpload(ctx, upload)
}
func (stub *mediaStoreStub) FindUpload(ctx context.Context, uploadID string) (adminmedia.UploadReservation, error) {
	if stub.findUpload == nil {
		return adminmedia.UploadReservation{}, nil
	}
	return stub.findUpload(ctx, uploadID)
}
func (stub *mediaStoreStub) AttachUploadContent(_ context.Context, _, _, _ string, _ time.Time) (string, bool, error) {
	return "", true, nil
}
func (stub *mediaStoreStub) ClaimUploadCompletion(ctx context.Context, uploadID, token string, now time.Time, lease time.Duration) (adminmedia.CompletionClaim, error) {
	if stub.claimUploadCompletion == nil {
		return adminmedia.CompletionClaim{}, nil
	}
	return stub.claimUploadCompletion(ctx, uploadID, token, now, lease)
}
func (stub *mediaStoreStub) UploadCompletionStatus(ctx context.Context, uploadID string) (string, error) {
	if stub.uploadCompletionStatus == nil {
		return "", nil
	}
	return stub.uploadCompletionStatus(ctx, uploadID)
}
func (stub *mediaStoreStub) FinalizeUpload(ctx context.Context, input adminmedia.FinalizeUploadParams) error {
	if stub.finalizeUpload == nil {
		return nil
	}
	return stub.finalizeUpload(ctx, input)
}
func (stub *mediaStoreStub) FailUploadCompletion(ctx context.Context, uploadID, token string, retryable bool, reason string, now time.Time) error {
	if stub.failUploadCompletion == nil {
		return nil
	}
	return stub.failUploadCompletion(ctx, uploadID, token, retryable, reason, now)
}
func (stub *mediaStoreStub) AbandonUpload(ctx context.Context, actorID, uploadID string) error {
	return nil
}

type directMediaIdempotency struct{}

func (directMediaIdempotency) ExecuteReservation(
	_ context.Context,
	_ idempotencyport.Input,
	op func() (adminmedia.UploadReservationDTO, error),
) (adminmedia.UploadReservationDTO, bool, error) {
	body, err := op()
	return body, false, err
}

func (directMediaIdempotency) ExecuteCompletion(
	_ context.Context,
	_ idempotencyport.Input,
	op func() (adminmedia.UploadCompletionDTO, error),
) (adminmedia.UploadCompletionDTO, bool, error) {
	body, err := op()
	return body, false, err
}

type mediaInspectorStub struct {
	result adminmedia.InspectedMedia
	err    error
}

func (stub *mediaInspectorStub) Inspect(_ context.Context, _ adminmedia.UploadReservation) (adminmedia.InspectedMedia, error) {
	return stub.result, stub.err
}

type fixedClock struct{ now time.Time }

func (f fixedClock) Now() time.Time { return f.now }

func newTestMediaService(
	t *testing.T,
	store adminmedia.Store,
	inspector adminmedia.MediaInspector,
	now time.Time,
) *adminmedia.Service {
	t.Helper()
	tempDir := t.TempDir()
	mediaStore, err := localmedia.NewStore(
		filepath.Join(tempDir, "assets"),
		1024*1024*1024,
	)
	if err != nil {
		t.Fatal(err)
	}

	service, err := adminmedia.NewService(
		300,
		1024*1024*1024,
		adminmedia.ServiceDependencies{
			Sleeper:     clock.System{},
			Repository:  store,
			Idempotency: directMediaIdempotency{},
			LocalMedia:  mediaStore,
			Inspector:   inspector,
			Clock:       fixedClock{now: now},
			IDGenerator: func() string { return "upload-1" },
		})
	if err != nil {
		t.Fatal(err)
	}
	return service
}

func TestCreateUploadReturnsUploadPath(t *testing.T) {
	now := time.Date(2026, 7, 16, 1, 2, 3, 0, time.UTC)
	checksum := strings.Repeat("a", 64)
	var created adminmedia.UploadReservation
	store := &mediaStoreStub{
		createUpload: func(_ context.Context, input adminmedia.UploadReservation) error {
			created = input
			return nil
		},
	}
	service := newTestMediaService(t, store, &mediaInspectorStub{}, now)
	res, _, err := service.CreateUpload(context.Background(), "admin-1", "key-1", adminmedia.CreateUploadInput{
		Purpose:        adminmedia.PurposeTrackSource,
		TargetID:       "00000000-0000-0000-0000-000000000001",
		FileName:       "source.flac",
		ContentType:    "audio/flac",
		SizeBytes:      1024,
		ChecksumSHA256: checksum,
	})
	if err != nil {
		t.Fatal(err)
	}
	// The service returns only reservation data; routes assemble uploadUrl and
	// uploadPath from the upload ID.
	if res.ID != "upload-1" || res.Method != "PUT" || res.UploadPath != "" || res.UploadURL != "" {
		t.Fatalf("unexpected res: %#v", res)
	}
	if created.ID != "upload-1" || created.StoragePath != "temp/upload_upload-1.partial" {
		t.Fatalf("unexpected created: %#v", created)
	}
}

func TestDirectUploadAndComplete(t *testing.T) {
	now := time.Date(2026, 7, 16, 1, 2, 3, 0, time.UTC)
	data := []byte("test audio stream content 1234567890")
	hasher := sha256.New()
	hasher.Write(data)
	checksum := hex.EncodeToString(hasher.Sum(nil))

	store := &mediaStoreStub{
		findUpload: func(_ context.Context, uploadID string) (adminmedia.UploadReservation, error) {
			return adminmedia.UploadReservation{
				ID:                     uploadID,
				Purpose:                adminmedia.PurposeTrackSource,
				TargetID:               "00000000-0000-0000-0000-000000000001",
				UploaderID:             "admin-1",
				StoragePath:            "temp/upload_upload-1.partial",
				Status:                 adminmedia.UploadStatusCreated,
				ExpectedSize:           int64(len(data)),
				ExpectedChecksumSHA256: checksum,
			}, nil
		},
		claimUploadCompletion: func(_ context.Context, uploadID, token string, _ time.Time, _ time.Duration) (adminmedia.CompletionClaim, error) {
			return adminmedia.CompletionClaim{
				Outcome: adminmedia.CompletionClaimed,
				Token:   token,
				Upload: adminmedia.UploadReservation{
					ID:          uploadID,
					Purpose:     adminmedia.PurposeTrackSource,
					TargetID:    "00000000-0000-0000-0000-000000000001",
					StoragePath: "temp/upload_upload-1.partial",
					Status:      adminmedia.UploadStatusCompleting,
				},
			}, nil
		},
		finalizeUpload: func(_ context.Context, input adminmedia.FinalizeUploadParams) error {
			if input.UploadID != "upload-1" || input.Inspected.Kind != "AUDIO_SOURCE" {
				t.Fatalf("unexpected finalize: %#v", input)
			}
			return nil
		},
	}

	dur := int64(120000)
	inspector := &mediaInspectorStub{
		result: adminmedia.InspectedMedia{
			StoragePath:    "sources/upload-1.flac",
			Kind:           "AUDIO_SOURCE",
			MIMEType:       "audio/flac",
			SizeBytes:      int64(len(data)),
			ChecksumSHA256: "abc",
			DurationMs:     &dur,
		},
	}

	service := newTestMediaService(t, store, inspector, now)

	// Direct upload
	err := service.UploadDirect(context.Background(), "admin-1", "upload-1", bytes.NewReader(data), int64(len(data)))
	if err != nil {
		t.Fatal(err)
	}

	// Complete upload
	res, _, err := service.CompleteUpload(context.Background(), "admin-1", "upload-1", "key-comp", adminmedia.CompleteUploadInput{})
	if err != nil {
		t.Fatal(err)
	}
	if res.Status != adminmedia.UploadStatusCompleted || res.UploadID != "upload-1" {
		t.Fatalf("unexpected complete res: %#v", res)
	}
}

func TestValidationErrors(t *testing.T) {
	service := newTestMediaService(t, &mediaStoreStub{}, &mediaInspectorStub{}, time.Now())
	_, _, err := service.CreateUpload(context.Background(), "admin-1", "key-1", adminmedia.CreateUploadInput{
		Purpose: "INVALID",
	})
	if !apperror.IsCode(err, apperror.CodeValidationError) {
		t.Fatalf("expected validation error, got %v", err)
	}
}

func TestCreateAndCompleteUserAvatarUpload(t *testing.T) {
	now := time.Date(2026, 7, 16, 1, 2, 3, 0, time.UTC)
	checksum := strings.Repeat("d", 64)
	var created adminmedia.UploadReservation
	var finalized adminmedia.FinalizeUploadParams

	store := &mediaStoreStub{
		createUpload: func(_ context.Context, input adminmedia.UploadReservation) error {
			created = input
			return nil
		},
		claimUploadCompletion: func(_ context.Context, uploadID, token string, _ time.Time, _ time.Duration) (adminmedia.CompletionClaim, error) {
			return adminmedia.CompletionClaim{
				Outcome: adminmedia.CompletionClaimed,
				Token:   token,
				Upload: adminmedia.UploadReservation{
					ID:          uploadID,
					Purpose:     adminmedia.PurposeUserAvatar,
					TargetID:    "00000000-0000-0000-0000-000000000002",
					StoragePath: "temp/upload_upload-1.partial",
					Status:      adminmedia.UploadStatusCompleting,
				},
			}, nil
		},
		finalizeUpload: func(_ context.Context, input adminmedia.FinalizeUploadParams) error {
			finalized = input
			return nil
		},
	}

	w, h := 400, 400
	inspector := &mediaInspectorStub{
		result: adminmedia.InspectedMedia{
			StoragePath:    "artworks/upload-1.jpg",
			Kind:           "ARTWORK",
			MIMEType:       "image/jpeg",
			SizeBytes:      2048,
			ChecksumSHA256: checksum,
			Width:          &w,
			Height:         &h,
		},
	}

	service := newTestMediaService(t, store, inspector, now)

	// 1. Create upload reservation
	res, _, err := service.CreateUpload(context.Background(), "admin-1", "key-avatar-1", adminmedia.CreateUploadInput{
		Purpose:        adminmedia.PurposeUserAvatar,
		TargetID:       "00000000-0000-0000-0000-000000000002",
		FileName:       "avatar.png",
		ContentType:    "image/png",
		SizeBytes:      2048,
		ChecksumSHA256: checksum,
	})
	if err != nil {
		t.Fatalf("create user avatar upload failed: %v", err)
	}
	if res.Purpose != adminmedia.PurposeUserAvatar || res.TargetID != "00000000-0000-0000-0000-000000000002" {
		t.Fatalf("unexpected res: %#v", res)
	}
	if created.Purpose != adminmedia.PurposeUserAvatar || created.TrackID != nil {
		t.Fatalf("unexpected created reservation: %#v", created)
	}

	// 2. Complete upload
	compRes, _, err := service.CompleteUpload(context.Background(), "admin-1", "upload-1", "key-comp-avatar", adminmedia.CompleteUploadInput{})
	if err != nil {
		t.Fatalf("complete user avatar upload failed: %v", err)
	}
	if compRes.Status != adminmedia.UploadStatusCompleted || compRes.UploadID != "upload-1" {
		t.Fatalf("unexpected complete res: %#v", compRes)
	}
	if finalized.Inspected.Kind != "ARTWORK" {
		t.Fatalf("expected ARTWORK kind in finalized: %#v", finalized)
	}
}
