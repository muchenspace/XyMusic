import type { ArtworkPaletteExtractor } from "../../application/ports/ArtworkPaletteExtractor";
import { extractArtworkPaletteFromPixels, type ArtworkPalette } from "../../domain/artworkPalette";
import { artworkVariantUrl } from "../../shared/artworkVariant";

const SAMPLE_DIMENSION = 64;

export class BrowserArtworkPaletteExtractor implements ArtworkPaletteExtractor {
  async extract(url: string, signal?: AbortSignal): Promise<ArtworkPalette | null> {
    if (!url || signal?.aborted || typeof fetch !== "function") return null;

    const response = await fetchArtworkResponse(artworkVariantUrl(url, 128), signal);
    if (!response || !response.ok || signal?.aborted) return null;

    let blob: Blob;
    try {
      blob = await response.blob();
    } catch {
      return null;
    }
    if (signal?.aborted || blob.size === 0) return null;

    const sampled = await sampleBlobPixels(blob, signal);
    if (!sampled || signal?.aborted) return null;

    return extractArtworkPaletteFromPixels(sampled.data, sampled.width, sampled.height);
  }
}

async function fetchArtworkResponse(url: string, signal?: AbortSignal): Promise<Response | null> {
  try {
    return await fetch(url, { mode: "cors", signal });
  } catch {
    if (signal?.aborted) return null;
  }

  // Self-heal once when a prior no-CORS <img> load poisoned the HTTP disk cache
  // on a server or proxy that omitted `Vary: Origin`.
  try {
    return await fetch(url, { mode: "cors", cache: "reload", signal });
  } catch {
    return null;
  }
}

async function sampleBlobPixels(blob: Blob, signal?: AbortSignal): Promise<ImageData | null> {
  if (typeof createImageBitmap === "function") {
    try {
      const bitmap = await createImageBitmap(blob, {
        resizeWidth: SAMPLE_DIMENSION,
        resizeHeight: SAMPLE_DIMENSION,
        resizeQuality: "medium",
      });
      try {
        if (signal?.aborted) return null;
        return drawToImageData(bitmap, bitmap.width || SAMPLE_DIMENSION, bitmap.height || SAMPLE_DIMENSION);
      } finally {
        bitmap.close();
      }
    } catch {
      if (signal?.aborted) return null;
    }
  }

  return sampleViaHtmlImage(blob, signal);
}

async function sampleViaHtmlImage(blob: Blob, signal?: AbortSignal): Promise<ImageData | null> {
  if (typeof Image === "undefined" || typeof URL === "undefined" || typeof URL.createObjectURL !== "function") {
    return null;
  }

  const objectUrl = URL.createObjectURL(blob);
  try {
    const image = await loadHtmlImage(objectUrl, signal);
    if (!image || signal?.aborted) return null;
    const width = Math.min(SAMPLE_DIMENSION, Math.max(1, image.naturalWidth || SAMPLE_DIMENSION));
    const height = Math.min(SAMPLE_DIMENSION, Math.max(1, image.naturalHeight || SAMPLE_DIMENSION));
    return drawToImageData(image, width, height);
  } finally {
    URL.revokeObjectURL(objectUrl);
  }
}

function loadHtmlImage(src: string, signal?: AbortSignal): Promise<HTMLImageElement | null> {
  return new Promise((resolve) => {
    if (signal?.aborted) {
      resolve(null);
      return;
    }
    const image = new Image();
    const finish = (value: HTMLImageElement | null) => {
      signal?.removeEventListener("abort", handleAbort);
      image.onload = null;
      image.onerror = null;
      resolve(value);
    };
    const handleAbort = () => finish(null);
    signal?.addEventListener("abort", handleAbort, { once: true });
    image.decoding = "async";
    image.onload = () => finish(image);
    image.onerror = () => finish(null);
    image.src = src;
  });
}

function drawToImageData(
  source: CanvasImageSource,
  width: number,
  height: number,
): ImageData | null {
  const safeWidth = Math.max(1, Math.min(SAMPLE_DIMENSION, Math.round(width)));
  const safeHeight = Math.max(1, Math.min(SAMPLE_DIMENSION, Math.round(height)));

  if (typeof OffscreenCanvas !== "undefined") {
    try {
      const canvas = new OffscreenCanvas(safeWidth, safeHeight);
      const context = canvas.getContext("2d", { willReadFrequently: true });
      if (context) {
        context.drawImage(source, 0, 0, safeWidth, safeHeight);
        return context.getImageData(0, 0, safeWidth, safeHeight);
      }
    } catch {
      // Fall through to HTMLCanvasElement when OffscreenCanvas 2D is unavailable.
    }
  }

  if (typeof document === "undefined") return null;
  try {
    const canvas = document.createElement("canvas");
    canvas.width = safeWidth;
    canvas.height = safeHeight;
    const context = canvas.getContext("2d", { willReadFrequently: true });
    if (!context) return null;
    context.drawImage(source, 0, 0, safeWidth, safeHeight);
    return context.getImageData(0, 0, safeWidth, safeHeight);
  } catch {
    return null;
  }
}
