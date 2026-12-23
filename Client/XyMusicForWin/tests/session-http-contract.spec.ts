import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { UserProfile } from "../src/application/ports/SessionRepository";
import {
  ApiClient,
  type AuthSessionResponse,
  type CurrentUserResponse,
  type StoredSession,
} from "../src/infrastructure/http/ApiClient";
import { HttpSessionRepository } from "../src/infrastructure/repositories/HttpSessionRepository";
import type {
  PersistedSessionCredential,
  SessionCredentialStore,
} from "../src/infrastructure/session/SessionCredentialStore";

describe("desktop authentication API contract", () => {
  beforeEach(() => {
    localStorage.clear();
    sessionStorage.clear();
  });

  afterEach(() => vi.unstubAllGlobals());

  it("restores connectivity with one shared refresh and no unauthenticated requests", async () => {
    const credentials = new MemoryCredentialStore();
    credentials.value = persistedCredential();
    const fetchMock = vi.fn()
      .mockRejectedValueOnce(new TypeError("offline"))
      .mockResolvedValueOnce(jsonResponse(authResponse()))
      .mockImplementation(async () => jsonResponse({ items: [] }));
    vi.stubGlobal("fetch", fetchMock);
    const api = new ApiClient({ credentialStore: credentials as SessionCredentialStore });
    await new HttpSessionRepository(api).restore();
    fetchMock.mockClear();

    await Promise.all(["playlists", "tracks", "albums", "artists"].map(path => api.request(`api/v1/${path}`)));
    const [refresh, ...requests] = fetchMock.mock.calls.map(requestCall);
    expect(refresh.url).toMatch(/\/auth\/refresh$/u);
    expect(requests).toHaveLength(4);
    for (const { init } of requests) expect(new Headers(init.headers).get("Authorization")).toBe("Bearer access-token");
  });

  it("cancels an individual refresh waiter without cancelling the other view", async () => {
    const credentials = new MemoryCredentialStore();
    credentials.value = persistedCredential();
    let finish!: (response: Response) => void;
    const fetchMock = vi.fn()
      .mockImplementationOnce(() => new Promise<Response>(resolve => { finish = resolve; }))
      .mockResolvedValueOnce(jsonResponse({ items: [] }));
    vi.stubGlobal("fetch", fetchMock);
    const api = new ApiClient({ credentialStore: credentials as SessionCredentialStore });
    await api.restoreSession();
    const obsolete = new AbortController();
    const cancelled = api.request("api/v1/albums", { signal: obsolete.signal });
    const current = api.request("api/v1/tracks");
    obsolete.abort();
    await expect(cancelled).rejects.toMatchObject({ name: "AbortError" });
    expect(fetchMock).toHaveBeenCalledOnce();
    finish(jsonResponse(authResponse()));
    await expect(current).resolves.toEqual({ items: [] });
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(requestCall(fetchMock.mock.calls[1]!).url).toMatch(/\/tracks$/u);
  });

  it("never dispatches a waiting request under a replacement account", async () => {
    const credentials = new MemoryCredentialStore();
    credentials.value = persistedCredential();
    let finish!: (response: Response) => void;
    const fetchMock = vi.fn(() => new Promise<Response>(resolve => { finish = resolve; }));
    vi.stubGlobal("fetch", fetchMock);
    const api = new ApiClient({ credentialStore: credentials as SessionCredentialStore });
    await api.restoreSession();
    const obsolete = api.request("api/v1/playlists");
    await api.setSession({ ...storedSession(), user: currentUser({ id: "other" }) });
    finish(jsonResponse(authResponse()));
    await expect(obsolete).rejects.toMatchObject({ name: "AbortError" });
    expect(fetchMock).toHaveBeenCalledOnce();
  });

  it("logs in, updates the profile, and revokes all sessions with the expected credentials", async () => {
    const credentials = new MemoryCredentialStore();
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(jsonResponse(authResponse()))
      .mockResolvedValueOnce(jsonResponse(currentUser({ displayName: "Updated", version: 2 })))
      .mockResolvedValueOnce(new Response(null, { status: 204 }));
    vi.stubGlobal("fetch", fetchMock);
    const api = new ApiClient({ credentialStore: credentials as SessionCredentialStore });
    const repository = new HttpSessionRepository(api);

    await expect(repository.login(
      { protocol: "https", host: "music.example.com", port: "443" },
      " listener ",
      "password-123",
    )).resolves.toMatchObject({ user: { id: "user-1", displayName: "Listener" } });
    await expect(repository.updateProfile({ displayName: "Updated", bio: "Bio", expectedVersion: 1 }))
      .resolves.toMatchObject({ user: { displayName: "Updated", version: 2 } });
    await expect(repository.logoutAll()).resolves.toEqual({ warning: null });

    const [login, profile, logoutAll] = fetchMock.mock.calls.map(requestCall);
    expect(login.url).toBe("https://music.example.com/api/v1/auth/login");
    expect(login.init.method).toBe("POST");
    expect(JSON.parse(String(login.init.body))).toMatchObject({
      username: "listener",
      password: "password-123",
      device: { platform: "WINDOWS", appVersion: "0.1.3" },
    });
    expect(profile.url).toBe("https://music.example.com/api/v1/users/me");
    expect(profile.init.method).toBe("PATCH");
    expect(new Headers(profile.init.headers).get("Authorization")).toBe("Bearer access-token");
    expect(new Headers(profile.init.headers).get("Idempotency-Key")).toBeTruthy();
    expect(JSON.parse(String(profile.init.body))).toEqual({ displayName: "Updated", bio: "Bio", expectedVersion: 1 });
    expect(logoutAll.url).toBe("https://music.example.com/api/v1/auth/logout-all");
    expect(new Headers(logoutAll.init.headers).get("Authorization")).toBe("Bearer access-token");
    expect(api.storedSession).toBeNull();
    expect(credentials.value).toBeNull();
  });

  it("restores the current profile and avatar with one refresh and one credential write", async () => {
    const credentials = new MemoryCredentialStore();
    credentials.value = persistedCredential();
    const write = vi.spyOn(credentials, "write");
    const fetchMock = vi.fn().mockResolvedValueOnce(jsonResponse({
      ...authResponse({ accessToken: "new-access", refreshToken: "new-refresh" }),
      user: currentUser({ displayName: "Fresh profile", version: 4, avatar: { url: "/api/v1/assets/avatar-1" } }),
    }));
    vi.stubGlobal("fetch", fetchMock);
    const api = new ApiClient({ credentialStore: credentials as SessionCredentialStore });

    const user = {
      id: "user-1", displayName: "Fresh profile", version: 4, avatarUrl: "https://music.example.com/api/v1/assets/avatar-1",
    };
    await expect(new HttpSessionRepository(api).restore()).resolves.toMatchObject({ user });

    expect(fetchMock).toHaveBeenCalledOnce();
    const [refresh] = fetchMock.mock.calls.map(requestCall);
    expect(refresh.url).toBe("https://music.example.com/api/v1/auth/refresh");
    expect(refresh.init.method).toBe("POST");
    expect(new Headers(refresh.init.headers).get("Idempotency-Key")).toBe("refresh-key-1");
    expect(JSON.parse(String(refresh.init.body))).toEqual({ refreshToken: "persisted-refresh" });
    expect(write).toHaveBeenCalledOnce();
    expect(credentials.value).toMatchObject({ refreshToken: "new-refresh", user });
    expect(credentials.value?.refreshIdempotencyKey).not.toBe("refresh-key-1");
  });

  it("retries one protected request after a 401 using a refreshed access token", async () => {
    const credentials = new MemoryCredentialStore();
    const api = new ApiClient({ credentialStore: credentials as SessionCredentialStore });
    await api.setSession(storedSession());
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(problemResponse(401, "TOKEN_EXPIRED"))
      .mockResolvedValueOnce(jsonResponse(authResponse({ accessToken: "renewed-access", refreshToken: "renewed-refresh" })))
      .mockResolvedValueOnce(jsonResponse({ items: [] }));
    vi.stubGlobal("fetch", fetchMock);

    await expect(api.request("api/v1/tracks")).resolves.toEqual({ items: [] });

    const [first, refresh, retry] = fetchMock.mock.calls.map(requestCall);
    expect(new Headers(first.init.headers).get("Authorization")).toBe("Bearer access-token");
    expect(refresh.url).toBe("https://music.example.com/api/v1/auth/refresh");
    expect(JSON.parse(String(refresh.init.body))).toEqual({ refreshToken: "refresh-token" });
    expect(new Headers(retry.init.headers).get("Authorization")).toBe("Bearer renewed-access");
    expect(credentials.value?.refreshToken).toBe("renewed-refresh");
  });

  it("authenticates a server-local avatar upload and completes with an empty object payload", async () => {
    const credentials = new MemoryCredentialStore();
    const api = new ApiClient({ credentialStore: credentials as SessionCredentialStore });
    await api.setSession(storedSession());
    const requestSpy = vi.spyOn(api, "request");
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(jsonResponse({
        id: "upload-local",
        method: "PUT",
        uploadUrl: "/api/v1/users/me/avatar/uploads/01234567-89ab-cdef-0123-456789abcdef",
        requiredHeaders: { "Content-Type": "image/png", "Content-Length": "3" },
      }))
      .mockResolvedValueOnce(new Response(null, { status: 200 }))
      .mockResolvedValueOnce(jsonResponse(currentUser({
        avatar: { url: "/api/v1/assets/avatar-1" },
        version: 2,
      })));
    vi.stubGlobal("fetch", fetchMock);

    await expect(new HttpSessionRepository(api).uploadAvatar({
      name: "avatar.png",
      mediaType: "image/png",
      bytes: new Uint8Array([1, 2, 3]),
    })).resolves.toMatchObject({
      user: {
        avatarUrl: "https://music.example.com/api/v1/assets/avatar-1",
        version: 2,
      },
    });

    const [, upload, complete] = fetchMock.mock.calls.map(requestCall);
    expect(upload.url).toBe("https://music.example.com/api/v1/users/me/avatar/uploads/01234567-89ab-cdef-0123-456789abcdef");
    expect(new Headers(upload.init.headers).get("Authorization")).toBe("Bearer access-token");
    expect(new Headers(upload.init.headers).get("Content-Length")).toBe("3");
    expect(complete.url).toContain("/api/v1/users/me/avatar/uploads/upload-local/complete");
    expect(JSON.parse(String(complete.init.body))).toEqual({});
    const completeRequest = requestSpy.mock.calls.find(([path]) => String(path).endsWith("/complete"));
    expect(completeRequest?.[1]).toMatchObject({ timeoutMs: 75_000 });
    expect(credentials.value?.user.avatarUrl).toBe("https://music.example.com/api/v1/assets/avatar-1");
  });

  it("rejects cross-origin avatar upload URLs", async () => {
    const credentials = new MemoryCredentialStore();
    const api = new ApiClient({ credentialStore: credentials as SessionCredentialStore });
    await api.setSession(storedSession());
    const fetchMock = vi.fn()
      .mockResolvedValueOnce(jsonResponse({
        id: "upload-off-origin",
        method: "PUT",
        uploadUrl: "https://other.example/upload",
        requiredHeaders: { "Content-Type": "image/png" },
      }));
    vi.stubGlobal("fetch", fetchMock);
    const avatar = { name: "avatar.png", mediaType: "image/png", bytes: new Uint8Array([1]) };

    await expect(new HttpSessionRepository(api).uploadAvatar(avatar))
      .rejects.toMatchObject({ code: "INVALID_REQUEST_URL" });
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});

class MemoryCredentialStore {
  value: PersistedSessionCredential | null = null;

  async read(): Promise<PersistedSessionCredential | null> { return this.value; }
  async write(value: PersistedSessionCredential): Promise<void> { this.value = structuredClone(value); }
  async delete(): Promise<void> { this.value = null; }
}

function requestCall(call: unknown[]): { url: string; init: RequestInit } {
  return { url: String(call[0]), init: (call[1] ?? {}) as RequestInit };
}

function jsonResponse(value: unknown, status = 200): Response {
  return new Response(JSON.stringify(value), { status, headers: { "Content-Type": "application/json" } });
}

function problemResponse(status: number, code: string): Response {
  return new Response(JSON.stringify({ title: "Unauthorized", code }), {
    status,
    headers: { "Content-Type": "application/problem+json" },
  });
}

function authResponse(tokens: Partial<AuthSessionResponse["tokens"]> = {}): AuthSessionResponse {
  return {
    user: currentUser(),
    tokens: { accessToken: "access-token", refreshToken: "refresh-token", ...tokens },
  };
}

function currentUser(overrides: Partial<CurrentUserResponse> = {}): CurrentUserResponse {
  return {
    id: "user-1",
    username: "listener",
    displayName: "Listener",
    bio: null,
    role: "USER",
    version: 1,
    ...overrides,
  };
}

function storedSession(): StoredSession {
  return {
    serverUrl: "https://music.example.com",
    accessToken: "access-token",
    refreshToken: "refresh-token",
    user: userProfile(),
  };
}

function persistedCredential(): PersistedSessionCredential {
  return {
    serverUrl: "https://music.example.com",
    refreshToken: "persisted-refresh",
    refreshIdempotencyKey: "refresh-key-1",
    user: userProfile(),
  };
}

function userProfile(): UserProfile {
  return {
    id: "user-1",
    username: "listener",
    displayName: "Listener",
    bio: null,
    role: "USER",
    version: 1,
  };
}
