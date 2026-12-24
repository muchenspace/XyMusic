package adminmetadata

import (
	"math"
	"regexp"

	sharedlyrics "xymusic/server/internal/shared/lyrics"
	metatags "xymusic/server/internal/shared/metadata"
)

// FilterMetadataPatch validates field types, lengths and date formats before normalization.
func FilterMetadataPatch(input map[string]any) (map[string]any, error) {
	patch := make(map[string]any)
	for _, field := range metatags.EditableFields {
		name := string(field)
		value, present := input[name]
		if !present {
			continue
		}
		switch field {
		case metatags.FieldTitle:
			text, ok := inputString(value, 1, 300, nil)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = text
		case metatags.FieldCredits:
			credits, err := inputCredits(value)
			if err != nil {
				return nil, err
			}
			patch[name] = credits
		case metatags.FieldAlbumArtists:
			values, err := inputStringArray(value, 1, 100, 1, 200)
			if err != nil {
				return nil, err
			}
			patch[name] = values
		case metatags.FieldAlbum:
			if value == nil {
				patch[name] = nil
				continue
			}
			text, ok := inputString(value, 1, 300, nil)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = text
		case metatags.FieldReleaseDate:
			if value == nil {
				patch[name] = nil
				continue
			}
			text, ok := inputString(value, 1, 10, releaseDateRoutePattern)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = text
		case metatags.FieldTrackNumber, metatags.FieldTrackTotal:
			if value == nil {
				patch[name] = nil
				continue
			}
			number, ok := InputInteger(value, 1, 9_999)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = number
		case metatags.FieldDiscNumber, metatags.FieldDiscTotal:
			if value == nil {
				patch[name] = nil
				continue
			}
			number, ok := InputInteger(value, 1, 999)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = number
		case metatags.FieldGenres:
			values, err := inputStringArray(value, 0, 100, 1, 100)
			if err != nil {
				return nil, err
			}
			patch[name] = values
		case metatags.FieldBPM:
			if value == nil {
				patch[name] = nil
				continue
			}
			number, ok := inputNumber(value, 1, 999.99)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = number
		case metatags.FieldISRC:
			if value == nil {
				patch[name] = nil
				continue
			}
			text, ok := inputString(value, 12, 12, isrcRoutePattern)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = text
		case metatags.FieldComment:
			if value == nil {
				patch[name] = nil
				continue
			}
			text, ok := inputString(value, 1, 20_000, nil)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = text
		case metatags.FieldCopyright:
			if value == nil {
				patch[name] = nil
				continue
			}
			text, ok := inputString(value, 1, 2_000, nil)
			if !ok {
				return nil, InvalidContract()
			}
			patch[name] = text
		case metatags.FieldLyrics:
			if value == nil {
				patch[name] = nil
				continue
			}
			lyrics, err := inputLyrics(value)
			if err != nil {
				return nil, err
			}
			patch[name] = lyrics
		}
	}
	return patch, nil
}

func inputCredits(value any) ([]any, error) {
	items, ok := value.([]any)
	if !ok || len(items) < 1 || len(items) > 100 {
		return nil, InvalidContract()
	}
	result := make([]any, 0, len(items))
	for _, value := range items {
		item, ok := value.(map[string]any)
		if !ok {
			return nil, InvalidContract()
		}
		name, err := RequiredString(item, "name", 1, 200, nil)
		if err != nil {
			return nil, err
		}
		role, err := RequiredString(item, "role", 1, 20, nil)
		if err != nil || !metatags.ValidCreditRole(metatags.CreditRole(role)) {
			return nil, InvalidContract()
		}
		result = append(result, map[string]any{"name": name, "role": role})
	}
	return result, nil
}

func inputLyrics(value any) (map[string]any, error) {
	item, ok := value.(map[string]any)
	if !ok {
		return nil, InvalidContract()
	}
	content, err := RequiredString(item, "content", 1, 500_000, nil)
	if err != nil {
		return nil, err
	}
	format, err := RequiredString(item, "format", 1, 10, nil)
	if err != nil || (format != "LRC" && format != "PLAIN") {
		return nil, InvalidContract()
	}
	language, err := RequiredString(item, "language", 1, 35, languageRoutePattern)
	if err != nil {
		return nil, err
	}
	rawTiming, exists := item["timing"]
	if !exists {
		return nil, InvalidContract()
	}
	timing, ok := rawTiming.(string)
	if !ok {
		return nil, InvalidContract()
	}
	if !sharedlyrics.ValidTiming(timing) {
		return nil, InvalidContract()
	}
	if err := sharedlyrics.ValidateDocument(format, sharedlyrics.Timing(timing), content); err != nil {
		return nil, InvalidContract()
	}
	offset, ok := metatags.ExactInteger(item["offsetTenths"])
	if !ok || !sharedlyrics.ValidOffset(format, content, offset) {
		return nil, InvalidContract()
	}
	result := map[string]any{"content": content, "format": format, "language": language, "timing": timing, "offsetTenths": offset}
	if rawTranslation, hasTranslation := item["translation"]; hasTranslation && rawTranslation != nil {
		translation, ok := inputString(rawTranslation, 0, sharedlyrics.MaxTranslationLength, nil)
		if !ok {
			return nil, InvalidContract()
		}
		if cleaned := sharedlyrics.NormalizeTranslation(translation); cleaned != "" {
			result["translation"] = cleaned
		}
	}
	if rawRomanization, hasRomanization := item["romanization"]; hasRomanization && rawRomanization != nil {
		romanization, ok := inputString(rawRomanization, 0, sharedlyrics.MaxRomanizationLength, nil)
		if !ok {
			return nil, InvalidContract()
		}
		if cleaned := sharedlyrics.NormalizeRomanization(romanization); cleaned != "" {
			result["romanization"] = cleaned
		}
	}
	return result, nil
}

func inputStringArray(value any, minItems, maxItems, minLength, maxLength int) ([]any, error) {
	items, ok := value.([]any)
	if !ok || len(items) < minItems || len(items) > maxItems {
		return nil, InvalidContract()
	}
	result := make([]any, 0, len(items))
	for _, item := range items {
		text, ok := inputString(item, minLength, maxLength, nil)
		if !ok {
			return nil, InvalidContract()
		}
		result = append(result, text)
	}
	return result, nil
}

func inputNumber(value any, minimum, maximum float64) (float64, bool) {
	number, ok := metatags.FloatingNumber(value)
	if !ok || math.IsNaN(number) || math.IsInf(number, 0) || number < minimum || number > maximum {
		return 0, false
	}
	return number, true
}

var (
	releaseDateRoutePattern = regexp.MustCompile(`^[0-9]{4}(?:-[0-9]{2}(?:-[0-9]{2})?)?$`)
	isrcRoutePattern        = regexp.MustCompile(`^[A-Za-z]{2}[A-Za-z0-9]{3}[0-9]{7}$`)
	languageRoutePattern    = regexp.MustCompile(`^(?:[A-Za-z]{2,8}(?:-[A-Za-z0-9]{2,8})*|und)$`)
)
