-- Old scans stored normalized spellings instead of the actual filenames.
-- Keep these rows available for reconciliation alongside newly verified paths.
ALTER TABLE local_music_sources ADD COLUMN source_path_exact boolean NOT NULL DEFAULT false;
--> statement-breakpoint
ALTER TABLE local_music_sources ALTER COLUMN source_path_exact SET DEFAULT true;
--> statement-breakpoint
DROP INDEX local_music_sources_root_path_unique;
--> statement-breakpoint
CREATE UNIQUE INDEX local_music_sources_root_path_unique
  ON local_music_sources (root_id, normalized_source_path, source_path_exact);
