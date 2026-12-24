package adminmutation

import "xymusic/server/internal/shared/apperror"

func VersionConflict(label string, expected, current int, extra map[string]any) error {
	metadata := map[string]any{"expectedVersion": expected, "currentVersion": current}
	for k, v := range extra {
		metadata[k] = v
	}
	return apperror.Conflict(apperror.CodeVersionConflict, label+" version is stale", metadata)
}
