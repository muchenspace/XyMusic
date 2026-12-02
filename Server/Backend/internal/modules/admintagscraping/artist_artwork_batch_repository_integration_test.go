package admintagscraping

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5/pgconn"

	"xymusic/server/internal/config"
	"xymusic/server/internal/modules/adminmedia"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/testsupport"
)

func TestArtistArtworkBatchClaimAgainstConfiguredPostgres(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run artist artwork batch claim checks")
	}
	testsupport.RequireWriteIntegration(t)
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := config.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = config.ResolveRuntime(cfg, filepath.Dir(absolutePath))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)

	jobIDs := make([]string, 0, 2)
	artistIDs := make([]string, 0, 2)
	t.Cleanup(func() {
		cleanupCtx, cleanupCancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cleanupCancel()
		for _, jobID := range jobIDs {
			_, _ = pool.Exec(cleanupCtx, "DELETE FROM artist_artwork_scraping_jobs WHERE id = $1", jobID)
		}
		for _, artistID := range artistIDs {
			_, _ = pool.Exec(cleanupCtx, "DELETE FROM artists WHERE id = $1", artistID)
		}
	})

	optionsJSON, err := json.Marshal(ArtistArtworkBatchOptions{
		Sources: []Source{SourceQMusic},
		Reason:  "artist artwork claim integration",
	})
	if err != nil {
		t.Fatal(err)
	}
	repository := NewRepository(pool.Pool)
	tests := []struct {
		name       string
		workerID   string
		batchClaim bool
		claim      func(context.Context, string, time.Time) (ArtistArtworkBatchClaimResult, error)
	}{
		{
			name:       "batch",
			workerID:   "artist-artwork-batch-integration-worker",
			batchClaim: true,
			claim: func(ctx context.Context, workerID string, now time.Time) (ArtistArtworkBatchClaimResult, error) {
				return repository.ClaimArtistArtworkBatchItems(ctx, workerID, now, time.Minute, 1)
			},
		},
		{
			name:     "single delegates to batch",
			workerID: "artist-artwork-single-integration-worker",
			claim: func(ctx context.Context, workerID string, now time.Time) (ArtistArtworkBatchClaimResult, error) {
				return repository.ClaimArtistArtworkBatchItem(ctx, workerID, now, time.Minute)
			},
		},
	}

	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			artistID := uuid.NewString()
			jobID := uuid.NewString()
			itemID := uuid.NewString()
			artistIDs = append(artistIDs, artistID)
			jobIDs = append(jobIDs, jobID)
			claimAt := time.Now().UTC()
			artistName := "Artist Artwork Claim " + artistID[:8]

			if _, err := pool.Exec(ctx, `
				INSERT INTO artists (id, name, normalized_name)
				VALUES ($1, $2, $3)`, artistID, artistName, normalizeLookup(artistName)); err != nil {
				t.Fatal(err)
			}
			if _, err := pool.Exec(ctx, `
				INSERT INTO artist_artwork_scraping_jobs (
					id, options, total, created_at, updated_at
				) VALUES ($1, $2::jsonb, 1, $3, $4)`,
				jobID, optionsJSON, time.Date(1900, time.January, 1, 0, 0, 0, 0, time.UTC), claimAt,
			); err != nil {
				t.Fatal(err)
			}
			if _, err := pool.Exec(ctx, `
				INSERT INTO artist_artwork_scraping_job_items (
					id, job_id, artist_id, expected_version, position, next_attempt_at
				) VALUES ($1, $2, $3, 1, 0, $4)`, itemID, jobID, artistID, claimAt); err != nil {
				t.Fatal(err)
			}

			var pendingStatus string
			var pendingAttempts int
			if err := pool.QueryRow(ctx, `
				SELECT status::text, attempts
				FROM artist_artwork_scraping_job_items
				WHERE id = $1`, itemID).Scan(&pendingStatus, &pendingAttempts); err != nil {
				t.Fatal(err)
			}
			if pendingStatus != string(ItemPending) || pendingAttempts != 0 {
				t.Fatalf("initial item state = %s/%d, want PENDING/0", pendingStatus, pendingAttempts)
			}

			result, err := test.claim(ctx, test.workerID, claimAt)
			if err != nil {
				t.Fatal(err)
			}
			if result.FinishJobID != "" {
				t.Fatalf("finish job ID = %q, want an item claim", result.FinishJobID)
			}
			var claimed *ClaimedArtistArtworkBatchItem
			if test.batchClaim {
				if len(result.Items) != 1 {
					t.Fatalf("claimed items = %d, want 1", len(result.Items))
				}
				claimed = &result.Items[0]
			} else {
				if result.Item == nil {
					t.Fatal("single-item claim returned no item")
				}
				claimed = result.Item
			}
			if claimed.Item.ID != itemID || claimed.AttemptID == "" {
				t.Fatalf("claim item/attempt = %q/%q, want %q/non-empty", claimed.Item.ID, claimed.AttemptID, itemID)
			}
			if claimed.Item.AttemptID == nil || *claimed.Item.AttemptID != claimed.AttemptID {
				t.Fatalf("claim attempt fence = %#v/%q", claimed.Item.AttemptID, claimed.AttemptID)
			}

			var status string
			var attempts int
			var lockedBy string
			var attemptID string
			if err := pool.QueryRow(ctx, `
				SELECT status::text, attempts, locked_by, attempt_id::text
				FROM artist_artwork_scraping_job_items
				WHERE id = $1`, itemID).Scan(&status, &attempts, &lockedBy, &attemptID); err != nil {
				t.Fatal(err)
			}
			if status != string(ItemRunning) || attempts != 1 || lockedBy != test.workerID || attemptID != claimed.AttemptID {
				t.Fatalf(
					"claimed database state = %s/%d/%q/%q, want RUNNING/1/%q/%q",
					status, attempts, lockedBy, attemptID, test.workerID, claimed.AttemptID,
				)
			}
		})
	}
}

func TestArtistArtworkBatchCompletionIsAtomicWithUpload(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run the artist artwork completion transaction")
	}
	testsupport.RequireWriteIntegration(t)
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := config.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = config.ResolveRuntime(cfg, filepath.Dir(absolutePath))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Minute)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)

	actorID, artistID := uuid.NewString(), uuid.NewString()
	jobID, itemID, attemptID := uuid.NewString(), uuid.NewString(), uuid.NewString()
	uploadID, oldAssetID, newAssetID := uuid.NewString(), uuid.NewString(), uuid.NewString()
	const workerID = "artist-artwork-finalize-integration"
	t.Cleanup(func() {
		cleanupCtx, cleanupCancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cleanupCancel()
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM media_uploads WHERE id = $1`, uploadID)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM artist_artwork_scraping_jobs WHERE id = $1`, jobID)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM artists WHERE id = $1`, artistID)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM media_assets WHERE id IN ($1, $2)`, oldAssetID, newAssetID)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM users WHERE id = $1`, actorID)
	})

	exec := func(query string, args ...any) {
		t.Helper()
		if _, err := pool.Exec(ctx, query, args...); err != nil {
			t.Fatal(err)
		}
	}
	exec(`INSERT INTO users (id, username, normalized_username, password_hash, role, status)
		VALUES ($1, $2, $2, $3, 'ADMIN', 'ACTIVE')`, actorID, "it_artist_"+actorID[:8], integrationPasswordHash(t, actorID))
	exec(`INSERT INTO media_assets (id, uploader_id, storage_path, kind, mime_type, size_bytes, status)
		VALUES ($1, $2, $3, 'ARTWORK', 'image/jpeg', 48, 'READY')`, oldAssetID, actorID, "artworks/"+oldAssetID+".jpg")
	exec(`INSERT INTO artists (id, name, normalized_name, artwork_asset_id)
		VALUES ($1, $2, $2, $3)`, artistID, "artist artwork completion "+artistID, oldAssetID)
	exec(`INSERT INTO artist_artwork_scraping_jobs (id, requested_by, status, total)
		VALUES ($1, $2, 'RUNNING', 1)`, jobID, actorID)
	exec(`INSERT INTO artist_artwork_scraping_job_items (id, job_id, artist_id, position, status, attempts, attempt_id, locked_by, locked_until)
		VALUES ($1, $2, $3, 0, 'RUNNING', 1, $4, $5, clock_timestamp() - interval '1 second')`, itemID, jobID, artistID, attemptID, workerID)

	mediaRepository := adminmedia.NewRepository(pool.Pool)
	repository := NewRepository(pool.Pool)
	now := time.Now().UTC()
	if err := mediaRepository.CreateUpload(ctx, adminmedia.UploadReservation{
		ID: uploadID, Purpose: adminmedia.PurposeArtistArtwork, TargetID: artistID, UploaderID: actorID,
		StoragePath: "temp/" + uploadID + ".png", OriginalFileName: "scraped-artist.png",
		ExpectedMIMEType: "image/png", ExpectedSize: 64, ExpectedChecksumSHA256: strings.Repeat("a", 64),
		CreatedAt: now, ExpiresAt: now.Add(time.Minute),
	}); err != nil {
		t.Fatal(err)
	}
	claim, err := mediaRepository.ClaimUploadCompletion(ctx, uploadID, uuid.NewString(), now, time.Minute)
	if err != nil || claim.Outcome != adminmedia.CompletionClaimed {
		t.Fatalf("upload claim = %+v, error = %v", claim, err)
	}
	candidate := ArtistCandidate{
		Source: SourceQMusic, ID: "qq-artist", Name: "Artist", ImageURL: "https://y.qq.com/avatar.jpg",
		Aliases: []string{"Alternate"}, Score: 2,
	}
	params := adminmedia.FinalizeUploadParams{
		UploadID: uploadID, CompletionToken: claim.Token, AssetID: newAssetID, Now: now,
		Inspected: adminmedia.InspectedMedia{
			StoragePath: "artworks/" + newAssetID + ".jpg", MIMEType: "image/jpeg", SizeBytes: 48,
			ChecksumSHA256: strings.Repeat("b", 64),
		},
		CompletionFence: &artistArtworkCompletionFence{
			artistID: artistID, expectedVersion: 1, overwrite: true, candidate: candidate,
			mutationFence: &ArtistArtworkBatchMutationFence{
				JobID: jobID, ItemID: itemID, AttemptID: attemptID, WorkerID: workerID,
			},
		},
	}
	assertDurableState := func(wantBatchSuccess bool) {
		t.Helper()
		job, items, err := repository.ArtistArtworkBatch(ctx, jobID, nil)
		if err != nil || len(items) != 1 {
			t.Fatalf("artist batch = %+v / %+v, error = %v", job, items, err)
		}
		item := items[0]
		upload, err := mediaRepository.FindUpload(ctx, uploadID)
		if err != nil {
			t.Fatal(err)
		}
		var attachedAssetID, oldAssetStatus string
		var version int
		var newAssetExists bool
		if err := pool.QueryRow(ctx, `
			SELECT artist.artwork_asset_id::text, artist.version, old.status::text,
			       EXISTS (SELECT 1 FROM media_assets WHERE id = $3)
			FROM artists artist CROSS JOIN media_assets old
			WHERE artist.id = $1 AND old.id = $2`, artistID, oldAssetID, newAssetID,
		).Scan(&attachedAssetID, &version, &oldAssetStatus, &newAssetExists); err != nil {
			t.Fatal(err)
		}
		if !wantBatchSuccess {
			if job.Processed != 0 || job.Succeeded != 0 || item.Status != ItemRunning || item.Candidate != nil ||
				item.AttemptID == nil || *item.AttemptID != attemptID || item.LockedBy == nil || *item.LockedBy != workerID {
				t.Fatalf("batch changed after failed finalization: job = %+v, item = %+v", job, item)
			}
			if upload.Status != adminmedia.UploadStatusCompleting || upload.AssetID != nil ||
				attachedAssetID != oldAssetID || version != 1 || oldAssetStatus != "READY" || newAssetExists {
				t.Fatalf("artwork changed after failed finalization: upload = %+v, attached = %s, version = %d, old status = %s, new exists = %v",
					upload, attachedAssetID, version, oldAssetStatus, newAssetExists)
			}
			return
		}
		if job.Processed != 1 || job.Succeeded != 1 || item.Status != ItemSucceeded || item.AttemptID != nil ||
			item.LockedBy != nil || item.LockedUntil != nil || item.CompletedAt == nil ||
			item.Source == nil || *item.Source != candidate.Source ||
			item.Message == nil || *item.Message != "Artist artwork scraping completed" ||
			!reflect.DeepEqual(item.Candidate, &candidate) {
			t.Fatalf("batch result = %+v, item = %+v", job, item)
		}
		if upload.Status != adminmedia.UploadStatusCompleted || upload.AssetID == nil || *upload.AssetID != newAssetID ||
			attachedAssetID != newAssetID || version != 2 || oldAssetStatus != "DELETE_PENDING" || !newAssetExists {
			t.Fatalf("completed artwork: upload = %+v, attached = %s, version = %d, old status = %s, new exists = %v",
				upload, attachedAssetID, version, oldAssetStatus, newAssetExists)
		}
	}

	if err := mediaRepository.FinalizeUpload(ctx, params); !errors.Is(err, ErrArtistArtworkBatchLeaseLost) {
		t.Fatalf("expired lease finalization error = %v, want ErrArtistArtworkBatchLeaseLost", err)
	}
	assertDurableState(false)
	exec(`UPDATE artist_artwork_scraping_job_items SET locked_until = clock_timestamp() + interval '1 minute' WHERE id = $1`, itemID)

	// Force the media asset insert to fail after the fence has recorded success.
	badWidth := 0
	badParams := params
	badParams.Inspected.Width = &badWidth
	err = mediaRepository.FinalizeUpload(ctx, badParams)
	var postgresErr *pgconn.PgError
	if !errors.As(err, &postgresErr) || postgresErr.Code != "23514" || postgresErr.TableName != "media_assets" {
		t.Fatalf("finalization error = %v, want the media asset check constraint", err)
	}
	assertDurableState(false)

	if err := mediaRepository.FinalizeUpload(ctx, params); err != nil {
		t.Fatal(err)
	}
	assertDurableState(true)
	if err := mediaRepository.FinalizeUpload(ctx, params); err != nil {
		t.Fatalf("finalization replay: %v", err)
	}
	assertDurableState(true)
}
