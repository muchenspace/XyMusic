import { afterEach, describe, expect, it, vi } from "vitest";
import { BrowserArtworkPaletteExtractor } from "../src/infrastructure/media/BrowserArtworkPaletteExtractor";

describe("browser artwork palette extractor", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  function stubPixelDecoder(color: readonly [number, number, number, number]): void {
    const data = new Uint8ClampedArray(4 * 4 * 4);
    for (let index = 0; index < 16; index += 1) {
      data[index * 4] = color[0];
      data[index * 4 + 1] = color[1];
      data[index * 4 + 2] = color[2];
      data[index * 4 + 3] = color[3];
    }
    vi.stubGlobal("createImageBitmap", vi.fn(async () => ({
      width: 4,
      height: 4,
      close: vi.fn(),
    })));
    vi.stubGlobal("OffscreenCanvas", class {
      getContext() {
        return {
          drawImage: vi.fn(),
          getImageData: vi.fn(() => ({ data, width: 4, height: 4 })),
        };
      }
    });
  }

  it("uses the default HTTP cache on the happy path when CORS succeeds", async () => {
    stubPixelDecoder([40, 104, 188, 255]);
    const fetchMock = vi.fn(async () => ({
      ok: true,
      blob: async () => new Blob([new Uint8Array([1, 2, 3])], { type: "image/png" }),
    }));
    vi.stubGlobal("fetch", fetchMock);

    const extractor = new BrowserArtworkPaletteExtractor();
    const palette = await extractor.extract("https://music.test/api/v1/assets/1/v1");

    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledWith("https://music.test/api/v1/assets/1/v1", {
      mode: "cors",
      signal: undefined,
    });
    expect(palette?.primary).toEqual({ r: 40, g: 104, b: 188 });
  });

  it("self-heals once with cache reload when a poisoned no-CORS cache entry rejects the initial fetch", async () => {
    stubPixelDecoder([198, 52, 62, 255]);
    const fetchMock = vi.fn()
      .mockRejectedValueOnce(new TypeError("Failed to fetch"))
      .mockResolvedValueOnce({
        ok: true,
        blob: async () => new Blob([new Uint8Array([1, 2, 3])], { type: "image/png" }),
      });
    vi.stubGlobal("fetch", fetchMock);

    const extractor = new BrowserArtworkPaletteExtractor();
    const palette = await extractor.extract("https://music.test/api/v1/assets/2/v1");

    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(fetchMock).toHaveBeenNthCalledWith(1, "https://music.test/api/v1/assets/2/v1", {
      mode: "cors",
      signal: undefined,
    });
    expect(fetchMock).toHaveBeenNthCalledWith(2, "https://music.test/api/v1/assets/2/v1", {
      mode: "cors",
      cache: "reload",
      signal: undefined,
    });
    expect(palette?.primary).toEqual({ r: 198, g: 52, b: 62 });
  });

  it("does not retry with cache reload on HTTP errors or aborted requests", async () => {
    const fetchMock = vi.fn(async () => ({
      ok: false,
      status: 404,
      blob: async () => new Blob(),
    }));
    vi.stubGlobal("fetch", fetchMock);

    const extractor = new BrowserArtworkPaletteExtractor();
    expect(await extractor.extract("https://music.test/missing.png")).toBeNull();
    expect(fetchMock).toHaveBeenCalledTimes(1);

    const controller = new AbortController();
    fetchMock.mockImplementationOnce(async () => {
      controller.abort();
      throw new Error("aborted");
    });
    expect(await extractor.extract("https://music.test/aborted.png", controller.signal)).toBeNull();
    expect(fetchMock).toHaveBeenCalledTimes(2);
  });
});
