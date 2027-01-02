package metadata

import (
	"bytes"
	"encoding/json"
	"fmt"
	"math"
	"regexp"
	"slices"
	"strconv"
	"strings"
	"time"
	"unicode/utf16"

	"golang.org/x/text/unicode/norm"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/lyrics"
)

const (
	MaxTrackNumber          = 9_999
	MaxDiscNumber           = 999
	MaxLyricsLanguageLength = 35
)

var (
	LanguagePattern = regexp.MustCompile(`^(?:[a-z]{2,8}(?:-[a-z0-9]{2,8})*|und)$`)
	IsrcPattern     = regexp.MustCompile(`^[A-Z]{2}[A-Z0-9]{3}[0-9]{7}$`)
)

func NormalizeMetadataSnapshot(value any) (MetadataSnapshot, error) {
	input, err := objectValue(value, "Metadata snapshot")
	if err != nil {
		return MetadataSnapshot{}, err
	}
	allowed := editableFieldSet()
	allowed["hasArtwork"] = struct{}{}
	if err := rejectUnknownKeys(input, allowed); err != nil {
		return MetadataSnapshot{}, err
	}

	credits, err := normalizeCredits(input["credits"], true)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	primary := make([]string, 0, len(credits))
	for _, credit := range credits {
		if credit.Role == CreditPrimary {
			primary = append(primary, credit.Name)
		}
	}
	albumArtists, err := normalizeAlbumArtists(input["albumArtists"], primary, true)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	title, err := requiredText(input["title"], "title", 300)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	album, err := nullableText(input["album"], "album", 300, false)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	releaseDate, err := NormalizeReleaseDate(input["releaseDate"])
	if err != nil {
		return MetadataSnapshot{}, err
	}
	trackNumber, err := nullableInteger(input["trackNumber"], "trackNumber", 1, MaxTrackNumber)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	trackTotal, err := nullableInteger(input["trackTotal"], "trackTotal", 1, MaxTrackNumber)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	discNumber, err := nullableInteger(input["discNumber"], "discNumber", 1, MaxDiscNumber)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	discTotal, err := nullableInteger(input["discTotal"], "discTotal", 1, MaxDiscNumber)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	genres, err := normalizeStringArray(input["genres"], "genres", 100, 100)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	bpm, err := nullableNumber(input["bpm"], "bpm", 1, 999.99)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	isrc, err := normalizeISRC(input["isrc"])
	if err != nil {
		return MetadataSnapshot{}, err
	}
	comment, err := nullableText(input["comment"], "comment", 20_000, true)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	copyright, err := nullableText(input["copyright"], "copyright", 2_000, true)
	if err != nil {
		return MetadataSnapshot{}, err
	}
	lyrics, err := normalizeLyrics(input["lyrics"])
	if err != nil {
		return MetadataSnapshot{}, err
	}
	hasArtwork, ok := input["hasArtwork"].(bool)
	if !ok {
		return MetadataSnapshot{}, apperror.Validation("hasArtwork must be a boolean")
	}
	snapshot := MetadataSnapshot{
		Title: title, Credits: credits, AlbumArtists: albumArtists, Album: album,
		ReleaseDate: releaseDate, TrackNumber: trackNumber, TrackTotal: trackTotal,
		DiscNumber: discNumber, DiscTotal: discTotal, Genres: genres, BPM: bpm,
		ISRC: isrc, Comment: comment, Copyright: copyright, Lyrics: lyrics,
		HasArtwork: hasArtwork,
	}
	if err := validateNumberTotals(snapshot); err != nil {
		return MetadataSnapshot{}, err
	}
	return snapshot, nil
}

func NormalizeMetadataPatch(value any) (MetadataOverrides, error) {
	input, err := objectValue(value, "Metadata patch")
	if err != nil {
		return nil, err
	}
	if err := rejectUnknownKeys(input, editableFieldSet()); err != nil {
		return nil, err
	}
	patch := make(MetadataOverrides, len(input))
	for key, value := range input {
		switch EditableField(key) {
		case FieldTitle:
			patch[key], err = requiredText(value, key, 300)
		case FieldCredits:
			patch[key], err = normalizeCredits(value, false)
		case FieldAlbumArtists:
			patch[key], err = normalizeAlbumArtists(value, nil, false)
		case FieldAlbum:
			var normalized *string
			normalized, err = nullableText(value, key, 300, false)
			patch[key] = optionalValue(normalized)
		case FieldReleaseDate:
			var normalized *string
			normalized, err = NormalizeReleaseDate(value)
			patch[key] = optionalValue(normalized)
		case FieldTrackNumber, FieldTrackTotal:
			var normalized *int
			normalized, err = nullableInteger(value, key, 1, MaxTrackNumber)
			patch[key] = optionalValue(normalized)
		case FieldDiscNumber, FieldDiscTotal:
			var normalized *int
			normalized, err = nullableInteger(value, key, 1, MaxDiscNumber)
			patch[key] = optionalValue(normalized)
		case FieldGenres:
			patch[key], err = normalizeStringArray(value, key, 100, 100)
		case FieldBPM:
			var normalized *float64
			normalized, err = nullableNumber(value, key, 1, 999.99)
			patch[key] = optionalValue(normalized)
		case FieldISRC:
			var normalized *string
			normalized, err = normalizeISRC(value)
			patch[key] = optionalValue(normalized)
		case FieldComment:
			var normalized *string
			normalized, err = nullableText(value, key, 20_000, true)
			patch[key] = optionalValue(normalized)
		case FieldCopyright:
			var normalized *string
			normalized, err = nullableText(value, key, 2_000, true)
			patch[key] = optionalValue(normalized)
		case FieldLyrics:
			var normalized *MetadataLyrics
			normalized, err = normalizeLyrics(value)
			patch[key] = optionalValue(normalized)
		default:
			err = apperror.Validation("Unknown metadata field: " + key)
		}
		if err != nil {
			return nil, err
		}
	}
	return patch, nil
}

func NormalizeMetadataOverrides(value any) (MetadataOverrides, error) {
	return NormalizeMetadataPatch(value)
}

func ApplyMetadataOverrides(raw MetadataSnapshot, overrides MetadataOverrides) (MetadataSnapshot, error) {
	combined := snapshotObject(raw)
	for key, value := range overrides {
		combined[key] = value
	}
	combined["hasArtwork"] = raw.HasArtwork
	return NormalizeMetadataSnapshot(combined)
}

func UpdateMetadataOverrides(current MetadataOverrides, patchValue any) (MetadataOverrides, error) {
	patch, err := NormalizeMetadataPatch(patchValue)
	if err != nil {
		return nil, err
	}
	if len(patch) == 0 {
		return nil, apperror.Validation("At least one metadata field must be changed")
	}
	if len(current) == 0 {
		return patch, nil
	}
	for key, value := range current {
		if _, ok := patch[key]; !ok {
			patch[key] = value
		}
	}
	return NormalizeMetadataOverrides(patch)
}

func equalOptional[T comparable](left, right *T) bool {
	return left == right || (left != nil && right != nil && *left == *right)
}

// LyricsEqual compares optional text by content. Equal translations can come
// from different decoded documents and need not share the same pointers.
func LyricsEqual(left, right *MetadataLyrics) bool {
	return left == right || (left != nil && right != nil &&
		left.Content == right.Content && left.Language == right.Language && left.Format == right.Format &&
		left.Timing == right.Timing && left.OffsetTenths == right.OffsetTenths &&
		equalOptional(left.Translation, right.Translation) && equalOptional(left.Romanization, right.Romanization))
}

func MetadataChangedFields(previous, next MetadataSnapshot) []string {
	fields := make([]string, 0, len(EditableFields))
	for _, field := range EditableFields {
		if !sameField(previous, next, field) {
			fields = append(fields, string(field))
		}
	}
	return fields
}

func sameField(a, b MetadataSnapshot, field EditableField) bool {
	switch field {
	case FieldTitle:
		return a.Title == b.Title
	case FieldCredits:
		return slices.Equal(a.Credits, b.Credits)
	case FieldAlbumArtists:
		return slices.Equal(a.AlbumArtists, b.AlbumArtists)
	case FieldAlbum:
		return equalOptional(a.Album, b.Album)
	case FieldReleaseDate:
		return equalOptional(a.ReleaseDate, b.ReleaseDate)
	case FieldTrackNumber:
		return equalOptional(a.TrackNumber, b.TrackNumber)
	case FieldTrackTotal:
		return equalOptional(a.TrackTotal, b.TrackTotal)
	case FieldDiscNumber:
		return equalOptional(a.DiscNumber, b.DiscNumber)
	case FieldDiscTotal:
		return equalOptional(a.DiscTotal, b.DiscTotal)
	case FieldGenres:
		return slices.Equal(a.Genres, b.Genres)
	case FieldBPM:
		return equalOptional(a.BPM, b.BPM)
	case FieldISRC:
		return equalOptional(a.ISRC, b.ISRC)
	case FieldComment:
		return equalOptional(a.Comment, b.Comment)
	case FieldCopyright:
		return equalOptional(a.Copyright, b.Copyright)
	case FieldLyrics:
		return LyricsEqual(a.Lyrics, b.Lyrics)
	default:
		panic("unknown metadata field: " + field)
	}
}

func MetadataSnapshotsEqual(left, right MetadataSnapshot) bool {
	if left.HasArtwork != right.HasArtwork {
		return false
	}
	for _, field := range EditableFields {
		if !sameField(left, right, field) {
			return false
		}
	}
	return true
}

func MetadataOverridesForTarget(raw, target MetadataSnapshot) (MetadataOverrides, error) {
	targetObject := snapshotObject(target)
	overrides := make(MetadataOverrides)
	for _, field := range EditableFields {
		if !sameField(raw, target, field) {
			overrides[string(field)] = targetObject[string(field)]
		}
	}
	return NormalizeMetadataOverrides(overrides)
}

func DecodeSnapshot(raw json.RawMessage) (MetadataSnapshot, error) {
	value, err := decodeJSONValue(raw)
	if err != nil {
		return MetadataSnapshot{}, fmt.Errorf("decode metadata snapshot: %w", err)
	}
	return NormalizeMetadataSnapshot(value)
}

func DecodeOverrides(raw json.RawMessage) (MetadataOverrides, error) {
	value, err := decodeJSONValue(raw)
	if err != nil {
		return nil, fmt.Errorf("decode metadata overrides: %w", err)
	}
	return NormalizeMetadataOverrides(value)
}

func EncodeJSON(value any) (json.RawMessage, error) {
	encoded, err := json.Marshal(value)
	if err != nil {
		return nil, fmt.Errorf("encode metadata JSON: %w", err)
	}
	return encoded, nil
}

func objectValue(value any, label string) (map[string]any, error) {
	if raw, ok := value.(json.RawMessage); ok {
		decoded, err := decodeJSONValue(raw)
		if err != nil {
			return nil, apperror.Validation(label + " must be an object")
		}
		value = decoded
	}
	if raw, ok := value.([]byte); ok {
		decoded, err := decodeJSONValue(raw)
		if err != nil {
			return nil, apperror.Validation(label + " must be an object")
		}
		value = decoded
	}
	if typed, ok := value.(MetadataOverrides); ok {
		result := make(map[string]any, len(typed))
		for key, child := range typed {
			result[key] = child
		}
		return result, nil
	}
	input, ok := value.(map[string]any)
	if !ok || input == nil {
		return nil, apperror.Validation(label + " must be an object")
	}
	return input, nil
}

func decodeJSONValue(raw []byte) (any, error) {
	decoder := json.NewDecoder(bytes.NewReader(raw))
	decoder.UseNumber()
	var value any
	if err := decoder.Decode(&value); err != nil {
		return nil, err
	}
	if decoder.More() {
		return nil, fmt.Errorf("multiple JSON values")
	}
	return value, nil
}

// The normalizers accept typed values as well as JSON. Preserve the exact
// optional values without serializing a full lyric for every changed field.
func snapshotObject(s MetadataSnapshot) map[string]any {
	return map[string]any{
		"title": s.Title, "credits": s.Credits, "albumArtists": s.AlbumArtists, "album": s.Album,
		"releaseDate": s.ReleaseDate, "trackNumber": s.TrackNumber, "trackTotal": s.TrackTotal,
		"discNumber": s.DiscNumber, "discTotal": s.DiscTotal, "genres": s.Genres,
		"bpm": s.BPM, "isrc": s.ISRC, "comment": s.Comment, "copyright": s.Copyright,
		"lyrics": s.Lyrics, "hasArtwork": s.HasArtwork,
	}
}

func normalizeCredits(value any, addFallbackPrimary bool) ([]MetadataCredit, error) {
	items, ok := value.([]any)
	if !ok {
		if typed, typedOK := value.([]MetadataCredit); typedOK {
			items = make([]any, len(typed))
			for index := range typed {
				items[index] = map[string]any{"name": typed[index].Name, "role": string(typed[index].Role)}
			}
		} else {
			return nil, apperror.Validation("credits must be an array")
		}
	}
	if len(items) > 100 {
		return nil, apperror.Validation("credits cannot contain more than 100 entries")
	}
	seen := make(map[string]struct{}, len(items))
	credits := make([]MetadataCredit, 0, len(items)+1)
	for _, item := range items {
		credit, err := objectValue(item, "credit")
		if err != nil {
			return nil, err
		}
		if err := rejectUnknownKeys(credit, map[string]struct{}{"name": {}, "role": {}}); err != nil {
			return nil, err
		}
		name, err := requiredText(credit["name"], "credit.name", 200)
		if err != nil {
			return nil, err
		}
		role, ok := credit["role"].(string)
		if !ok || !ValidCreditRole(CreditRole(role)) {
			return nil, apperror.Validation("credit.role is invalid")
		}
		key := role + ":" + NormalizeLookup(name)
		if _, duplicate := seen[key]; duplicate {
			continue
		}
		seen[key] = struct{}{}
		credits = append(credits, MetadataCredit{Name: name, Role: CreditRole(role)})
	}
	hasPrimary := false
	for _, credit := range credits {
		if credit.Role == CreditPrimary {
			hasPrimary = true
			break
		}
	}
	if len(credits) == 0 || !hasPrimary {
		if !addFallbackPrimary {
			return nil, apperror.Validation("At least one PRIMARY artist credit is required")
		}
		credits = append([]MetadataCredit{{Name: "Unknown Artist", Role: CreditPrimary}}, credits...)
	}
	return credits, nil
}

func normalizeAlbumArtists(value any, fallback []string, allowFallback bool) ([]string, error) {
	if (value == nil) && allowFallback {
		return append([]string(nil), fallback...), nil
	}
	artists, err := normalizeStringArray(value, "albumArtists", 100, 200)
	if err != nil {
		return nil, err
	}
	if len(artists) > 0 {
		return artists, nil
	}
	if allowFallback && len(fallback) > 0 {
		return append([]string(nil), fallback...), nil
	}
	return nil, apperror.Validation("At least one album artist is required")
}

func normalizeLyrics(value any) (*MetadataLyrics, error) {
	if value == nil {
		return nil, nil
	}
	if typed, ok := value.(*MetadataLyrics); ok {
		if typed == nil {
			return nil, nil
		}
		value = *typed
	}
	if typed, ok := value.(MetadataLyrics); ok {
		value = map[string]any{
			"content": typed.Content, "format": typed.Format, "language": typed.Language,
			"timing": string(typed.Timing), "offsetTenths": typed.OffsetTenths,
			"translation": typed.Translation, "romanization": typed.Romanization,
		}
	}
	input, err := objectValue(value, "lyrics")
	if err != nil {
		return nil, err
	}
	if err := rejectUnknownKeys(input, map[string]struct{}{
		"content": {}, "format": {}, "language": {}, "timing": {}, "offsetTenths": {}, "translation": {}, "romanization": {},
	}); err != nil {
		return nil, err
	}
	content, err := requiredRawText(input["content"], "lyrics.content", 500_000)
	if err != nil {
		return nil, err
	}
	format, ok := input["format"].(string)
	if !ok || (format != "LRC" && format != "PLAIN") {
		return nil, apperror.Validation("lyrics.format is invalid")
	}
	language, err := requiredText(input["language"], "lyrics.language", MaxLyricsLanguageLength)
	if err != nil {
		return nil, err
	}
	language = strings.ToLower(language)
	if !LanguagePattern.MatchString(language) {
		return nil, apperror.Validation("lyrics.language must be a valid language tag")
	}
	timingValue, ok := input["timing"].(string)
	if !ok {
		return nil, apperror.Validation("lyrics.timing is required")
	}
	if !lyrics.ValidTiming(timingValue) {
		return nil, apperror.Validation("lyrics.timing is invalid")
	}
	offset, ok := ExactInteger(input["offsetTenths"])
	if !ok || !lyrics.ValidOffset(format, content, offset) {
		return nil, apperror.Validation("lyrics.offsetTenths is invalid")
	}
	timing := lyrics.Timing(timingValue)
	if err := lyrics.ValidateDocument(format, timing, content); err != nil {
		return nil, apperror.Validation("lyrics.timing does not match lyrics.content")
	}
	translation, err := normalizeOptionalMultiline(input["translation"], "lyrics.translation", lyrics.MaxTranslationLength)
	if err != nil {
		return nil, err
	}
	romanization, err := normalizeOptionalMultiline(input["romanization"], "lyrics.romanization", lyrics.MaxRomanizationLength)
	if err != nil {
		return nil, err
	}
	return &MetadataLyrics{
		Content:      content,
		Format:       format,
		Language:     language,
		Timing:       timing,
		OffsetTenths: offset,
		Translation:  translation,
		Romanization: romanization,
	}, nil
}

func normalizeOptionalMultiline(value any, field string, maximum int) (*string, error) {
	if pointer, ok := value.(*string); ok {
		if pointer == nil {
			return nil, nil
		}
		value = *pointer
	}
	if value == nil {
		return nil, nil
	}
	text, ok := value.(string)
	if !ok {
		return nil, apperror.Validation(field + " must be a string")
	}
	if strings.ContainsRune(text, '\x00') {
		return nil, apperror.Validation(field + " contains an invalid character")
	}
	cleaned := lyrics.NormalizeSecondaryTrack(text)
	if cleaned == "" {
		return nil, nil
	}
	if JavaScriptLength(cleaned) > maximum {
		return nil, apperror.Validation(field + " is invalid")
	}
	return &cleaned, nil
}

func NormalizeReleaseDate(value any) (*string, error) {
	if value == nil {
		return nil, nil
	}
	if pointer, ok := value.(*string); ok {
		if pointer == nil {
			return nil, nil
		}
		value = *pointer
	}
	candidate, ok := value.(string)
	if !ok {
		return nil, apperror.Validation("releaseDate must be a date string or null")
	}
	candidate = strings.TrimSpace(candidate)
	if candidate == "" {
		return nil, nil
	}
	if matched, _ := regexp.MatchString(`^[0-9]{4}$`, candidate); matched {
		return &candidate, nil
	}
	if matched, _ := regexp.MatchString(`^[0-9]{4}-[0-9]{2}$`, candidate); matched {
		month, _ := strconv.Atoi(candidate[5:7])
		if month >= 1 && month <= 12 {
			return &candidate, nil
		}
		return nil, apperror.Validation("releaseDate is invalid")
	}
	if matched, _ := regexp.MatchString(`^[0-9]{4}-[0-9]{2}-[0-9]{2}$`, candidate); !matched {
		return nil, apperror.Validation("releaseDate must use YYYY, YYYY-MM or YYYY-MM-DD")
	}
	parsed, err := time.Parse("2006-01-02", candidate)
	if err != nil || parsed.Format("2006-01-02") != candidate {
		return nil, apperror.Validation("releaseDate is invalid")
	}
	return &candidate, nil
}

func normalizeISRC(value any) (*string, error) {
	text, err := nullableText(value, "isrc", 14, false)
	if err != nil || text == nil {
		return text, err
	}
	normalized := strings.ToUpper(strings.ReplaceAll(*text, "-", ""))
	if !IsrcPattern.MatchString(normalized) {
		return nil, apperror.Validation("isrc must be a valid 12-character ISRC")
	}
	return &normalized, nil
}

func normalizeStringArray(value any, field string, maxItems, maxLength int) ([]string, error) {
	var items []any
	switch typed := value.(type) {
	case []any:
		items = typed
	case []string:
		items = make([]any, len(typed))
		for index := range typed {
			items[index] = typed[index]
		}
	default:
		return nil, apperror.Validation(field + " must be an array")
	}
	if len(items) > maxItems {
		return nil, apperror.Validation(field + " contains too many entries")
	}
	seen := make(map[string]struct{}, len(items))
	result := make([]string, 0, len(items))
	for _, item := range items {
		text, err := requiredText(item, field, maxLength)
		if err != nil {
			return nil, err
		}
		key := NormalizeLookup(text)
		if _, duplicate := seen[key]; duplicate {
			continue
		}
		seen[key] = struct{}{}
		result = append(result, text)
	}
	return result, nil
}

func requiredText(value any, field string, maximum int) (string, error) {
	if pointer, ok := value.(*string); ok {
		if pointer == nil {
			return "", apperror.Validation(field + " must be a string")
		}
		value = *pointer
	}
	text, ok := value.(string)
	if !ok {
		return "", apperror.Validation(field + " must be a string")
	}
	if strings.ContainsRune(text, '\x00') {
		return "", apperror.Validation(field + " contains an invalid character")
	}
	text = strings.Join(strings.Fields(norm.NFKC.String(text)), " ")
	if text == "" || JavaScriptLength(text) > maximum {
		return "", apperror.Validation(field + " is invalid")
	}
	return text, nil
}

func requiredRawText(value any, field string, maximum int) (string, error) {
	if pointer, ok := value.(*string); ok {
		if pointer == nil {
			return "", apperror.Validation(field + " must be a string")
		}
		value = *pointer
	}
	text, ok := value.(string)
	if !ok {
		return "", apperror.Validation(field + " must be a string")
	}
	if strings.ContainsRune(text, '\x00') {
		return "", apperror.Validation(field + " contains an invalid character")
	}
	text = strings.TrimSpace(NormalizeLineEndings(norm.NFC.String(text)))
	if text == "" || JavaScriptLength(text) > maximum {
		return "", apperror.Validation(field + " is invalid")
	}
	return text, nil
}

func NormalizeLineEndings(value string) string {
	value = strings.ReplaceAll(value, "\r\n", "\n")
	return strings.ReplaceAll(value, "\r", "\n")
}

func nullableText(value any, field string, maximum int, preserveWhitespace bool) (*string, error) {
	if pointer, ok := value.(*string); ok {
		if pointer == nil {
			return nil, nil
		}
		value = *pointer
	}
	if value == nil {
		return nil, nil
	}
	if text, ok := value.(string); ok && text == "" {
		return nil, nil
	}
	var (
		text string
		err  error
	)
	if preserveWhitespace {
		text, err = requiredRawText(value, field, maximum)
	} else {
		text, err = requiredText(value, field, maximum)
	}
	if err != nil {
		return nil, err
	}
	return &text, nil
}

func nullableInteger(value any, field string, minimum, maximum int) (*int, error) {
	if value == nil {
		return nil, nil
	}
	if pointer, ok := value.(*int); ok {
		if pointer == nil {
			return nil, nil
		}
		value = *pointer
	}
	number, ok := ExactInteger(value)
	if !ok || number < int64(minimum) || number > int64(maximum) {
		return nil, apperror.Validation(field + " is invalid")
	}
	converted := int(number)
	return &converted, nil
}

func nullableNumber(value any, field string, minimum, maximum float64) (*float64, error) {
	if value == nil {
		return nil, nil
	}
	if pointer, ok := value.(*float64); ok {
		if pointer == nil {
			return nil, nil
		}
		value = *pointer
	}
	number, ok := FloatingNumber(value)
	if !ok || math.IsNaN(number) || math.IsInf(number, 0) || number < minimum || number > maximum {
		return nil, apperror.Validation(field + " is invalid")
	}
	number = math.Round(number*100) / 100
	return &number, nil
}

func validateNumberTotals(snapshot MetadataSnapshot) error {
	if snapshot.TrackTotal != nil && snapshot.TrackNumber == nil {
		return apperror.Validation("trackTotal requires trackNumber")
	}
	if snapshot.TrackNumber != nil && snapshot.TrackTotal != nil && *snapshot.TrackNumber > *snapshot.TrackTotal {
		return apperror.Validation("trackNumber cannot exceed trackTotal")
	}
	if snapshot.DiscTotal != nil && snapshot.DiscNumber == nil {
		return apperror.Validation("discTotal requires discNumber")
	}
	if snapshot.DiscNumber != nil && snapshot.DiscTotal != nil && *snapshot.DiscNumber > *snapshot.DiscTotal {
		return apperror.Validation("discNumber cannot exceed discTotal")
	}
	return nil
}

func rejectUnknownKeys(input map[string]any, allowed map[string]struct{}) error {
	for key := range input {
		if _, valid := allowed[key]; !valid {
			return apperror.Validation("Unknown metadata field: " + key)
		}
	}
	return nil
}

func editableFieldSet() map[string]struct{} {
	result := make(map[string]struct{}, len(EditableFields))
	for _, field := range EditableFields {
		result[string(field)] = struct{}{}
	}
	return result
}

func ValidCreditRole(role CreditRole) bool {
	return role == CreditPrimary || role == CreditFeatured || role == CreditComposer ||
		role == CreditLyricist || role == CreditProducer
}

func ExactInteger(value any) (int64, bool) {
	switch number := value.(type) {
	case int:
		return int64(number), true
	case int64:
		return number, true
	case float64:
		if math.Trunc(number) != number || math.Abs(number) > float64(1<<53-1) {
			return 0, false
		}
		return int64(number), true
	case json.Number:
		parsed, err := strconv.ParseInt(string(number), 10, 64)
		return parsed, err == nil
	default:
		return 0, false
	}
}

func FloatingNumber(value any) (float64, bool) {
	switch number := value.(type) {
	case int:
		return float64(number), true
	case int64:
		return float64(number), true
	case float64:
		return number, true
	case json.Number:
		parsed, err := strconv.ParseFloat(string(number), 64)
		return parsed, err == nil
	default:
		return 0, false
	}
}

func StableEqual(left, right any) bool {
	leftJSON, leftErr := json.Marshal(left)
	rightJSON, rightErr := json.Marshal(right)
	return leftErr == nil && rightErr == nil && bytes.Equal(leftJSON, rightJSON)
}

func NormalizeLookup(value string) string {
	return strings.ToLower(strings.Join(strings.Fields(norm.NFKC.String(value)), " "))
}

func JavaScriptLength(value string) int {
	return len(utf16.Encode([]rune(value)))
}

func SortedOverrideFields(overrides MetadataOverrides) []string {
	fields := make([]string, 0, len(overrides))
	for _, field := range EditableFields {
		if _, present := overrides[string(field)]; present {
			fields = append(fields, string(field))
		}
	}
	return fields
}

func optionalValue[T any](value *T) any {
	if value == nil {
		return nil
	}
	return *value
}
