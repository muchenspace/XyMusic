package catalogadapter

import "fmt"

const publishedTrackPredicate = "t.status = 'READY' AND t.published_at IS NOT NULL"

var randomTrackSampleSQL = randomCatalogSampleSQL("tracks t", publishedTrackPredicate, publishedTrackPredicate, "$2")

var randomAlbumSampleSQL = randomCatalogSampleSQL("albums al", "TRUE", visibleAlbumSQL, "$1")

// Every row has one immutable integer slot. Drawing uniformly from the slot
// interval and rejecting gaps, ineligible rows, and duplicates samples eligible
// rows without replacement. All reads share the statement's MVCC snapshot.
// Sparse slot ranges and small populations fall back to sampling eligible IDs
// across the catalog. This also returns all available rows when fewer than the
// requested number exist, with the same visibility rules as the indexed path.
func randomCatalogSampleSQL(relation, boundsPredicate, eligible, limit string) string {
	return fmt.Sprintf(`
		WITH bounds AS MATERIALIZED (
			SELECT first_slot, last_slot - first_slot + 1 AS slot_count
			FROM (
				SELECT min(random_sample_slot) AS first_slot, max(random_sample_slot) AS last_slot
				FROM %[1]s WHERE %[2]s
			) extent
		), draws AS MATERIALIZED (
			SELECT ordinal,
			       (floor(random() * 4294967296)::bigint << 31)
			       | floor(random() * 2147483648)::bigint AS bits
			FROM bounds
			CROSS JOIN generate_series(1, %[4]s::integer * 6 + 24) AS g(ordinal)
			WHERE slot_count >= %[4]s::integer * 4
		), fast AS MATERIALIZED (
			SELECT picked.id, min(draws.ordinal)::bigint AS sample_order
			FROM bounds CROSS JOIN draws
			CROSS JOIN LATERAL (
				SELECT id FROM %[1]s
				WHERE random_sample_slot = bounds.first_slot + mod(draws.bits, bounds.slot_count)
				  AND %[3]s
				LIMIT 1
			) picked
			-- Discard the last, incomplete modulo bucket to avoid bias. Use a
			-- subtraction on each side so the signed bigint calculation cannot overflow.
			WHERE draws.bits - mod(draws.bits, bounds.slot_count) <= 9223372036854775807 - (bounds.slot_count - 1)
			GROUP BY picked.id
			ORDER BY sample_order
			LIMIT %[4]s::integer
		), fast_complete AS MATERIALIZED (
			SELECT count(*) = %[4]s::integer AS complete FROM fast
		), sampled AS MATERIALIZED (
			SELECT id, sample_order FROM fast WHERE (SELECT complete FROM fast_complete)
			UNION ALL
			SELECT id, row_number() OVER (ORDER BY sample_key, tie_breaker) AS sample_order
			FROM (
				SELECT id, random() AS sample_key, random() AS tie_breaker FROM %[1]s
				WHERE NOT (SELECT complete FROM fast_complete) AND %[3]s
				ORDER BY sample_key, tie_breaker
				LIMIT %[4]s::integer
			) fallback
		)
	`, relation, boundsPredicate, eligible, limit)
}
