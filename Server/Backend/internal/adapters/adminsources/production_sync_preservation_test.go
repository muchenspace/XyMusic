package adminsourcesadapter

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	"xymusic/server/internal/modules/adminsources"
	"xymusic/server/internal/platform/libraryfs"
	"xymusic/server/internal/platform/mediafile"
)

func TestPreserveSourceFailureDistinguishesAnalysisRelocationAndCancellation(t *testing.T) {
	snapshot := &sourceScanSnapshot{seenSourceIDs: make(map[string]struct{})}
	ctx := context.WithValue(context.Background(), sourceScanSnapshotContextKey{}, snapshot)
	relocatedSource := localSourceRecord{ID: "source-1", SourcePath: "old/song.flac"}

	if got := preserveSourceAnalysisFailure(ctx, relocatedSource, "new/song.flac", context.Canceled); !errors.Is(got, context.Canceled) {
		t.Fatalf("canceled analysis error = %v, want context.Canceled", got)
	}
	if got := preserveSourceRelocationFailure(ctx, relocatedSource, "new/song.flac", adminsources.ErrScanCancelled); !errors.Is(got, adminsources.ErrScanCancelled) {
		t.Fatalf("scan canceled relocation error = %v, want ErrScanCancelled", got)
	}
	if snapshot.sourceSeen(relocatedSource.ID) {
		t.Fatal("cancelled scan must not mark source seen")
	}

	probeErr := errors.New("corrupt audio container")
	analysisErr := preserveSourceAnalysisFailure(ctx, relocatedSource, "new/song.flac", probeErr)
	var preserved *preservedSourceFailureError
	if !errors.As(analysisErr, &preserved) || preserved.kind != preservedFailureAnalysis || preserved.sourceID != relocatedSource.ID {
		t.Fatalf("analysis error = %#v, want preservedFailureAnalysis", analysisErr)
	}
	if !snapshot.sourceSeen(relocatedSource.ID) {
		t.Fatal("analysis failure on relocated source must keep existing record out of missing cleanup")
	}
	// Wrapping a relocation error later in the pipeline must retain its relocation category.
	relocationErr := preserveSourceRelocationFailure(ctx, relocatedSource, "new/song.flac", errors.New("relocation conflict"))
	reWrapped := preserveSourceAnalysisFailure(ctx, relocatedSource, "new/song.flac", relocationErr)
	if !errors.As(reWrapped, &preserved) || preserved.kind != preservedFailureRelocation {
		t.Fatalf("rewrapped relocation error = %#v, want preservedFailureRelocation", reWrapped)
	}

	samePath := localSourceRecord{ID: "source-exact", SourcePath: "exact/song.flac"}
	if got := preserveSourceAnalysisFailure(ctx, samePath, "exact/song.flac", probeErr); got != probeErr {
		t.Fatalf("same-path failure = %v, want original unwrapped error", got)
	}
}

func TestPartitionPreparedBatchItemsKeepsExactBatchableFilesTogether(t *testing.T) {
	dir := t.TempDir()
	writeTemp := func(name string) (DiscoveredFile, os.FileInfo) {
		t.Helper()
		full := filepath.Join(dir, name)
		if err := os.WriteFile(full, []byte("audio-"+name), 0o600); err != nil {
			t.Fatal(err)
		}
		info, err := os.Stat(full)
		if err != nil {
			t.Fatal(err)
		}
		return DiscoveredFile{AudioPath: full, RelativePath: name, FileInfo: info}, info
	}

	f0, i0 := writeTemp("batch1.flac")
	f1, i1 := writeTemp("renamed.flac")
	f2, i2 := writeTemp("batch2.flac")
	f3, i3 := writeTemp("reused.flac")

	sync := &ProductionSynchronizer{now: func() time.Time { return time.Now().UTC() }}
	probed := &mediafile.ProbedMetadataFile{}
	batch := []PreparedScanBatchFile{
		{
			File: f0,
			Prepared: &preparedStandardFile{
				Metadata: i0, Probed: probed, ExistingFound: true,
				Existing: localSourceRecord{NormalizedPath: libraryfs.SourcePathKey(f0.RelativePath)},
			},
		},
		{
			File: f1,
			Prepared: &preparedStandardFile{
				Metadata: i1, Probed: probed, ExistingFound: true,
				Existing: localSourceRecord{NormalizedPath: "old/renamed.flac"},
			},
		},
		{
			File: f2,
			Prepared: &preparedStandardFile{
				Metadata: i2, Probed: probed, ExistingFound: false,
			},
		},
		{
			File: f3,
			Prepared: &preparedStandardFile{
				Metadata: i3, UnchangedReady: true, ExistingFound: true,
				Existing: localSourceRecord{NormalizedPath: libraryfs.SourcePathKey(f3.RelativePath)},
			},
		},
	}

	batchIndices, preparedFiles, individualIndices := sync.partitionPreparedBatchItems(batch)
	if len(batchIndices) != 2 || batchIndices[0] != 0 || batchIndices[1] != 2 || len(preparedFiles) != 2 {
		t.Fatalf("batchIndices=%v len(prepared)=%d, want [0 2]", batchIndices, len(preparedFiles))
	}
	if len(individualIndices) != 2 || individualIndices[0] != 1 || individualIndices[1] != 3 {
		t.Fatalf("individualIndices=%v, want [1 3]", individualIndices)
	}
}
