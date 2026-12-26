package database

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type Baseline struct {
	CreatedAt int64
	SQL       []string
	steps     []migrationStep
}

type migrationStep struct {
	version int64
	end     int
}

var migrationTag = regexp.MustCompile(`^[0-9]{4}_[a-z0-9_]+$`)

func ReadBaseline(directory string) (Baseline, error) {
	data, err := os.ReadFile(filepath.Join(directory, "meta", "_journal.json"))
	if err != nil {
		return Baseline{}, fmt.Errorf("read schema manifest: %w", err)
	}
	var journal struct {
		Entries []struct {
			Tag  string `json:"tag"`
			When int64  `json:"when"`
		} `json:"entries"`
	}
	if err := json.Unmarshal(data, &journal); err != nil {
		return Baseline{}, fmt.Errorf("parse schema manifest: %w", err)
	}
	if len(journal.Entries) == 0 || journal.Entries[0].Tag != "0000_initial" {
		return Baseline{}, errors.New("schema manifest must start with 0000_initial")
	}
	var baseline Baseline
	for i, entry := range journal.Entries {
		if !migrationTag.MatchString(entry.Tag) || !strings.HasPrefix(entry.Tag, fmt.Sprintf("%04d_", i)) || entry.When <= baseline.CreatedAt {
			return Baseline{}, errors.New("invalid or unordered schema migration")
		}
		contents, err := os.ReadFile(filepath.Join(directory, entry.Tag+".sql"))
		if err != nil {
			return Baseline{}, fmt.Errorf("read database migration: %w", err)
		}
		before := len(baseline.SQL)
		for _, statement := range strings.Split(string(contents), "--> statement-breakpoint") {
			if sql := strings.TrimSpace(statement); sql != "" {
				baseline.SQL = append(baseline.SQL, sql)
			}
		}
		if len(baseline.SQL) == before {
			return Baseline{}, errors.New("database migration is empty")
		}
		baseline.CreatedAt = entry.When
		baseline.steps = append(baseline.steps, migrationStep{entry.When, len(baseline.SQL)})
	}
	return baseline, nil
}

type schemaReader interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

func (baseline Baseline) Installed(ctx context.Context, db schemaReader) (bool, error) {
	offset, err := baseline.appliedStatements(ctx, db)
	return offset == len(baseline.SQL), err
}

func (baseline Baseline) appliedStatements(ctx context.Context, db schemaReader) (int, error) {
	var initialized bool
	if err := db.QueryRow(ctx, "SELECT to_regclass('public.schema_migrations') IS NOT NULL").Scan(&initialized); err != nil {
		return 0, fmt.Errorf("inspect database baseline: %w", err)
	}
	if !initialized {
		return 0, nil
	}
	var current int64
	if err := db.QueryRow(ctx, `SELECT CASE WHEN count(*)=1 THEN max(created_at) ELSE -1 END FROM public.schema_migrations`).Scan(&current); err != nil {
		return 0, fmt.Errorf("read database baseline: %w", err)
	}
	for _, step := range baseline.steps {
		if step.version == current {
			return step.end, nil
		}
	}
	return 0, errors.New("database schema does not match the current XyMusic baseline")
}

// Create the schema and its marker atomically. Concurrent starters share the
// transaction lock and check the marker after the first initializer commits.
func RunMigrations(ctx context.Context, pool *pgxpool.Pool, directory string) error {
	baseline, err := ReadBaseline(directory)
	if err != nil {
		return err
	}
	tx, err := pool.Begin(ctx)
	if err != nil {
		return fmt.Errorf("begin database initialization: %w", err)
	}
	defer func() {
		cleanup, cancel := context.WithTimeout(context.WithoutCancel(ctx), 5*time.Second)
		defer cancel()
		_ = tx.Rollback(cleanup)
	}()
	if _, err := tx.Exec(ctx, "SET LOCAL statement_timeout = 0"); err != nil {
		return fmt.Errorf("disable statement timeout for migrations: %w", err)
	}
	if _, err := tx.Exec(ctx, "SELECT pg_advisory_xact_lock(hashtextextended('xymusic.schema-migrations', 0))"); err != nil {
		return fmt.Errorf("lock database initialization: %w", err)
	}
	offset, err := baseline.appliedStatements(ctx, tx)
	if err != nil {
		return err
	}
	if offset == len(baseline.SQL) {
		return tx.Commit(ctx)
	}
	for index, statement := range baseline.SQL[offset:] {
		if _, err := tx.Exec(ctx, statement); err != nil {
			return fmt.Errorf("apply database migration statement %d: %w", index+offset, err)
		}
	}
	marker := "INSERT INTO public.schema_migrations (created_at) VALUES ($1)"
	if offset > 0 {
		marker = "UPDATE public.schema_migrations SET created_at=$1"
	}
	if _, err := tx.Exec(ctx, marker, baseline.CreatedAt); err != nil {
		return fmt.Errorf("record database baseline: %w", err)
	}
	return tx.Commit(ctx)
}
