import type { AvatarUpload as AvatarUploadInput } from "../../application/ports/SessionRepository";
import { assertAvatarUpload } from "../../application/services/AvatarUploadMapper";
import { ApiClient, type CurrentUserResponse } from "../http/ApiClient";

interface AvatarUploadReservation {
  id: string;
  method: "PUT";
  uploadUrl: string;
  requiredHeaders: Record<string, string>;
}

export class AvatarUploader {
  constructor(private readonly api: ApiClient) {}

  async upload(avatar: AvatarUploadInput): Promise<CurrentUserResponse> {
    assertAvatarUpload(avatar);
    const sessionSignal = this.api.sessionSignal;
    throwIfAborted(sessionSignal);
    const checksumSha256 = await sha256(avatar.bytes);
    throwIfAborted(sessionSignal);
    const upload = await this.api.request<AvatarUploadReservation>("api/v1/users/me/avatar/uploads", {
      method: "POST",
      headers: { "Idempotency-Key": crypto.randomUUID() },
      body: JSON.stringify({ fileName: avatar.name, contentType: avatar.mediaType, sizeBytes: avatar.bytes.byteLength, checksumSha256 }),
    });
    const uploadHeaders = new Headers(upload.requiredHeaders);
    await this.api.request<void>(upload.uploadUrl, {
      method: upload.method,
      headers: uploadHeaders,
      body: avatar.bytes,
      signal: sessionSignal,
      timeoutMs: AVATAR_UPLOAD_TIMEOUT_MS,
    });
    throwIfAborted(sessionSignal);
    return this.api.request<CurrentUserResponse>(`api/v1/users/me/avatar/uploads/${encodeURIComponent(upload.id)}/complete`, {
      method: "POST",
      headers: { "Idempotency-Key": crypto.randomUUID() },
      body: JSON.stringify({}),
      timeoutMs: AVATAR_COMPLETE_TIMEOUT_MS,
    });
  }
}

async function sha256(bytes: Uint8Array): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return [...new Uint8Array(digest)].map((value) => value.toString(16).padStart(2, "0")).join("");
}

function throwIfAborted(signal: AbortSignal): void {
  if (signal.aborted) throw signal.reason ?? abortError();
}

function abortError(): DOMException {
  return new DOMException("会话已变更", "AbortError");
}

const AVATAR_UPLOAD_TIMEOUT_MS = 30_000;
const AVATAR_COMPLETE_TIMEOUT_MS = 75_000;
