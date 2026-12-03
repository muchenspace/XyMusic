package adminsources

import (
	"context"
	"errors"
	"os"
	"path/filepath"
	"testing"
	"time"

	"xymusic/server/internal/platform/mediafile"
)

func TestPreserveSourceFailureDistinguishesAnalysisRelocationAndCancellation(t *testing.T) {
	snapshot := &sourceScanSnapshot{seenSourceIDs: make(map[string]bool)}
	ctx := context.WithValue(context.Background(), sourceScanSnapshotContextKey{}, snapshot)
	legacySource := localSourceRecord{ID: "source-1", SourcePath: "old/song.flac", PathExact: false}

	if got := preserveSourceAnalysisFailure(ctx, legacySource, "new/song.flac", context.Canceled); !errors.Is(got, context.Canceled) {
		t.Fatalf("canceled analysis error = %v, want context.Canceled", got)
	}
	if got := preserveSourceRelocationFailure(ctx, legacySource, "new/song.flac", ErrScanCancelled); !errors.Is(got, ErrScanCancelled) {
		t.Fatalf("scan canceled relocation error = %v, want ErrScanCancelled", got)
	}
	if snapshot.sourceSeen(legacySource.ID) {
		t.Fatal("cancelled scan must not mark source seen")
	}

	probeErr := errors.New("corrupt audio container")
	analysisErr := preserveSourceAnalysisFailure(ctx, legacySource, "old/song.flac", probeErr)
	var preserved *preservedSourceFailureError
	if !errors.As(analysisErr, &preserved) || preserved.kind != preservedFailureAnalysis || preserved.sourceID != legacySource.ID {
		t.Fatalf("analysis error = %#v, want preservedFailureAnalysis", analysisErr)
	}
	if !snapshot.sourceSeen(legacySource.ID) {
		t.Fatal("analysis failure on unverified source must keep existing record out of missing cleanup")
	}
	// Wrapping a relocation error later in the pipeline must retain its relocation category.
	relocationErr := preserveSourceRelocationFailure(ctx, legacySource, "new/song.flac", errors.New("ambiguous legacy file"))
	reWrapped := preserveSourceAnalysisFailure(ctx, legacySource, "new/song.flac", relocationErr)
	if !errors.As(reWrapped, &preserved) || preserved.kind != preservedFailureRelocation {
		t.Fatalf("rewrapped relocation error = %#v, want preservedFailureRelocation", reWrapped)
	}

	exactSamePath := localSourceRecord{ID: "source-exact", SourcePath: "exact/song.flac", PathExact: true}
	if got := preserveSourceAnalysisFailure(ctx, exactSamePath, "exact/song.flac", probeErr); got != probeErr {
		t.Fatalf("exact same-path failure = %v, want original unwrapped error", got)
	}
}

func TestPreindexLegacyDiscoveryEliminatesSecondWalk(t *testing.T) {
	legacySource := localSourceRecord{ID: "legacy-1", SourcePath: "album/legacy.flac", NormalizedPath: "album/legacy.flac", PathExact: false}
	snapshot := &sourceScanSnapshot{
		rootPath:            `Z:\nonexistent-second-walk-root`,
		legacySourcesByPath: map[string]*localSourceRecord{"album/legacy.flac": &legacySource},
	}
	discovered := make(chan DiscoveredFile, 2)
	done := make(chan libraryDiscoveryResult, 1)
	first := DiscoveredFile{RelativePath: "album/legacy.flac", AudioPath: "/tmp/album/legacy.flac"}
	second := DiscoveredFile{RelativePath: "album/exact.flac", AudioPath: "/tmp/album/exact.flac"}
	discovered <- second
	close(discovered)
	done <- libraryDiscoveryResult{count: 2}

	gotFirst, outFiles, outDone := preindexLegacyDiscovery(snapshot, first, discovered, done)
	if gotFirst.RelativePath != first.RelativePath {
		t.Fatalf("first file = %+v", gotFirst)
	}
	var drained []DiscoveredFile
	for file := range outFiles {
		drained = append(drained, file)
	}
	if len(drained) != 1 || drained[0].RelativePath != second.RelativePath {
		t.Fatalf("drained files = %+v", drained)
	}
	if res := <-outDone; res.count != 2 || res.err != nil {
		t.Fatalf("discovery result = %+v", res)
	}
	// Notice snapshot.rootPath does not exist: legacyPathsFor must return the pre-indexed result without walking.
	candidates, err := snapshot.legacyPathsFor(context.Background(), "album/legacy.flac")
	if err != nil || len(candidates) != 1 || candidates[0] != "album/legacy.flac" {
		t.Fatalf("legacyPathsFor(legacy) = %#v, %v", candidates, err)
	}

	emptySnapshot := &sourceScanSnapshot{rootPath: `Z:\nonexistent-second-walk-root`}
	if emptySnapshot.hasLegacySources() {
		t.Fatal("snapshot without legacy rows should not request legacy discovery")
	}
	if got, err := emptySnapshot.legacyPathsFor(context.Background(), "anything"); err != nil || len(got) != 0 {
		t.Fatalf("empty legacyPathsFor = %#v, %v", got, err)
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
	f1, i1 := writeTemp("legacy.flac")
	f2, i2 := writeTemp("batch2.flac")
	f3, i3 := writeTemp("reused.flac")

	sync := &ProductionSynchronizer{now: func() time.Time { return time.Now().UTC() }}
	probed := &mediafile.ProbedMetadataFile{}
	batch := []PreparedScanBatchFile{
		{
			File: f0,
			Prepared: &preparedStandardFile{
				Metadata: i0, Probed: probed, ExistingFound: true,
				Existing: localSourceRecord{PathExact: true, NormalizedPath: sourcePathKey(f0.RelativePath)},
			},
		},
		{
			File: f1,
			Prepared: &preparedStandardFile{
				Metadata: i1, Probed: probed, ExistingFound: true,
				Existing: localSourceRecord{PathExact: false, NormalizedPath: sourcePathKey(f1.RelativePath)},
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
				Existing: localSourceRecord{PathExact: true, NormalizedPath: sourcePathKey(f3.RelativePath)},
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
