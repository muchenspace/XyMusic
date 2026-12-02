ALTER TABLE tracks ADD COLUMN random_sample_slot bigint GENERATED ALWAYS AS IDENTITY;
--> statement-breakpoint
ALTER TABLE albums ADD COLUMN random_sample_slot bigint GENERATED ALWAYS AS IDENTITY;
--> statement-breakpoint
CREATE UNIQUE INDEX tracks_playable_random_slot_index ON tracks (random_sample_slot)
  WHERE status = 'READY' AND published_at IS NOT NULL;
--> statement-breakpoint
CREATE UNIQUE INDEX albums_random_slot_index ON albums (random_sample_slot);
