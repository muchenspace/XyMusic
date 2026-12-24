package admincatalogadapter

import (
	"strings"
	"testing"

	"xymusic/server/internal/modules/admincatalog"
)

func TestWritebackHasTerminalError(t *testing.T) {
	errorCode := "WRITE_FAILED"
	message := "Tag writeback failed"
	for _, test := range []struct {
		name      string
		status    string
		errorCode *string
		message   *string
		want      bool
	}{
		{name: "failed without details", status: "FAILED", want: true},
		{name: "cancelled with code", status: "CANCELLED", errorCode: &errorCode, want: true},
		{name: "cancelled with message", status: "CANCELLED", message: &message, want: true},
		{name: "ordinary cancellation", status: "CANCELLED", want: false},
		{name: "ready with historical error", status: "READY", errorCode: &errorCode, message: &message, want: false},
	} {
		t.Run(test.name, func(t *testing.T) {
			if got := writebackHasTerminalError(test.status, test.errorCode, test.message); got != test.want {
				t.Fatalf("terminal error=%v want=%v", got, test.want)
			}
		})
	}
}

func TestCatalogSeekConditionHandlesNullableReleaseDates(t *testing.T) {
	date := "2026-01-02"
	for _, test := range []struct {
		name      string
		order     admincatalog.SortOrder
		cursor    admincatalog.ListCursor
		wantParts []string
	}{
		{name: "release ascending before nulls", order: admincatalog.SortAscending, cursor: admincatalog.ListCursor{Value: date, ID: "album-1"}, wantParts: []string{"al.release_date > $2::date", "al.release_date IS NULL", "al.id > $1"}},
		{name: "release descending non-null", order: admincatalog.SortDescending, cursor: admincatalog.ListCursor{Value: date, ID: "album-1"}, wantParts: []string{"al.release_date < $2::date", "al.id < $1"}},
		{name: "null release group", order: admincatalog.SortAscending, cursor: admincatalog.ListCursor{Null: true, ID: "album-1"}, wantParts: []string{"al.release_date IS NULL", "al.id > $1"}},
	} {
		t.Run(test.name, func(t *testing.T) {
			arguments := make([]any, 0, 2)
			condition, err := catalogSeekCondition("al.release_date", "al.id", "releaseDate", test.order, &test.cursor, true, &arguments)
			if err != nil {
				t.Fatal(err)
			}
			for _, part := range test.wantParts {
				if !strings.Contains(condition, part) {
					t.Fatalf("condition %q does not contain %q", condition, part)
				}
			}
		})
	}
}

func TestTrackSeekUsesCompositeIndexOrder(t *testing.T) {
	arguments := []any{"filter"}
	cursor := &admincatalog.ListCursor{Value: "2026-01-02T00:00:00Z", ID: "track"}
	condition, err := catalogSeekCondition("t.updated_at", "t.id", "updatedAt", admincatalog.SortDescending, cursor, false, &arguments)
	if err != nil || condition != "(t.updated_at, t.id) < ($3::timestamptz, $2)" ||
		arguments[1] != cursor.ID || arguments[2] != cursor.Value {
		t.Fatalf("condition=%s args=%v err=%v", condition, arguments, err)
	}
}

func TestApplyTrackWritebackUsesCurrentMetadataVersion(t *testing.T) {
	errorCode := "WRITEBACK_FAILED"
	errorMessage := "Tag 写回失败"
	failedRecord := &admincatalog.TrackRecord{ID: "track-failed", MetadataStatus: admincatalog.MetadataNormal}
	supersededRecord := &admincatalog.TrackRecord{ID: "track-superseded", MetadataStatus: admincatalog.MetadataNormal}
	pendingRecord := &admincatalog.TrackRecord{ID: "track-pending", MetadataStatus: admincatalog.MetadataNormal}
	failedRecord.MetadataVersion = new(3)
	supersededRecord.MetadataVersion = new(4)
	pendingRecord.MetadataVersion = new(2)
	failure := trackWritebackSnapshot{id: "job-1", status: "FAILED", metadataVersion: 3, lastErrorCode: &errorCode, lastError: &errorMessage}
	applyTrackWriteback(failedRecord, failure)
	applyTrackWriteback(supersededRecord, failure)
	applyTrackWriteback(pendingRecord, trackWritebackSnapshot{id: "job-3", status: "PROCESSING", metadataVersion: 2})

	if failedRecord.MetadataStatus != admincatalog.MetadataWriteFailed || failedRecord.MetadataVersion == nil || *failedRecord.MetadataVersion != 3 {
		t.Fatalf("failedRecord = %#v", failedRecord)
	}
	if supersededRecord.MetadataStatus != admincatalog.MetadataNormal || supersededRecord.LatestWritebackErrorCode == nil {
		t.Fatalf("supersededRecord = %#v", supersededRecord)
	}
	if pendingRecord.MetadataStatus != admincatalog.MetadataPendingWrite || pendingRecord.ActiveWritebackJobID == nil || *pendingRecord.ActiveWritebackJobID != "job-3" {
		t.Fatalf("pendingRecord = %#v", pendingRecord)
	}
}
