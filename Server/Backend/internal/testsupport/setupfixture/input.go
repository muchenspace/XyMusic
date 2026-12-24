package setupfixture

import (
	"xymusic/server/internal/modules/setup"
)

func ValidSetupInput() setup.SetupInput {
	enabled := true
	syncOnStartup := false
	registration := false
	ffmpeg := "tools/ffmpeg.exe"
	ffprobe := "tools/ffprobe.exe"
	return setup.SetupInput{
		HTTP: setup.HTTPInput{
			IPv4Host: "0.0.0.0", IPv4Port: 3000,
			IPv6Host: "::", IPv6Port: 3000,
			TrustedProxyAddresses: []string{},
		},
		Paths: setup.PathsInput{MigrationsDirectory: "migrations", AdminWebDirectory: "admin"},
		Database: setup.DatabaseInput{
			Host: "127.0.0.1", Port: 5432, Database: "xymusic", Username: "xymusic",
			Password: "database-password", SSLMode: "disable", MaxConnections: 10,
		},
		Storage: setup.StorageInput{
			AssetDirectory: "assets",
		},
		Media: setup.MediaInput{FFmpegPath: &ffmpeg, FFprobePath: &ffprobe},
		Source: setup.SourceInput{
			Name: "Music", Directory: "music", Mode: "READ_ONLY", Enabled: &enabled,
			SyncOnStartup: &syncOnStartup, IncludePatterns: []string{}, ExcludePatterns: []string{},
		},
		Registration: setup.RegistrationInput{Enabled: &registration},
		Administrator: setup.AdministratorInput{
			Username: "administrator", DisplayName: "Administrator", Password: "strong-password-1234",
		},
	}
}
