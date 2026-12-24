package metadata

import (
	"errors"
	"regexp"
	"strings"

	"xymusic/server/internal/shared/apperror"
)

type WritebackError struct {
	Code    string
	Message string
	Cause   error
}

func NewWritebackError(code, message string) *WritebackError {
	return &WritebackError{Code: code, Message: message}
}

func WrapWritebackError(code, message string, cause error) *WritebackError {
	return &WritebackError{Code: code, Message: message, Cause: cause}
}

func (failure *WritebackError) Error() string {
	if failure == nil {
		return "<nil>"
	}
	if failure.Message == "" {
		return failure.Code
	}
	return failure.Message
}

func (failure *WritebackError) Unwrap() error {
	if failure == nil {
		return nil
	}
	return failure.Cause
}

func WritebackErrorCode(err error) string {
	var writeback *WritebackError
	if errors.As(err, &writeback) && writeback.Code != "" {
		return TruncateASCII(writeback.Code, 100)
	}
	if application, ok := apperror.As(err); ok {
		return string(application.Code)
	}
	type coded interface{ ErrorCode() string }
	var value coded
	if errors.As(err, &value) && value.ErrorCode() != "" {
		return TruncateASCII(value.ErrorCode(), 100)
	}
	return "WRITEBACK_FAILED"
}

func SafeWritebackError(err error) string {
	if err == nil {
		return "Unknown metadata writeback failure"
	}
	message := strings.TrimSpace(LineBreakPattern.ReplaceAllString(err.Error(), " "))
	if message == "" {
		return "Unknown metadata writeback failure"
	}
	if len(message) > 4_000 {
		message = message[:4_000]
	}
	return message
}

func TruncateASCII(value string, maximum int) string {
	if len(value) <= maximum {
		return value
	}
	return value[:maximum]
}

var LineBreakPattern = regexp.MustCompile(`[\r\n]+`)
