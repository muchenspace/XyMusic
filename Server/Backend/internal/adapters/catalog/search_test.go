package catalogadapter

import "testing"

func TestSearchArguments(t *testing.T) {
	for _, tc := range []struct {
		query, pattern string
		trigram        bool
	}{
		{`a%_\`, `%a\%\_\\%`, true}, {"a", "%a%", false}, {"音乐", "%音乐%", false}, {"🎵a", "%🎵a%", true},
	} {
		args := []any{"owner"}
		text, pattern := searchArguments(&args, tc.query)
		if (text != 0) != tc.trigram || (text != 0 && (text != 2 || args[text-1] != tc.query)) || pattern != len(args) || args[pattern-1] != tc.pattern {
			t.Fatalf("query %q: placeholders %d, %d, args %q", tc.query, text, pattern, args)
		}
	}
}
