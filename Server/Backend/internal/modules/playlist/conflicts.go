package playlist

func VersionConflict(playlistID string, expectedVersion, currentVersion int) error {
	return &VersionConflictError{
		PlaylistID:      playlistID,
		ExpectedVersion: expectedVersion,
		CurrentVersion:  currentVersion,
	}
}
