package lyrics

import (
	"fmt"
	"regexp"
	"strings"
	"unicode/utf16"

	"golang.org/x/text/unicode/norm"
)

const MaxTranslationLength = 500_000

var (
	translationNoiseTagPattern = regexp.MustCompile(
		`(?i)^\s*\[(?:kana|by|ti|ar|al|id|hash|sign|qq|total|language|tool|re|ve):[^\[\]\r\n]*\]\s*$`,
	)
	translationOffsetTagPattern = regexp.MustCompile(
		`(?i)^\s*\[offset:\s*([+-]?\d+)\s*\]\s*$`,
	)
	translationPlaceholderPattern = regexp.MustCompile(`^/+$`)
)

// NormalizeTranslation normalizes line endings, applies Unicode NFC, and trims
// surrounding whitespace. Empty or whitespace-only values collapse to "".
func NormalizeTranslation(value string) string {
	value = strings.ReplaceAll(value, "\r\n", "\n")
	value = strings.ReplaceAll(value, "\r", "\n")
	return strings.TrimSpace(norm.NFC.String(value))
}

// ValidateTranslation validates an optional translation document.
func ValidateTranslation(translation *string) error {
	if translation == nil {
		return nil
	}
	if strings.ContainsRune(*translation, '\x00') {
		return fmt.Errorf("lyrics translation contains an invalid character")
	}
	cleaned := NormalizeTranslation(*translation)
	if cleaned == "" {
		return fmt.Errorf("lyrics translation must not be empty when set")
	}
	if len(utf16.Encode([]rune(cleaned))) > MaxTranslationLength {
		return fmt.Errorf("lyrics translation exceeds %d characters", MaxTranslationLength)
	}
	return nil
}

// CleanScrapedTranslation removes provider noise tags (such as [kana:...]),
// empty timed lines, and QQ/NetEase "//" untranslated placeholders. Returns ""
// if no meaningful translated text remains or if the translation duplicates
// the primary lyrics text verbatim.
func CleanScrapedTranslation(primary, rawTranslation string) string {
	normalized := NormalizeTranslation(rawTranslation)
	if normalized == "" {
		return ""
	}
	lines := strings.Split(normalized, "\n")
	kept := make([]string, 0, len(lines))
	meaningfulBodies := make([]string, 0, len(lines))
	var offsetLine string

	for _, rawLine := range lines {
		trimmed := strings.TrimSpace(rawLine)
		if trimmed == "" {
			continue
		}
		if translationOffsetTagPattern.MatchString(trimmed) {
			if offsetLine == "" {
				offsetLine = trimmed
			}
			continue
		}
		if translationNoiseTagPattern.MatchString(trimmed) {
			continue
		}
		if prefix := lineTimestampPrefixPattern.FindStringIndex(trimmed); prefix != nil {
			timestamps := strings.TrimSpace(trimmed[:prefix[1]])
			body := strings.TrimSpace(trimmed[prefix[1]:])
			if body == "" || translationPlaceholderPattern.MatchString(body) {
				continue
			}
			kept = append(kept, timestamps+body)
			meaningfulBodies = append(meaningfulBodies, body)
			continue
		}
		if metadataOnlyLinePattern.MatchString(trimmed) {
			continue
		}
		if translationPlaceholderPattern.MatchString(trimmed) {
			continue
		}
		kept = append(kept, trimmed)
		meaningfulBodies = append(meaningfulBodies, trimmed)
	}
	if len(meaningfulBodies) == 0 {
		return ""
	}
	if primary != "" && sameLyricBodyText(primary, meaningfulBodies) {
		return ""
	}
	if offsetLine != "" {
		kept = append([]string{offsetLine}, kept...)
	}
	return strings.Join(kept, "\n")
}

func sameLyricBodyText(primary string, translationBodies []string) bool {
	primaryBodies := extractPlainBodies(primary)
	if len(primaryBodies) == 0 || len(primaryBodies) != len(translationBodies) {
		return false
	}
	for index := range primaryBodies {
		if normalizeForComparison(primaryBodies[index]) != normalizeForComparison(translationBodies[index]) {
			return false
		}
	}
	return true
}

func extractPlainBodies(content string) []string {
	normalized := NormalizeTranslation(content)
	if normalized == "" {
		return nil
	}
	result := make([]string, 0)
	for _, rawLine := range strings.Split(normalized, "\n") {
		trimmed := strings.TrimSpace(rawLine)
		if trimmed == "" || metadataOnlyLinePattern.MatchString(trimmed) {
			continue
		}
		body := trimmed
		if prefix := lineTimestampPrefixPattern.FindStringIndex(trimmed); prefix != nil {
			body = trimmed[prefix[1]:]
		}
		body = strings.TrimSpace(wordTimestampPattern.ReplaceAllString(body, ""))
		if body == "" || translationPlaceholderPattern.MatchString(body) {
			continue
		}
		result = append(result, body)
	}
	return result
}

func normalizeForComparison(value string) string {
	return strings.ToLower(strings.Join(strings.Fields(norm.NFKC.String(value)), " "))
}
