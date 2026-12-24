package catalogadapter

import (
	"context"
	"fmt"
	"math"
	"os"
	"slices"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/platform/configstore"
	"xymusic/server/internal/testsupport"
)

func TestIndexedRandomSamplingHandlesSparseAndDenseLibraries(t *testing.T) {
	ctx, connection := openSamplingFixture(t)
	seedSamplingFixture(t, ctx, connection, 10_000)

	trackQuery := randomTrackSampleSQL + `SELECT id FROM sampled WHERE $1::boolean ORDER BY sample_order`
	albumQuery := randomAlbumSampleSQL + `SELECT id FROM sampled ORDER BY sample_order`
	for _, candidate := range []struct {
		query string
		args  []any
	}{
		{trackQuery, []any{true, 50}},
		{albumQuery, []any{50}},
	} {
		ids := querySample(t, ctx, connection, candidate.query, candidate.args...)
		if len(ids) != 50 {
			t.Fatalf("dense sample size=%d, want 50", len(ids))
		}
		assertUniqueSample(t, ids)
		for _, id := range ids {
			if id%5 == 0 || id%5 == 1 || id%5 == 2 {
				t.Fatalf("ineligible candidate %d was selected", id)
			}
		}
	}

	if _, err := connection.Exec(ctx, `UPDATE tracks SET status='DRAFT' WHERE id NOT IN (3, 503, 9999)`); err != nil {
		t.Fatal(err)
	}
	for _, ids := range [][]int64{
		querySample(t, ctx, connection, trackQuery, true, 50),
		querySample(t, ctx, connection, albumQuery, 50),
	} {
		slices.Sort(ids)
		if !slices.Equal(ids, []int64{3, 503, 9999}) {
			t.Fatalf("sparse sample=%v, want all three eligible candidates", ids)
		}
	}
}

// The benchmark uses temporary tables and compares the sampling stage of the
// old and new queries. Run with -run ^$ -bench BenchmarkCatalogRandomSampling.
func BenchmarkCatalogRandomSampling(b *testing.B) {
	for _, size := range []int{10_000, 100_000} {
		b.Run(fmt.Sprint(size), func(b *testing.B) {
			ctx, connection := openSamplingFixture(b)
			seedSamplingFixture(b, ctx, connection, size)
			for _, candidate := range []struct {
				name  string
				query string
			}{
				{"track/legacy", `SELECT t.id FROM tracks t WHERE ` + publishedTrackPredicate + ` ORDER BY random() LIMIT $1`},
				{"track/indexed", randomCatalogSampleSQL("tracks t", publishedTrackPredicate, publishedTrackPredicate, "$1") + `SELECT id FROM sampled ORDER BY sample_order`},
				{"album/legacy", `SELECT al.id FROM albums al WHERE ` + visibleAlbumSQL + ` ORDER BY random() LIMIT $1`},
				{"album/indexed", randomAlbumSampleSQL + `SELECT id FROM sampled ORDER BY sample_order`},
			} {
				b.Run(candidate.name, func(b *testing.B) {
					samples := make([]time.Duration, 0, b.N)
					b.ResetTimer()
					for range b.N {
						started := time.Now()
						ids := querySample(b, ctx, connection, candidate.query, 16)
						samples = append(samples, time.Since(started))
						if len(ids) != 16 {
							b.Fatalf("sample size=%d, want 16", len(ids))
						}
					}
					b.StopTimer()
					slices.Sort(samples)
					b.ReportMetric(float64(samples[int(math.Ceil(float64(len(samples))*.95))-1])/float64(time.Millisecond), "ms-p95")
				})
			}
		})
	}
}

func openSamplingFixture(t testing.TB) (context.Context, *pgx.Conn) {
	t.Helper()
	environment := os.Getenv("XYMUSIC_INTEGRATION_ENV")
	if environment == "" {
		t.Skip("set XYMUSIC_INTEGRATION_ENV to verify random sampling against PostgreSQL")
	}
	testsupport.RequireWriteIntegration(t)
	cfg, err := configstore.NewStore(environment).Load()
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
	t.Cleanup(cancel)
	connection, err := pgx.Connect(ctx, cfg.Database.URL)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { _ = connection.Close(context.Background()) })
	return ctx, connection
}

func seedSamplingFixture(t testing.TB, ctx context.Context, connection *pgx.Conn, rows int) {
	t.Helper()
	for _, statement := range []string{
		`CREATE TEMP TABLE albums (id bigint PRIMARY KEY, random_sample_slot bigint GENERATED ALWAYS AS IDENTITY)`,
		`CREATE TEMP TABLE tracks (id bigint PRIMARY KEY, album_id bigint, status text, published_at timestamptz, random_sample_slot bigint GENERATED ALWAYS AS IDENTITY)`,
		`CREATE UNIQUE INDEX ON albums (random_sample_slot)`,
		`CREATE UNIQUE INDEX ON tracks (random_sample_slot) WHERE status='READY' AND published_at IS NOT NULL`,
		`CREATE INDEX ON tracks (album_id) WHERE status='READY' AND published_at IS NOT NULL`,
	} {
		if _, err := connection.Exec(ctx, statement); err != nil {
			t.Fatal(err)
		}
	}
	if _, err := connection.Exec(ctx, `INSERT INTO albums (id) SELECT i FROM generate_series(1, $1::integer) ids(i)`, rows); err != nil {
		t.Fatal(err)
	}
	if _, err := connection.Exec(ctx, `INSERT INTO tracks (id, album_id, status, published_at)
		SELECT i, i, CASE WHEN i % 5 IN (0,1) THEN 'DRAFT' ELSE 'READY' END,
		       CASE WHEN i % 5 = 2 THEN NULL ELSE now() END
		FROM generate_series(1, $1::integer) ids(i)`, rows); err != nil {
		t.Fatal(err)
	}
	if _, err := connection.Exec(ctx, `ANALYZE pg_temp.tracks; ANALYZE pg_temp.albums`); err != nil {
		t.Fatal(err)
	}
}

func querySample(t testing.TB, ctx context.Context, connection *pgx.Conn, query string, args ...any) []int64 {
	t.Helper()
	rows, err := connection.Query(ctx, query, args...)
	if err != nil {
		t.Fatal(err)
	}
	ids, err := pgx.CollectRows(rows, pgx.RowTo[int64])
	if err != nil {
		t.Fatal(err)
	}
	return ids
}

func assertUniqueSample(t *testing.T, ids []int64) {
	t.Helper()
	seen := make(map[int64]bool, len(ids))
	for _, id := range ids {
		if seen[id] {
			t.Fatalf("duplicate sample candidate %d", id)
		}
		seen[id] = true
	}
}
