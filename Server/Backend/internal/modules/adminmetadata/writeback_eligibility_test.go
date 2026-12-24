package adminmetadata

import (
	"encoding/json"
	"testing"
	"time"

	metatags "xymusic/server/internal/shared/metadata"
)

func TestPresentMetadataIncludesWritebackBlockReason(t *testing.T) {
	raw, err := json.Marshal(metatags.MetadataSnapshot{
		Title: "Track", Credits: []metatags.MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	overrides := json.RawMessage(`{}`)
	now := time.Now().UTC()
	mode, trackStatus := "READ_ONLY", "READY"
	enabled := true
	dto, err := PresentMetadata(MetadataRecord{
		TrackID: "track", Raw: raw, Overrides: overrides, Version: 1, CreatedAt: now, UpdatedAt: now,
		Source: &MetadataSourceRecord{
			ID: "source", SourcePath: "album/song.flac", Status: "READY",
			ChecksumSHA256: "checksum", RootMode: &mode, RootEnabled: &enabled,
			TrackStatus: &trackStatus, MappingCount: 1,
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if dto.Source == nil || dto.Source.CanWriteBack || dto.Source.WritebackBlockReason == nil ||
		*dto.Source.WritebackBlockReason != "The music source is read-only" {
		t.Fatalf("source eligibility = %#v", dto.Source)
	}

	code := "SOURCE_PATH_CHANGED"
	rawErr := "Rescan required"
	translated := presentWriteback(WritebackJob{
		Status:        WritebackFailed,
		LastErrorCode: &code,
		LastError:     &rawErr,
		CreatedAt:     now,
		UpdatedAt:     now,
	})
	if translated.LastError == nil || *translated.LastError != "源文件相对路径已变化，请重新扫描后再试。" {
		t.Fatalf("translated SOURCE_PATH_CHANGED writeback error = %v", translated.LastError)
	}
}
