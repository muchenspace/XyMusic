import type { ArtworkPalette } from "../../domain/artworkPalette";

export interface ArtworkPaletteExtractor {
  extract(url: string, signal?: AbortSignal): Promise<ArtworkPalette | null>;
}
