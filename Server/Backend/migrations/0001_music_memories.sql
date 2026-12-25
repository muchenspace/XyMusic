CREATE TABLE music_journal (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  track_id uuid REFERENCES tracks(id) ON DELETE SET NULL,
  track_title varchar(300) NOT NULL,
  position_ms bigint CHECK (position_ms BETWEEN 0 AND 9007199254740991),
  body text NOT NULL CHECK (char_length(body) BETWEEN 1 AND 2000),
  version integer NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
--> statement-breakpoint
CREATE INDEX music_journal_owner_time ON music_journal (user_id, created_at DESC, id DESC);
--> statement-breakpoint
CREATE INDEX music_journal_track ON music_journal (track_id, user_id, created_at DESC);
--> statement-breakpoint
CREATE TABLE listening_sessions (
  user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
  track_id uuid NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
  session_id uuid NOT NULL,
  started_at timestamptz,
  last_event_at timestamptz NOT NULL,
  listened_ms bigint NOT NULL DEFAULT 0 CHECK (listened_ms >= 0),
  played tstzmultirange NOT NULL DEFAULT '{}',
  PRIMARY KEY (user_id, track_id, session_id)
);
--> statement-breakpoint
CREATE INDEX listening_sessions_user_time ON listening_sessions (user_id, last_event_at, started_at);
--> statement-breakpoint
CREATE INDEX listening_sessions_track ON listening_sessions (track_id);
