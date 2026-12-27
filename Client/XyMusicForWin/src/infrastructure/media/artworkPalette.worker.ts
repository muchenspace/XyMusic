import { ARTWORK_SAMPLE_EDGE, type ArtworkPalette } from "../../domain/artworkPalette";
import { analyzeArtwork } from "../../domain/artworkPaletteAnalyzer";

export type PaletteCommand = { id: number; kind: "read"; url: string } | { id: number; kind: "cancel" };
export type PaletteReply =
  | { id: number; kind: "result"; palette: ArtworkPalette | null }
  | { id: number; kind: "error"; message: string };

const requests = new Map<number, AbortController>();
const edge = ARTWORK_SAMPLE_EDGE;
const canvas = new OffscreenCanvas(edge, edge);
const context = canvas.getContext("2d", { colorSpace: "srgb", willReadFrequently: true });

self.onmessage = ({ data }: MessageEvent<PaletteCommand>) => {
  if (data.kind === "cancel") {
    requests.get(data.id)?.abort();
    return;
  }
  void run(data.id, data.url);
};

async function run(id: number, url: string): Promise<void> {
  const controller = new AbortController();
  requests.set(id, controller);
  try {
    const palette = await readPalette(url, controller.signal);
    if (!controller.signal.aborted) self.postMessage({ id, kind: "result", palette } satisfies PaletteReply);
  } catch (error) {
    if (controller.signal.aborted) return;
    const message = error instanceof Error ? error.message : "Artwork extraction failed";
    self.postMessage({ id, kind: "error", message } satisfies PaletteReply);
  } finally {
    requests.delete(id);
  }
}

async function readPalette(url: string, signal: AbortSignal): Promise<ArtworkPalette | null> {
  if (!context) throw new Error("Missing sRGB canvas context");
  const response = await fetchArtwork(url, signal);
  if (response.status === 404 || response.status === 410) return null;
  if (!response.ok) throw new Error(`Artwork HTTP ${response.status}`);
  const blob = await response.blob();
  signal.throwIfAborted();
  const bitmap = await createImageBitmap(blob, { imageOrientation: "from-image" });
  try {
    signal.throwIfAborted();
    // Match the centered object-fit: cover used by the square playback image.
    const size = Math.min(bitmap.width, bitmap.height);
    if (size < 1) throw new Error("Empty artwork bitmap");
    context.clearRect(0, 0, edge, edge);
    context.imageSmoothingQuality = "medium";
    context.drawImage(bitmap, (bitmap.width - size) / 2, (bitmap.height - size) / 2, size, size, 0, 0, edge, edge);
    return analyzeArtwork(context.getImageData(0, 0, edge, edge).data, edge);
  } finally {
    bitmap.close();
  }
}

async function fetchArtwork(url: string, signal: AbortSignal): Promise<Response> {
  try {
    return await fetch(url, { mode: "cors", signal });
  } catch (error) {
    if (signal.aborted || !(error instanceof TypeError)) throw error;
    // A no-CORS image may already occupy this URL in the HTTP cache. Revalidate it once.
    return fetch(url, { mode: "cors", cache: "reload", signal });
  }
}
