-- A scan may be reclaimed by a new worker. Only the owning attempt publishes
-- its failures, in the same order as the scan's failed_files counter.
CREATE TABLE library_scan_file_failures (
  run_id uuid NOT NULL REFERENCES library_scan_runs(id) ON DELETE CASCADE,
  attempt_id uuid NOT NULL,
  ordinal integer NOT NULL CHECK (ordinal > 0),
  source_path text NOT NULL CHECK (source_path <> ''),
  stage text NOT NULL CHECK (stage <> ''),
  error_code text NOT NULL CHECK (error_code <> ''),
  PRIMARY KEY (run_id, attempt_id, ordinal)
);
