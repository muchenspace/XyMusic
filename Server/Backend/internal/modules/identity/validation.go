package identity

import (
	"regexp"
	"strings"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identifiers"
	"xymusic/server/internal/shared/identitycontract"
	"xymusic/server/internal/shared/textlength"
)

var (
	registrationusernamePattern = regexp.MustCompile(`^[A-Za-z0-9_]{3,32}$`)
	installationIDPattern       = regexp.MustCompile(`(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`)
	bearerTokenPattern          = regexp.MustCompile(`(?i)^Bearer\s+(.+)$`)
)

func IsDevicePlatform(value identitycontract.DevicePlatform) bool {
	switch value {
	case identitycontract.DevicePlatformAndroid, identitycontract.DevicePlatformWindows, identitycontract.DevicePlatformWeb:
		return true
	default:
		return false
	}
}

func BearerToken(authorization string) (string, error) {
	match := bearerTokenPattern.FindStringSubmatch(authorization)
	if len(match) != 2 || match[1] == "" {
		return "", apperror.Unauthorized(
			apperror.CodeAuthenticationRequired,
			"Authentication is required",
		)
	}
	return match[1], nil
}

func ValidateRegistration(username, password string) error {
	if !registrationusernamePattern.MatchString(username) {
		return apperror.Validation("username must match ^[A-Za-z0-9_]{3,32}$")
	}
	return validatePassword(password, 8)
}

func ValidateLogin(input identitycontract.LoginInput) error {
	usernameLength := textlength.UTF16(input.Username)
	if usernameLength < 3 || usernameLength > 32 {
		return apperror.Validation("username must contain 3 to 32 characters")
	}
	if err := validatePassword(input.Password, 1); err != nil {
		return err
	}
	return validateDevice(input.Device)
}

func validatePassword(password string, minimum int) error {
	length := textlength.UTF16(password)
	if length < minimum || length > 128 {
		if minimum == 8 {
			return apperror.Validation("password must contain 8 to 128 characters")
		}
		return apperror.Validation("password must contain 1 to 128 characters")
	}
	return nil
}

func validateDevice(device identitycontract.DeviceInfoInput) error {
	if !installationIDPattern.MatchString(device.InstallationID) {
		return apperror.Validation("device.installationId must be a UUID")
	}
	if !IsDevicePlatform(device.Platform) {
		return apperror.Validation("device.platform must be ANDROID, WINDOWS or WEB")
	}
	nameLength := textlength.UTF16(TrimSpace(device.Name))
	if nameLength < 1 || nameLength > 100 {
		return apperror.Validation("device.name is invalid")
	}
	appVersionLength := textlength.UTF16(TrimSpace(device.AppVersion))
	if appVersionLength < 1 || appVersionLength > 40 {
		return apperror.Validation("device.appVersion is invalid")
	}
	return nil
}

func ValidateRefreshInput(refreshToken, idempotencyKey string) error {
	length := textlength.UTF16(refreshToken)
	if length < 32 || length > 4096 {
		return apperror.Validation("refreshToken is invalid")
	}
	if !identifiers.IsIdempotencyKey(idempotencyKey) {
		return apperror.Validation("Idempotency-Key is invalid")
	}
	return nil
}

func requireActiveUser(status identitycontract.UserStatus) error {
	if status == identitycontract.UserStatusSuspended {
		return apperror.AccountState(
			apperror.CodeAccountSuspended,
			"Account is suspended",
		)
	}
	if status != identitycontract.UserStatusActive {
		return sessionRevoked("Account is unavailable")
	}
	return nil
}

func duplicateUsernameError() error {
	return apperror.Conflict(
		apperror.CodeDuplicateUsername,
		"Username is already registered",
		nil,
	)
}

func sessionRevoked(detail string) error {
	return apperror.Unauthorized(apperror.CodeSessionRevoked, detail)
}

func TrimSpace(value string) string {
	return strings.TrimSpace(value)
}
