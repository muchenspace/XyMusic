package adminmetadata

import (
	"encoding/json"
	"testing"
	"time"
)

func TestPresentMetadataIncludesWritebackBlockReason(t *testing.T) {
	raw, err := json.Marshal(MetadataSnapshot{
		Title: "Track", Credits: []MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	overrides := json.RawMessage(`{}`)
	now := time.Now().UTC()
	mode, trackStatus := "READ_ONLY", "READY"
	enabled := true
	dto, err := presentMetadata(MetadataRecord{
		TrackID: "track", Raw: raw, Overrides: overrides, Version: 1, CreatedAt: now, UpdatedAt: now,
		Source: &MetadataSourceRecord{
			ID: "source", SourcePath: "album/song.flac", SourcePathExact: true, Status: "READY",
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
}

func TestPresentMetadataBlocksUnverifiedSourcePath(t *testing.T) {
	raw, err := json.Marshal(MetadataSnapshot{
		Title: "Track", Credits: []MetadataCredit{}, AlbumArtists: []string{}, Genres: []string{},
	})
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now().UTC()
	mode, trackStatus := "READ_WRITE", "READY"
	enabled := true
	dto, err := presentMetadata(MetadataRecord{
		TrackID: "track", Raw: raw, Overrides: json.RawMessage(`{}`), Version: 1, CreatedAt: now, UpdatedAt: now,
		Source: &MetadataSourceRecord{
			ID: "source", SourcePath: "album/song.flac", SourcePathExact: false, Status: "READY",
			ChecksumSHA256: "checksum", RootMode: &mode, RootEnabled: &enabled,
			TrackStatus: &trackStatus, MappingCount: 1,
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if dto.Source == nil || dto.Source.CanWriteBack || dto.Source.WritebackBlockReason == nil ||
		*dto.Source.WritebackBlockReason != "Rescan the music source to verify its file path before Tag writeback" {
		t.Fatalf("unverified source eligibility = %#v", dto.Source)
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
	if translated.LastError == nil || *translated.LastError != "源文件相对路径已变化或尚未完成路径核对，请重新扫描后再试。" {
		t.Fatalf("translated SOURCE_PATH_CHANGED writeback error = %v", translated.LastError)
	}
}
