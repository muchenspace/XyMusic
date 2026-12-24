package adminmetadata

import (
	"regexp"

	"xymusic/server/internal/shared/apperror"
	metatags "xymusic/server/internal/shared/metadata"
	"xymusic/server/internal/shared/textlength"
)

func RequiredString(
	object map[string]any,
	name string,
	minimum, maximum int,
	pattern *regexp.Regexp,
) (string, error) {
	value, exists := object[name]
	if !exists {
		return "", InvalidContract()
	}
	result, ok := inputString(value, minimum, maximum, pattern)
	if !ok {
		return "", InvalidContract()
	}
	return result, nil
}

func inputString(value any, minimum, maximum int, pattern *regexp.Regexp) (string, bool) {
	text, ok := value.(string)
	if !ok || inputStringLength(text) < minimum || inputStringLength(text) > maximum {
		return "", false
	}
	if pattern != nil && !pattern.MatchString(text) {
		return "", false
	}
	return text, true
}

func inputStringLength(value string) int {
	return textlength.UTF16(value)
}

func InputInteger(value any, minimum, maximum int) (int, bool) {
	number, ok := metatags.ExactInteger(value)
	if !ok || number < int64(minimum) || number > int64(maximum) {
		return 0, false
	}
	return int(number), true
}

func InvalidContract() error {
	return apperror.Validation("请求参数不符合接口要求")
}
