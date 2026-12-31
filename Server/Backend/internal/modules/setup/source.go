package setup

import (
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/libraryroot"
)

func ValidateSource(probe libraryroot.Probe, input SourceInput, root string) (libraryroot.Spec, error) {
	if input.Enabled == nil || input.SyncOnStartup == nil {
		return libraryroot.Spec{}, apperror.Validation("Music source flags are required")
	}
	return libraryroot.Validate(root, probe, libraryroot.Spec{
		Name: input.Name, Mode: libraryroot.Mode(input.Mode), Path: input.Directory,
		Enabled: *input.Enabled, ScanOnStartup: *input.SyncOnStartup,
		ScanIntervalMinutes: CloneInt(input.ScanIntervalMinutes),
		IncludePatterns:     input.IncludePatterns, ExcludePatterns: input.ExcludePatterns,
	})
}
