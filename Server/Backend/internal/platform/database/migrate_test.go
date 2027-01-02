package database

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestReadBaselineRejectsInvalidMigrationName(t *testing.T) {
	directory := t.TempDir()
	if err := os.Mkdir(filepath.Join(directory, "meta"), 0o700); err != nil {
		t.Fatal(err)
	}
	manifest := `{"entries":[{"tag":"0000_initial","when":1},{"tag":"extra","when":2}]}`
	if err := os.WriteFile(filepath.Join(directory, "meta", "_journal.json"), []byte(manifest), 0o600); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(filepath.Join(directory, "0000_initial.sql"), []byte("SELECT 1;"), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := ReadBaseline(directory); err == nil || !strings.Contains(err.Error(), "invalid or unordered") {
		t.Fatalf("expected rejection of an unnumbered migration, got %v", err)
	}
}

func TestDatabaseMigrationChain(t *testing.T) {
	directory := filepath.Join("..", "..", "..", "migrations")
	files, err := filepath.Glob(filepath.Join(directory, "*.sql"))
	if err != nil || len(files) != 4 ||
		filepath.Base(files[0]) != "0000_initial.sql" ||
		filepath.Base(files[1]) != "0001_music_memories.sql" ||
		filepath.Base(files[2]) != "0002_indexes_and_fk_tuning.sql" ||
		filepath.Base(files[3]) != "0003_scan_file_failures.sql" {
		t.Fatalf("unexpected migration files %v: %v", files, err)
	}
	baseline, err := ReadBaseline(directory)
	if err != nil {
		t.Fatal(err)
	}
	sql := strings.ToUpper(strings.Join(baseline.SQL, "\n"))
	for _, expected := range []string{
		"CREATE TABLE MUSIC_JOURNAL",
		"CREATE TABLE LIBRARY_SCAN_FILE_FAILURES",
		"RUN_ID UUID NOT NULL REFERENCES LIBRARY_SCAN_RUNS(ID) ON DELETE CASCADE",
		"PRIMARY KEY (RUN_ID, ATTEMPT_ID, ORDINAL)",
		"CREATE TABLE LISTENING_SESSIONS",
		"CREATE INDEX LIBRARY_SCAN_RUNS_UPDATED_AT_INDEX ON LIBRARY_SCAN_RUNS (UPDATED_AT)",
		"CREATE INDEX METADATA_WRITEBACK_JOBS_UPDATED_AT_INDEX ON METADATA_WRITEBACK_JOBS (UPDATED_AT)",
		"CREATE TABLE PLAYBACK_SNAPSHOTS",
		"USER_ID UUID PRIMARY KEY REFERENCES USERS(ID) ON DELETE CASCADE",
		"INSTALLATION_ID UUID NOT NULL",
		"QUEUE_ID UUID NOT NULL",
		"TRACK_IDS UUID[] NOT NULL CHECK (CARDINALITY(TRACK_IDS) > 0)",
		"CHECK (CURRENT_INDEX >= 0 AND CURRENT_INDEX < CARDINALITY(TRACK_IDS))",
		"CHECK (POSITION_MS BETWEEN 0 AND 9007199254740991)",
		"PLAYBACK_STATE VARCHAR(12) NOT NULL CHECK (PLAYBACK_STATE IN ('PLAYING', 'PAUSED', 'COMPLETED', 'INACTIVE'))",
		"PAUSE_ID UUID",
		"CLAIMED BOOLEAN NOT NULL DEFAULT FALSE",
		"CHECK ((PLAYBACK_STATE = 'PAUSED') = (PAUSE_ID IS NOT NULL))",
		"CHECK (NOT CLAIMED OR PAUSE_ID IS NOT NULL)",
		"REVISION BIGINT NOT NULL DEFAULT 1 CHECK (REVISION > 0)",
		"CREATE TABLE USERS",
		"CREATE TABLE AUTH_SESSIONS",
		"CREATE TABLE MEDIA_ASSETS",
		"STORAGE_PATH",
		"CREATE TABLE TRACKS",
		"SOURCE_ASSET_ID",
		"ARCHIVED_MANUALLY",
		"CREATE TABLE DISMISSED_DEFAULT_LIBRARY_ROOTS",
		"CONFIRM_EMPTY_CLEANUP",
		"RANDOM_SAMPLE_SLOT",
		"TRACKS_PLAYABLE_RANDOM_SLOT_INDEX",
		"ALBUMS_RANDOM_SLOT_INDEX",
		"PLAYLIST_TRACKS_PLAYLIST_ADDED_INDEX",
		"TRACKS_ADMIN_ACTIVE_UPDATED_AT_ID_INDEX",
		"LOCAL_MUSIC_SOURCES_SOURCE_ASSET_INDEX",
		"LYRICS_ASSET_ID_INDEX",
		"MEDIA_UPLOADS_ASSET_ID_INDEX",
		"ARTISTS_ARTWORK_ASSET_ID_INDEX",
		"ALBUMS_COVER_ASSET_ID_INDEX",
		"PLAYLISTS_COVER_ASSET_ID_INDEX",
		"USER_PROFILES_AVATAR_ASSET_ID_INDEX",
		"CHECK (TOTAL >= 1)",
		"CREATE TABLE LOCAL_MUSIC_SOURCES",
		"CREATE TABLE LOCAL_MUSIC_SOURCE_TRACKS",
		"CREATE TABLE MEDIA_UPLOADS",
		"TRANSLATION TEXT",
		"ROMANIZATION TEXT",
		"OFFSET_TENTHS BIGINT NOT NULL",
		"TAG_SCRAPING_JOB_ITEMS_TRACK_ID_INDEX",
		"ARTIST_ARTWORK_SCRAPING_JOB_ITEMS_ARTIST_ID_INDEX",
		"FAVORITE_TRACKS_TRACK_ID_INDEX",
		"PLAY_HISTORY_TRACK_ID_INDEX",
		"METADATA_WRITEBACK_JOBS_ROOT_ID_INDEX",
		"REFRESH_TOKENS_PARENT_TOKEN_ID_INDEX",
		"DROP INDEX IF EXISTS LOCAL_MUSIC_SOURCES_ROOT_CHECKSUM_INDEX",
		"DROP INDEX IF EXISTS LOCAL_MUSIC_SOURCE_TRACKS_TRACK_INDEX",
		"DROP INDEX IF EXISTS LIBRARY_SCAN_RUNS_CLAIM_INDEX",
		"ALBUMS_RELEASE_DATE_DESC_ID_DESC_INDEX",
		"TRACKS_ALBUM_COALESCED_ORDER_INDEX",
	} {
		if !strings.Contains(sql, expected) {
			t.Fatalf("baseline migration missing expected element %q", expected)
		}
	}
	for _, forbidden := range []string{
		"TRACK_VARIANTS",
		"MEDIA_JOBS",
		"OBJECT_CLEANUP_JOBS",
		"OBJECT_KEY",
		"AUDIO_VARIANT",
		"SOURCE_PATH_EXACT",
		"LOCAL_MUSIC_SOURCE_TRACKS_SOURCE_TRACK_INDEX",
		"XYMUSIC_SYNC_LIBRARY_ROOT_SCAN_STATE",
		"BACKUP_PATH",
		"BACKUP_EXPIRES_AT",
	} {
		if strings.Contains(sql, forbidden) {
			t.Fatalf("baseline migration contains forbidden legacy element %q", forbidden)
		}
	}
}

func TestBaselineMigrationDoesNotDuplicateTagScrapingAttemptsConstraint(t *testing.T) {
	baseline, err := ReadBaseline(filepath.Join("..", "..", "..", "migrations"))
	if err != nil {
		t.Fatal(err)
	}
	sql := strings.Join(baseline.SQL, "\n")
	start := strings.Index(sql, "CREATE TABLE tag_scraping_job_items (")
	if start < 0 {
		t.Fatal("tag scraping item table is missing from the baseline migration")
	}
	remainder := sql[start:]
	end := strings.Index(remainder, "\n);")
	if end < 0 {
		t.Fatal("tag scraping item table definition is incomplete")
	}
	table := remainder[:end]
	if strings.Contains(table, "attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0)") {
		t.Fatal("tag scraping item attempts must not combine an implicit and explicit constraint with the same generated name")
	}
	if count := strings.Count(table, "CONSTRAINT tag_scraping_job_items_attempts_check"); count != 1 {
		t.Fatalf("tag scraping item attempts constraint count=%d, want 1", count)
	}
}
