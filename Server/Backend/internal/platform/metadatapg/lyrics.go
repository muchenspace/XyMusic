package metadatapg

import (
	"context"
	"encoding/json"
	"fmt"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/shared/metadata"
)

type lyricRow struct {
	TrackID string `json:"track_id"`
	metadata.MetadataLyrics
}

const lyricColumns = ` AS change(track_id uuid, language text, format lyrics_format, timing lyrics_timing,
    content text, "offsetTenths" bigint, translation text, romanization text)`

func projectLyrics(ctx context.Context, tx pgx.Tx, changes []metadata.Change, origin Origin) error {
	var removed, written []lyricRow
	var replaceDefault, chooseDefault []string
	for _, change := range changes {
		previous, next := change.Previous.Lyrics, change.Effective.Lyrics
		if metadata.LyricsEqual(previous, next) {
			continue
		}
		if previous != nil && (next == nil || previous.Language != next.Language) {
			removed = append(removed, lyricRow{change.TrackID, *previous})
		}
		if next == nil {
			chooseDefault = append(chooseDefault, change.TrackID)
			continue
		}
		replaceDefault = append(replaceDefault, change.TrackID)
		written = append(written, lyricRow{change.TrackID, *next})
	}

	if len(removed) != 0 {
		// Independent edits and file-backed lyrics do not belong to this projection.
		if err := execLyricRows(ctx, tx, removed, `
            DELETE FROM lyrics l USING jsonb_to_recordset($1::jsonb)`+lyricColumns+`
            WHERE l.track_id = change.track_id AND l.language = change.language AND l.asset_id IS NULL
              AND l.format = change.format AND l.timing = change.timing AND l.content = change.content
              AND l.offset_tenths = change."offsetTenths"
              AND l.translation IS NOT DISTINCT FROM change.translation
              AND l.romanization IS NOT DISTINCT FROM change.romanization`); err != nil {
			return fmt.Errorf("remove previous projected lyrics: %w", err)
		}
	}

	if len(written) != 0 {
		// Release the partial unique index before inserting a different default.
		if _, err := tx.Exec(ctx, `UPDATE lyrics SET is_default=false, updated_at=now()
            WHERE track_id=ANY($1::uuid[]) AND is_default`, replaceDefault); err != nil {
			return fmt.Errorf("clear projected default lyrics: %w", err)
		}
		if err := execLyricRows(ctx, tx, written, `
            INSERT INTO lyrics(track_id,format,timing,language,origin,content,translation,romanization,offset_tenths,is_default)
            SELECT track_id,format,timing,language,$2::lyrics_origin,content,translation,romanization,"offsetTenths",true
            FROM jsonb_to_recordset($1::jsonb)`+lyricColumns+`
            ON CONFLICT (track_id,language) DO UPDATE SET
                format=excluded.format, timing=excluded.timing, content=excluded.content, offset_tenths=excluded.offset_tenths,
                translation=excluded.translation, romanization=excluded.romanization, origin=excluded.origin,
                asset_id=null, is_default=true, version=lyrics.version+1, updated_at=now()`, string(origin)); err != nil {
			return fmt.Errorf("upsert projected lyrics: %w", err)
		}
	}
	if len(chooseDefault) != 0 {
		if _, err := tx.Exec(ctx, `
            WITH missing AS (
                SELECT DISTINCT ON (l.track_id) l.id FROM lyrics l
                WHERE l.track_id=ANY($1::uuid[])
                  AND NOT EXISTS (SELECT 1 FROM lyrics d WHERE d.track_id=l.track_id AND d.is_default)
                ORDER BY l.track_id,l.created_at,l.id
            )
            UPDATE lyrics SET is_default=true,updated_at=now() FROM missing WHERE lyrics.id=missing.id`, chooseDefault); err != nil {
			return fmt.Errorf("select remaining default lyrics: %w", err)
		}
	}
	return nil
}

func execLyricRows(ctx context.Context, tx pgx.Tx, rows []lyricRow, sql string, args ...any) error {
	payload, err := json.Marshal(rows)
	if err != nil {
		return fmt.Errorf("encode lyric changes: %w", err)
	}
	_, err = tx.Exec(ctx, sql, append([]any{payload}, args...)...)
	return err
}
