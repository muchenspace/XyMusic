CREATE INDEX IF NOT EXISTS tag_scraping_job_items_track_id_index
  ON tag_scraping_job_items (track_id);
--> statement-breakpoint
CREATE INDEX IF NOT EXISTS artist_artwork_scraping_job_items_artist_id_index
  ON artist_artwork_scraping_job_items (artist_id);
--> statement-breakpoint
CREATE INDEX IF NOT EXISTS favorite_tracks_track_id_index
  ON favorite_tracks (track_id);
--> statement-breakpoint
CREATE INDEX IF NOT EXISTS play_history_track_id_index
  ON play_history (track_id);
--> statement-breakpoint
CREATE INDEX IF NOT EXISTS metadata_writeback_jobs_root_id_index
  ON metadata_writeback_jobs (root_id) WHERE root_id IS NOT NULL;
--> statement-breakpoint
CREATE INDEX IF NOT EXISTS refresh_tokens_parent_token_id_index
  ON refresh_tokens (parent_token_id) WHERE parent_token_id IS NOT NULL;
--> statement-breakpoint
DROP INDEX IF EXISTS local_music_sources_root_checksum_index;
--> statement-breakpoint
DROP INDEX IF EXISTS local_music_source_tracks_track_index;
--> statement-breakpoint
DROP INDEX IF EXISTS library_scan_runs_claim_index;
--> statement-breakpoint
CREATE INDEX IF NOT EXISTS albums_release_date_desc_id_desc_index
  ON albums (release_date DESC NULLS LAST, id DESC);
--> statement-breakpoint
CREATE INDEX IF NOT EXISTS tracks_album_coalesced_order_index
  ON tracks (album_id, COALESCE(disc_number, 1), COALESCE(track_number, 0), id);
