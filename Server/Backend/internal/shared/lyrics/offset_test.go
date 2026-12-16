package lyrics

import (
	"math"
	"testing"
)

func TestOffsetExternalLRCRoundTrip(t *testing.T) {
	const body = "[ti:Title]\n[00:01.234]<00:01.234>word<00:01.567>"
	for _, want := range []int64{0, -1, 1, -99999, 5008, math.MaxInt64, math.MinInt64} {
		content, offset, err := SplitOffset("LRC", ExportLRC(body, want))
		if err != nil || offset != want || content != body {
			t.Fatalf("round trip %d: %q, %d, %v", want, content, offset, err)
		}
	}
}

func TestOffsetImportSeparatesMetadataFromLyrics(t *testing.T) {
	for raw, want := range map[string]int64{"-150": -2, "+150": 2, "-149": -1, "49": 0} {
		const line = "[00:01.234]literal [offset:100]"
		input := "[ti:Title][OFFSET: " + raw + "]\r\n[offset:300]\r\n" + line
		text, offset, err := SplitOffset("LRC", input)
		if err != nil || text != "[ti:Title]\n"+line || offset != want {
			t.Fatalf("import %s: %q, %d, %v", raw, text, offset, err)
		}
		if ValidOffset("LRC", input, offset) || !ValidOffset("LRC", text, offset) {
			t.Fatal("embedded offsets must not compete with the stored offset")
		}
	}
	if ValidOffset("PLAIN", "text", 1) {
		t.Fatal("plain text must not be shifted")
	}
}
