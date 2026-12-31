package identityadapter

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"

	"xymusic/server/internal/modules/identity"
	"xymusic/server/internal/shared/apperror"
	"xymusic/server/internal/shared/identitycontract"
)

func TestRegisterNormalizesAndCreatesProfileBackedUser(t *testing.T) {
	t.Parallel()
	store := &storeStub{}
	store.usernameExists = func(_ context.Context, normalized string) (bool, error) {
		if normalized != "alice_1" {
			t.Fatalf("normalized username = %q", normalized)
		}
		return false, nil
	}
	store.createUser = func(_ context.Context, input identity.CreateUserParams) (identity.User, error) {
		if input.Username != "Alice_1" || input.NormalizedUsername != "alice_1" || input.PasswordHash != "hashed:password1" {
			t.Fatalf("unexpected CreateUser input: %#v", input)
		}
		return identity.User{ID: "user-1", Username: input.Username, Status: identitycontract.UserStatusActive}, nil
	}
	service := newTestService(t, store)
	result, err := service.Register(context.Background(), identity.RegisterInput{Username: " Alice_1 ", Password: "password1"})
	if err != nil {
		t.Fatal(err)
	}
	if result != (identity.RegistrationDTO{UserID: "user-1", Username: "Alice_1", Status: identitycontract.UserStatusActive}) {
		t.Fatalf("Register() = %#v", result)
	}
}

func TestRegisterExplainsWhenSelfServiceRegistrationIsDisabled(t *testing.T) {
	t.Parallel()
	service, err := identity.NewService(3600, false, identity.ServiceDependencies{
		Clock:        fixedClock{value: time.Date(2026, time.July, 16, 8, 0, 0, 0, time.UTC)},
		IDGenerator:  func() string { return "generated-id" },
		Repository:   &storeStub{},
		AccessTokens: tokenStub{},
		Idempotency:  &idempotencyStub{},
		ArtworkURLs:  artworkSignerStub{},
		Passwords:    fakePasswords{},
		Secrets:      SecuritySecretHasher{},
		OpaqueToken:  func() (string, error) { return strings.Repeat("o", 64), nil },
	})
	if err != nil {
		t.Fatal(err)
	}
	_, err = service.Register(context.Background(), identity.RegisterInput{Username: "alice_1", Password: "password1"})
	applicationError, ok := apperror.As(err)
	if !ok || applicationError.Code != apperror.CodeForbidden {
		t.Fatalf("disabled registration error = %#v", err)
	}
	if applicationError.Detail != "当前服务器未开放用户注册，请联系管理员开启注册功能。" {
		t.Fatalf("disabled registration detail = %q", applicationError.Detail)
	}
}

func TestLoginCreatesCompatibleSessionResponse(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, time.July, 16, 8, 0, 0, 123_000_000, time.UTC)
	store := &storeStub{}
	user := identity.User{
		ID: "user-1", Username: "Alice", NormalizedUsername: "alice", PasswordHash: "hashed:password1",
		Role: identitycontract.RoleUser, Status: identitycontract.UserStatusActive, AuthVersion: 3, Version: 2,
		CreatedAt: now.Add(-time.Hour), UpdatedAt: now.Add(-time.Minute),
	}
	store.findUserByNormalizedUsername = func(_ context.Context, normalized string) (identity.User, error) {
		if normalized != "alice" {
			t.Fatalf("normalized username = %q", normalized)
		}
		return user, nil
	}
	store.createSession = func(_ context.Context, input identity.CreateSessionParams) (identity.AuthSession, error) {
		if input.Device.Name != "Desktop" || input.Device.AppVersion != "2.0" {
			t.Fatalf("device was not trimmed: %#v", input.Device)
		}
		if input.RefreshTokenHash != testHashSecret(strings.Repeat("t", 64)) {
			t.Fatalf("refresh token hash = %q", input.RefreshTokenHash)
		}
		if input.RefreshTokenFamilyID != "family-1" || !input.RefreshTokenExpiresAt.Equal(now.Add(time.Hour)) {
			t.Fatalf("unexpected refresh metadata: %#v", input)
		}
		return identity.AuthSession{ID: "session-1", UserID: user.ID, DeviceName: input.Device.Name, CreatedAt: now}, nil
	}
	store.findCurrentUser = func(_ context.Context, userID string) (identity.CurrentUserRecord, error) {
		return identity.CurrentUserRecord{User: user, DisplayName: "Alice", ProfileUpdatedAt: now}, nil
	}
	service := newTestServiceWith(t, store, testDependencies{
		clock:       fixedClock{value: now},
		idGenerator: func() string { return "family-1" },
		opaqueToken: func() (string, error) { return strings.Repeat("t", 64), nil },
	})
	result, err := service.Login(context.Background(), identitycontract.LoginInput{
		Username: "  ＡLICE ", Password: "password1",
		Device: identitycontract.DeviceInfoInput{
			InstallationID: "550e8400-e29b-41d4-a716-446655440000",
			Name:           " Desktop ", Platform: identitycontract.DevicePlatformWindows, AppVersion: " 2.0 ",
		},
	})
	if err != nil {
		t.Fatal(err)
	}
	if result.User.ID != user.ID || result.Session.ID != "session-1" || result.Tokens.TokenType != "Bearer" {
		t.Fatalf("Login() = %#v", result)
	}
	if result.Tokens.AccessToken != "access-token" || result.Tokens.RefreshToken != strings.Repeat("t", 64) {
		t.Fatalf("unexpected token DTO: %#v", result.Tokens)
	}
	if result.Tokens.RefreshTokenExpiresAt != "2026-07-16T09:00:00.123Z" {
		t.Fatalf("refresh expiry = %q", result.Tokens.RefreshTokenExpiresAt)
	}
}

func TestLoginUnknownUserUsesDummyHashAndReturnsGenericCredentialsError(t *testing.T) {
	t.Parallel()
	store := &storeStub{}
	store.findUserByNormalizedUsername = func(context.Context, string) (identity.User, error) {
		return identity.User{}, identity.ErrNotFound
	}
	service := newTestService(t, store)
	_, err := service.Login(context.Background(), identitycontract.LoginInput{
		Username: "alice", Password: "wrong-password",
		Device: identitycontract.DeviceInfoInput{
			InstallationID: "550e8400-e29b-41d4-a716-446655440000",
			Name:           "PC",
			Platform:       identitycontract.DevicePlatformWindows,
			AppVersion:     "1.0",
		},
	})
	if !apperror.IsCode(err, apperror.CodeInvalidCredentials) {
		t.Fatalf("Login() error = %v, want INVALID_CREDENTIALS", err)
	}
}

func TestRefreshTokenReuseRevokesFamilyAndSession(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, time.July, 16, 8, 0, 0, 0, time.UTC)
	usedAt := now.Add(-time.Minute)
	token := strings.Repeat("r", 64)
	record := identity.RefreshRecord{
		Token:   identity.RefreshToken{ID: "token-1", FamilyID: "family-1", UsedAt: &usedAt, ExpiresAt: now.Add(time.Hour)},
		Session: identity.AuthSession{ID: "session-1", UserID: "user-1"},
		User:    identity.User{ID: "user-1", Status: identitycontract.UserStatusActive},
	}
	store := &storeStub{}
	store.findRefreshRecord = func(_ context.Context, hash string) (identity.RefreshRecord, error) {
		if hash != testHashSecret(token) {
			t.Fatalf("token hash = %q", hash)
		}
		return record, nil
	}
	revoked := false
	store.revokeRefreshFamily = func(_ context.Context, familyID, sessionID string, revokedAt time.Time) error {
		revoked = true
		if familyID != "family-1" || sessionID != "session-1" || !revokedAt.Equal(now) {
			t.Fatalf("unexpected family revocation: %s %s %s", familyID, sessionID, revokedAt)
		}
		return nil
	}
	idempotency := &idempotencyStub{}
	service := newTestServiceWith(t, store, testDependencies{clock: fixedClock{value: now}, idempotency: idempotency})
	_, err := service.Refresh(context.Background(), token, "request-123")
	if !apperror.IsCode(err, apperror.CodeSessionRevoked) {
		t.Fatalf("Refresh() error = %v, want SESSION_REVOKED", err)
	}
	if !revoked {
		t.Fatal("refresh token family was not revoked")
	}
	if idempotency.input.ActorID != "user-1" || idempotency.input.Scope != "auth.refresh" || idempotency.input.Key != "request-123" {
		t.Fatalf("unexpected idempotency input: %#v", idempotency.input)
	}
	payload, ok := idempotency.input.Payload.(map[string]string)
	if !ok || payload["refreshTokenHash"] != testHashSecret(token) {
		t.Fatalf("unexpected idempotency payload: %#v", idempotency.input.Payload)
	}
	if len(idempotency.input.RequestHash) != 64 {
		t.Fatalf("request hash = %q", idempotency.input.RequestHash)
	}
}

func TestRefreshRotatesTokenAndReturnsNewSessionCredentials(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, time.July, 16, 8, 0, 0, 0, time.UTC)
	oldToken := strings.Repeat("r", 64)
	newToken := strings.Repeat("n", 64)
	user := identity.User{
		ID: "user-1", Username: "alice", Role: identitycontract.RoleUser, Status: identitycontract.UserStatusActive,
		AuthVersion: 2, Version: 1, CreatedAt: now.Add(-time.Hour), UpdatedAt: now,
	}
	session := identity.AuthSession{ID: "session-1", UserID: user.ID, DeviceName: "PC", CreatedAt: now.Add(-time.Minute)}
	record := identity.RefreshRecord{
		Token:   identity.RefreshToken{ID: "token-1", SessionID: session.ID, FamilyID: "family-1", ExpiresAt: now.Add(time.Hour)},
		Session: session,
		User:    user,
	}
	store := &storeStub{}
	store.findRefreshRecord = func(_ context.Context, _ string) (identity.RefreshRecord, error) { return record, nil }
	rotated := false
	store.rotateRefreshToken = func(_ context.Context, input identity.RotateRefreshTokenParams) error {
		rotated = true
		if input.TokenID != "token-1" || input.SessionID != "session-1" || input.FamilyID != "family-1" || input.ParentTokenID != "token-1" {
			t.Fatalf("unexpected rotation linkage: %#v", input)
		}
		if input.TokenHash != testHashSecret(newToken) || !input.ExpiresAt.Equal(now.Add(time.Hour)) || !input.ConsumedAt.Equal(now) {
			t.Fatalf("unexpected rotation token data: %#v", input)
		}
		return nil
	}
	store.findCurrentUser = func(_ context.Context, _ string) (identity.CurrentUserRecord, error) {
		return identity.CurrentUserRecord{User: user, DisplayName: "Alice", ProfileUpdatedAt: now}, nil
	}
	service := newTestServiceWith(t, store, testDependencies{
		clock:       fixedClock{value: now},
		opaqueToken: func() (string, error) { return newToken, nil },
	})
	result, err := service.Refresh(context.Background(), oldToken, "request-123")
	if err != nil {
		t.Fatal(err)
	}
	if !rotated {
		t.Fatal("refresh token was not rotated")
	}
	if result.Replayed || result.Session.Tokens.RefreshToken != newToken || result.Session.Session.ID != session.ID {
		t.Fatalf("Refresh() = %#v", result)
	}
}

func TestAdminRefreshIdempotencyReplaysAndRejectsChangedTokenPayload(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, time.July, 16, 8, 0, 0, 0, time.UTC)
	originalToken := strings.Repeat("r", 64)
	differentToken := strings.Repeat("d", 64)
	rotatedToken := strings.Repeat("n", 64)
	user := identity.User{
		ID: "admin-1", Username: "administrator", Role: identitycontract.RoleAdmin, Status: identitycontract.UserStatusActive,
		AuthVersion: 3, Version: 2, CreatedAt: now.Add(-time.Hour), UpdatedAt: now,
	}
	session := identity.AuthSession{ID: "session-1", UserID: user.ID, DeviceName: "Admin browser", CreatedAt: now.Add(-time.Minute)}
	recordFor := func(id string) identity.RefreshRecord {
		return identity.RefreshRecord{
			Token:   identity.RefreshToken{ID: id, SessionID: session.ID, FamilyID: "family-1", ExpiresAt: now.Add(time.Hour)},
			Session: session,
			User:    user,
		}
	}
	store := &storeStub{}
	store.findRefreshRecord = func(_ context.Context, hash string) (identity.RefreshRecord, error) {
		switch hash {
		case testHashSecret(originalToken):
			return recordFor("token-original"), nil
		case testHashSecret(differentToken):
			return recordFor("token-different"), nil
		default:
			return identity.RefreshRecord{}, identity.ErrNotFound
		}
	}
	rotations := 0
	store.rotateRefreshToken = func(_ context.Context, input identity.RotateRefreshTokenParams) error {
		rotations++
		if input.TokenID != "token-original" || input.TokenHash != testHashSecret(rotatedToken) {
			t.Fatalf("rotation=%+v", input)
		}
		return nil
	}
	store.findCurrentUser = func(_ context.Context, userID string) (identity.CurrentUserRecord, error) {
		if userID != user.ID {
			t.Fatalf("user id=%q", userID)
		}
		return identity.CurrentUserRecord{User: user, DisplayName: "Administrator", ProfileUpdatedAt: now}, nil
	}
	idempotency := newStrictRefreshIdempotencyStub()
	service := newTestServiceWith(t, store, testDependencies{
		clock:       fixedClock{value: now},
		idempotency: idempotency,
		opaqueToken: func() (string, error) { return rotatedToken, nil },
	})

	first, err := service.Refresh(context.Background(), originalToken, "admin-refresh-key")
	if err != nil {
		t.Fatal(err)
	}
	if first.Replayed || first.Session.User.Role != identitycontract.RoleAdmin || first.Session.Tokens.RefreshToken != rotatedToken {
		t.Fatalf("first=%+v", first)
	}
	replay, err := service.Refresh(context.Background(), originalToken, "admin-refresh-key")
	if err != nil {
		t.Fatal(err)
	}
	if !replay.Replayed || replay.Session.Tokens.RefreshToken != rotatedToken || rotations != 1 {
		t.Fatalf("replay/rotations=%+v/%d", replay, rotations)
	}
	if _, err := service.Refresh(context.Background(), differentToken, "admin-refresh-key"); !apperror.IsCode(err, apperror.CodeIdempotencyKeyReused) {
		t.Fatalf("conflict error=%v", err)
	}
	if rotations != 1 || len(idempotency.inputs) != 3 {
		t.Fatalf("rotations/idempotency calls=%d/%d", rotations, len(idempotency.inputs))
	}
	for index, input := range idempotency.inputs {
		if input.ActorID != user.ID || input.Scope != "auth.refresh" || input.Key != "admin-refresh-key" {
			t.Fatalf("input[%d]=%+v", index, input)
		}
		payload, ok := input.Payload.(map[string]string)
		if !ok || len(payload) != 1 || payload["refreshTokenHash"] == "" {
			t.Fatalf("payload[%d]=%#v", index, input.Payload)
		}
	}
	if idempotency.inputs[0].RequestHash != idempotency.inputs[1].RequestHash || idempotency.inputs[0].RequestHash == idempotency.inputs[2].RequestHash {
		t.Fatalf("request hashes=%q/%q/%q", idempotency.inputs[0].RequestHash, idempotency.inputs[1].RequestHash, idempotency.inputs[2].RequestHash)
	}
}

func TestRefreshCASFailureRevokesFamily(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, time.July, 16, 8, 0, 0, 0, time.UTC)
	store := &storeStub{}
	store.findRefreshRecord = func(_ context.Context, _ string) (identity.RefreshRecord, error) {
		return identity.RefreshRecord{
			Token:   identity.RefreshToken{ID: "token-1", FamilyID: "family-1", ExpiresAt: now.Add(time.Hour)},
			Session: identity.AuthSession{ID: "session-1"},
			User:    identity.User{ID: "user-1", Role: identitycontract.RoleUser, Status: identitycontract.UserStatusActive, AuthVersion: 1},
		}, nil
	}
	store.rotateRefreshToken = func(context.Context, identity.RotateRefreshTokenParams) error {
		return identity.ErrRefreshTokenConsumed
	}
	revoked := false
	store.revokeRefreshFamily = func(_ context.Context, _, _ string, _ time.Time) error {
		revoked = true
		return nil
	}
	service := newTestServiceWith(t, store, testDependencies{clock: fixedClock{value: now}})
	_, err := service.Refresh(context.Background(), strings.Repeat("r", 64), "request-123")
	if !apperror.IsCode(err, apperror.CodeSessionRevoked) || !revoked {
		t.Fatalf("Refresh() error = %v, revoked = %v", err, revoked)
	}
}

func TestAuthenticateChecksBackedSessionAndAuthorizationVersion(t *testing.T) {
	t.Parallel()
	const installationID = "550e8400-e29b-41d4-a716-446655440000"
	store := &storeStub{}
	store.findAuthenticatedSession = func(_ context.Context, userID, sessionID string) (identity.User, identity.AuthSession, error) {
		return identity.User{ID: userID, Role: identitycontract.RoleAdmin, Status: identitycontract.UserStatusActive, AuthVersion: 4},
			identity.AuthSession{ID: sessionID, UserID: userID, InstallationID: installationID, Platform: identitycontract.DevicePlatformWindows}, nil
	}
	service := newTestServiceWith(t, store, testDependencies{tokens: tokenStub{
		principal: identity.Principal{UserID: "user-1", SessionID: "session-1", AuthVersion: 4, Role: "ADMIN"},
	}})
	actor, err := service.Authenticate(context.Background(), "Bearer signed-token")
	if err != nil {
		t.Fatal(err)
	}
	if actor != (identitycontract.AuthenticatedActor{
		UserID: "user-1", SessionID: "session-1", Role: identitycontract.RoleAdmin, AuthVersion: 4,
		InstallationID: installationID, Platform: identitycontract.DevicePlatformWindows,
	}) {
		t.Fatalf("Authenticate() = %#v", actor)
	}
}

func TestAuthenticateMapsExpiredAndStaleTokens(t *testing.T) {
	t.Parallel()
	t.Run("expired access token", func(t *testing.T) {
		service := newTestServiceWith(t, &storeStub{}, testDependencies{tokens: tokenStub{verifyErr: identity.ErrExpiredAccessToken}})
		_, err := service.Authenticate(context.Background(), "Bearer expired")
		if !apperror.IsCode(err, apperror.CodeAccessTokenExpired) {
			t.Fatalf("Authenticate() error = %v, want ACCESS_TOKEN_EXPIRED", err)
		}
	})
	t.Run("authorization version changed", func(t *testing.T) {
		store := &storeStub{}
		store.findAuthenticatedSession = func(context.Context, string, string) (identity.User, identity.AuthSession, error) {
			return identity.User{ID: "user-1", Role: identitycontract.RoleUser, Status: identitycontract.UserStatusActive, AuthVersion: 2},
				identity.AuthSession{ID: "session-1", UserID: "user-1"}, nil
		}
		service := newTestServiceWith(t, store, testDependencies{tokens: tokenStub{principal: identity.Principal{
			UserID: "user-1", SessionID: "session-1", Role: "USER", AuthVersion: 1,
		}}})
		_, err := service.Authenticate(context.Background(), "Bearer stale")
		if !apperror.IsCode(err, apperror.CodeSessionRevoked) {
			t.Fatalf("Authenticate() error = %v, want SESSION_REVOKED", err)
		}
	})
}

func TestCurrentUserPresentsAvatarAndLaterUpdateTimestamp(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, time.July, 16, 8, 0, 0, 0, time.UTC)
	checksum := strings.Repeat("a", 64)
	width := 256
	store := &storeStub{}
	store.findCurrentUser = func(_ context.Context, _ string) (identity.CurrentUserRecord, error) {
		return identity.CurrentUserRecord{
			User: identity.User{
				ID: "user-1", Username: "alice", Role: identitycontract.RoleUser, Status: identitycontract.UserStatusActive,
				Version: 2, CreatedAt: now.Add(-time.Hour), UpdatedAt: now.Add(-time.Minute),
			},
			DisplayName: "Alice", ProfileUpdatedAt: now,
			Avatar: &identity.AvatarAsset{
				ID: "asset-1", MimeType: "image/webp",
				ChecksumSHA256: &checksum, Width: &width, UpdatedAt: now.Add(-time.Hour),
			},
		}, nil
	}
	service := newTestServiceWith(t, store, testDependencies{clock: fixedClock{value: now}})
	result, err := service.CurrentUser(context.Background(), "user-1")
	if err != nil {
		t.Fatal(err)
	}
	if result.Avatar == nil || result.Avatar.URL != "https://objects.example/artwork/asset-1" {
		t.Fatalf("avatar = %#v", result.Avatar)
	}
	if result.Avatar.CacheKey != "asset-1:"+checksum {
		t.Fatalf("avatar metadata = %#v", result.Avatar)
	}
	if result.UpdatedAt != "2026-07-16T08:00:00.000Z" {
		t.Fatalf("updatedAt = %q", result.UpdatedAt)
	}
}

func TestLogoutAndLogoutAllUseActorScope(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, time.July, 16, 8, 0, 0, 0, time.UTC)
	store := &storeStub{}
	logoutCalled := false
	store.revokeSession = func(_ context.Context, userID, sessionID string, at time.Time) error {
		logoutCalled = userID == "user-1" && sessionID == "session-1" && at.Equal(now)
		return nil
	}
	logoutAllCalled := false
	store.revokeAllSessions = func(_ context.Context, userID string, at time.Time) error {
		logoutAllCalled = userID == "user-1" && at.Equal(now)
		return nil
	}
	service := newTestServiceWith(t, store, testDependencies{clock: fixedClock{value: now}})
	actor := identitycontract.AuthenticatedActor{UserID: "user-1", SessionID: "session-1"}
	if err := service.Logout(context.Background(), actor); err != nil {
		t.Fatal(err)
	}
	if err := service.LogoutAll(context.Background(), actor); err != nil {
		t.Fatal(err)
	}
	if !logoutCalled || !logoutAllCalled {
		t.Fatalf("logout called = %v, logout-all called = %v", logoutCalled, logoutAllCalled)
	}
}

func testHashSecret(value string) string {
	return SecuritySecretHasher{}.HashSecret(value)
}

type storeStub struct {
	usernameExists               func(context.Context, string) (bool, error)
	createUser                   func(context.Context, identity.CreateUserParams) (identity.User, error)
	findUserByNormalizedUsername func(context.Context, string) (identity.User, error)
	createSession                func(context.Context, identity.CreateSessionParams) (identity.AuthSession, error)
	findRefreshRecord            func(context.Context, string) (identity.RefreshRecord, error)
	rotateRefreshToken           func(context.Context, identity.RotateRefreshTokenParams) error
	revokeRefreshFamily          func(context.Context, string, string, time.Time) error
	findAuthenticatedSession     func(context.Context, string, string) (identity.User, identity.AuthSession, error)
	revokeSession                func(context.Context, string, string, time.Time) error
	revokeAllSessions            func(context.Context, string, time.Time) error
	findCurrentUser              func(context.Context, string) (identity.CurrentUserRecord, error)
}

func (s *storeStub) UsernameExists(ctx context.Context, value string) (bool, error) {
	if s.usernameExists == nil {
		return false, errors.New("unexpected UsernameExists call")
	}
	return s.usernameExists(ctx, value)
}

func (s *storeStub) CreateUser(ctx context.Context, input identity.CreateUserParams) (identity.User, error) {
	if s.createUser == nil {
		return identity.User{}, errors.New("unexpected CreateUser call")
	}
	return s.createUser(ctx, input)
}

func (s *storeStub) FindUserByNormalizedUsername(ctx context.Context, value string) (identity.User, error) {
	if s.findUserByNormalizedUsername == nil {
		return identity.User{}, errors.New("unexpected FindUserByNormalizedUsername call")
	}
	return s.findUserByNormalizedUsername(ctx, value)
}

func (s *storeStub) CreateSession(ctx context.Context, input identity.CreateSessionParams) (identity.AuthSession, error) {
	if s.createSession == nil {
		return identity.AuthSession{}, errors.New("unexpected CreateSession call")
	}
	return s.createSession(ctx, input)
}

func (s *storeStub) FindRefreshRecord(ctx context.Context, hash string) (identity.RefreshRecord, error) {
	if s.findRefreshRecord == nil {
		return identity.RefreshRecord{}, errors.New("unexpected FindRefreshRecord call")
	}
	return s.findRefreshRecord(ctx, hash)
}

func (s *storeStub) RotateRefreshToken(ctx context.Context, input identity.RotateRefreshTokenParams) error {
	if s.rotateRefreshToken == nil {
		return errors.New("unexpected RotateRefreshToken call")
	}
	return s.rotateRefreshToken(ctx, input)
}

func (s *storeStub) RevokeRefreshFamily(ctx context.Context, familyID, sessionID string, at time.Time) error {
	if s.revokeRefreshFamily == nil {
		return errors.New("unexpected RevokeRefreshFamily call")
	}
	return s.revokeRefreshFamily(ctx, familyID, sessionID, at)
}

func (s *storeStub) FindAuthenticatedSession(ctx context.Context, userID, sessionID string) (identity.User, identity.AuthSession, error) {
	if s.findAuthenticatedSession == nil {
		return identity.User{}, identity.AuthSession{}, errors.New("unexpected FindAuthenticatedSession call")
	}
	return s.findAuthenticatedSession(ctx, userID, sessionID)
}

func (s *storeStub) RevokeSession(ctx context.Context, userID, sessionID string, at time.Time) error {
	if s.revokeSession == nil {
		return errors.New("unexpected RevokeSession call")
	}
	return s.revokeSession(ctx, userID, sessionID, at)
}

func (s *storeStub) RevokeAllSessions(ctx context.Context, userID string, at time.Time) error {
	if s.revokeAllSessions == nil {
		return errors.New("unexpected RevokeAllSessions call")
	}
	return s.revokeAllSessions(ctx, userID, at)
}

func (s *storeStub) FindCurrentUser(ctx context.Context, userID string) (identity.CurrentUserRecord, error) {
	if s.findCurrentUser == nil {
		return identity.CurrentUserRecord{}, errors.New("unexpected FindCurrentUser call")
	}
	return s.findCurrentUser(ctx, userID)
}

type fakePasswords struct{}

func (fakePasswords) Hash(password string) (string, error) {
	return "hashed:" + password, nil
}

func (fakePasswords) Verify(password, encoded string) (bool, error) {
	return encoded == "hashed:"+password, nil
}

type tokenStub struct {
	principal identity.Principal
	verifyErr error
}

func (t tokenStub) Issue(principal identity.Principal) (string, time.Time, error) {
	return "access-token", time.Date(2026, time.July, 16, 8, 15, 0, 123_000_000, time.UTC), nil
}

func (t tokenStub) Verify(string) (identity.Principal, error) {
	return t.principal, t.verifyErr
}

type idempotencyStub struct {
	input    identity.RefreshIdempotencyInput
	replayed bool
}

type strictRefreshIdempotencyRecord struct {
	requestHash string
	session     identitycontract.AuthSessionDTO
}

type strictRefreshIdempotencyStub struct {
	inputs  []identity.RefreshIdempotencyInput
	records map[string]strictRefreshIdempotencyRecord
}

func newStrictRefreshIdempotencyStub() *strictRefreshIdempotencyStub {
	return &strictRefreshIdempotencyStub{records: make(map[string]strictRefreshIdempotencyRecord)}
}

func (stub *strictRefreshIdempotencyStub) ExecuteRefresh(
	ctx context.Context,
	input identity.RefreshIdempotencyInput,
	operation identity.RefreshOperation,
) (identitycontract.AuthSessionDTO, bool, error) {
	stub.inputs = append(stub.inputs, input)
	key := input.ActorID + "\x00" + input.Scope + "\x00" + input.Key
	if record, exists := stub.records[key]; exists {
		if record.requestHash != input.RequestHash {
			return identitycontract.AuthSessionDTO{}, false, apperror.Conflict(
				apperror.CodeIdempotencyKeyReused,
				"idempotency key payload changed",
				nil,
			)
		}
		return record.session, true, nil
	}
	session, err := operation(ctx)
	if err != nil {
		return identitycontract.AuthSessionDTO{}, false, err
	}
	stub.records[key] = strictRefreshIdempotencyRecord{requestHash: input.RequestHash, session: session}
	return session, false, nil
}

func (s *idempotencyStub) ExecuteRefresh(
	ctx context.Context,
	input identity.RefreshIdempotencyInput,
	operation identity.RefreshOperation,
) (identitycontract.AuthSessionDTO, bool, error) {
	s.input = input
	result, err := operation(ctx)
	return result, s.replayed, err
}

type artworkSignerStub struct{}

func (artworkSignerStub) PresentArtwork(
	assetID string,
	checksumSHA256 *string,
	updatedAt time.Time,
) (string, string, error) {
	version := updatedAt.UTC().Format("20060102150405")
	if checksumSHA256 != nil {
		version = *checksumSHA256
	}
	return "https://objects.example/artwork/" + assetID, assetID + ":" + version, nil
}

type fixedClock struct {
	value time.Time
}

func (c fixedClock) Now() time.Time {
	return c.value
}

type testDependencies struct {
	clock       identity.Clock
	tokens      identity.AccessTokenManager
	idempotency identity.RefreshIdempotency
	idGenerator func() string
	opaqueToken func() (string, error)
}

func newTestService(t *testing.T, store identity.Store) *identity.Service {
	t.Helper()
	return newTestServiceWith(t, store, testDependencies{})
}

func newTestServiceWith(t *testing.T, store identity.Store, overrides testDependencies) *identity.Service {
	t.Helper()
	if overrides.clock == nil {
		overrides.clock = fixedClock{value: time.Date(2026, time.July, 16, 8, 0, 0, 0, time.UTC)}
	}
	if overrides.tokens == nil {
		overrides.tokens = tokenStub{}
	}
	if overrides.idempotency == nil {
		overrides.idempotency = &idempotencyStub{}
	}
	if overrides.idGenerator == nil {
		overrides.idGenerator = func() string { return "generated-id" }
	}
	if overrides.opaqueToken == nil {
		overrides.opaqueToken = func() (string, error) { return strings.Repeat("o", 64), nil }
	}
	service, err := identity.NewService(3600, true, identity.ServiceDependencies{
		Repository:   store,
		AccessTokens: overrides.tokens,
		Idempotency:  overrides.idempotency,
		ArtworkURLs:  artworkSignerStub{},
		Passwords:    fakePasswords{},
		Secrets:      SecuritySecretHasher{},
		Clock:        overrides.clock,
		IDGenerator:  overrides.idGenerator,
		OpaqueToken:  overrides.opaqueToken,
	})
	if err != nil {
		t.Fatal(err)
	}
	return service
}
