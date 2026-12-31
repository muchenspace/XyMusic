import type { Lyrics } from "../../domain/music";
import { buildLyrics, type LyricResource } from "./LyricsParser";

export interface DecodeRequest {
  trackId: string;
  resource: LyricResource;
}

export type DecodeResult = { lyrics: Lyrics | null } | { error: string };

self.onmessage = ({ data }: MessageEvent<DecodeRequest>) => {
  try {
    self.postMessage({ lyrics: buildLyrics(data.trackId, data.resource) } satisfies DecodeResult);
  } catch (cause) {
    self.postMessage({ error: cause instanceof Error ? cause.message : String(cause) } satisfies DecodeResult);
  }
};
