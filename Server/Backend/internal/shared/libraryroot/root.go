package libraryroot

import (
	"errors"
	"regexp"
	"strings"
	"unicode/utf8"

	"golang.org/x/text/unicode/norm"

	"xymusic/server/internal/shared/apperror"
)

type Mode string

const (
	ReadOnly  Mode = "READ_ONLY"
	ReadWrite Mode = "READ_WRITE"
)

type Status string

const (
	StatusUnknown  Status = "UNKNOWN"
	StatusReady    Status = "READY"
	StatusScanning Status = "SCANNING"
	StatusError    Status = "ERROR"
	StatusDisabled Status = "DISABLED"
)

type Spec struct {
	Name                string
	Path                string
	NormalizedPath      string
	Mode                Mode
	Enabled             bool
	ScanOnStartup       bool
	ScanIntervalMinutes *int
	IncludePatterns     []string
	ExcludePatterns     []string
	Status              Status
}

type Location struct {
	Path string
	Key  string
	Name string
}

type Probe interface {
	Resolve(root, candidate string) (Location, error)
	IsDirectory(path string) (bool, error)
	Readable(path string) error
	Writable(path string) error
}

func Validate(rootDirectory string, probe Probe, input Spec) (Spec, error) {
	input.Name = strings.TrimSpace(input.Name)
	if input.Name == "" || utf8.RuneCountInString(input.Name) > 120 {
		return Spec{}, apperror.Validation("Music source name is invalid")
	}
	if input.Mode != ReadOnly && input.Mode != ReadWrite {
		return Spec{}, apperror.Validation("Music source mode is invalid")
	}
	if input.ScanIntervalMinutes != nil && (*input.ScanIntervalMinutes < 5 || *input.ScanIntervalMinutes > 10080) {
		return Spec{}, apperror.Validation("Scan interval must be 5 to 10080 minutes")
	}
	path := strings.TrimSpace(input.Path)
	if path == "" || utf8.RuneCountInString(path) > 4000 {
		return Spec{}, apperror.Validation("Music source path is invalid")
	}
	resolved, err := probe.Resolve(rootDirectory, path)
	if err != nil {
		return Spec{}, apperror.New(apperror.CodeValidationError, "Music source path is invalid", apperror.WithCause(err))
	}
	path = resolved.Path
	isDir, err := probe.IsDirectory(path)
	if err != nil || !isDir {
		return Spec{}, apperror.New(apperror.CodeValidationError, "Music source path is not a directory", apperror.WithCause(err))
	}
	if err := probe.Readable(path); err != nil {
		return Spec{}, apperror.New(apperror.CodeValidationError, "Music source path is not readable", apperror.WithCause(err))
	}
	if input.Mode == ReadWrite {
		if err := probe.Writable(path); err != nil {
			return Spec{}, apperror.New(apperror.CodeValidationError, "Music source path is not readable and writable", apperror.WithCause(err))
		}
	}
	input.IncludePatterns, err = validatePatterns(input.IncludePatterns)
	if err != nil {
		return Spec{}, err
	}
	input.ExcludePatterns, err = validatePatterns(input.ExcludePatterns)
	if err != nil {
		return Spec{}, err
	}
	input.Path = path
	input.NormalizedPath = resolved.Key
	if input.Enabled {
		input.Status = StatusUnknown
	} else {
		input.Status = StatusDisabled
	}
	return input, nil
}

func validatePatterns(patterns []string) ([]string, error) {
	if patterns == nil {
		return nil, apperror.Validation("Music source patterns are required")
	}
	if len(patterns) > 100 {
		return nil, apperror.Validation("A music source cannot contain more than 100 patterns")
	}
	seen := make(map[string]struct{}, len(patterns))
	result := make([]string, 0, len(patterns))
	for _, pattern := range patterns {
		value := strings.TrimSpace(pattern)
		if _, err := CompileGlob(value); err != nil {
			return nil, apperror.Validation("Music source pattern is invalid")
		}
		if _, exists := seen[value]; exists {
			continue
		}
		seen[value] = struct{}{}
		result = append(result, value)
	}
	return result, nil
}

func CompileGlob(pattern string) (*regexp.Regexp, error) {
	value := strings.ReplaceAll(strings.TrimSpace(norm.NFKC.String(pattern)), "\\", "/")
	if value == "" || utf8.RuneCountInString(value) > 500 {
		return nil, errors.New("library source pattern is invalid")
	}
	var expression strings.Builder
	expression.WriteByte('^')
	runes := []rune(value)
	for index := 0; index < len(runes); index++ {
		character := runes[index]
		if character == '*' && index+1 < len(runes) && runes[index+1] == '*' {
			if index+2 < len(runes) && runes[index+2] == '/' {
				expression.WriteString("(?:.*/)?")
				index += 2
			} else {
				expression.WriteString(".*")
				index++
			}
		} else if character == '*' {
			expression.WriteString("[^/]*")
		} else if character == '?' {
			expression.WriteString("[^/]")
		} else {
			expression.WriteString(regexp.QuoteMeta(string(character)))
		}
	}
	expression.WriteByte('$')
	return regexp.Compile(expression.String())
}
