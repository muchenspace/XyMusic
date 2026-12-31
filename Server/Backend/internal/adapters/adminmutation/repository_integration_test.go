package adminmutationadapter

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/google/uuid"

	"xymusic/server/internal/modules/adminmutation"
	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/platform/database"
	platformsecurity "xymusic/server/internal/platform/security"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/mediadto"
	"xymusic/server/internal/testsupport"
)

func TestAdminMutationProductionLifecycle(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run production admin mutation lifecycle")
	}
	testsupport.RequireWriteIntegration(t)
	absolute, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolute).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolute))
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
	var actorID string
	if err := pool.QueryRow(ctx, `SELECT id FROM users WHERE role='ADMIN' AND status='ACTIVE' ORDER BY id LIMIT 1`).Scan(&actorID); err != nil {
		t.Skipf("no active administrator: %v", err)
	}
	repository := NewRepository(pool.Pool)
	service, err := adminmutation.NewService(repository, mutationArtworkStub{}, cfg.LocalLibrary.Directory)
	if err != nil {
		t.Fatal(err)
	}
	createdIDs := []string{}
	cleanup := func() {
		cleanupCtx, cleanupCancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cleanupCancel()
		if len(createdIDs) > 0 {
		}
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM tracks WHERE title LIKE '__admin_mutation_it_%'`)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM media_assets WHERE storage_path LIKE 'integration/admin-mutation/%'`)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM albums WHERE title LIKE '__admin_mutation_it_%'`)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM artists WHERE name LIKE '__admin_mutation_it_%'`)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM users WHERE username LIKE 'admin_mutation_it_%'`)
	}
	t.Cleanup(cleanup)
	suffix := strings.ReplaceAll(uuid.NewString()[:12], "-", "")
	artist, err := service.CreateArtist(ctx, adminmutation.CreateArtistInput{Name: "__admin_mutation_it_artist_" + suffix})
	if err != nil {
		t.Fatal(err)
	}
	createdIDs = append(createdIDs, artist.ID)
	artist, err = service.UpdateArtist(ctx, artist.ID, adminmutation.UpdateArtistInput{ExpectedVersion: artist.Version, Description: adminmutation.OptionalNullableString{Set: true, Value: stringPointer("integration")}})
	if err != nil || artist.Version != 2 {
		t.Fatalf("UpdateArtist=%#v,%v", artist, err)
	}
	credit := adminmutation.CreditInput{ArtistID: artist.ID, Role: adminmutation.CreditPrimary, SortOrder: 0, SortOrderSet: true}
	title := "__admin_mutation_it_album_" + suffix
	target, err := service.CreateAlbum(ctx, adminmutation.CreateAlbumInput{Title: title, ArtistCredits: []adminmutation.CreditInput{credit}})
	if err != nil {
		t.Fatal(err)
	}
	source, err := service.CreateAlbum(ctx, adminmutation.CreateAlbumInput{Title: title, ArtistCredits: []adminmutation.CreditInput{credit}})
	if err != nil {
		t.Fatal(err)
	}
	createdIDs = append(createdIDs, target.ID, source.ID)
	targetTrack, err := service.CreateTrack(ctx, adminmutation.CreateTrackInput{Title: "__admin_mutation_it_target_" + suffix, AlbumID: adminmutation.OptionalNullableString{Set: true, Value: &target.ID}, ArtistCredits: []adminmutation.CreditInput{credit}, DiscNumber: adminmutation.OptionalInt{Set: true, Value: 1}})
	if err != nil {
		t.Fatal(err)
	}
	sourceTrack, err := service.CreateTrack(ctx, adminmutation.CreateTrackInput{Title: "__admin_mutation_it_source_" + suffix, AlbumID: adminmutation.OptionalNullableString{Set: true, Value: &source.ID}, ArtistCredits: []adminmutation.CreditInput{credit}, DiscNumber: adminmutation.OptionalInt{Set: true, Value: 1}})
	if err != nil {
		t.Fatal(err)
	}
	createdIDs = append(createdIDs, targetTrack.ID, sourceTrack.ID)
	content := "[00:00.00] integration"
	lyric, err := service.UpsertLyrics(ctx, targetTrack.ID, adminmutation.LyricsInput{
		ExpectedVersion: targetTrack.Version, Language: "zh", Format: "LRC", Timing: "LINE", OffsetTenths: new(int64(-99999)),
		Content: adminmutation.OptionalString{Set: true, Value: content}, IsDefault: adminmutation.OptionalBool{Set: true, Value: true},
	})
	if err != nil || lyric.TrackVersion != 2 || lyric.OffsetTenths != -99999 {
		t.Fatalf("UpsertLyrics=%#v,%v", lyric, err)
	}
	newTitle := "__admin_mutation_it_target_updated_" + suffix
	targetTrack, err = service.UpdateTrack(ctx, targetTrack.ID, adminmutation.UpdateTrackInput{ExpectedVersion: lyric.TrackVersion, Title: adminmutation.OptionalString{Set: true, Value: newTitle}})
	if err != nil || targetTrack.Version != 3 {
		t.Fatalf("UpdateTrack=%#v,%v", targetTrack, err)
	}
	merge, err := service.MergeAlbums(ctx, adminmutation.MergeAlbumsInput{Target: adminmutation.AlbumVersionInput{AlbumID: target.ID, ExpectedVersion: target.Version}, Sources: []adminmutation.AlbumVersionInput{{AlbumID: source.ID, ExpectedVersion: source.Version}}, FieldSources: adminmutation.AlbumMergeFieldSources{Title: target.ID, Cover: adminmutation.OptionalNullableString{Set: true}, ArtistCredits: target.ID, ReleaseDate: adminmutation.OptionalNullableString{Set: true}, Description: adminmutation.OptionalNullableString{Set: true}}})
	if err != nil || merge.MovedTracks != 1 || merge.MergedAlbums != 1 {
		t.Fatalf("MergeAlbums=%#v,%v", merge, err)
	}
	if _, err := service.PublishTrack(ctx, targetTrack.ID, targetTrack.Version); !apperror.IsCode(err, apperror.CodeTrackNotPlayable) {
		t.Fatalf("PublishTrack error=%v", err)
	}
	sourceTrack, err = service.ArchiveTrack(ctx, sourceTrack.ID, sourceTrack.Version+1)
	if err != nil {
		t.Fatalf("ArchiveTrack=%v", err)
	}
	if _, err := service.ArchiveTrack(ctx, sourceTrack.ID, sourceTrack.Version); !apperror.IsCode(err, apperror.CodeInvalidStateTransition) {
		t.Fatalf("ArchiveTrack repeated error=%v", err)
	}
	if _, err := service.PublishTrack(ctx, sourceTrack.ID, sourceTrack.Version); !apperror.IsCode(err, apperror.CodeInvalidStateTransition) {
		t.Fatalf("PublishTrack archived error=%v", err)
	}
	if _, err := service.UpdateTrack(ctx, sourceTrack.ID, adminmutation.UpdateTrackInput{
		ExpectedVersion: sourceTrack.Version,
		Title:           adminmutation.OptionalString{Set: true, Value: "Archived title must not change"},
	}); !apperror.IsCode(err, apperror.CodeInvalidStateTransition) {
		t.Fatalf("UpdateTrack archived error=%v", err)
	}
	if _, err := service.UpsertLyrics(ctx, sourceTrack.ID, adminmutation.LyricsInput{
		ExpectedVersion: sourceTrack.Version, Language: "zh", Format: "LRC", Timing: "LINE",
		OffsetTenths: new(int64),
		Content:      adminmutation.OptionalString{Set: true, Value: "[00:00.00] archived"}, IsDefault: adminmutation.OptionalBool{Set: true, Value: true},
	}); !apperror.IsCode(err, apperror.CodeInvalidStateTransition) {
		t.Fatalf("UpsertLyrics archived error=%v", err)
	}
	if _, err := service.RestoreTrack(ctx, sourceTrack.ID, sourceTrack.Version); !apperror.IsCode(err, apperror.CodeTrackNotPlayable) {
		t.Fatalf("RestoreTrack unplayable error=%v", err)
	}
	playableAssetID := uuid.NewString()
	if _, err := pool.Exec(ctx, `UPDATE tracks SET duration_ms=120000 WHERE id=$1`, sourceTrack.ID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO media_assets(
		id,storage_path,kind,mime_type,size_bytes,status
	) VALUES($1,$2,'AUDIO_SOURCE','audio/flac',1,'READY')`,
		playableAssetID, "integration/admin-mutation/"+playableAssetID+".flac"); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO media_uploads(
		id,purpose,target_id,track_id,uploader_id,storage_path,expected_size,
		expected_checksum_sha256,expected_mime_type,original_file_name,status,asset_id,expires_at
	) VALUES($1,'TRACK_SOURCE',$2,$2,$3,'path',1,repeat('a',64),'audio/flac','source.flac','COMPLETED',$4,now()+interval '1 hour')`,
		uuid.NewString(), sourceTrack.ID, actorID, playableAssetID); err != nil {
		t.Fatal(err)
	}
	sourceTrack, err = service.RestoreTrack(ctx, sourceTrack.ID, sourceTrack.Version)
	if err != nil || sourceTrack.Status != "READY" {
		t.Fatalf("RestoreTrack=%#v,%v", sourceTrack, err)
	}
	if _, err := service.RestoreTrack(ctx, sourceTrack.ID, sourceTrack.Version); !apperror.IsCode(err, apperror.CodeInvalidStateTransition) {
		t.Fatalf("RestoreTrack repeated error=%v", err)
	}
	if _, err := service.ArchiveTrack(ctx, sourceTrack.ID, sourceTrack.Version-1); !apperror.IsCode(err, apperror.CodeVersionConflict) {
		t.Fatalf("ArchiveTrack stale error=%v", err)
	}
	sourceTrack, err = service.ArchiveTrack(ctx, sourceTrack.ID, sourceTrack.Version)
	if err != nil || sourceTrack.Status != "ARCHIVED" {
		t.Fatalf("ArchiveTrack after restore=%#v,%v", sourceTrack, err)
	}
	deleted, err := service.DeleteTrackPermanently(ctx, sourceTrack.ID, sourceTrack.Version)
	if err != nil || !deleted.Deleted {
		t.Fatalf("DeleteTrack=%#v,%v", deleted, err)
	}
	userID := uuid.NewString()
	username := "admin_mutation_it_" + suffix
	createdIDs = append(createdIDs, userID)
	passwordHash, err := platformsecurity.HashPassword("admin-mutation-integration-" + userID)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO users(id,username,normalized_username,password_hash,role,status) VALUES($1,$2,$2,$3,'USER','ACTIVE')`, userID, username, passwordHash); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `INSERT INTO user_profiles(user_id,display_name) VALUES($1,'Mutation Integration')`, userID); err != nil {
		t.Fatal(err)
	}
	user, err := service.UpdateUserStatus(ctx, actorID, userID, adminmutation.UserStatusInput{ExpectedVersion: 1, Status: adminmutation.UserSuspended})
	if err != nil || user.Status != adminmutation.UserSuspended || user.Version != 2 {
		t.Fatalf("UpdateUserStatus=%#v,%v", user, err)
	}
}

func TestArchiveAndPermanentDeleteCoordinateMetadataWritebacks(t *testing.T) {
	environmentPath := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environmentPath == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to run writeback deletion integration")
	}
	testsupport.RequireWriteIntegration(t)
	absolute, err := filepath.Abs(environmentPath)
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := configstore.NewStore(absolute).Load()
	if err != nil {
		t.Fatal(err)
	}
	cfg, err = (configstore.Paths{}).ResolveRuntime(cfg, filepath.Dir(absolute))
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

	suffix := strings.ReplaceAll(uuid.NewString(), "-", "")[:12]
	rootPath := filepath.Join(t.TempDir(), "library")
	if err := os.MkdirAll(rootPath, 0o700); err != nil {
		t.Fatal(err)
	}
	var trackID, rootID string
	if err := pool.QueryRow(ctx, `
		INSERT INTO tracks(title,normalized_title,duration_ms,status)
		VALUES($1,$2,1000,'READY') RETURNING id::text`,
		"__admin_mutation_it_writeback_"+suffix,
		"__admin_mutation_it_writeback_"+suffix,
	).Scan(&trackID); err != nil {
		t.Fatal(err)
	}
	if err := pool.QueryRow(ctx, `
		INSERT INTO library_roots(name,path,normalized_path,mode,enabled,status,scan_on_startup)
		VALUES($1,$2,$2,'READ_WRITE',true,'READY',false) RETURNING id::text`,
		"__admin_mutation_it_root_"+suffix, rootPath,
	).Scan(&rootID); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		cleanupCtx, cleanupCancel := context.WithTimeout(context.Background(), 20*time.Second)
		defer cleanupCancel()
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM tracks WHERE id=$1`, trackID)
		_, _ = pool.Exec(cleanupCtx, `DELETE FROM library_roots WHERE id=$1`, rootID)
	})

	type sourceFixture struct {
		id, relative, absolute string
	}
	createSource := func(label string) sourceFixture {
		t.Helper()
		relative := label + "-" + suffix + ".flac"
		absolutePath := filepath.Join(rootPath, relative)
		if err := os.WriteFile(absolutePath, []byte("audio-"+label), 0o600); err != nil {
			t.Fatal(err)
		}
		var sourceID string
		if err := pool.QueryRow(ctx, `
			INSERT INTO local_music_sources(
				source_path,normalized_source_path,checksum_sha256,size_bytes,
				modified_at,track_id,status,root_id
			) VALUES($1,$1,$2,100,now(),$3,'READY',$4) RETURNING id::text`,
			relative, strings.Repeat("a", 64), trackID, rootID,
		).Scan(&sourceID); err != nil {
			t.Fatal(err)
		}
		if _, err := pool.Exec(ctx, `
			INSERT INTO local_music_source_tracks(source_id,track_id)
			VALUES($1,$2)`, sourceID, trackID); err != nil {
			t.Fatal(err)
		}
		return sourceFixture{id: sourceID, relative: relative, absolute: absolutePath}
	}
	pendingSource := createSource("pending")
	processingSource := createSource("processing")
	recoverySource := createSource("recovery")

	createWriteback := func(source sourceFixture, status string) string {
		t.Helper()
		var jobID string
		if err := pool.QueryRow(ctx, `
			INSERT INTO metadata_writeback_jobs(
				track_id,source_id,reason,metadata_snapshot,metadata_version,
				expected_source_checksum,root_path_snapshot,source_path_snapshot,status
			) VALUES($1,$2,'integration writeback','{}'::jsonb,1,$3,$4,$5,$6::metadata_writeback_status)
			RETURNING id::text`, trackID, source.id, strings.Repeat("a", 64),
			rootPath, source.relative, status,
		).Scan(&jobID); err != nil {
			t.Fatal(err)
		}
		return jobID
	}
	pendingJobID := createWriteback(pendingSource, "PENDING")
	processingJobID := createWriteback(processingSource, "PROCESSING")
	recoveryJobID := createWriteback(recoverySource, "PENDING")
	processingAttemptID := uuid.NewString()
	if _, err := pool.Exec(ctx, `
		UPDATE metadata_writeback_jobs SET attempt_id=$2,stage='PREPARING',
			locked_by='integration-worker',locked_until=now()+interval '1 hour'
		WHERE id=$1`, processingJobID, processingAttemptID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		UPDATE metadata_writeback_jobs SET stage='PREPARED'
		WHERE id=$1`, recoveryJobID); err != nil {
		t.Fatal(err)
	}

	repository := NewRepository(pool.Pool)
	if err := repository.ArchiveTrack(ctx, trackID, 1); err != nil {
		t.Fatal(err)
	}
	assertWriteback := func(jobID, expectedStatus string, expectedCancel bool) {
		t.Helper()
		var status string
		var requested bool
		if err := pool.QueryRow(ctx, `
			SELECT status::text,cancel_requested FROM metadata_writeback_jobs WHERE id=$1`,
			jobID,
		).Scan(&status, &requested); err != nil {
			t.Fatal(err)
		}
		if status != expectedStatus || requested != expectedCancel {
			t.Fatalf("writeback %s=%s/%v want %s/%v", jobID, status, requested, expectedStatus, expectedCancel)
		}
	}
	assertWriteback(pendingJobID, "CANCELLED", true)
	assertWriteback(processingJobID, "PROCESSING", true)
	assertWriteback(recoveryJobID, "CANCELLED", true)

	if _, err := repository.DeleteTrackPermanently(ctx, trackID, 2, rootPath); !apperror.IsCode(err, apperror.CodeResourceConflict) {
		t.Fatalf("processing delete error=%v", err)
	} else if applicationError, ok := apperror.As(err); !ok ||
		applicationError.Metadata["conflictResourceType"] != "metadata_writeback_job" ||
		applicationError.Metadata["conflictResourceId"] != processingJobID ||
		applicationError.Metadata["cancellationRequested"] != true {
		t.Fatalf("processing delete metadata=%v", err)
	}

	if _, err := pool.Exec(ctx, `
		UPDATE metadata_writeback_jobs SET status='FAILED',stage='PREPARED',
			locked_by=NULL,locked_until=NULL,completed_at=now()
		WHERE id=$1`, processingJobID); err != nil {
		t.Fatal(err)
	}
	readyJobID := createWriteback(pendingSource, "READY")
	if _, err := pool.Exec(ctx, `
		UPDATE metadata_writeback_jobs SET stage='COMMITTED',completed_at=now()
		WHERE id=$1`, readyJobID); err != nil {
		t.Fatal(err)
	}

	deleted, err := repository.DeleteTrackPermanently(ctx, trackID, 2, rootPath)
	if err != nil {
		t.Fatal(err)
	}
	if deleted.DeletedFiles != 3 || deleted.QuarantinedFiles != 0 {
		t.Fatalf("delete result=%+v", deleted)
	}
	for _, path := range []string{pendingSource.absolute, processingSource.absolute, recoverySource.absolute} {
		if _, err := os.Lstat(path); !errors.Is(err, os.ErrNotExist) {
			t.Fatalf("deleted path remains %q: %v", path, err)
		}
	}
}

type mutationArtworkStub struct{}

func (mutationArtworkStub) Artworks(context.Context, []string) (map[string]mediadto.ArtworkDTO, error) {
	return map[string]mediadto.ArtworkDTO{}, nil
}

func stringPointer(value string) *string { return &value }

func TestBatchTrackTransitionsUseLockedVersionsAndInputOrder(t *testing.T) {
	testsupport.RequireWriteIntegration(t)
	env := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if env == "" {
		t.Skip("requires an isolated PostgreSQL database")
	}
	cfg, err := configstore.NewStore(env).Load()
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	pool, err := database.Open(ctx, cfg.Database)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	repo := NewRepository(pool.Pool)
	ids := []string{uuid.NewString(), uuid.NewString(), uuid.NewString()}
	root := uuid.NewString()
	var jobID string
	defer func() {
		cleanup := context.WithoutCancel(ctx)
		if jobID != "" {
			if _, err := pool.Exec(cleanup, "DELETE FROM track_delete_batches WHERE id=$1", jobID); err != nil {
				t.Error(err)
			}
		}
		if _, err := pool.Exec(cleanup, "DELETE FROM tracks WHERE id=ANY($1::uuid[])", ids); err != nil {
			t.Error(err)
		}
		if _, err := pool.Exec(cleanup, "DELETE FROM library_roots WHERE id=$1", root); err != nil {
			t.Error(err)
		}
	}()
	exec := func(sql string, args ...any) {
		t.Helper()
		if _, err := pool.Exec(ctx, sql, args...); err != nil {
			t.Fatal(err)
		}
	}
	exec(`INSERT INTO tracks(id,title,normalized_title,duration_ms,status)
        SELECT id,'Batch','batch',10000,'READY' FROM unnest($1::uuid[]) id`, ids)
	exec(`INSERT INTO library_roots(id,name,path,normalized_path,mode,enabled,status,scan_on_startup)
        VALUES($1,$2,$2,$2,'READ_WRITE',true,'READY',false)`, root, t.TempDir())
	items := []adminmutation.BatchTrackItemInput{{TrackID: strings.ToUpper(ids[2]), ExpectedVersion: 1},
		{TrackID: ids[0], ExpectedVersion: 1}, {TrackID: ids[1], ExpectedVersion: 1}}
	check := func(records []adminmutation.TrackTransition, status string) {
		t.Helper()
		if len(records) != len(items) {
			t.Fatalf("records=%d", len(records))
		}
		for i, entry := range records {
			if entry.TrackID != items[i].TrackID || entry.Status != status || entry.Version != items[i].ExpectedVersion+1 {
				t.Fatalf("transition[%d]=%+v", i, entry)
			}
			items[i].ExpectedVersion = entry.Version
		}
	}
	archived, err := repo.ArchiveTracksBatch(ctx, items)
	if err != nil {
		t.Fatal(err)
	}
	check(archived, "ARCHIVED")
	if _, err := repo.RestoreTracksBatch(ctx, items); !errors.Is(err, adminmutation.ErrTrackHasNoReadySource) {
		t.Fatalf("unplayable batch: %v", err)
	}
	exec(`WITH sources AS (
        INSERT INTO local_music_sources(source_path,normalized_source_path,checksum_sha256,size_bytes,modified_at,track_id,status,root_id)
        SELECT id::text,id::text,repeat('a',64),100,now(),id,'READY',$2 FROM unnest($1::uuid[]) id
        RETURNING id,track_id
    ) INSERT INTO local_music_source_tracks(source_id,track_id) SELECT id,track_id FROM sources`, ids, root)
	restored, err := repo.RestoreTracksBatch(ctx, items)
	if err != nil {
		t.Fatal(err)
	}
	check(restored, "READY")
	var count int
	if err := pool.QueryRow(ctx, `SELECT count(*) FROM tracks WHERE id=ANY($1::uuid[]) AND NOT archived_manually AND published_at IS NOT NULL`, ids).Scan(&count); err != nil || count != len(ids) {
		t.Fatalf("restored count=%d err=%v", count, err)
	}
	items[1].ExpectedVersion--
	if _, err := repo.ArchiveTracksBatch(ctx, items); !errors.Is(err, adminmutation.ErrTrackVersionStale) {
		t.Fatalf("stale archive: %v", err)
	}
	items[1].ExpectedVersion++
	archived, err = repo.ArchiveTracksBatch(ctx, items)
	if err != nil {
		t.Fatal(err)
	}
	check(archived, "ARCHIVED")
	job, created, err := repo.CreatePermanentDeleteBatch(ctx, items)
	if err != nil {
		t.Fatal(err)
	}
	jobID = job.ID
	if len(created) != len(items) {
		t.Fatalf("created=%d", len(created))
	}
	for i, record := range created {
		if !strings.EqualFold(record.TrackID, items[i].TrackID) || record.Position != i || record.ExpectedVersion != items[i].ExpectedVersion {
			t.Fatalf("delete order[%d]=%+v", i, record)
		}
	}
}
