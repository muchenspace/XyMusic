package identity

import (
	"encoding/json"
	"strings"
	"testing"

	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identitycontract"
)

func TestNormalizeUsernameUsesLegacyNFKCCaseFold(t *testing.T) {
	t.Parallel()
	if actual := identitycontract.NormalizeUsername("  ＡLiＣe  "); actual != "alice" {
		t.Fatalf("identitycontract.NormalizeUsername() = %q, want alice", actual)
	}
}

func TestBearerToken(t *testing.T) {
	t.Parallel()
	tests := []struct {
		name   string
		header string
		want   string
		valid  bool
	}{
		{name: "standard", header: "Bearer abc.def", want: "abc.def", valid: true},
		{name: "case insensitive", header: "bEaReR\tsecret", want: "secret", valid: true},
		{name: "missing token", header: "Bearer ", valid: false},
		{name: "wrong scheme", header: "Basic secret", valid: false},
		{name: "leading whitespace", header: " Bearer secret", valid: false},
		{name: "missing header", header: "", valid: false},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			actual, err := BearerToken(test.header)
			if test.valid {
				if err != nil || actual != test.want {
					t.Fatalf("BearerToken(%q) = %q, %v; want %q", test.header, actual, err, test.want)
				}
				return
			}
			if !apperror.IsCode(err, apperror.CodeAuthenticationRequired) {
				t.Fatalf("BearerToken(%q) error = %v, want AUTHENTICATION_REQUIRED", test.header, err)
			}
		})
	}
}

func TestInputValidation(t *testing.T) {
	t.Parallel()
	validDevice := identitycontract.DeviceInfoInput{
		InstallationID: "550e8400-e29b-41d4-a716-446655440000",
		Name:           "Windows PC",
		Platform:       identitycontract.DevicePlatformWindows,
		AppVersion:     "1.2.3",
	}
	tests := []struct {
		name string
		err  error
	}{
		{name: "registration username", err: ValidateRegistration("two words", "password1")},
		{name: "registration password", err: ValidateRegistration("alice_1", "short")},
		{name: "login username", err: ValidateLogin(identitycontract.LoginInput{Username: "a", Password: "password1", Device: validDevice})},
		{name: "login empty password", err: ValidateLogin(identitycontract.LoginInput{Username: "alice", Device: validDevice})},
		{name: "device uuid", err: validateDevice(identitycontract.DeviceInfoInput{Name: "PC", Platform: identitycontract.DevicePlatformWindows, AppVersion: "1", InstallationID: "not-a-uuid"})},
		{name: "device platform", err: validateDevice(identitycontract.DeviceInfoInput{Name: "PC", Platform: "LINUX", AppVersion: "1", InstallationID: validDevice.InstallationID})},
		{name: "device trimmed name", err: validateDevice(identitycontract.DeviceInfoInput{Name: "   ", Platform: identitycontract.DevicePlatformWindows, AppVersion: "1", InstallationID: validDevice.InstallationID})},
		{name: "refresh token", err: ValidateRefreshInput("short", "valid-key")},
		{name: "idempotency key", err: ValidateRefreshInput(strings.Repeat("r", 64), "bad key")},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			if !apperror.IsCode(test.err, apperror.CodeValidationError) {
				t.Fatalf("error = %v, want VALIDATION_ERROR", test.err)
			}
		})
	}
	if err := ValidateLogin(identitycontract.LoginInput{Username: "alice", Password: "password1", Device: validDevice}); err != nil {
		t.Fatalf("valid login rejected: %v", err)
	}
	if err := ValidateRefreshInput(strings.Repeat("r", 64), "request-123"); err != nil {
		t.Fatalf("valid refresh rejected: %v", err)
	}
}

func TestAuthSessionDTOJSONCompatibility(t *testing.T) {
	t.Parallel()
	dto := identitycontract.AuthSessionDTO{
		User: identitycontract.CurrentUserDTO{
			ID:          "user-1",
			Username:    "alice",
			DisplayName: "Alice",
			Bio:         nil,
			Avatar:      nil,
			Role:        identitycontract.RoleUser,
			Status:      identitycontract.UserStatusActive,
			Version:     1,
			CreatedAt:   "2026-01-02T03:04:05.000Z",
			UpdatedAt:   "2026-01-02T03:04:05.000Z",
		},
		Session: identitycontract.SessionDTO{ID: "session-1", DeviceName: "PC", CreatedAt: "2026-01-02T03:04:05.000Z"},
		Tokens: identitycontract.TokensDTO{
			TokenType:             "Bearer",
			AccessToken:           "access",
			AccessTokenExpiresAt:  "2026-01-02T03:19:05.000Z",
			RefreshToken:          "refresh",
			RefreshTokenExpiresAt: "2026-02-01T03:04:05.000Z",
		},
	}
	encoded, err := json.Marshal(dto)
	if err != nil {
		t.Fatal(err)
	}
	var payload map[string]any
	if err := json.Unmarshal(encoded, &payload); err != nil {
		t.Fatal(err)
	}
	assertKeys(t, payload, "user", "session", "tokens")
	assertKeys(t, payload["user"].(map[string]any),
		"id", "username", "displayName", "bio", "avatar", "role", "status", "version", "createdAt", "updatedAt")
	assertKeys(t, payload["session"].(map[string]any), "id", "deviceName", "createdAt")
	assertKeys(t, payload["tokens"].(map[string]any),
		"tokenType", "accessToken", "accessTokenExpiresAt", "refreshToken", "refreshTokenExpiresAt")
	if payload["user"].(map[string]any)["bio"] != nil || payload["user"].(map[string]any)["avatar"] != nil {
		t.Fatal("bio and avatar must be explicit JSON null values")
	}
}

func assertKeys(t *testing.T, value map[string]any, expected ...string) {
	t.Helper()
	if len(value) != len(expected) {
		t.Fatalf("keys = %#v, want %#v", value, expected)
	}
	for _, key := range expected {
		if _, exists := value[key]; !exists {
			t.Fatalf("missing key %q in %#v", key, value)
		}
	}
}
