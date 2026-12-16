CREATE TABLE playback_snapshots (
  user_id uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
  installation_id uuid NOT NULL,
  source_platform varchar(20) NOT NULL CHECK (source_platform IN ('ANDROID', 'WINDOWS', 'WEB')),
  queue_id uuid NOT NULL,
  track_ids uuid[] NOT NULL CHECK (cardinality(track_ids) > 0),
  current_index integer NOT NULL CHECK (current_index >= 0 AND current_index < cardinality(track_ids)),
  position_ms bigint NOT NULL CHECK (position_ms BETWEEN 0 AND 9007199254740991),
  playback_state varchar(12) NOT NULL CHECK (playback_state IN ('PLAYING', 'PAUSED', 'COMPLETED', 'INACTIVE')),
  pause_id uuid,
  claimed boolean NOT NULL DEFAULT false,
  occurred_at timestamptz NOT NULL,
  revision bigint NOT NULL DEFAULT 1 CHECK (revision > 0),
  CONSTRAINT playback_snapshots_pause CHECK ((playback_state = 'PAUSED') = (pause_id IS NOT NULL)),
  CONSTRAINT playback_snapshots_claim CHECK (NOT claimed OR pause_id IS NOT NULL)
);
