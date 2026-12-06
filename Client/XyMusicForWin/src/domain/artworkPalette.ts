export interface RgbColor {
  readonly r: number;
  readonly g: number;
  readonly b: number;
}

export interface ArtworkPalette {
  readonly primary: RgbColor;
  readonly secondary: RgbColor;
  readonly highlight: RgbColor;
}

export type PlaybackThemeScheme = "dark" | "light";

export interface PlaybackBackdropColors {
  readonly base: string;
  readonly start: string;
  readonly center: string;
  readonly highlight: string;
  readonly end: string;
  readonly controls: string;
  readonly glow: string;
}

export interface OklchColor {
  readonly l: number;
  readonly c: number;
  readonly h: number;
}

interface QuantizedEntry {
  readonly r5: number;
  readonly g5: number;
  readonly b5: number;
  count: number;
  rSum: number;
  gSum: number;
  bSum: number;
}

interface ColorBox {
  entries: QuantizedEntry[];
  population: number;
  rMin: number;
  rMax: number;
  gMin: number;
  gMax: number;
  bMin: number;
  bMax: number;
}

interface Swatch {
  readonly color: RgbColor;
  readonly oklch: OklchColor;
  readonly population: number;
}

interface OklchStopConfig {
  readonly minL: number;
  readonly maxL: number;
  readonly chromaScale: number;
  readonly maxChroma: number;
  readonly minChromaFloor: number;
}

const MAX_QUANTIZED_BOXES = 16;
const MIN_OPAQUE_ALPHA = 128;
const ACHROMATIC_CHROMA_THRESHOLD = 0.012;
const NEUTRAL_CHROMA_THRESHOLD = 0.026;
const MEANINGFUL_CHROMA_THRESHOLD = 0.045;
const ANALOGOUS_MAX_HUE_GAP = 54;

export function extractArtworkPaletteFromPixels(
  pixels: Uint8ClampedArray,
  width: number,
  height: number,
): ArtworkPalette | null {
  if (!Number.isInteger(width) || !Number.isInteger(height) || width <= 0 || height <= 0) return null;
  const pixelCount = width * height;
  if (pixels.length < pixelCount * 4) return null;

  const buckets = new Map<number, QuantizedEntry>();
  let totalPopulation = 0;

  for (let index = 0; index < pixelCount; index += 1) {
    const offset = index * 4;
    const alpha = pixels[offset + 3]!;
    if (alpha < MIN_OPAQUE_ALPHA) continue;

    const r = pixels[offset]!;
    const g = pixels[offset + 1]!;
    const b = pixels[offset + 2]!;
    const r5 = r >> 3;
    const g5 = g >> 3;
    const b5 = b >> 3;
    const key = (r5 << 10) | (g5 << 5) | b5;

    let entry = buckets.get(key);
    if (!entry) {
      entry = { r5, g5, b5, count: 0, rSum: 0, gSum: 0, bSum: 0 };
      buckets.set(key, entry);
    }
    entry.count += 1;
    entry.rSum += r;
    entry.gSum += g;
    entry.bSum += b;
    totalPopulation += 1;
  }

  if (totalPopulation === 0) return null;

  const boxes = quantizeEntries(Array.from(buckets.values()), MAX_QUANTIZED_BOXES);
  const swatches = boxes.map(boxToSwatch).sort((left, right) => right.population - left.population);
  if (!swatches.length) return null;

  const primary = pickPrimarySwatch(swatches, totalPopulation);
  const isNeutralCover = isCoverPredominantlyNeutral(swatches, primary, totalPopulation);

  if (isNeutralCover) {
    const neutralHue = primary.oklch.h;
    const preservedChroma = primary.oklch.c < ACHROMATIC_CHROMA_THRESHOLD
      ? 0
      : Math.min(primary.oklch.c, 0.03);
    return {
      primary: oklchToSrgb({ l: primary.oklch.l, c: preservedChroma, h: neutralHue }),
      secondary: oklchToSrgb({
        l: clamp(primary.oklch.l - 0.07, 0.14, 0.88),
        c: preservedChroma * 0.88,
        h: neutralHue,
      }),
      highlight: oklchToSrgb({
        l: clamp(primary.oklch.l + 0.08, 0.2, 0.92),
        c: preservedChroma,
        h: neutralHue,
      }),
    };
  }

  const secondary = pickAnalogousSecondary(swatches, primary, totalPopulation);
  const highlight = pickAnalogousHighlight(swatches, primary, secondary, totalPopulation);

  return {
    primary: primary.color,
    secondary,
    highlight,
  };
}

export function resolvePlaybackBackdropTheme(
  palette: ArtworkPalette,
  scheme: PlaybackThemeScheme,
): PlaybackBackdropColors {
  const primaryOklch = rgbToOklch(palette.primary);
  const secondaryOklch = harmonizeTowardPrimary(primaryOklch, rgbToOklch(palette.secondary), 38);
  const highlightOklch = harmonizeTowardPrimary(primaryOklch, rgbToOklch(palette.highlight), 48);
  const companionOklch = blendOklch(secondaryOklch, primaryOklch, 0.35);

  if (scheme === "dark") {
    const start = calibrateOklchTone(primaryOklch, "dark", {
      minL: 0.28,
      maxL: 0.34,
      chromaScale: 0.48,
      maxChroma: 0.076,
      minChromaFloor: 0.018,
    });
    const center = calibrateOklchTone(secondaryOklch, "dark", {
      minL: 0.22,
      maxL: 0.27,
      chromaScale: 0.42,
      maxChroma: 0.058,
      minChromaFloor: 0.014,
    });
    const highlight = calibrateOklchTone(highlightOklch, "dark", {
      minL: 0.33,
      maxL: 0.39,
      chromaScale: 0.54,
      maxChroma: 0.088,
      minChromaFloor: 0.02,
    });
    const end = calibrateOklchTone(companionOklch, "dark", {
      minL: 0.17,
      maxL: 0.21,
      chromaScale: 0.36,
      maxChroma: 0.044,
      minChromaFloor: 0.011,
    });

    return {
      base: rgbToHex(end),
      start: rgbToHex(start),
      center: rgbToHex(center),
      highlight: rgbToHex(highlight),
      end: rgbToHex(end),
      controls: "rgba(0, 0, 0, 0.16)",
      glow: rgbToRgba(highlight, 0.46),
    };
  }

  const start = calibrateOklchTone(primaryOklch, "light", {
    minL: 0.85,
    maxL: 0.89,
    chromaScale: 0.34,
    maxChroma: 0.054,
    minChromaFloor: 0.015,
  });
  const center = calibrateOklchTone(secondaryOklch, "light", {
    minL: 0.88,
    maxL: 0.915,
    chromaScale: 0.28,
    maxChroma: 0.042,
    minChromaFloor: 0.012,
  });
  const highlight = calibrateOklchTone(highlightOklch, "light", {
    minL: 0.91,
    maxL: 0.945,
    chromaScale: 0.38,
    maxChroma: 0.06,
    minChromaFloor: 0.016,
  });
  const end = calibrateOklchTone(companionOklch, "light", {
    minL: 0.86,
    maxL: 0.9,
    chromaScale: 0.25,
    maxChroma: 0.036,
    minChromaFloor: 0.01,
  });

  return {
    base: rgbToHex(end),
    start: rgbToHex(start),
    center: rgbToHex(center),
    highlight: rgbToHex(highlight),
    end: rgbToHex(end),
    controls: "rgba(255, 255, 255, 0.24)",
    glow: rgbToRgba(highlight, 0.5),
  };
}

export function rgbToOklch(color: RgbColor): OklchColor {
  const r = srgbChannelToLinear(color.r);
  const g = srgbChannelToLinear(color.g);
  const b = srgbChannelToLinear(color.b);

  const l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
  const m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
  const s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);

  const okL = 0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s;
  const okA = 1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s;
  const okB = 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s;

  const c = Math.hypot(okA, okB);
  const h = c < 1e-6 ? 0 : ((Math.atan2(okB, okA) * 180) / Math.PI + 360) % 360;
  return { l: clamp(okL, 0, 1), c, h };
}

export function oklchToSrgb(color: OklchColor): RgbColor {
  const targetL = clamp(color.l, 0, 1);
  const targetH = ((color.h % 360) + 360) % 360;
  const targetC = Math.max(0, color.c);

  const direct = oklchToLinearRgb(targetL, targetC, targetH);
  if (isInLinearSrgbGamut(direct)) return linearRgbToSrgb(direct);

  // Gamut-map by reducing chroma only, preserving perceptual lightness and hue.
  let low = 0;
  let high = targetC;
  let best = oklchToLinearRgb(targetL, 0, targetH);

  for (let iteration = 0; iteration < 16; iteration += 1) {
    const mid = (low + high) / 2;
    const candidate = oklchToLinearRgb(targetL, mid, targetH);
    if (isInLinearSrgbGamut(candidate)) {
      best = candidate;
      low = mid;
    } else {
      high = mid;
    }
  }

  return linearRgbToSrgb(best);
}

export function relativeLuminance(color: RgbColor): number {
  const r = srgbChannelToLinear(color.r);
  const g = srgbChannelToLinear(color.g);
  const b = srgbChannelToLinear(color.b);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

export function contrastRatio(left: RgbColor, right: RgbColor): number {
  const l1 = relativeLuminance(left);
  const l2 = relativeLuminance(right);
  const lighter = Math.max(l1, l2);
  const darker = Math.min(l1, l2);
  return (lighter + 0.05) / (darker + 0.05);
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

function quantizeEntries(entries: QuantizedEntry[], maxBoxes: number): ColorBox[] {
  const boxes: ColorBox[] = [createBox(entries)];

  while (boxes.length < maxBoxes) {
    let bestIndex = -1;
    let bestScore = 0;

    for (let index = 0; index < boxes.length; index += 1) {
      const box = boxes[index]!;
      if (box.entries.length <= 1) continue;
      const volume = Math.max(1, (box.rMax - box.rMin + 1) * (box.gMax - box.gMin + 1) * (box.bMax - box.bMin + 1));
      const score = volume * Math.sqrt(box.population);
      if (score > bestScore) {
        bestScore = score;
        bestIndex = index;
      }
    }

    if (bestIndex < 0) break;
    const split = splitBox(boxes[bestIndex]!);
    if (!split) break;
    boxes.splice(bestIndex, 1, split[0], split[1]);
  }

  return boxes;
}

function createBox(entries: QuantizedEntry[]): ColorBox {
  let population = 0;
  let rMin = 31;
  let rMax = 0;
  let gMin = 31;
  let gMax = 0;
  let bMin = 31;
  let bMax = 0;

  for (const entry of entries) {
    population += entry.count;
    if (entry.r5 < rMin) rMin = entry.r5;
    if (entry.r5 > rMax) rMax = entry.r5;
    if (entry.g5 < gMin) gMin = entry.g5;
    if (entry.g5 > gMax) gMax = entry.g5;
    if (entry.b5 < bMin) bMin = entry.b5;
    if (entry.b5 > bMax) bMax = entry.b5;
  }

  return { entries, population, rMin, rMax, gMin, gMax, bMin, bMax };
}

function splitBox(box: ColorBox): [ColorBox, ColorBox] | null {
  if (box.entries.length <= 1) return null;

  const rSpan = box.rMax - box.rMin;
  const gSpan = box.gMax - box.gMin;
  const bSpan = box.bMax - box.bMin;

  const sorted = [...box.entries];
  if (rSpan >= gSpan && rSpan >= bSpan) {
    sorted.sort((left, right) => left.r5 - right.r5);
  } else if (gSpan >= rSpan && gSpan >= bSpan) {
    sorted.sort((left, right) => left.g5 - right.g5);
  } else {
    sorted.sort((left, right) => left.b5 - right.b5);
  }

  const halfPopulation = box.population / 2;
  let accumulated = 0;
  let splitIndex = 1;

  for (let index = 0; index < sorted.length - 1; index += 1) {
    accumulated += sorted[index]!.count;
    splitIndex = index + 1;
    if (accumulated >= halfPopulation) break;
  }

  return [
    createBox(sorted.slice(0, splitIndex)),
    createBox(sorted.slice(splitIndex)),
  ];
}

function boxToSwatch(box: ColorBox): Swatch {
  let rSum = 0;
  let gSum = 0;
  let bSum = 0;
  for (const entry of box.entries) {
    rSum += entry.rSum;
    gSum += entry.gSum;
    bSum += entry.bSum;
  }
  const color: RgbColor = {
    r: clampByte(Math.round(rSum / box.population)),
    g: clampByte(Math.round(gSum / box.population)),
    b: clampByte(Math.round(bSum / box.population)),
  };
  return {
    color,
    oklch: rgbToOklch(color),
    population: box.population,
  };
}

function isExtremeBorderNoise(swatch: Swatch): boolean {
  return swatch.oklch.c < NEUTRAL_CHROMA_THRESHOLD && (swatch.oklch.l > 0.93 || swatch.oklch.l < 0.14);
}

function pickPrimarySwatch(swatches: readonly Swatch[], totalPopulation: number): Swatch {
  const nonExtreme = swatches.filter((swatch) => !isExtremeBorderNoise(swatch));
  const nonExtremePopulation = nonExtreme.reduce((sum, swatch) => sum + swatch.population, 0);
  const pool = nonExtremePopulation >= totalPopulation * 0.15 ? nonExtreme : swatches;
  const maxPoolPopulation = Math.max(1, ...pool.map((swatch) => swatch.population));

  let best = pool[0]!;
  let bestScore = -1;
  for (const swatch of pool) {
    const populationRatio = swatch.population / maxPoolPopulation;
    const chromaRatio = clamp(swatch.oklch.c / 0.18, 0, 1);
    const lightnessFit = 1 - Math.min(1, Math.abs(swatch.oklch.l - 0.56) / 0.56);
    const score = populationRatio * (0.68 + 0.27 * chromaRatio + 0.05 * lightnessFit);
    if (score > bestScore) {
      bestScore = score;
      best = swatch;
    }
  }
  return best;
}

function isCoverPredominantlyNeutral(
  swatches: readonly Swatch[],
  primary: Swatch,
  totalPopulation: number,
): boolean {
  if (primary.oklch.c >= 0.036) return false;
  const chromaticPopulation = swatches.reduce(
    (sum, swatch) => (swatch.oklch.c >= MEANINGFUL_CHROMA_THRESHOLD ? sum + swatch.population : sum),
    0,
  );
  return chromaticPopulation < totalPopulation * 0.12;
}

function pickAnalogousSecondary(
  swatches: readonly Swatch[],
  primary: Swatch,
  totalPopulation: number,
): RgbColor {
  const maxPopulation = Math.max(1, swatches[0]!.population);
  let best: Swatch | null = null;
  let bestScore = -1;

  for (const swatch of swatches) {
    if (swatch === primary) continue;
    if (swatch.population < totalPopulation * 0.06) continue;
    if (isExtremeBorderNoise(swatch)) continue;
    if (swatch.oklch.c < MEANINGFUL_CHROMA_THRESHOLD) continue;

    const hueGap = hueDistance(primary.oklch.h, swatch.oklch.h);
    if (hueGap > ANALOGOUS_MAX_HUE_GAP) continue;
    const lightGap = Math.abs(primary.oklch.l - swatch.oklch.l);
    if (hueGap < 8 && lightGap < 0.08) continue;

    const harmonyScore = 1 - Math.abs(hueGap - 22) / ANALOGOUS_MAX_HUE_GAP;
    const chromaScore = clamp(swatch.oklch.c / 0.18, 0, 1);
    const score = (swatch.population / maxPopulation) * 0.5 + harmonyScore * 0.3 + chromaScore * 0.2;
    if (score > bestScore) {
      bestScore = score;
      best = swatch;
    }
  }

  if (best) return best.color;
  return oklchToSrgb({
    l: clamp(primary.oklch.l - 0.08, 0.18, 0.84),
    c: primary.oklch.c * 0.9,
    h: (primary.oklch.h - 14 + 360) % 360,
  });
}

function pickAnalogousHighlight(
  swatches: readonly Swatch[],
  primary: Swatch,
  secondary: RgbColor,
  totalPopulation: number,
): RgbColor {
  const maxPopulation = Math.max(1, swatches[0]!.population);
  let best: Swatch | null = null;
  let bestScore = -1;

  for (const swatch of swatches) {
    if (swatch === primary) continue;
    if (swatch.population < totalPopulation * 0.04) continue;
    if (isExtremeBorderNoise(swatch)) continue;
    if (swatch.oklch.c < MEANINGFUL_CHROMA_THRESHOLD) continue;

    const hueGap = hueDistance(primary.oklch.h, swatch.oklch.h);
    if (hueGap > ANALOGOUS_MAX_HUE_GAP) continue;

    const lightnessFit = 1 - Math.min(1, Math.abs(swatch.oklch.l - 0.65) / 0.65);
    const chromaScore = clamp(swatch.oklch.c / 0.18, 0, 1);
    const score = chromaScore * 0.45 + lightnessFit * 0.35 + (swatch.population / maxPopulation) * 0.2;
    if (score > bestScore) {
      bestScore = score;
      best = swatch;
    }
  }

  if (best) return best.color;
  const fallback = rgbToOklch(mixRgb(primary.color, secondary, 0.25));
  return oklchToSrgb({
    l: clamp(fallback.l + 0.1, 0.28, 0.9),
    c: Math.min(fallback.c * 1.08, 0.2),
    h: (fallback.h + 16) % 360,
  });
}

function harmonizeTowardPrimary(
  primary: OklchColor,
  candidate: OklchColor,
  maxHueDelta: number,
): OklchColor {
  if (primary.c < ACHROMATIC_CHROMA_THRESHOLD) {
    return { l: candidate.l, c: 0, h: primary.h };
  }
  if (primary.c < NEUTRAL_CHROMA_THRESHOLD) {
    return { l: candidate.l, c: Math.min(candidate.c, primary.c), h: primary.h };
  }
  if (candidate.c < NEUTRAL_CHROMA_THRESHOLD) {
    return { l: candidate.l, c: primary.c * 0.72, h: primary.h };
  }
  const signedDelta = signedHueDelta(primary.h, candidate.h);
  const clampedDelta = clamp(signedDelta, -maxHueDelta, maxHueDelta);
  return {
    l: candidate.l,
    c: candidate.c,
    h: (primary.h + clampedDelta + 360) % 360,
  };
}

function calibrateOklchTone(
  source: OklchColor,
  scheme: PlaybackThemeScheme,
  config: OklchStopConfig,
): RgbColor {
  const isAchromatic = source.c < ACHROMATIC_CHROMA_THRESHOLD;
  const hue = scheme === "dark" && !isAchromatic
    ? warmShiftDarkYellowHue(source.h)
    : source.h;

  let chroma: number;
  if (isAchromatic) {
    chroma = 0;
  } else if (source.c < MEANINGFUL_CHROMA_THRESHOLD) {
    // Preserve authentic subtle sepia/slate temperature on low-chroma covers
    // without exaggerating noise or flattening them into dead gray.
    const lowRatio = (source.c - ACHROMATIC_CHROMA_THRESHOLD)
      / (MEANINGFUL_CHROMA_THRESHOLD - ACHROMATIC_CHROMA_THRESHOLD);
    const targetLowChroma = lerp(config.minChromaFloor * 0.45, config.minChromaFloor * 1.15, lowRatio);
    chroma = Math.min(config.maxChroma, targetLowChroma);
  } else {
    chroma = clamp(source.c * config.chromaScale, config.minChromaFloor, config.maxChroma);
  }

  const lightness = lerp(config.minL, config.maxL, clamp(source.l, 0, 1));
  return oklchToSrgb({ l: lightness, c: chroma, h: hue });
}

/**
 * Darkened sRGB yellow/yellow-green (OKLCH h ~ 74..118 deg) perceptually reads
 * as muddy olive/khaki. Nudge those hues warmly toward rich bronze-amber in
 * dark mode while leaving true forest greens (>= 124 deg) untouched.
 */
function warmShiftDarkYellowHue(hue: number): number {
  const normalized = ((hue % 360) + 360) % 360;
  if (normalized < 72 || normalized > 122) return normalized;

  // Peak warm-shift around pure yellow (98 deg), tapering smoothly to 0 at edges.
  const center = 98;
  const halfWidth = normalized <= center ? center - 72 : 122 - center;
  const weight = Math.max(0, 1 - Math.abs(normalized - center) / halfWidth);
  const smoothWeight = weight * weight * (3 - 2 * weight);
  return (normalized - 32 * smoothWeight + 360) % 360;
}

function blendOklch(first: OklchColor, second: OklchColor, weightSecond: number): OklchColor {
  const t = clamp(weightSecond, 0, 1);
  const hue = first.c < NEUTRAL_CHROMA_THRESHOLD
    ? second.h
    : second.c < NEUTRAL_CHROMA_THRESHOLD
      ? first.h
      : (first.h + signedHueDelta(first.h, second.h) * t + 360) % 360;
  return {
    l: lerp(first.l, second.l, t),
    c: lerp(first.c, second.c, t),
    h: hue,
  };
}

function oklchToLinearRgb(okL: number, okC: number, okH: number): [number, number, number] {
  const radians = (okH * Math.PI) / 180;
  const okA = okC * Math.cos(radians);
  const okB = okC * Math.sin(radians);

  const l_ = okL + 0.3963377774 * okA + 0.2158037573 * okB;
  const m_ = okL - 0.1055613458 * okA - 0.0638541728 * okB;
  const s_ = okL - 0.0894841775 * okA - 1.291485548 * okB;

  const l = l_ * l_ * l_;
  const m = m_ * m_ * m_;
  const s = s_ * s_ * s_;

  return [
    +4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
    -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
    -0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s,
  ];
}

function isInLinearSrgbGamut([r, g, b]: readonly [number, number, number]): boolean {
  const epsilon = 1e-4;
  return r >= -epsilon && r <= 1 + epsilon
    && g >= -epsilon && g <= 1 + epsilon
    && b >= -epsilon && b <= 1 + epsilon;
}

function linearRgbToSrgb([r, g, b]: readonly [number, number, number]): RgbColor {
  return {
    r: linearChannelToSrgbByte(r),
    g: linearChannelToSrgbByte(g),
    b: linearChannelToSrgbByte(b),
  };
}

function linearChannelToSrgbByte(linear: number): number {
  const clamped = clamp(linear, 0, 1);
  const encoded = clamped <= 0.0031308
    ? 12.92 * clamped
    : 1.055 * (clamped ** (1 / 2.4)) - 0.055;
  return clampByte(Math.round(encoded * 255));
}

function mixRgb(first: RgbColor, second: RgbColor, weightSecond: number): RgbColor {
  const t = clamp(weightSecond, 0, 1);
  return {
    r: clampByte(Math.round(lerp(first.r, second.r, t))),
    g: clampByte(Math.round(lerp(first.g, second.g, t))),
    b: clampByte(Math.round(lerp(first.b, second.b, t))),
  };
}

function rgbToRgba(color: RgbColor, alpha: number): string {
  return `rgba(${color.r}, ${color.g}, ${color.b}, ${clamp(alpha, 0, 1).toFixed(2)})`;
}

function hueDistance(left: number, right: number): number {
  return Math.abs(signedHueDelta(left, right));
}

function signedHueDelta(from: number, to: number): number {
  let diff = ((to - from) % 360 + 540) % 360 - 180;
  if (diff === -180) diff = 180;
  return diff;
}

function srgbChannelToLinear(channel: number): number {
  const normalized = clamp(channel / 255, 0, 1);
  return normalized <= 0.04045 ? normalized / 12.92 : ((normalized + 0.055) / 1.055) ** 2.4;
}

function clamp(value: number, minimum: number, maximum: number): number {
  if (!Number.isFinite(value)) return minimum;
  return Math.max(minimum, Math.min(maximum, value));
}

function clampByte(value: number): number {
  return Math.max(0, Math.min(255, value));
}

function lerp(start: number, end: number, amount: number): number {
  return start + (end - start) * amount;
}

function toHexByte(value: number): string {
  return clampByte(Math.round(value)).toString(16).padStart(2, "0");
}
