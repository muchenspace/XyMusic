package database

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type Baseline struct {
	CreatedAt int64
	SQL       []string
}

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
	if len(journal.Entries) != 1 || journal.Entries[0].Tag != "0000_initial" || journal.Entries[0].When < 1 {
		return Baseline{}, errors.New("schema manifest must contain only 0000_initial")
	}
	contents, err := os.ReadFile(filepath.Join(directory, "0000_initial.sql"))
	if err != nil {
		return Baseline{}, fmt.Errorf("read database baseline: %w", err)
	}
	var statements []string
	for _, statement := range strings.Split(string(contents), "--> statement-breakpoint") {
		if sql := strings.TrimSpace(statement); sql != "" {
			statements = append(statements, sql)
		}
	}
	if len(statements) == 0 {
		return Baseline{}, errors.New("database baseline is empty")
	}
	return Baseline{CreatedAt: journal.Entries[0].When, SQL: statements}, nil
}

type schemaReader interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

func (baseline Baseline) Installed(ctx context.Context, db schemaReader) (bool, error) {
	var initialized bool
	if err := db.QueryRow(ctx, "SELECT to_regclass('public.schema_migrations') IS NOT NULL").Scan(&initialized); err != nil {
		return false, fmt.Errorf("inspect database baseline: %w", err)
	}
	if !initialized {
		return false, nil
	}
	var matches bool
	if err := db.QueryRow(ctx, `
		SELECT count(*) = 1 AND count(*) FILTER (WHERE created_at = $1) = 1
		FROM public.schema_migrations`, baseline.CreatedAt).Scan(&matches); err != nil {
		return false, fmt.Errorf("read database baseline: %w", err)
	}
	if !matches {
		return false, errors.New("database schema does not match the current XyMusic baseline")
	}
	return true, nil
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
	if _, err := tx.Exec(ctx, "SELECT pg_advisory_xact_lock(hashtextextended('xymusic.schema-migrations', 0))"); err != nil {
		return fmt.Errorf("lock database initialization: %w", err)
	}
	installed, err := baseline.Installed(ctx, tx)
	if err != nil {
		return err
	}
	if installed {
		return tx.Commit(ctx)
	}
	for index, statement := range baseline.SQL {
		if _, err := tx.Exec(ctx, statement); err != nil {
			return fmt.Errorf("apply database baseline statement %d: %w", index, err)
		}
	}
	if _, err := tx.Exec(ctx, "INSERT INTO public.schema_migrations (created_at) VALUES ($1)", baseline.CreatedAt); err != nil {
		return fmt.Errorf("record database baseline: %w", err)
	}
	return tx.Commit(ctx)
}
