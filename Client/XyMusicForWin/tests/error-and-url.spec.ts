import { describe, expect, it } from "vitest";
import { ApiError } from "../src/infrastructure/http/ApiError";
import { normalizeServerUrl, resolveServerResourceUrls } from "../src/infrastructure/http/url";
import { errorMessage } from "../src/presentation/utils/errorMessage";
import { artworkVariantUrl } from "../src/shared/artworkVariant";

describe("safe Chinese errors", () => {
  it("maps English server failures to Chinese without exposing internals", () => {
    expect(errorMessage(new ApiError("database connection refused at 10.0.0.8", 500)))
      .toBe("服务器暂时无法完成请求，请稍后重试");
  });

  it("does not expose raw native command strings", () => {
    expect(errorMessage("failed to read Windows credential: access denied", "恢复登录状态失败"))
      .toBe("恢复登录状态失败");
  });

  it("recognizes named cancellation and timeout errors without relying on a browser constructor", () => {
    expect(errorMessage(namedError("AbortError"))).toBe(errorMessage(new DOMException("cancelled", "AbortError")));
    expect(errorMessage(namedError("TimeoutError"))).toBe(errorMessage(new DOMException("timed out", "TimeoutError")));
  });

  it("includes the trace id for detailed server errors", () => {
    expect(errorMessage(new ApiError("账号创建未完成，请稍后重试。", 500, "INTERNAL_ERROR", undefined, "trace-register")))
      .toBe("账号创建未完成，请稍后重试。（追踪 ID：trace-register）");
  });

  it("rejects server URLs containing an unexpected base path", () => {
    expect(() => normalizeServerUrl("https://music.example.com/alternate-api"))
      .toThrow("服务器地址不能包含路径");
    expect(normalizeServerUrl("https://music.example.com/"))
      .toBe("https://music.example.com");
  });

  it("only copies changed branches and preserves the parsed source document", () => {
    const credit = { id: "1", name: "Artist" };
    const original = { tracks: [{ artists: [credit], artwork: "/api/v1/assets/test/123" }] };
    const resolved = resolveServerResourceUrls(original, "https://music.example.com");
    expect(resolved.tracks[0]?.artists).toBe(original.tracks[0]?.artists);
    expect(original.tracks[0]?.artwork).toBe("/api/v1/assets/test/123");
    expect(resolved.tracks[0]?.artwork).toBe("https://music.example.com/api/v1/assets/test/123");
    expect(resolveServerResourceUrls(resolved, "https://music.example.com")).toBe(resolved);
  });

  it("sizes versioned artwork and leaves signed or unrelated URLs intact", () => {
    const base = "/api/v1/assets/00000000-0000-4000-8000-000000000001/";
    for (const cover of [`${base}12345`, `https://music.example.com${base}${"a".repeat(64)}`]) {
      expect(artworkVariantUrl(cover, 128)).toBe(`${cover}?size=128`);
      expect(artworkVariantUrl(`${cover}?token=ab`, 128)).toBe(`${cover}?token=ab`);
    }
    expect(artworkVariantUrl("https://images.example.com/art.jpg", 256)).toBe("https://images.example.com/art.jpg");
  });

  it("resolves nested OSS proxy URLs against the connected server", () => {
    expect(resolveServerResourceUrls({
      artwork: { url: "/api/v1/assets/00000000-0000-4000-8000-000000000001/cover-version" },
      playback: { url: "/api/v1/playback/streams/session-1?ticket=abc" },
      items: ["/api/v1/oss/b2JqZWN0cw/song.flac?X-Amz-Signature=a%2Bb"],
    }, "https://music.example.com")).toEqual({
      artwork: { url: "https://music.example.com/api/v1/assets/00000000-0000-4000-8000-000000000001/cover-version" },
      playback: { url: "https://music.example.com/api/v1/playback/streams/session-1?ticket=abc" },
      items: ["https://music.example.com/api/v1/oss/b2JqZWN0cw/song.flac?X-Amz-Signature=a%2Bb"],
    });
  });
});

function namedError(name: string): Error {
  const error = new Error(name);
  error.name = name;
  return error;
}

describe("HTTP failure translation", () => {
  it.each([408, 500, 502, 503, 504])("marks transient HTTP %i as retryable", (status) => {
    const error = new ApiError("test", status);
    expect(error.retryable).toBe(true);
    expect(error.connectionFailed).toBe(false);
  });

  it.each([400, 401, 403, 404, 409, 413, 429, 501])("preserves terminal HTTP %i", (status) => {
    expect(new ApiError("test", status).retryable).toBe(false);
  });

  it.each(["NETWORK_ERROR", "REQUEST_TIMEOUT"])("recognizes %s independently of HTTP", (code) => {
    expect(new ApiError("test", 0, code)).toMatchObject({ retryable: true, connectionFailed: true });
  });
});
