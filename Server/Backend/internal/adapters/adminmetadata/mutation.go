package adminmetadataadapter

import (
	"context"
	"fmt"

	"github.com/jackc/pgx/v5"

	"xymusic/server/internal/modules/adminmetadata"
	"xymusic/server/internal/platform/metadatapg"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/metadata"
)

func (r *Repository) UpdateMetadata(ctx context.Context, actorID, trackID string, input adminmetadata.MetadataMutationInput) (adminmetadata.MetadataRecord, error) {
	_, err := r.applyChanges(ctx, actorID, adminmetadata.BatchMetadataMutationInput{
		Items: []adminmetadata.BatchMutationItem{{TrackID: trackID, ExpectedVersion: input.ExpectedVersion}},
		Patch: input.Patch,
	}, false)
	if err != nil {
		return adminmetadata.MetadataRecord{}, err
	}
	return r.FindMetadata(ctx, trackID)
}

func (r *Repository) BatchUpdateMetadata(ctx context.Context, actorID string, input adminmetadata.BatchMetadataMutationInput) ([]adminmetadata.BatchUpdateRecord, error) {
	return r.applyChanges(ctx, actorID, input, true)
}

func (r *Repository) applyChanges(ctx context.Context, actorID string, input adminmetadata.BatchMetadataMutationInput, batch bool) ([]adminmetadata.BatchUpdateRecord, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return nil, fmt.Errorf("begin metadata edits: %w", err)
	}
	defer tx.Rollback(ctx)
	changes, err := lockChanges(ctx, tx, input, batch)
	if err != nil {
		return nil, err
	}
	result := make([]adminmetadata.BatchUpdateRecord, len(changes))
	for i, c := range changes {
		result[i] = adminmetadata.BatchUpdateRecord{TrackID: c.TrackID, Version: c.Version + 1, ChangedFields: metadata.MetadataChangedFields(c.Previous, c.Effective)}
	}
	if err := metadatapg.Apply(ctx, tx, actorID, changes, metadatapg.Manual); err != nil {
		return nil, err
	}
	if err := tx.Commit(ctx); err != nil {
		return nil, fmt.Errorf("commit metadata edits: %w", err)
	}
	return result, nil
}

func lockChanges(ctx context.Context, tx pgx.Tx, input adminmetadata.BatchMetadataMutationInput, batch bool) ([]metadata.Change, error) {
	patch, err := metadata.NormalizeMetadataPatch(input.Patch)
	if err != nil {
		return nil, err
	}
	ids := make([]string, len(input.Items))
	for i, item := range input.Items {
		ids[i] = item.TrackID
	}
	rows, err := tx.Query(ctx, `
        SELECT request.ordinality,t.id::text,t.status::text,m.raw_tags,m.overrides,m.version
        FROM unnest($1::uuid[]) WITH ORDINALITY AS request(id,ordinality)
        JOIN tracks t ON t.id=request.id JOIN track_metadata m ON m.track_id=t.id
        ORDER BY t.id FOR UPDATE OF t,m`, ids)
	if err != nil {
		return nil, fmt.Errorf("lock metadata changes: %w", err)
	}
	defer rows.Close()
	changes := make([]metadata.Change, len(ids))
	count := 0
	for rows.Next() {
		var position int
		var status string
		var record adminmetadata.MetadataRecord
		if err := rows.Scan(&position, &record.TrackID, &status, &record.Raw, &record.Overrides, &record.Version); err != nil {
			return nil, fmt.Errorf("read metadata edit: %w", err)
		}
		if status == "ARCHIVED" {
			return nil, apperror.Conflict(apperror.CodeInvalidStateTransition,
				"Archived tracks are read-only; restore the track before editing metadata", map[string]any{"trackId": record.TrackID, "trackStatus": status})
		}
		expected := input.Items[position-1].ExpectedVersion
		if record.Version != expected {
			id := ""
			if batch {
				id = record.TrackID
			}
			return nil, metadataVersionConflict(expected, record.Version, id)
		}
		document, err := metadata.DecodeDocument(record.Raw, record.Overrides)
		if err != nil {
			return nil, err
		}
		change, err := document.PrepareChange(record.TrackID, record.Version, patch)
		if err != nil {
			return nil, err
		}
		changes[position-1] = change
		count++
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("read metadata edits: %w", err)
	}
	if count != len(ids) {
		return nil, apperror.NotFound("Track metadata was not found")
	}
	return changes, nil
}
