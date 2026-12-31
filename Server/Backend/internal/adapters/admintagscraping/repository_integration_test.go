package admintagscrapingadapter

import (
	"context"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/adapters/adminmedia"
	"xymusic/server/internal/modules/adminmedia"
	"xymusic/server/internal/modules/admintagscraping"
	"xymusic/server/internal/platform/clock"
	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/platform/database"
	"xymusic/server/internal/platform/localmedia"
	platformsecurity "xymusic/server/internal/platform/security"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/idempotencyport"
	metatags "xymusic/server/internal/shared/metadata"
	"xymusic/server/internal/testsupport"
)

func TestRepositoryReadsConfiguredProductionScrapingState(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production tag scraping queries")
	}
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolutePath))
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
	repository := NewRepository(pool.Pool)
	for _, query := range []string{
		`EXPLAIN SELECT id FROM tag_scraping_jobs WHERE status IN ('PENDING','RUNNING') ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT 1`,
		`EXPLAIN SELECT id FROM tag_scraping_job_items WHERE job_id = '00000000-0000-0000-0000-000000000000'
		 AND status = 'PENDING' AND next_attempt_at <= now() AND attempts < max_attempts
		 ORDER BY next_attempt_at, position FOR UPDATE SKIP LOCKED LIMIT 1`,
		claimedBatchItemSelect + `
		 WHERE item.job_id = '00000000-0000-0000-0000-000000000000'
		   AND item.status = 'PENDING' AND item.next_attempt_at <= now()
		   AND item.attempts < item.max_attempts
		 ORDER BY item.next_attempt_at, item.position FOR UPDATE OF item SKIP LOCKED LIMIT 8`,
	} {
		if _, err := pool.Pool.Exec(ctx, query); err != nil {
			t.Fatalf("batch claim SQL: %v", err)
		}
	}

	var trackID string
	err = pool.Pool.QueryRow(ctx, "SELECT track_id FROM track_metadata ORDER BY updated_at DESC LIMIT 1").Scan(&trackID)
	if err == nil {
		metadata, loadErr := repository.loadMetadata(ctx, trackID)
		if loadErr != nil {
			t.Fatalf("loadMetadata: %v", loadErr)
		}
		if metadata.TrackID != trackID || metadata.Version < 1 {
			t.Fatalf("metadata=%#v", metadata)
		}
	} else if !errors.Is(err, pgx.ErrNoRows) {
		t.Fatalf("select track metadata: %v", err)
	}

	var jobID string
	err = pool.Pool.QueryRow(ctx, "SELECT id FROM tag_scraping_jobs ORDER BY created_at DESC LIMIT 1").Scan(&jobID)
	if err == nil {
		if _, _, lookupErr := repository.Batch(ctx, jobID, nil); lookupErr != nil {
			t.Fatalf("Batch: %v", lookupErr)
		}
	} else if !errors.Is(err, pgx.ErrNoRows) {
		t.Fatalf("select tag scraping batch: %v", err)
	}
}

func TestProductionBatchClaimWindowLoadsMetadataAndRecoversExpiredLeases(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production batch claim window checks")
	}
	testsupport.RequireWriteIntegration(t)
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolutePath))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)

	suffix := uuid.NewString()
	actorID := uuid.NewString()
	trackIDs := []string{uuid.NewString(), uuid.NewString()}
	jobID := ""
	cleanup := func() {
		cleanupContext, cleanupCancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cleanupCancel()
		if jobID != "" {
			_, _ = pool.Exec(cleanupContext, "DELETE FROM tag_scraping_jobs WHERE id = $1", jobID)
		}
		for _, trackID := range trackIDs {
			_, _ = pool.Exec(cleanupContext, "DELETE FROM tracks WHERE id = $1", trackID)
		}
		_, _ = pool.Exec(cleanupContext, "DELETE FROM users WHERE id = $1", actorID)
	}
	t.Cleanup(cleanup)
	cleanup()

	username := "it_tag_claim_" + suffix[:8]
	if _, err := pool.Exec(ctx, `INSERT INTO users(
		id,username,normalized_username,password_hash,role,status
	) VALUES($1,$2,$2,$3,'ADMIN','ACTIVE')`, actorID, username, integrationPasswordHash(t, suffix)); err != nil {
		t.Fatal(err)
	}
	items := make([]admintagscraping.BatchItemInput, 0, len(trackIDs))
	for index, trackID := range trackIDs {
		title := "Batch Claim Track " + suffix[:8] + " " + string(rune('A'+index))
		if _, err := pool.Exec(ctx, `INSERT INTO tracks(
			id,title,normalized_title,status
		) VALUES($1,$2,$3,'READY')`, trackID, title, strings.ToLower(title)); err != nil {
			t.Fatal(err)
		}
		rawTags, err := json.Marshal(metatags.MetadataSnapshot{
			Title: title, Credits: []metatags.MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
		})
		if err != nil {
			t.Fatal(err)
		}
		if _, err := pool.Exec(ctx, `INSERT INTO track_metadata(track_id,raw_tags,overrides,version)
			VALUES($1,$2::jsonb,'{}'::jsonb,1)`, trackID, rawTags); err != nil {
			t.Fatal(err)
		}
		items = append(items, admintagscraping.BatchItemInput{TrackID: trackID, ExpectedVersion: 1})
	}

	repository := NewRepository(pool.Pool)
	jobID, err = repository.CreateBatch(ctx, actorID, admintagscraping.CreateBatchInput{
		Items: items,
		Options: admintagscraping.BatchOptions{
			Sources: []admintagscraping.Source{admintagscraping.SourceQMusic}, MatchMode: admintagscraping.MatchStrict,
			Fields: admintagscraping.ApplyFields{Title: true}, Reason: "batch claim window integration",
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, "UPDATE tag_scraping_jobs SET created_at = '1900-01-01' WHERE id = $1", jobID); err != nil {
		t.Fatal(err)
	}

	now := time.Now().UTC()
	first, err := repository.ClaimBatchItems(ctx, "batch-window-worker-a", now, time.Minute, len(trackIDs))
	if err != nil || first.FinishJobID != "" || len(first.Items) != len(trackIDs) {
		t.Fatalf("first batch claim=%+v error=%v", first, err)
	}
	attempts := make(map[string]struct{}, len(first.Items))
	for _, claim := range first.Items {
		if claim.Metadata == nil || claim.Metadata.TrackID != claim.Item.TrackID ||
			claim.Metadata.Version != 1 || claim.Metadata.Effective.Title == "" ||
			claim.AttemptID == "" || claim.Item.AttemptID == nil || *claim.Item.AttemptID != claim.AttemptID {
			t.Fatalf("claimed item metadata/fence=%+v", claim)
		}
		if _, exists := attempts[claim.AttemptID]; exists {
			t.Fatalf("duplicate attempt id %q", claim.AttemptID)
		}
		attempts[claim.AttemptID] = struct{}{}
	}
	var running, distinctAttempts int
	if err := pool.QueryRow(ctx, `SELECT count(*)::int, count(DISTINCT attempt_id)::int
		FROM tag_scraping_job_items WHERE job_id = $1 AND status = 'RUNNING'`, jobID).Scan(
		&running, &distinctAttempts,
	); err != nil {
		t.Fatal(err)
	}
	if running != len(trackIDs) || distinctAttempts != len(trackIDs) {
		t.Fatalf("running/distinct attempts = %d/%d", running, distinctAttempts)
	}
	var minimumAttempts, maximumAttempts int
	if err := pool.QueryRow(ctx, `SELECT min(attempts), max(max_attempts)
		FROM tag_scraping_job_items WHERE job_id = $1`, jobID).Scan(&minimumAttempts, &maximumAttempts); err != nil {
		t.Fatal(err)
	}
	if minimumAttempts != 1 || maximumAttempts != 3 {
		t.Fatalf("initial retry state = attempts %d/max %d", minimumAttempts, maximumAttempts)
	}

	second, err := repository.ClaimBatchItems(ctx, "batch-window-worker-b", now, time.Minute, len(trackIDs))
	if err != nil || second.FinishJobID != "" || len(second.Items) != 0 {
		t.Fatalf("duplicate batch claim=%+v error=%v", second, err)
	}

	recovered, err := repository.ClaimBatchItems(ctx, "batch-window-worker-b", now.Add(2*time.Minute), time.Minute, 1)
	if err != nil || recovered.FinishJobID != "" || len(recovered.Items) != 1 {
		t.Fatalf("expired batch claim=%+v error=%v", recovered, err)
	}
	if recovered.Items[0].Metadata == nil || recovered.Items[0].Metadata.TrackID != recovered.Items[0].Item.TrackID ||
		recovered.Items[0].AttemptID == "" || recovered.Items[0].AttemptID == first.Items[0].AttemptID ||
		recovered.Items[0].Item.Attempts != 2 ||
		recovered.Items[0].Item.LockedBy == nil || *recovered.Items[0].Item.LockedBy != "batch-window-worker-b" {
		t.Fatalf("expired lease recovery=%+v", recovered.Items[0])
	}
}

func TestProductionBatchRetryItemFencingBackoffAndCancellation(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production tag scraping item retry checks")
	}
	testsupport.RequireWriteIntegration(t)
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolutePath))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)

	suffix := uuid.NewString()
	actorID := uuid.NewString()
	trackID := uuid.NewString()
	jobID := ""
	cleanup := func() {
		cleanupContext, cleanupCancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cleanupCancel()
		if jobID != "" {
			_, _ = pool.Exec(cleanupContext, "DELETE FROM tag_scraping_jobs WHERE id = $1", jobID)
		}
		_, _ = pool.Exec(cleanupContext, "DELETE FROM tracks WHERE id = $1", trackID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM users WHERE id = $1", actorID)
	}
	t.Cleanup(cleanup)
	cleanup()

	username := "it_tag_retry_" + suffix[:8]
	if _, err := pool.Exec(ctx, `INSERT INTO users(
		id,username,normalized_username,password_hash,role,status
	) VALUES($1,$2,$2,$3,'ADMIN','ACTIVE')`, actorID, username, integrationPasswordHash(t, suffix)); err != nil {
		t.Fatal(err)
	}
	title := "Batch Retry Track " + suffix[:8]
	if _, err := pool.Exec(ctx, `INSERT INTO tracks(
		id,title,normalized_title,status
	) VALUES($1,$2,$3,'READY')`, trackID, title, strings.ToLower(title)); err != nil {
		t.Fatal(err)
	}
	rawTags, err := json.Marshal(metatags.MetadataSnapshot{
		Title: title, Credits: []metatags.MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO track_metadata(track_id,raw_tags,overrides,version)
		VALUES($1,$2::jsonb,'{}'::jsonb,1)`, trackID, rawTags); err != nil {
		t.Fatal(err)
	}

	repository := NewRepository(pool.Pool)
	jobID, err = repository.CreateBatch(ctx, actorID, admintagscraping.CreateBatchInput{
		Items: []admintagscraping.BatchItemInput{{TrackID: trackID, ExpectedVersion: 1}},
		Options: admintagscraping.BatchOptions{
			Sources: []admintagscraping.Source{admintagscraping.SourceQMusic}, MatchMode: admintagscraping.MatchStrict,
			Fields: admintagscraping.ApplyFields{Title: true}, Reason: "batch item retry integration",
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, "UPDATE tag_scraping_jobs SET created_at = '1900-01-01' WHERE id = $1", jobID); err != nil {
		t.Fatal(err)
	}

	now := time.Now().UTC()
	first, err := repository.ClaimBatchItems(ctx, "retry-worker-a", now, time.Minute, 1)
	if err != nil || len(first.Items) != 1 {
		t.Fatalf("initial claim=%+v error=%v", first, err)
	}
	claim := first.Items[0]
	if claim.Item.Attempts != 1 || claim.Item.MaxAttempts != 3 {
		t.Fatalf("initial attempts=%d/%d", claim.Item.Attempts, claim.Item.MaxAttempts)
	}
	if _, err := repository.RetryBatchItem(
		ctx, jobID, claim.Item.ID, "wrong-attempt", "retry-worker-a", nil,
		"must be rejected", now.Add(time.Second), now,
	); !errors.Is(err, admintagscraping.ErrBatchLeaseLost) {
		t.Fatalf("stale retry error=%v", err)
	}

	candidate := &admintagscraping.Candidate{ID: "candidate-1", Name: "Retry Candidate", Source: admintagscraping.SourceQMusic}
	nextAttemptAt := now.Add(10 * time.Second)
	control, err := repository.RetryBatchItem(
		ctx, jobID, claim.Item.ID, claim.AttemptID, "retry-worker-a", candidate,
		"temporary upstream failure", nextAttemptAt, now,
	)
	if err != nil || !control.Owned || control.CancelRequested {
		t.Fatalf("retry control=%+v error=%v", control, err)
	}
	var status string
	var attempts int
	var lockedBy *string
	var storedCandidate []byte
	var storedNext time.Time
	if err := pool.QueryRow(ctx, `SELECT status::text,attempts,locked_by,candidate,next_attempt_at
		FROM tag_scraping_job_items WHERE id = $1`, claim.Item.ID).Scan(
		&status, &attempts, &lockedBy, &storedCandidate, &storedNext,
	); err != nil {
		t.Fatal(err)
	}
	if status != string(admintagscraping.ItemPending) || attempts != 1 || lockedBy != nil ||
		storedNext.Sub(nextAttemptAt.Truncate(time.Microsecond)) != 0 {
		t.Fatalf("requeued item state=%s attempts=%d lockedBy=%v next=%s", status, attempts, lockedBy, storedNext)
	}
	var stored admintagscraping.Candidate
	if err := json.Unmarshal(storedCandidate, &stored); err != nil {
		t.Fatal(err)
	}
	if stored.ID != candidate.ID || stored.Source != candidate.Source {
		t.Fatalf("stored candidate=%+v", stored)
	}

	beforeDue, err := repository.ClaimBatchItems(ctx, "retry-worker-b", now.Add(5*time.Second), time.Minute, 1)
	if err != nil || len(beforeDue.Items) != 0 {
		t.Fatalf("claim before backoff=%+v error=%v", beforeDue, err)
	}
	second, err := repository.ClaimBatchItems(ctx, "retry-worker-b", nextAttemptAt.Add(time.Second), time.Minute, 1)
	if err != nil || len(second.Items) != 1 {
		t.Fatalf("claim after backoff=%+v error=%v", second, err)
	}
	secondClaim := second.Items[0]
	if secondClaim.Item.Attempts != 2 || secondClaim.AttemptID == claim.AttemptID ||
		secondClaim.Item.LockedBy == nil || *secondClaim.Item.LockedBy != "retry-worker-b" {
		t.Fatalf("second attempt=%+v", secondClaim)
	}

	if err := repository.RequestBatchCancel(ctx, jobID); err != nil {
		t.Fatal(err)
	}
	control, err = repository.RetryBatchItem(
		ctx, jobID, secondClaim.Item.ID, secondClaim.AttemptID, "retry-worker-b", nil,
		"cancelled retry", nextAttemptAt.Add(2*time.Second), nextAttemptAt.Add(time.Second),
	)
	if err != nil || !control.Owned || !control.CancelRequested {
		t.Fatalf("cancelled retry control=%+v error=%v", control, err)
	}
	completedIDs, err := repository.CompleteBatchItems(
		ctx, jobID, "retry-worker-b", []admintagscraping.BatchItemCompletion{{
			ItemID: secondClaim.Item.ID, AttemptID: secondClaim.AttemptID,
			Status: admintagscraping.ItemSkipped, Message: "The batch was cancelled",
		}}, nextAttemptAt.Add(2*time.Second),
	)
	if err != nil || len(completedIDs) != 1 || completedIDs[0] != secondClaim.Item.ID {
		t.Fatalf("cancelled completion=%v error=%v", completedIDs, err)
	}
	if err := pool.QueryRow(ctx, `SELECT status::text,attempts,candidate
		FROM tag_scraping_job_items WHERE id = $1`, secondClaim.Item.ID).Scan(
		&status, &attempts, &storedCandidate,
	); err != nil {
		t.Fatal(err)
	}
	if status != string(admintagscraping.ItemSkipped) || attempts != 2 || storedCandidate != nil {
		t.Fatalf("cancelled item state=%s attempts=%d candidate=%s", status, attempts, storedCandidate)
	}
}

func TestProductionArchivedTrackScrapingGuards(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run archived track scraping guards")
	}
	testsupport.RequireWriteIntegration(t)
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolutePath))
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

	suffix := uuid.NewString()
	actorID := uuid.NewString()
	trackID := uuid.NewString()
	rootID := uuid.NewString()
	sourceID := uuid.NewString()
	rootPath := filepath.Join(os.TempDir(), "tag-scraping-archived-"+suffix)
	cleanup := func() {
		cleanupContext, cleanupCancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cleanupCancel()
		_, _ = pool.Exec(cleanupContext, "DELETE FROM local_music_source_tracks WHERE track_id = $1", trackID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM local_music_sources WHERE id = $1", sourceID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM track_metadata WHERE track_id = $1", trackID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM tracks WHERE id = $1", trackID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM library_roots WHERE id = $1", rootID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM users WHERE id = $1", actorID)
	}
	t.Cleanup(cleanup)
	cleanup()

	username := "it_tag_archived_" + suffix[:8]
	if _, err := pool.Exec(ctx, `INSERT INTO users(
		id,username,normalized_username,password_hash,role,status
	) VALUES($1,$2,$2,$3,'ADMIN','ACTIVE')`, actorID, username, integrationPasswordHash(t, suffix)); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO tracks(
		id,title,normalized_title,status
	) VALUES($1,$2,$3,'ARCHIVED')`, trackID, "Archived Track "+suffix[:8], "archived track "+suffix); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO library_roots(
		id,name,path,normalized_path,mode,enabled,scan_on_startup,status
	) VALUES($1,$2,$3,$3,'READ_WRITE',true,false,'READY')`, rootID, "Archived Root "+suffix[:8], rootPath); err != nil {
		t.Fatal(err)
	}
	checksum := strings.Repeat("a", 56) + suffix[:8]
	sourcePath := "archived-" + suffix[:8] + ".flac"
	if _, err := pool.Exec(ctx, `INSERT INTO local_music_sources(
		id,root_id,source_path,normalized_source_path,checksum_sha256,size_bytes,
		modified_at,track_id,status
	) VALUES($1,$2,$3,$3,$4,100,now(),$5,'READY')`, sourceID, rootID, sourcePath, checksum, trackID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO local_music_source_tracks(
		source_id,track_id
	) VALUES($1,$2)`, sourceID, trackID); err != nil {
		t.Fatal(err)
	}
	rawTags, err := json.Marshal(metatags.MetadataSnapshot{
		Title: "Archived Track", Credits: []metatags.MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO track_metadata(track_id,source_id,raw_tags,overrides,version)
		VALUES($1,$2,$3::jsonb,'{}'::jsonb,1)`, trackID, sourceID, rawTags); err != nil {
		t.Fatal(err)
	}

	repository := NewRepository(pool.Pool)
	metadata, err := repository.Metadata(ctx, trackID)
	if err != nil || metadata.TrackStatus != admintagscraping.ArchivedTrackStatus {
		t.Fatalf("metadata=%+v error=%v", metadata, err)
	}
	if _, err := repository.UpdateMetadata(
		ctx, actorID, trackID, 1,
		admintagscraping.MetadataPatch{"title": "Must not change"}, "archived track guard",
	); !apperror.IsCode(err, apperror.CodeInvalidStateTransition) || !admintagscraping.IsArchivedTrackError(err) {
		t.Fatalf("metadata update error = %#v", err)
	}
	var version int
	var overrides string
	if err := pool.QueryRow(ctx, `SELECT version,overrides::text FROM track_metadata WHERE track_id=$1`, trackID).Scan(&version, &overrides); err != nil {
		t.Fatal(err)
	}
	if version != 1 || overrides != "{}" {
		t.Fatalf("version/overrides = %d/%s", version, overrides)
	}
}

func TestProductionBatchCancellationAcrossServiceInstances(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production tag scraping cancellation")
	}
	testsupport.RequireWriteIntegration(t)
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolutePath))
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

	suffix := uuid.NewString()
	actorID := uuid.NewString()
	rootID := uuid.NewString()
	sourceID := uuid.NewString()
	trackID := uuid.NewString()
	var jobID string
	cleanup := func() {
		cleanupContext, cleanupCancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cleanupCancel()
		if jobID != "" {
			_, _ = pool.Exec(cleanupContext, "DELETE FROM tag_scraping_jobs WHERE id = $1", jobID)
		}
		_, _ = pool.Exec(cleanupContext, "DELETE FROM metadata_writeback_jobs WHERE track_id = $1", trackID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM local_music_source_tracks WHERE source_id = $1", sourceID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM local_music_sources WHERE id = $1", sourceID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM tracks WHERE id = $1", trackID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM library_roots WHERE id = $1", rootID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM users WHERE id = $1", actorID)
	}
	t.Cleanup(cleanup)
	cleanup()

	username := "it_tag_cancel_" + suffix[:8]
	passwordHash, err := platformsecurity.HashPassword("tag-cancel-integration-" + suffix)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO users(
		id,username,normalized_username,password_hash,role,status
	) VALUES($1,$2,$2,$3,'ADMIN','ACTIVE')`, actorID, username, passwordHash); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO tracks(
		id,title,normalized_title,status
	) VALUES($1,'Original title',$2,'READY')`, trackID, "original title "+suffix); err != nil {
		t.Fatal(err)
	}
	rootPath := filepath.Join(os.TempDir(), "tag-cancel-root-"+suffix)
	if _, err := pool.Exec(ctx, `INSERT INTO library_roots(
		id,name,path,normalized_path,mode,enabled,scan_on_startup,status
	) VALUES($1,$2,$3,$3,'READ_WRITE',true,false,'READY')`, rootID, "Tag cancel root "+suffix[:8], rootPath); err != nil {
		t.Fatal(err)
	}
	sourcePath := filepath.Join(rootPath, "track.flac")
	if _, err := pool.Exec(ctx, `INSERT INTO local_music_sources(
		id,root_id,track_id,source_path,normalized_source_path,checksum_sha256,size_bytes,modified_at,status
	) VALUES($1,$2,$3,$4,$4,repeat('a',64),1,now(),'READY')`, sourceID, rootID, trackID, sourcePath); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO local_music_source_tracks(source_id,track_id)
		VALUES($1,$2)`, sourceID, trackID); err != nil {
		t.Fatal(err)
	}
	rawTags, err := json.Marshal(metatags.MetadataSnapshot{
		Title: "Original title", Credits: []metatags.MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO track_metadata(track_id,source_id,raw_tags,overrides,version)
		VALUES($1,$2,$3::jsonb,'{}'::jsonb,1)`, trackID, sourceID, rawTags); err != nil {
		t.Fatal(err)
	}

	repository := NewRepository(pool.Pool)
	processor := newBlockingBatchProcessor(false)
	api, err := admintagscraping.NewBatchService(admintagscraping.BatchServiceDependencies{Clock: clock.System{}, WorkerID: "integration-scrape", Store: repository, Processor: processor})
	if err != nil {
		t.Fatal(err)
	}
	workerID := "tag-cancel-integration-" + suffix
	worker, err := admintagscraping.NewBatchService(admintagscraping.BatchServiceDependencies{
		Clock: clock.System{}, Store: repository, Processor: processor, WorkerID: workerID,
		Lease: 2 * time.Minute, Heartbeat: 30 * time.Second,
	})
	if err != nil {
		t.Fatal(err)
	}
	created, err := api.Create(ctx, actorID, admintagscraping.CreateBatchInput{
		Items: []admintagscraping.BatchItemInput{{TrackID: trackID, ExpectedVersion: 1}},
		Options: admintagscraping.BatchOptions{
			Sources: []admintagscraping.Source{admintagscraping.SourceQMusic}, MatchMode: admintagscraping.MatchStrict,
			Fields: admintagscraping.ApplyFields{Title: true, Overwrite: true}, WriteBack: true,
			Reason: "cross-process cancellation integration",
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	jobID = created.ID
	if _, err := pool.Exec(ctx, "UPDATE tag_scraping_jobs SET created_at = '2000-01-01' WHERE id = $1", jobID); err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC()
	claimResult, err := repository.ClaimBatchItems(ctx, workerID, now, 2*time.Minute, 1)
	if err != nil || len(claimResult.Items) != 1 || claimResult.Items[0].Job.ID != jobID {
		t.Fatalf("claim=%+v error=%v", claimResult, err)
	}
	claimed := claimResult.Items[0]
	processed := make(chan struct{})
	go func() {
		worker.ProcessClaims(context.Background(), []admintagscraping.ClaimedBatchItem{claimed})
		close(processed)
	}()
	waitForSignal(t, processor.started, "production batch search did not start")
	if _, err := api.Cancel(ctx, jobID); err != nil {
		t.Fatal(err)
	}
	fencedContext := admintagscraping.WithBatchMutationFence(ctx, &admintagscraping.BatchMutationFence{
		JobID:     jobID,
		ItemID:    claimed.Item.ID,
		AttemptID: claimed.AttemptID,
		WorkerID:  workerID,
	})
	if _, err := repository.UpdateMetadata(
		fencedContext, actorID, trackID, 1,
		admintagscraping.MetadataPatch{"title": "Must not be applied"}, "cancelled batch",
	); !errors.Is(err, admintagscraping.ErrBatchCancellationRequested) {
		t.Fatalf("cancelled metadata update error = %v", err)
	}
	if _, err := repository.EnqueueWriteback(
		fencedContext, actorID, trackID, 1, "cancelled batch",
	); !errors.Is(err, admintagscraping.ErrBatchCancellationRequested) {
		t.Fatalf("cancelled writeback enqueue error = %v", err)
	}
	control, err := repository.RenewBatchItemLease(
		ctx, jobID, claimed.Item.ID, claimed.AttemptID, workerID, now.Add(2*time.Minute),
	)
	if err != nil || !control.Owned || !control.CancelRequested {
		t.Fatalf("lease control=%+v error=%v", control, err)
	}
	close(processor.release)
	waitForSignal(t, processed, "production batch item did not stop after cancellation")
	job, items, err := repository.Batch(ctx, jobID, nil)
	if err != nil || len(items) != 1 || items[0].Status != admintagscraping.ItemSkipped || processor.applyCalls.Load() != 0 {
		t.Fatalf("job/items/apply=%+v/%+v/%d error=%v", job, items, processor.applyCalls.Load(), err)
	}
	finished, err := repository.FinishBatch(ctx, jobID, time.Now().UTC())
	if err != nil || !finished {
		t.Fatalf("finish=%v error=%v", finished, err)
	}
	job, _, err = repository.Batch(ctx, jobID, nil)
	if err != nil || job.Status != admintagscraping.JobCancelled || job.Succeeded != 0 || job.Failed != 0 {
		t.Fatalf("cancelled job=%+v error=%v", job, err)
	}
	var version, writebacks int
	var overrides string
	if err := pool.QueryRow(ctx, `SELECT version,overrides::text,
		(SELECT count(*)::int FROM metadata_writeback_jobs WHERE track_id=$1)
		FROM track_metadata WHERE track_id=$1`, trackID).Scan(&version, &overrides, &writebacks); err != nil {
		t.Fatal(err)
	}
	if version != 1 || overrides != "{}" || writebacks != 0 {
		t.Fatalf("metadata version/overrides/writebacks=%d/%s/%d", version, overrides, writebacks)
	}
}

func TestProductionBatchAttemptFenceAndCancelledCompletion(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production tag scraping attempt fencing")
	}
	testsupport.RequireWriteIntegration(t)
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolutePath))
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)

	suffix := uuid.NewString()
	actorID := uuid.NewString()
	artistID := uuid.NewString()
	trackID := uuid.NewString()
	jobIDs := make([]string, 0, 2)
	cleanup := func() {
		cleanupContext, cleanupCancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cleanupCancel()
		for _, jobID := range jobIDs {
			_, _ = pool.Exec(cleanupContext, "DELETE FROM tag_scraping_jobs WHERE id = $1", jobID)
		}
		_, _ = pool.Exec(cleanupContext, "DELETE FROM tracks WHERE id = $1", trackID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM artists WHERE id = $1", artistID)
		_, _ = pool.Exec(cleanupContext, "DELETE FROM users WHERE id = $1", actorID)
	}
	t.Cleanup(cleanup)
	cleanup()

	username := "it_tag_fence_" + suffix[:8]
	artistName := "Attempt Fence Artist " + suffix[:8]
	if _, err := pool.Exec(ctx, `INSERT INTO users(
		id,username,normalized_username,password_hash,role,status
	) VALUES($1,$2,$2,$3,'ADMIN','ACTIVE')`, actorID, username, integrationPasswordHash(t, suffix)); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO artists(id,name,normalized_name)
		VALUES($1,$2,$3)`, artistID, artistName, metatags.NormalizeLookup(artistName)); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO tracks(
		id,title,normalized_title,status
	) VALUES($1,$2,$3,'READY')`, trackID, "Attempt Fence Original "+suffix[:8], "attempt fence original "+suffix[:8]); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO track_artists(track_id,artist_id,role,sort_order)
		VALUES($1,$2,'PRIMARY',0)`, trackID, artistID); err != nil {
		t.Fatal(err)
	}

	repository := NewRepository(pool.Pool)
	createBatch := func(expectedVersion int) string {
		t.Helper()
		jobID, createErr := repository.CreateBatch(ctx, actorID, admintagscraping.CreateBatchInput{
			Items: []admintagscraping.BatchItemInput{{TrackID: trackID, ExpectedVersion: expectedVersion}},
			Options: admintagscraping.BatchOptions{
				Sources: []admintagscraping.Source{admintagscraping.SourceQMusic}, MatchMode: admintagscraping.MatchStrict,
				Fields: admintagscraping.ApplyFields{Title: true, Overwrite: true}, Reason: "attempt fence integration",
			},
		})
		if createErr != nil {
			t.Fatal(createErr)
		}
		jobIDs = append(jobIDs, jobID)
		if _, createErr = pool.Exec(ctx, "UPDATE tag_scraping_jobs SET created_at = '1900-01-01' WHERE id = $1", jobID); createErr != nil {
			t.Fatal(createErr)
		}
		return jobID
	}

	jobID := createBatch(1)
	now := time.Now().UTC()
	claimAResult, err := repository.ClaimBatchItems(ctx, "attempt-worker-a", now, time.Minute, 1)
	if err != nil || len(claimAResult.Items) != 1 || claimAResult.Items[0].Job.ID != jobID {
		t.Fatalf("claim A=%+v error=%v", claimAResult, err)
	}
	claimA := claimAResult.Items[0]
	claimBResult, err := repository.ClaimBatchItems(ctx, "attempt-worker-b", now.Add(2*time.Minute), time.Minute, 1)
	if err != nil || len(claimBResult.Items) != 1 || claimBResult.Items[0].Job.ID != jobID || claimBResult.Items[0].AttemptID == claimA.AttemptID {
		t.Fatalf("claim B=%+v error=%v", claimBResult, err)
	}
	claimB := claimBResult.Items[0]
	fenceAContext := admintagscraping.WithBatchMutationFence(ctx, &admintagscraping.BatchMutationFence{
		JobID: jobID, ItemID: claimA.Item.ID, AttemptID: claimA.AttemptID, WorkerID: "attempt-worker-a",
	})
	if _, err := repository.Metadata(fenceAContext, trackID); !errors.Is(err, admintagscraping.ErrBatchLeaseLost) {
		t.Fatalf("stale Metadata error = %v", err)
	}
	if _, err := repository.UpdateMetadata(
		fenceAContext, actorID, trackID, 1,
		admintagscraping.MetadataPatch{"title": "Stale attempt must not apply"}, "stale attempt",
	); !errors.Is(err, admintagscraping.ErrBatchLeaseLost) {
		t.Fatalf("stale UpdateMetadata error = %v", err)
	}
	staleCompletedIDs, err := repository.CompleteBatchItems(
		ctx, jobID, "attempt-worker-a", []admintagscraping.BatchItemCompletion{{
			ItemID: claimA.Item.ID, AttemptID: claimA.AttemptID,
			Status: admintagscraping.ItemSucceeded, Message: "stale completion",
		}}, now.Add(2*time.Minute),
	)
	if err != nil || len(staleCompletedIDs) != 0 {
		t.Fatalf("stale CompleteBatchItems=%v error=%v", staleCompletedIDs, err)
	}
	var metadataRows int
	if err := pool.QueryRow(ctx, "SELECT count(*)::int FROM track_metadata WHERE track_id = $1", trackID).Scan(&metadataRows); err != nil {
		t.Fatal(err)
	}
	job, items, err := repository.Batch(ctx, jobID, nil)
	if err != nil || metadataRows != 0 || job.Processed != 0 || job.Succeeded != 0 || job.Failed != 0 ||
		len(items) != 1 || items[0].Status != admintagscraping.ItemRunning || items[0].AttemptID == nil || *items[0].AttemptID != claimB.AttemptID {
		t.Fatalf("state after stale attempt: metadata=%d job=%+v items=%+v error=%v", metadataRows, job, items, err)
	}

	fenceBContext := admintagscraping.WithBatchMutationFence(ctx, &admintagscraping.BatchMutationFence{
		JobID: jobID, ItemID: claimB.Item.ID, AttemptID: claimB.AttemptID, WorkerID: "attempt-worker-b",
	})
	baseline, err := repository.Metadata(fenceBContext, trackID)
	if err != nil || baseline.Version != 1 {
		t.Fatalf("current attempt baseline=%+v error=%v", baseline, err)
	}
	updatedTitle := "Attempt Fence Updated " + suffix[:8]
	updated, err := repository.UpdateMetadata(
		fenceBContext, actorID, trackID, baseline.Version,
		admintagscraping.MetadataPatch{"title": updatedTitle}, "current attempt",
	)
	if err != nil || updated.Version != 2 || updated.Effective.Title != updatedTitle {
		t.Fatalf("current attempt update=%+v error=%v", updated, err)
	}
	acceptedIDs, err := repository.CompleteBatchItems(ctx, jobID, "attempt-worker-b", []admintagscraping.BatchItemCompletion{{
		ItemID: claimB.Item.ID, AttemptID: claimB.AttemptID,
		Status: admintagscraping.ItemSucceeded, Message: "completed by current attempt",
	}}, now.Add(2*time.Minute))
	if err != nil || len(acceptedIDs) != 1 || acceptedIDs[0] != claimB.Item.ID {
		t.Fatalf("current CompleteBatchItems=%v error=%v", acceptedIDs, err)
	}
	if finished, err := repository.FinishBatch(ctx, jobID, now.Add(2*time.Minute)); err != nil || !finished {
		t.Fatalf("FinishBatch=%v error=%v", finished, err)
	}
	job, items, err = repository.Batch(ctx, jobID, nil)
	if err != nil || job.Status != admintagscraping.JobCompleted || job.Processed != 1 || job.Succeeded != 1 || job.Failed != 0 ||
		len(items) != 1 || items[0].Status != admintagscraping.ItemSucceeded {
		t.Fatalf("completed current attempt job=%+v items=%+v error=%v", job, items, err)
	}

	cancelledJobID := createBatch(updated.Version)
	cancelledClaimResult, err := repository.ClaimBatchItems(ctx, "cancelled-completion-worker", now.Add(3*time.Minute), time.Minute, 1)
	if err != nil || len(cancelledClaimResult.Items) != 1 || cancelledClaimResult.Items[0].Job.ID != cancelledJobID {
		t.Fatalf("cancelled completion claim=%+v error=%v", cancelledClaimResult, err)
	}
	cancelledClaim := cancelledClaimResult.Items[0]
	if err := repository.RequestBatchCancel(ctx, cancelledJobID); err != nil {
		t.Fatal(err)
	}
	candidate := &admintagscraping.Candidate{ID: "must-be-discarded", Name: "Must Be Discarded", Source: admintagscraping.SourceQMusic}
	acceptedIDs, err = repository.CompleteBatchItems(ctx, cancelledJobID, "cancelled-completion-worker", []admintagscraping.BatchItemCompletion{{
		ItemID: cancelledClaim.Item.ID, AttemptID: cancelledClaim.AttemptID,
		Status: admintagscraping.ItemSucceeded, Candidate: candidate, Message: "must be replaced",
	}}, now.Add(3*time.Minute))
	if err != nil || len(acceptedIDs) != 1 || acceptedIDs[0] != cancelledClaim.Item.ID {
		t.Fatalf("cancelled CompleteBatchItems=%v error=%v", acceptedIDs, err)
	}
	cancelledJob, cancelledItems, err := repository.Batch(ctx, cancelledJobID, nil)
	if err != nil || cancelledJob.Processed != 1 || cancelledJob.Succeeded != 0 || cancelledJob.Failed != 0 ||
		len(cancelledItems) != 1 || cancelledItems[0].Status != admintagscraping.ItemSkipped || cancelledItems[0].Candidate != nil ||
		cancelledItems[0].Source != nil || pointerValue(cancelledItems[0].Message) != "The batch was cancelled" {
		t.Fatalf("cancelled completion job=%+v items=%+v error=%v", cancelledJob, cancelledItems, err)
	}
	if finished, err := repository.FinishBatch(ctx, cancelledJobID, now.Add(3*time.Minute)); err != nil || !finished {
		t.Fatalf("finish cancelled batch=%v error=%v", finished, err)
	}
	cancelledJob, _, err = repository.Batch(ctx, cancelledJobID, nil)
	if err != nil || cancelledJob.Status != admintagscraping.JobCancelled || cancelledJob.Succeeded != 0 || cancelledJob.Failed != 0 {
		t.Fatalf("finished cancelled job=%+v error=%v", cancelledJob, err)
	}
}

func TestProductionStaleBatchAttemptCannotCommitMutations(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production stale-attempt fencing")
	}
	testsupport.RequireWriteIntegration(t)
	absolutePath, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolutePath).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolutePath))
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

	suffix := uuid.NewString()
	actorID := uuid.NewString()
	albumID := uuid.NewString()
	trackID := uuid.NewString()
	uploadID := uuid.NewString()
	assetID := uuid.NewString()
	raceUploadID := uuid.NewString()
	raceAssetID := uuid.NewString()
	var jobID, laterJobID string
	cleanup := func() {
		cleanupContext, cleanupCancel := context.WithTimeout(context.Background(), 15*time.Second)
		defer cleanupCancel()
		_, _ = pool.Exec(cleanupContext, `delete from media_uploads where id = any($1::uuid[])`, []string{uploadID, raceUploadID})
		_, _ = pool.Exec(cleanupContext, `delete from media_assets where id = any($1::uuid[])`, []string{assetID, raceAssetID})
		for _, cleanupJobID := range []string{jobID, laterJobID} {
			if cleanupJobID != "" {
				_, _ = pool.Exec(cleanupContext, `delete from tag_scraping_jobs where id = $1`, cleanupJobID)
			}
		}
		_, _ = pool.Exec(cleanupContext, `delete from metadata_writeback_jobs where track_id = $1`, trackID)
		_, _ = pool.Exec(cleanupContext, `delete from track_metadata where track_id = $1`, trackID)
		_, _ = pool.Exec(cleanupContext, `delete from tracks where id = $1`, trackID)
		_, _ = pool.Exec(cleanupContext, `delete from albums where id = $1`, albumID)
		_, _ = pool.Exec(cleanupContext, `delete from users where id = $1`, actorID)
	}
	t.Cleanup(cleanup)
	cleanup()

	username := "it_tag_stale_" + suffix[:8]
	if _, err := pool.Exec(ctx, `insert into users(
		id,username,normalized_username,password_hash,role,status
	) values($1,$2,$2,$3,'ADMIN','ACTIVE')`, actorID, username, integrationPasswordHash(t, suffix)); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `insert into albums(id,title,normalized_title)
		values($1,'Stale attempt album',$2)`, albumID, "stale attempt album "+suffix); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `insert into tracks(
		id,album_id,title,normalized_title,status
	) values($1,$2,'Original title',$3,'READY')`, trackID, albumID, "original title "+suffix); err != nil {
		t.Fatal(err)
	}

	repository := NewRepository(pool.Pool)
	batchInput := admintagscraping.CreateBatchInput{
		Items: []admintagscraping.BatchItemInput{{TrackID: trackID, ExpectedVersion: 1}},
		Options: admintagscraping.BatchOptions{
			Sources: []admintagscraping.Source{admintagscraping.SourceQMusic}, MatchMode: admintagscraping.MatchStrict,
			Fields:    admintagscraping.ApplyFields{Title: true, Cover: true, Overwrite: true},
			WriteBack: true, Reason: "stale attempt integration",
		},
	}
	jobID, err = repository.CreateBatch(ctx, actorID, batchInput)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `update tag_scraping_jobs set created_at = '1999-01-01' where id = $1`, jobID); err != nil {
		t.Fatal(err)
	}
	attemptAResult, err := repository.ClaimBatchItems(ctx, "worker-a", time.Now().UTC(), time.Minute, 1)
	if err != nil || len(attemptAResult.Items) != 1 || attemptAResult.Items[0].Job.ID != jobID ||
		attemptAResult.Items[0].Item.LockedUntil == nil {
		t.Fatalf("attempt A claim = %+v error=%v", attemptAResult, err)
	}
	attemptA := attemptAResult.Items[0]
	laterJobID, err = repository.CreateBatch(ctx, actorID, batchInput)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `update tag_scraping_jobs set created_at = '2000-01-01' where id = $1`, laterJobID); err != nil {
		t.Fatal(err)
	}
	leaseStillActiveNow := attemptA.Item.LockedUntil.Add(-time.Second)
	laterClaimResult, err := repository.ClaimBatchItems(ctx, "later-worker", leaseStillActiveNow, time.Minute, 1)
	if err != nil || len(laterClaimResult.Items) != 1 || laterClaimResult.Items[0].Job.ID != laterJobID {
		t.Fatalf("claim behind active lease = %+v error=%v", laterClaimResult, err)
	}
	if finished, err := repository.FinishBatch(ctx, jobID, leaseStillActiveNow); err != nil || finished {
		t.Fatalf("active leased batch finished=%v error=%v", finished, err)
	}
	leasedJob, leasedItems, err := repository.Batch(ctx, jobID, nil)
	if err != nil || leasedJob.Status != admintagscraping.JobRunning || len(leasedItems) != 1 ||
		leasedItems[0].AttemptID == nil || *leasedItems[0].AttemptID != attemptA.AttemptID {
		t.Fatalf("active leased batch changed job=%+v items=%+v error=%v", leasedJob, leasedItems, err)
	}
	attemptBNow := attemptA.Item.LockedUntil.Add(time.Second)
	attemptBResult, err := repository.ClaimBatchItems(ctx, "worker-b", attemptBNow, time.Minute, 1)
	if err != nil || len(attemptBResult.Items) != 1 || attemptBResult.Items[0].Item.ID != attemptA.Item.ID ||
		attemptBResult.Items[0].AttemptID == attemptA.AttemptID {
		t.Fatalf("attempt B claim = %+v error=%v", attemptBResult, err)
	}
	attemptB := attemptBResult.Items[0]
	staleContext := admintagscraping.WithBatchMutationFence(ctx, &admintagscraping.BatchMutationFence{
		JobID: jobID, ItemID: attemptA.Item.ID,
		AttemptID: attemptA.AttemptID, WorkerID: "worker-a",
	})
	if _, err := repository.UpdateMetadata(
		staleContext,
		actorID,
		trackID,
		1,
		admintagscraping.MetadataPatch{"title": "Must not be applied"},
		"stale attempt",
	); !errors.Is(err, admintagscraping.ErrBatchLeaseLost) {
		t.Fatalf("stale metadata update error = %v", err)
	}
	var metadataCount int
	if err := pool.QueryRow(ctx, `select count(*)::int from track_metadata where track_id = $1`, trackID).Scan(&metadataCount); err != nil {
		t.Fatal(err)
	}
	if metadataCount != 0 {
		t.Fatalf("stale attempt created %d metadata rows", metadataCount)
	}
	rawTags, err := json.Marshal(metatags.MetadataSnapshot{
		Title: "Original title", Credits: []metatags.MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `insert into track_metadata(track_id,raw_tags,overrides,version)
		values($1,$2::jsonb,'{}'::jsonb,1)`, trackID, rawTags); err != nil {
		t.Fatal(err)
	}
	if _, err := repository.EnqueueWriteback(
		staleContext,
		actorID,
		trackID,
		1,
		"stale attempt",
	); !errors.Is(err, admintagscraping.ErrBatchLeaseLost) {
		t.Fatalf("stale writeback enqueue error = %v", err)
	}
	var writebackCount int
	if err := pool.QueryRow(ctx, `select count(*)::int from metadata_writeback_jobs where track_id = $1`, trackID).Scan(&writebackCount); err != nil {
		t.Fatal(err)
	}
	if writebackCount != 0 {
		t.Fatalf("stale attempt enqueued %d writebacks", writebackCount)
	}

	mediaRepository := adminmediaadapter.NewRepository(pool.Pool)
	now := time.Now().UTC()
	err = mediaRepository.CreateUpload(ctx, adminmedia.UploadReservation{
		ID: uploadID, UploaderID: actorID, Purpose: adminmedia.PurposeAlbumArtwork,
		TargetID: albumID, StoragePath: "temp/stale.png", OriginalFileName: "stale.png",
		ExpectedMIMEType: "image/png", ExpectedSize: 64,
		ExpectedChecksumSHA256: strings.Repeat("a", 64), ExpiresAt: now.Add(5 * time.Minute),
		CreatedAt: now,
	})
	if err != nil {
		t.Fatal(err)
	}
	completion, err := mediaRepository.ClaimUploadCompletion(ctx, uploadID, uuid.NewString(), now, 10*time.Minute)
	if err != nil || completion.Outcome != adminmedia.CompletionClaimed {
		t.Fatalf("media completion claim = %+v error=%v", completion, err)
	}
	err = mediaRepository.FinalizeUpload(ctx, adminmedia.FinalizeUploadParams{
		UploadID:        uploadID,
		CompletionToken: completion.Token, AssetID: assetID,
		Inspected: adminmedia.InspectedMedia{
			StoragePath: "artworks/stale.jpg", MIMEType: "image/jpeg", SizeBytes: 48,
			ChecksumSHA256: strings.Repeat("b", 64),
		},
		CompletionFence: admintagscraping.BatchMutationFenceFromContext(staleContext),
		Now:             now.Add(time.Second),
	})
	if !errors.Is(err, admintagscraping.ErrBatchLeaseLost) {
		t.Fatalf("stale artwork completion error = %v", err)
	}
	var assetCount int
	var coverAssetID *string
	if err := pool.QueryRow(ctx, `select count(*)::int from media_assets where id = $1`, assetID).Scan(&assetCount); err != nil {
		t.Fatal(err)
	}
	if err := pool.QueryRow(ctx, `select cover_asset_id from albums where id = $1`, albumID).Scan(&coverAssetID); err != nil {
		t.Fatal(err)
	}
	if assetCount != 0 || coverAssetID != nil {
		t.Fatalf("stale artwork asset/cover = %d / %v", assetCount, coverAssetID)
	}

	err = mediaRepository.CreateUpload(ctx, adminmedia.UploadReservation{
		ID: raceUploadID, UploaderID: actorID, Purpose: adminmedia.PurposeAlbumArtwork,
		TargetID: albumID, StoragePath: "temp/race.png", OriginalFileName: "cancel-race.png",
		ExpectedMIMEType: "image/png", ExpectedSize: 64,
		ExpectedChecksumSHA256: strings.Repeat("c", 64), ExpiresAt: now.Add(5 * time.Minute),
		CreatedAt: now,
	})
	if err != nil {
		t.Fatal(err)
	}
	inspector := &blockingArtworkInspector{
		started: make(chan struct{}),
		release: make(chan struct{}),
		result: adminmedia.InspectedMedia{
			StoragePath: "artworks/race.jpg", MIMEType: "image/jpeg", SizeBytes: 48,
			ChecksumSHA256: strings.Repeat("d", 64),
		},
	}
	defer func() {
		select {
		case <-inspector.release:
		default:
			close(inspector.release)
		}
	}()
	generatedIDs := []string{uuid.NewString(), raceAssetID, uuid.NewString()}
	generatedIndex := 0
	localMediaStore, _ := localmedia.NewStore(t.TempDir(), 0)
	mediaService, err := adminmedia.NewService(
		cfg.MediaStorage.UploadTTLSeconds,
		cfg.MediaStorage.MaxUploadBytes,
		adminmedia.ServiceDependencies{
			Sleeper:     clock.System{},
			Repository:  mediaRepository,
			LocalMedia:  localMediaStore,
			Idempotency: directMediaIdempotencyStub{},
			Inspector:   inspector,
			Clock:       integrationMediaClock{now},
			IDGenerator: func() string {
				value := generatedIDs[generatedIndex]
				generatedIndex++
				return value
			},
		})
	if err != nil {
		t.Fatal(err)
	}
	currentContext := admintagscraping.WithBatchMutationFence(ctx, &admintagscraping.BatchMutationFence{
		JobID: jobID, ItemID: attemptB.Item.ID,
		AttemptID: attemptB.AttemptID, WorkerID: "worker-b",
	})
	completionContext, cancelCompletion := admintagscraping.ArtworkFollowupContext(currentContext)
	defer cancelCompletion()
	completionResult := make(chan error, 1)
	go func() {
		_, _, completeErr := mediaService.CompleteUpload(
			completionContext,
			actorID,
			raceUploadID,
			"",
			adminmedia.CompleteUploadInput{CompletionFence: &admintagscraping.ArtworkCompletionFence{
				ExecutionContext: currentContext,
				MutationFence:    admintagscraping.BatchMutationFenceFromContext(currentContext),
			}},
		)
		completionResult <- completeErr
	}()
	waitForSignal(t, inspector.started, "artwork inspection did not reach the final-fence barrier")
	if err := repository.RequestBatchCancel(ctx, jobID); err != nil {
		t.Fatal(err)
	}
	close(inspector.release)
	completionErr := <-completionResult
	if !errors.Is(completionErr, admintagscraping.ErrBatchCancellationRequested) {
		t.Fatalf("cancelled artwork completion error = %v", completionErr)
	}
	var raceStatus string
	var raceAssetCount int
	if err := pool.QueryRow(ctx, `select status::text from media_uploads where id = $1`, raceUploadID).Scan(&raceStatus); err != nil {
		t.Fatal(err)
	}
	if err := pool.QueryRow(ctx, `select count(*)::int from media_assets where id = $1`, raceAssetID).Scan(&raceAssetCount); err != nil {
		t.Fatal(err)
	}
	if err := pool.QueryRow(ctx, `select cover_asset_id from albums where id = $1`, albumID).Scan(&coverAssetID); err != nil {
		t.Fatal(err)
	}
	if raceStatus != adminmedia.UploadStatusFailed || raceAssetCount != 0 || coverAssetID != nil {
		t.Fatalf("cancelled artwork status/asset/cover = %q / %d / %v",
			raceStatus, raceAssetCount, coverAssetID)
	}
	var runningAttempt, lockedBy, itemStatus string
	if err := pool.QueryRow(ctx, `select attempt_id::text,locked_by,status::text
		from tag_scraping_job_items where id = $1`, attemptB.Item.ID).Scan(
		&runningAttempt,
		&lockedBy,
		&itemStatus,
	); err != nil {
		t.Fatal(err)
	}
	if runningAttempt != attemptB.AttemptID || lockedBy != "worker-b" || itemStatus != string(admintagscraping.ItemRunning) {
		t.Fatalf("current attempt ownership = %q / %q / %q", runningAttempt, lockedBy, itemStatus)
	}
}

type blockingArtworkInspector struct {
	started chan struct{}
	release chan struct{}
	result  adminmedia.InspectedMedia
}

func (inspector *blockingArtworkInspector) Inspect(
	ctx context.Context,
	_ adminmedia.UploadReservation,
) (adminmedia.InspectedMedia, error) {
	close(inspector.started)
	select {
	case <-ctx.Done():
		return adminmedia.InspectedMedia{}, ctx.Err()
	case <-inspector.release:
		return inspector.result, nil
	}
}

type directMediaIdempotencyStub struct{}

func (directMediaIdempotencyStub) ExecuteReservation(
	_ context.Context,
	_ idempotencyport.Input,
	action func() (adminmedia.UploadReservationDTO, error),
) (adminmedia.UploadReservationDTO, bool, error) {
	result, err := action()
	return result, false, err
}

func (directMediaIdempotencyStub) ExecuteCompletion(
	_ context.Context,
	_ idempotencyport.Input,
	action func() (adminmedia.UploadCompletionDTO, error),
) (adminmedia.UploadCompletionDTO, bool, error) {
	result, err := action()
	return result, false, err
}

func integrationPasswordHash(t *testing.T, suffix string) string {
	t.Helper()
	hash, err := platformsecurity.HashPassword("tag-scraping-integration-" + suffix)
	if err != nil {
		t.Fatal(err)
	}
	return hash
}

type integrationMediaClock struct{ now time.Time }

func (clock integrationMediaClock) Now() time.Time { return clock.now }
