import type { RgbColor } from "./perceptualColor";

export const ARTWORK_SAMPLE_EDGE = 64;
export const MAX_ARTWORK_COLORS = 3;

export interface ArtworkSwatch {
  readonly color: RgbColor;
  /** Fraction of the visible, alpha-weighted artwork represented by this swatch. */
  readonly weight: number;
}

export type ArtworkPalette =
  | readonly [ArtworkSwatch]
  | readonly [ArtworkSwatch, ArtworkSwatch]
  | readonly [ArtworkSwatch, ArtworkSwatch, ArtworkSwatch];

/** Also used when crossing the worker boundary, where structured cloning removes freezes. */
export function artworkPalette(swatches: readonly ArtworkSwatch[]): ArtworkPalette {
  let total = 0;
  let previous = 1;
  if (swatches.length < 1 || swatches.length > MAX_ARTWORK_COLORS) throw new RangeError("Invalid palette size");
  const colors = swatches.map(({ color: { r, g, b }, weight }) => {
    if (![r, g, b].every(c => Number.isInteger(c) && c >= 0 && c <= 255)) throw new RangeError("Invalid sRGB");
    if (!(weight > 0 && weight <= previous)) throw new RangeError("Unsorted or invalid artwork weights");
    previous = weight;
    total += weight;
    return Object.freeze({ color: Object.freeze({ r, g, b }), weight });
  });
  if (Math.abs(total - 1) > 1e-6) throw new RangeError("Artwork weights must sum to one");
  const [first, second, third] = colors;
  if (third) return Object.freeze([first, second, third] as const);
  if (second) return Object.freeze([first, second] as const);
  return Object.freeze([first] as const);
}
