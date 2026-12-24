package playbackadapter

import (
	"io"
	"os"
	"time"

	"xymusic/server/internal/modules/playback"
)

// OSAssetOpener opens source files directly from the filesystem.
type OSAssetOpener struct{}

func NewOSAssetOpener() *OSAssetOpener { return &OSAssetOpener{} }

func (*OSAssetOpener) Open(path string) (io.ReadSeekCloser, int64, time.Time, error) {
	file, err := os.Open(path)
	if err != nil {
		return nil, 0, time.Time{}, &playback.AssetOpenError{Operation: "open", Err: err}
	}
	stat, err := file.Stat()
	if err != nil {
		_ = file.Close()
		return nil, 0, time.Time{}, &playback.AssetOpenError{Operation: "stat", Err: err}
	}
	return file, stat.Size(), stat.ModTime(), nil
}
