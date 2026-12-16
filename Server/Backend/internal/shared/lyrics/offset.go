package lyrics

import (
	"math/big"
	"regexp"
	"strconv"
	"strings"
)

var offsetTag = regexp.MustCompile(`(?i)\[offset:[ \t]*([+-]?\d+)[ \t]*\]`)

// Only external LRC documents use milliseconds. Round ties away from zero.
func parseOffsetTenths(milliseconds string) (int64, error) {
	value, ok := new(big.Int).SetString(milliseconds, 10)
	if !ok {
		return 0, strconv.ErrSyntax
	}
	value.Add(value, big.NewInt(int64(value.Sign())*50))
	value.Quo(value, big.NewInt(100))
	if !value.IsInt64() {
		return 0, strconv.ErrRange
	}
	return value.Int64(), nil
}

// SplitOffset extracts the first offset, including tags sharing a metadata
// line, and leaves timestamped lyrics and unrelated metadata intact.
func SplitOffset(format, content string) (string, int64, error) {
	if format != "LRC" {
		return content, 0, nil
	}
	body, raw := stripOffsetTags(content)
	if raw == "" {
		return content, 0, nil
	}
	offset, err := parseOffsetTenths(raw)
	return body, offset, err
}

func stripOffsetTags(content string) (string, string) {
	if !offsetTag.MatchString(content) {
		return content, ""
	}
	content = strings.TrimPrefix(content, "\uFEFF")
	content = strings.ReplaceAll(strings.ReplaceAll(content, "\r\n", "\n"), "\r", "\n")
	lines := strings.Split(content, "\n")
	kept := lines[:0]
	var first string
	for _, line := range lines {
		if match := offsetTag.FindStringSubmatch(line); match != nil && metadataOnlyLinePattern.MatchString(line) {
			if first == "" {
				first = match[1]
			}
			line = offsetTag.ReplaceAllString(line, "")
			if strings.TrimSpace(line) == "" {
				continue
			}
		}
		kept = append(kept, line)
	}
	return strings.Join(kept, "\n"), first
}

func ValidOffset(format, content string, tenths int64) bool {
	if format == "PLAIN" {
		return tenths == 0
	}
	_, raw := stripOffsetTags(content)
	return raw == ""
}

func ExportLRC(content string, tenths int64) string {
	if tenths == 0 {
		return content
	}
	return "[offset:" + strconv.FormatInt(tenths, 10) + "00]\n" + content
}
