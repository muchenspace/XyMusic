import type { ArtworkPalette } from "../../domain/artworkPalette";
import type { CancellationToken } from "./Cancellation";

export type ArtworkCancellation = Pick<CancellationToken, "aborted" | "onAbort">;

/** Null means the asset is absent or contains no visible pixels. Failures reject. */
export interface ArtworkPaletteExtractor {
  extract(url: string, cancellation: ArtworkCancellation): Promise<ArtworkPalette | null>;
  dispose(): void;
}
