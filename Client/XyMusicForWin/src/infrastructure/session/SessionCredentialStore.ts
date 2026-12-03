import { invoke, isTauri } from "@tauri-apps/api/core";
import type { UserProfile } from "../../application/ports/SessionRepository";
import { safeLocalStorage, safeSessionStorage } from "../storage/webStorage";

export interface PersistedSessionCredential {
  serverUrl: string;
  refreshToken: string;
  refreshIdempotencyKey: string;
  user: UserProfile;
}

type KeyValueStorage = Pick<Storage, "getItem" | "setItem" | "removeItem">;

/**
 * Persists only compact secret credentials in the OS credential vault while
 * caching non-sensitive user profile fields separately in local storage so OS
 * credential blob size limits are never exceeded. Access tokens stay in memory.
 */
export class SessionCredentialStore {
  constructor(
    private readonly webStorage: KeyValueStorage = safeSessionStorage(),
    private readonly profileStorage: KeyValueStorage = safeLocalStorage(),
  ) {}

  async read(): Promise<PersistedSessionCredential | null> {
    const raw = isTauri()
      ? await invoke<string | null>("credential_read", { key: CREDENTIAL_KEY })
      : this.webStorage.getItem(WEB_CREDENTIAL_KEY);
    const secret = parseSecretCredential(raw);
    if (secret) {
      const user = readCachedProfile(this.profileStorage, secret.serverUrl, secret.userId)
        ?? fallbackProfile(secret.userId);
      return {
        serverUrl: secret.serverUrl,
        refreshToken: secret.refreshToken,
        refreshIdempotencyKey: secret.refreshIdempotencyKey,
        user,
      };
    }
    if (raw) await this.deleteCurrent();
    return null;
  }

  async write(credential: PersistedSessionCredential): Promise<void> {
    const secretPayload = JSON.stringify({
      serverUrl: credential.serverUrl,
      userId: credential.user.id,
      refreshToken: credential.refreshToken,
      refreshIdempotencyKey: credential.refreshIdempotencyKey,
    } satisfies PersistedSecretCredential);

    if (isTauri()) await invoke<void>("credential_write", { key: CREDENTIAL_KEY, value: secretPayload });
    else this.webStorage.setItem(WEB_CREDENTIAL_KEY, secretPayload);

    writeCachedProfile(this.profileStorage, credential.serverUrl, credential.user);
  }

  async delete(): Promise<void> {
    await this.deleteCurrent();
  }

  private async deleteCurrent(): Promise<void> {
    if (isTauri()) await invoke<void>("credential_delete", { key: CREDENTIAL_KEY });
    else this.webStorage.removeItem(WEB_CREDENTIAL_KEY);
    removeCachedProfile(this.profileStorage);
  }
}

interface PersistedSecretCredential {
  serverUrl: string;
  userId: string;
  refreshToken: string;
  refreshIdempotencyKey: string;
}

interface CachedProfileEnvelope {
  ownerKey: string;
  user: UserProfile;
}

function parseSecretCredential(raw: string | null): PersistedSecretCredential | null {
  if (!raw) return null;
  try {
    const value = JSON.parse(raw) as Partial<PersistedSecretCredential>;
    if (
      typeof value.serverUrl !== "string"
      || !value.serverUrl
      || typeof value.userId !== "string"
      || !value.userId
      || typeof value.refreshToken !== "string"
      || !value.refreshToken
      || typeof value.refreshIdempotencyKey !== "string"
      || !IDEMPOTENCY_KEY_PATTERN.test(value.refreshIdempotencyKey)
    ) {
      return null;
    }
    return {
      serverUrl: value.serverUrl,
      userId: value.userId,
      refreshToken: value.refreshToken,
      refreshIdempotencyKey: value.refreshIdempotencyKey,
    };
  } catch {
    return null;
  }
}

function readCachedProfile(storage: KeyValueStorage, serverUrl: string, userId: string): UserProfile | null {
  try {
    const raw = storage.getItem(PROFILE_CACHE_KEY);
    if (!raw) return null;
    const envelope = JSON.parse(raw) as Partial<CachedProfileEnvelope>;
    if (envelope.ownerKey !== profileOwnerKey(serverUrl, userId)) return null;
    if (!isUserProfile(envelope.user) || envelope.user.id !== userId) return null;
    return normalizeUser(envelope.user);
  } catch {
    return null;
  }
}

function writeCachedProfile(storage: KeyValueStorage, serverUrl: string, user: UserProfile): void {
  try {
    storage.setItem(PROFILE_CACHE_KEY, JSON.stringify({
      ownerKey: profileOwnerKey(serverUrl, user.id),
      user: normalizeUser(user),
    } satisfies CachedProfileEnvelope));
  } catch {
    // Profile cache is non-critical; AuthSessionRepository refreshes from /api/v1/users/me on restore.
  }
}

function removeCachedProfile(storage: KeyValueStorage): void {
  try {
    storage.removeItem(PROFILE_CACHE_KEY);
  } catch {
    // Non-critical cache cleanup failure.
  }
}

function profileOwnerKey(serverUrl: string, userId: string): string {
  return `${serverUrl}|${userId}`;
}

function fallbackProfile(userId: string): UserProfile {
  return {
    id: userId,
    username: "",
    displayName: "",
    bio: null,
    role: "USER",
    version: 1,
  };
}

function isUserProfile(value: unknown): value is UserProfile {
  if (!value || typeof value !== "object") return false;
  const user = value as Partial<UserProfile>;
  return typeof user.id === "string" && user.id.length > 0;
}

function normalizeUser(user: UserProfile): UserProfile {
  return {
    id: user.id,
    username: typeof user.username === "string" ? user.username : "",
    displayName: typeof user.displayName === "string" ? user.displayName : user.username,
    bio: typeof user.bio === "string" ? user.bio : null,
    role: user.role === "ADMIN" ? "ADMIN" : "USER",
    version: Number.isSafeInteger(user.version) && user.version > 0 ? user.version : 1,
    ...(typeof user.avatarUrl === "string" && user.avatarUrl ? { avatarUrl: user.avatarUrl } : {}),
  };
}

const IDEMPOTENCY_KEY_PATTERN = /^[A-Za-z0-9._~-]{8,128}$/;
const WEB_CREDENTIAL_KEY = "xymusic.desktop.credential.v2";
const CREDENTIAL_KEY = "xymusic.desktop.session.v2";
const PROFILE_CACHE_KEY = "xymusic.desktop.profile-cache.v1";
