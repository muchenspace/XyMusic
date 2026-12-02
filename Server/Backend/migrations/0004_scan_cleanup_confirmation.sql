ALTER TABLE library_scan_runs
  ADD COLUMN confirm_empty_cleanup boolean NOT NULL DEFAULT false,
  ADD COLUMN last_error_code text;
