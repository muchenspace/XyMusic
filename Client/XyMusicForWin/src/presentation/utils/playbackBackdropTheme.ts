import type { ArtworkPalette } from "../../domain/artworkPalette";
import { oklchToSrgb, rgbToOklch, type OklchColor, type RgbColor } from "../../domain/perceptualColor";

export type PlaybackThemeScheme = "dark" | "light";

export interface PlaybackBackdropColors {
  readonly base: string;
  readonly start: string;
  readonly center: string;
  readonly highlight: string;
  readonly end: string;
  readonly glow: string;
  readonly flowPrimary: string;
  readonly flowAccent: string;
  readonly flowHighlight: string;
  readonly secondaryWeight: number;
  readonly accentWeight: number;
}

export interface PlaybackBackdropLayout {
  readonly angleDeg: number;
  readonly orb1X: number;
  readonly orb1Y: number;
  readonly orb2X: number;
  readonly orb2Y: number;
}

// Very low chroma is unstable under 8-bit quantization. Ease it to neutral instead of amplifying it.
function tone(source: OklchColor, lightness: number, scale: number, limit: number): RgbColor {
  const chroma = Math.min(limit, source.c * scale * clamp((source.c - 0.006) / 0.01, 0, 1));
  return oklchToSrgb({ l: lightness, c: chroma, h: source.h });
}

/** Dark and light surfaces share source hues. A missing color contributes exactly zero. */
export function resolvePlaybackBackdropTheme(palette: ArtworkPalette, scheme: PlaybackThemeScheme): PlaybackBackdropColors {
  const light = scheme === "light";
  const main = rgbToOklch(palette[0].color);
  const second = palette[1] ? rgbToOklch(palette[1].color) : main;
  const third = palette[2] ? rgbToOklch(palette[2].color) : main;
  const secondaryWeight = palette[1]?.weight ?? 0;
  const accentWeight = palette[2]?.weight ?? 0;
  const start = light ? tone(main, 0.865, 0.80, 0.11) : tone(main, 0.42, 0.86, 0.125);
  const center = light ? tone(main, 0.915, 0.46, 0.056) : tone(main, 0.245, 0.58, 0.08);
  const end = light ? tone(main, 0.965, 0.22, 0.022) : tone(main, 0.115, 0.26, 0.028);
  const glow = light ? tone(second, 0.865, 0.80, 0.11) : tone(second, 0.42, 0.86, 0.125);
  const highlight = light ? tone(third, 0.875, 0.72, 0.095) : tone(third, 0.355, 0.78, 0.112);
  return {
    base: rgbToHex(end),
    start: rgbToHex(start),
    center: rgbToHex(center),
    end: rgbToHex(end),
    glow: rgbToRgba(glow, secondaryWeight * 1.8),
    highlight: rgbToRgba(highlight, accentWeight * 2.7),
    flowPrimary: rgbToHex(light ? tone(main, 0.71, 1, 0.22) : tone(main, 0.49, 1, 0.23)),
    flowAccent: rgbToHex(light ? tone(second, 0.76, 0.95, 0.21) : tone(second, 0.41, 0.95, 0.22)),
    flowHighlight: rgbToHex(light ? tone(third, 0.86, 0.85, 0.16) : tone(third, 0.51, 0.85, 0.19)),
    secondaryWeight,
    accentWeight,
  };
}

export function resolvePlaybackSurfaceTint(palette: ArtworkPalette | null, scheme: PlaybackThemeScheme): string | null {
  if (!palette) return null;
  const main = rgbToOklch(palette[0].color);
  return rgbToHex(scheme === "dark"
    ? tone(main, 0.185 + 0.06 * main.l, 0.32, 0.04)
    : tone(main, 0.918 + 0.036 * main.l, 0.28, 0.036));
}

/**
 * Generates an organic randomized gradient path whose accent light pools stay anchored to the
 * colorful `start` hemisphere while keeping the opposite `end` pole clean and unobstructed.
 * When `previousAngleDeg` is provided, the new axis rotates by 85..275 deg so every track
 * switch produces a visibly fresh gradient sweep.
 */
export function createPlaybackBackdropLayout(
  previousAngleDeg?: number | null,
  random: () => number = Math.random,
): PlaybackBackdropLayout {
  const sample = (): number => clamp(random(), 0, 0.999999);
  const angleDeg = typeof previousAngleDeg === "number" && Number.isFinite(previousAngleDeg)
    ? Math.round(((previousAngleDeg + 85 + sample() * 190) % 360 + 360) % 360) % 360
    : Math.round(sample() * 360) % 360;

  // In CSS linear-gradient(A deg, start 0%, end 100%), the 0% start pole sits at
  // (-sin(A), +cos(A)) from canvas center. Keep both glows on the start hemisphere.
  const placeOnStartSide = (deg: number, minRadius: number, maxRadius: number): readonly [number, number] => {
    const rad = (deg * Math.PI) / 180;
    const radius = minRadius + sample() * (maxRadius - minRadius);
    const x = Math.round(clamp(50 - Math.sin(rad) * radius, 8, 92));
    const y = Math.round(clamp(50 + Math.cos(rad) * radius, 10, 90));
    return [x, y];
  };

  const primaryDeg = angleDeg + (sample() * 36 - 18);
  const sideSign = sample() < 0.5 ? -1 : 1;
  const companionDeg = angleDeg + sideSign * (52 + sample() * 18);

  const [orb1X, orb1Y] = placeOnStartSide(primaryDeg, 32, 44);
  const [orb2X, orb2Y] = placeOnStartSide(companionDeg, 30, 42);

  return {
    angleDeg,
    orb1X,
    orb1Y,
    orb2X,
    orb2Y,
  };
}

export function rgbToHex(color: RgbColor): string {
  return `#${toHexByte(color.r)}${toHexByte(color.g)}${toHexByte(color.b)}`;
}

export function hexToRgb(hex: string): RgbColor | null {
  const match = /^#?([0-9a-f]{6})$/iu.exec(hex.trim());
  if (!match) return null;
  const numeric = Number.parseInt(match[1]!, 16);
  return {
    r: (numeric >> 16) & 0xff,
    g: (numeric >> 8) & 0xff,
    b: numeric & 0xff,
  };
}

function rgbToRgba(color: RgbColor, alpha: number): string {
  return `rgba(${color.r}, ${color.g}, ${color.b}, ${clamp(alpha, 0, 1).toFixed(5)})`;
}

function clamp(value: number, minimum: number, maximum: number): number {
  if (!Number.isFinite(value)) return minimum;
  return Math.max(minimum, Math.min(maximum, value));
}

function clampByte(value: number): number {
  return Math.max(0, Math.min(255, value));
}

function toHexByte(value: number): string {
  return clampByte(Math.round(value)).toString(16).padStart(2, "0");
}
