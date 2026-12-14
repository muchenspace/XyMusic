package lyrics

import (
	"fmt"
	"regexp"
	"strings"
	"unicode/utf16"

	"golang.org/x/text/unicode/norm"
)

const (
	MaxTranslationLength  = 500_000
	MaxRomanizationLength = 500_000
)

var (
	translationNoiseTagPattern = regexp.MustCompile(
		`(?i)^\s*\[(?:kana|by|ti|ar|al|id|hash|sign|qq|total|language|tool|re|ve):[^\[\]\r\n]*\]\s*$`,
	)
	translationOffsetTagPattern = regexp.MustCompile(
		`(?i)^\s*\[offset:\s*([+-]?\d+)\s*\]\s*$`,
	)
	translationPlaceholderPattern = regexp.MustCompile(`^/+$`)
	romanizationNoticePattern     = regexp.MustCompile(`(?i)^以下音译标注由.*生产$`)
)

// NormalizeTranslation normalizes line endings, applies Unicode NFC, and trims
// surrounding whitespace. Empty or whitespace-only values collapse to "".
func NormalizeTranslation(value string) string {
	return normalizeSecondaryTrack(value)
}

// NormalizeRomanization normalizes line endings, applies Unicode NFC, and trims
// surrounding whitespace. Empty or whitespace-only values collapse to "".
func NormalizeRomanization(value string) string {
	return normalizeSecondaryTrack(value)
}

func normalizeSecondaryTrack(value string) string {
	value = strings.ReplaceAll(value, "\r\n", "\n")
	value = strings.ReplaceAll(value, "\r", "\n")
	return strings.TrimSpace(norm.NFC.String(value))
}

// ValidateTranslation validates an optional translation document.
func ValidateTranslation(translation *string) error {
	return validateSecondaryTrack(translation, "translation", MaxTranslationLength)
}

// ValidateRomanization validates an optional romanization/transliteration document.
func ValidateRomanization(romanization *string) error {
	return validateSecondaryTrack(romanization, "romanization", MaxRomanizationLength)
}

func validateSecondaryTrack(track *string, field string, maximum int) error {
	if track == nil {
		return nil
	}
	if strings.ContainsRune(*track, '\x00') {
		return fmt.Errorf("lyrics %s contains an invalid character", field)
	}
	cleaned := normalizeSecondaryTrack(*track)
	if cleaned == "" {
		return fmt.Errorf("lyrics %s must not be empty when set", field)
	}
	if len(utf16.Encode([]rune(cleaned))) > maximum {
		return fmt.Errorf("lyrics %s exceeds %d characters", field, maximum)
	}
	return nil
}

// CleanScrapedTranslation removes provider noise tags (such as [kana:...]),
// empty timed lines, and QQ/NetEase "//" untranslated placeholders. Returns ""
// if no meaningful translated text remains or if the translation duplicates
// the primary lyrics text verbatim.
func CleanScrapedTranslation(primary, rawTranslation string) string {
	return cleanScrapedSecondaryTrack(primary, rawTranslation, nil)
}

// CleanScrapedRomanization removes provider noise tags, AI attribution notice
// lines (such as QQ Music's AI disclaimer), empty timed lines, and "//"
// placeholders. Returns "" if no meaningful romanized text remains or if it
// duplicates the primary lyrics text verbatim.
func CleanScrapedRomanization(primary, rawRomanization string) string {
	return cleanScrapedSecondaryTrack(primary, rawRomanization, romanizationNoticePattern)
}

func cleanScrapedSecondaryTrack(primary, raw string, extraNoiseBody *regexp.Regexp) string {
	normalized := normalizeSecondaryTrack(raw)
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
			if body == "" || translationPlaceholderPattern.MatchString(body) ||
				(extraNoiseBody != nil && extraNoiseBody.MatchString(body)) {
				continue
			}
			kept = append(kept, timestamps+body)
			meaningfulBodies = append(meaningfulBodies, body)
			continue
		}
		if metadataOnlyLinePattern.MatchString(trimmed) {
			continue
		}
		if translationPlaceholderPattern.MatchString(trimmed) ||
			(extraNoiseBody != nil && extraNoiseBody.MatchString(trimmed)) {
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
