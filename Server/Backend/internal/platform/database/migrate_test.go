package database

import (
	"path/filepath"
	"strings"
	"testing"
)

func TestMigrationsCanBeRead(t *testing.T) {
	migrations, err := ReadMigrations(filepath.Join("..", "..", "..", "migrations"))
	if err != nil {
		t.Fatal(err)
	}
	if len(migrations) != 2 {
		t.Fatalf("expected 2 migrations, got %d", len(migrations))
	}
	if migrations[0].Tag != "0000_initial" {
		t.Fatalf("unexpected migration tag: %s", migrations[0].Tag)
	}
	if migrations[1].Tag != "0001_playback_snapshots" || migrations[1].CreatedAt <= migrations[0].CreatedAt {
		t.Fatalf("unexpected playback migration: %#v", migrations[1])
	}
	snapshotSQL := strings.ToUpper(strings.Join(migrations[1].SQL, "\n"))
	for _, expected := range []string{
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
	} {
		if !strings.Contains(snapshotSQL, expected) {
			t.Fatalf("playback migration missing expected element %q", expected)
		}
	}
	if len(migrations[0].SQL) < 2 {
		t.Fatalf("migration parsing is incompatible: %#v", migrations[0])
	}
	sql := strings.ToUpper(strings.Join(migrations[0].SQL, "\n"))
	for _, expected := range []string{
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
	migrations, err := ReadMigrations(filepath.Join("..", "..", "..", "migrations"))
	if err != nil {
		t.Fatal(err)
	}
	if len(migrations) < 1 {
		t.Fatalf("expected a baseline migration, got %d", len(migrations))
	}
	sql := strings.Join(migrations[0].SQL, "\n")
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
