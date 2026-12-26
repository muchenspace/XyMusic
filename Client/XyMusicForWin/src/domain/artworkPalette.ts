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
  readonly glow: string;
  readonly flowPrimary: string;
  readonly flowAccent: string;
  readonly flowHighlight: string;
}

export interface PlaybackBackdropLayout {
  readonly angleDeg: number;
  readonly orb1X: number;
  readonly orb1Y: number;
  readonly orb2X: number;
  readonly orb2Y: number;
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

interface SwatchSample {
  readonly color: RgbColor;
  readonly oklch: OklchColor;
  readonly proportion: number;
}

interface HueCluster {
  readonly anchorHue: number;
  readonly members: readonly SwatchSample[];
  readonly proportion: number;
  readonly representative: SwatchSample;
  readonly score: number;
}

interface OklchStopConfig {
  readonly lightness: number;
  readonly chromaScale: number;
  readonly maxChroma: number;
}

const MAX_QUANTIZED_BOXES = 24;
const MIN_OPAQUE_ALPHA = 128;
const ACHROMATIC_CHROMA_THRESHOLD = 0.012;
const MIN_CHROMATIC_SWATCH_CHROMA = 0.018;
const LOW_CHROMA_ANALOGOUS_CUTOFF = 0.036;
const MIN_CHROMATIC_CLUSTER_PROPORTION = 0.08;
const CLUSTER_HUE_RADIUS_DEG = 22;
const SCORE_PROPORTION_WEIGHT = 0.7;
const SCORE_CHROMA_WEIGHT = 0.3;
const TARGET_EFFECTIVE_CHROMA = 0.16;
const CHROMA_SCORE_AT_TARGET = 0.85;
const MIN_GAMUT_ENVELOPE = 0.38;
const MAX_EFFECTIVE_CHROMA = 0.32;
const SECONDARY_HUE_DELTA_DEG = 25;
const SECONDARY_HARMONIOUS_MAX_DELTA_DEG = 95;
const SECONDARY_MIN_PROPORTION = 0.12;
const SECONDARY_MIN_PRIMARY_RATIO = 0.35;
const SECONDARY_OPPOSING_MIN_PROPORTION = 0.22;
const MIN_HUE_SEPARATION_DEG = 24;
const ANALOGOUS_SECONDARY_SHIFT_DEG = 24;
const ANALOGOUS_HIGHLIGHT_SHIFT_DEG = 38;
const YELLOW_ZONE_MIN_DEG = 66;
const YELLOW_ZONE_MAX_DEG = 128;

const LIGHT_BACKDROP_START: OklchStopConfig = { lightness: 0.865, chromaScale: 0.8, maxChroma: 0.11 };
const LIGHT_BACKDROP_CENTER: OklchStopConfig = { lightness: 0.915, chromaScale: 0.46, maxChroma: 0.056 };
const LIGHT_BACKDROP_HIGHLIGHT: OklchStopConfig = { lightness: 0.875, chromaScale: 0.72, maxChroma: 0.095 };
const LIGHT_BACKDROP_END: OklchStopConfig = { lightness: 0.965, chromaScale: 0.22, maxChroma: 0.022 };

const DARK_BACKDROP_START: OklchStopConfig = { lightness: 0.42, chromaScale: 0.86, maxChroma: 0.125 };
const DARK_BACKDROP_CENTER: OklchStopConfig = { lightness: 0.245, chromaScale: 0.58, maxChroma: 0.08 };
const DARK_BACKDROP_HIGHLIGHT: OklchStopConfig = { lightness: 0.355, chromaScale: 0.78, maxChroma: 0.112 };
const DARK_BACKDROP_END: OklchStopConfig = { lightness: 0.115, chromaScale: 0.26, maxChroma: 0.028 };

// Vivid luminous orb stops: distinct glowing pools over the directional base gradient.
const LIGHT_FLOW_PRIMARY: OklchStopConfig = { lightness: 0.71, chromaScale: 1.65, maxChroma: 0.22 };
const LIGHT_FLOW_ACCENT: OklchStopConfig = { lightness: 0.76, chromaScale: 1.55, maxChroma: 0.21 };
const LIGHT_FLOW_HIGHLIGHT: OklchStopConfig = { lightness: 0.86, chromaScale: 1.25, maxChroma: 0.16 };
const DARK_FLOW_PRIMARY: OklchStopConfig = { lightness: 0.49, chromaScale: 1.7, maxChroma: 0.23 };
const DARK_FLOW_ACCENT: OklchStopConfig = { lightness: 0.41, chromaScale: 1.6, maxChroma: 0.22 };
const DARK_FLOW_HIGHLIGHT: OklchStopConfig = { lightness: 0.51, chromaScale: 1.4, maxChroma: 0.19 };

const SURFACE_TINT_DARK_LIGHTNESS = 0.225;
const SURFACE_TINT_DARK_CHROMA_SCALE = 0.32;
const SURFACE_TINT_DARK_MAX_CHROMA = 0.04;
const SURFACE_TINT_LIGHT_LIGHTNESS = 0.942;
const SURFACE_TINT_LIGHT_CHROMA_SCALE = 0.28;
const SURFACE_TINT_LIGHT_MAX_CHROMA = 0.036;
const SURFACE_MONO_DARK_MIN_L = 0.185;
const SURFACE_MONO_DARK_MAX_L = 0.245;
const SURFACE_MONO_LIGHT_MIN_L = 0.918;
const SURFACE_MONO_LIGHT_MAX_L = 0.954;

/**
 * Extracts perceptually true ambient colors from raw RGBA pixels in OKLCH space.
 * Nearby hues are clustered before scoring with an area-dominant 70/30 additive model so
 * large pastel/muted backgrounds stay primary over small vivid accents, while pure neutral
 * borders are skipped and monochrome covers remain cleanly neutral.
 */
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
  const samples = boxes
    .map((box) => boxToSample(box, totalPopulation))
    .sort((left, right) => right.proportion - left.proportion);
  if (!samples.length) return null;

  const chromaticSamples = samples.filter((sample) => sample.oklch.c >= MIN_CHROMATIC_SWATCH_CHROMA);
  const clusters = clusterChromaticSamples(chromaticSamples);
  const meaningfulClusters = clusters.filter((cluster) => cluster.proportion >= MIN_CHROMATIC_CLUSTER_PROPORTION);

  if (!meaningfulClusters.length) {
    const dominant = samples[0]!;
    const preservedChroma = dominant.oklch.c < ACHROMATIC_CHROMA_THRESHOLD
      ? 0
      : Math.min(dominant.oklch.c, 0.016);
    const neutralColor = oklchToSrgb({ l: dominant.oklch.l, c: preservedChroma, h: dominant.oklch.h });
    return {
      primary: neutralColor,
      secondary: neutralColor,
      highlight: neutralColor,
    };
  }

  const scoredClusters = scoreClusters(meaningfulClusters);
  const primaryCluster = scoredClusters.reduce((best, candidate) => (
    candidate.score > best.score ? candidate : best
  ));
  const secondaryCluster = selectSecondaryCluster(primaryCluster, scoredClusters);
  const highlightSample = selectHighlightSample(primaryCluster, secondaryCluster);

  return {
    primary: primaryCluster.representative.color,
    secondary: (secondaryCluster ?? primaryCluster).representative.color,
    highlight: highlightSample.color,
  };
}

/**
 * Derives perceptually balanced full-screen playback backdrop stops in OKLCH space with
 * smooth analogous hue depth and guaranteed WCAG AAA typography contrast in both themes.
 */
export function resolvePlaybackBackdropTheme(
  palette: ArtworkPalette,
  scheme: PlaybackThemeScheme,
): PlaybackBackdropColors {
  const anchor = resolvePrimaryAnchor(palette);
  const rawSecondary = rgbToOklch(palette.secondary);
  const rawHighlight = rgbToOklch(palette.highlight);
  const secondaryOklch = harmonizeAnalogousHue(anchor, rawSecondary, ANALOGOUS_SECONDARY_SHIFT_DEG);
  const highlightOklch = harmonizeAnalogousHue(anchor, rawHighlight, ANALOGOUS_HIGHLIGHT_SHIFT_DEG);
  const accent = resolveDistinctFlowTone(anchor, rawSecondary, -28);
  const shine = resolveDistinctFlowTone(anchor, rawHighlight, 42, accent);

  if (scheme === "dark") {
    const start = mapOklchStop(anchor, "dark", DARK_BACKDROP_START);
    const center = mapOklchStop(secondaryOklch, "dark", DARK_BACKDROP_CENTER);
    const highlight = mapOklchStop(highlightOklch, "dark", DARK_BACKDROP_HIGHLIGHT);
    const end = mapOklchStop(anchor, "dark", DARK_BACKDROP_END);

    return {
      base: rgbToHex(end),
      start: rgbToHex(start),
      center: rgbToHex(center),
      highlight: rgbToHex(highlight),
      end: rgbToHex(end),
      glow: rgbToRgba(start, 0.56),
      flowPrimary: rgbToHex(mapOklchStop(anchor, scheme, DARK_FLOW_PRIMARY)),
      flowAccent: rgbToHex(mapOklchStop(accent, scheme, DARK_FLOW_ACCENT)),
      flowHighlight: rgbToHex(mapOklchStop(shine, scheme, DARK_FLOW_HIGHLIGHT)),
    };
  }

  const start = mapOklchStop(anchor, "light", LIGHT_BACKDROP_START);
  const center = mapOklchStop(secondaryOklch, "light", LIGHT_BACKDROP_CENTER);
  const highlight = mapOklchStop(highlightOklch, "light", LIGHT_BACKDROP_HIGHLIGHT);
  const end = mapOklchStop(secondaryOklch, "light", LIGHT_BACKDROP_END);

  return {
    base: rgbToHex(end),
    start: rgbToHex(start),
    center: rgbToHex(center),
    highlight: rgbToHex(highlight),
    end: rgbToHex(end),
    glow: rgbToRgba(start, 0.54),
    flowPrimary: rgbToHex(mapOklchStop(anchor, scheme, LIGHT_FLOW_PRIMARY)),
    flowAccent: rgbToHex(mapOklchStop(accent, scheme, LIGHT_FLOW_ACCENT)),
    flowHighlight: rgbToHex(mapOklchStop(shine, scheme, LIGHT_FLOW_HIGHLIGHT)),
  };
}

/**
 * Resolves a restrained cover-tinted surface color for compact mini-player windows.
 * Monochrome covers map to clean neutral silver/graphite scaled by artwork lightness
 * rather than falling back flatly to the page background.
 */
export function resolvePlaybackSurfaceTint(
  palette: ArtworkPalette | null | undefined,
  scheme: PlaybackThemeScheme,
): string | null {
  if (!palette) return null;
  const anchor = resolveChromaticAnchor(palette, MIN_CHROMATIC_SWATCH_CHROMA);
  if (!anchor) {
    const primaryL = clamp(rgbToOklch(palette.primary).l, 0, 1);
    const neutralL = scheme === "dark"
      ? SURFACE_MONO_DARK_MIN_L + (SURFACE_MONO_DARK_MAX_L - SURFACE_MONO_DARK_MIN_L) * primaryL
      : SURFACE_MONO_LIGHT_MIN_L + (SURFACE_MONO_LIGHT_MAX_L - SURFACE_MONO_LIGHT_MIN_L) * primaryL;
    return rgbToHex(oklchToSrgb({ l: neutralL, c: 0, h: 0 }));
  }

  const perceptualChroma = effectiveChroma(anchor);
  const hue = scheme === "dark" ? warmShiftDarkYellowHue(anchor.h) : anchor.h;
  const tinted = scheme === "dark"
    ? oklchToSrgb({
      l: SURFACE_TINT_DARK_LIGHTNESS,
      c: Math.min(perceptualChroma * SURFACE_TINT_DARK_CHROMA_SCALE, SURFACE_TINT_DARK_MAX_CHROMA),
      h: hue,
    })
    : oklchToSrgb({
      l: SURFACE_TINT_LIGHT_LIGHTNESS,
      c: Math.min(perceptualChroma * SURFACE_TINT_LIGHT_CHROMA_SCALE, SURFACE_TINT_LIGHT_MAX_CHROMA),
      h: hue,
    });
  return rgbToHex(tinted);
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
    ? Math.round(((previousAngleDeg + 85 + sample() * 190) % 360 + 360) % 360)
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

function boxToSample(box: ColorBox, totalPopulation: number): SwatchSample {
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
    proportion: box.population / totalPopulation,
  };
}

function clusterChromaticSamples(samples: readonly SwatchSample[]): HueCluster[] {
  if (!samples.length) return [];
  const groups: SwatchSample[][] = [];
  const anchors: number[] = [];

  for (const sample of samples) {
    let matchedIndex = -1;
    let bestDistance = Number.POSITIVE_INFINITY;
    for (let index = 0; index < anchors.length; index += 1) {
      const distance = hueDistance(anchors[index]!, sample.oklch.h);
      if (distance <= CLUSTER_HUE_RADIUS_DEG && distance < bestDistance) {
        bestDistance = distance;
        matchedIndex = index;
      }
    }
    if (matchedIndex >= 0) {
      groups[matchedIndex]!.push(sample);
    } else {
      anchors.push(sample.oklch.h);
      groups.push([sample]);
    }
  }

  return groups.map((members, index) => {
    const clusterProportion = members.reduce((sum, member) => sum + member.proportion, 0);
    const representative = weightedClusterRepresentative(members, clusterProportion);
    return {
      anchorHue: anchors[index]!,
      members,
      proportion: clusterProportion,
      representative,
      score: 0,
    };
  });
}

function weightedClusterRepresentative(
  members: readonly SwatchSample[],
  clusterProportion: number,
): SwatchSample {
  if (members.length === 1) return members[0]!;
  let sumL = 0;
  let sumA = 0;
  let sumB = 0;
  let weightSum = 0;

  for (const member of members) {
    const weight = member.proportion;
    const rad = (member.oklch.h * Math.PI) / 180;
    sumL += member.oklch.l * weight;
    sumA += member.oklch.c * Math.cos(rad) * weight;
    sumB += member.oklch.c * Math.sin(rad) * weight;
    weightSum += weight;
  }

  const invWeight = 1 / Math.max(weightSum, 1e-6);
  const meanL = clamp(sumL * invWeight, 0, 1);
  const meanA = sumA * invWeight;
  const meanB = sumB * invWeight;
  const meanC = Math.hypot(meanA, meanB);
  const meanH = meanC < 1e-6 ? 0 : ((Math.atan2(meanB, meanA) * 180) / Math.PI + 360) % 360;
  const meanOklch: OklchColor = { l: meanL, c: meanC, h: meanH };
  return {
    color: oklchToSrgb(meanOklch),
    oklch: meanOklch,
    proportion: clusterProportion,
  };
}

function scoreClusters(clusters: readonly HueCluster[]): HueCluster[] {
  const totalChromaticProportion = Math.max(
    clusters.reduce((sum, cluster) => sum + cluster.proportion, 0),
    1e-6,
  );
  return clusters.map((cluster) => {
    const chromaticShare = clamp(cluster.proportion / totalChromaticProportion, 0, 1);
    return {
      ...cluster,
      score: additiveClusterScore(cluster.representative.oklch, chromaticShare),
    };
  });
}

function additiveClusterScore(oklch: OklchColor, chromaticShare: number): number {
  const perceptualChroma = effectiveChroma(oklch);
  const chromaScore = perceptualChroma <= TARGET_EFFECTIVE_CHROMA
    ? (perceptualChroma / TARGET_EFFECTIVE_CHROMA) * CHROMA_SCORE_AT_TARGET
    : CHROMA_SCORE_AT_TARGET
      + clamp((perceptualChroma - TARGET_EFFECTIVE_CHROMA) / TARGET_EFFECTIVE_CHROMA, 0, 1)
      * (1 - CHROMA_SCORE_AT_TARGET);
  return SCORE_PROPORTION_WEIGHT * chromaticShare + SCORE_CHROMA_WEIGHT * chromaScore;
}

function selectSecondaryCluster(primary: HueCluster, clusters: readonly HueCluster[]): HueCluster | null {
  let best: HueCluster | null = null;
  for (const candidate of clusters) {
    if (candidate === primary) continue;
    const hueDelta = hueDistance(primary.anchorHue, candidate.anchorHue);
    const meetsBaseShare = candidate.proportion >= SECONDARY_MIN_PROPORTION
      && candidate.proportion >= primary.proportion * SECONDARY_MIN_PRIMARY_RATIO;
    const isHarmoniousOrLargeSplit = hueDelta <= SECONDARY_HARMONIOUS_MAX_DELTA_DEG
      || candidate.proportion >= SECONDARY_OPPOSING_MIN_PROPORTION;
    if (!meetsBaseShare || hueDelta < SECONDARY_HUE_DELTA_DEG || !isHarmoniousOrLargeSplit) continue;
    if (!best || candidate.score > best.score) best = candidate;
  }
  return best;
}

function selectHighlightSample(primary: HueCluster, secondary: HueCluster | null): SwatchSample {
  const pool = secondary ? [...primary.members, ...secondary.members] : primary.members;
  return pool.reduce((best, candidate) => {
    const bestWeight = best.proportion * (0.7 + best.oklch.l * 0.65);
    const candidateWeight = candidate.proportion * (0.7 + candidate.oklch.l * 0.65);
    return candidateWeight > bestWeight ? candidate : best;
  });
}

/**
 * Normalizes raw OKLCH chroma relative to the approximate sRGB gamut envelope at the swatch's
 * original lightness so pastel covers (e.g. bright mint-cyan near L=0.88) retain their true
 * perceived vividness when remapped into darker or lighter UI tones.
 */
function effectiveChroma(oklch: OklchColor): number {
  if (oklch.c < ACHROMATIC_CHROMA_THRESHOLD) return 0;
  const gamutEnvelope = clamp(4 * oklch.l * (1 - oklch.l), MIN_GAMUT_ENVELOPE, 1);
  return Math.min(oklch.c / gamutEnvelope, MAX_EFFECTIVE_CHROMA);
}

function resolvePrimaryAnchor(palette: ArtworkPalette): OklchColor {
  const rawPrimary = rgbToOklch(palette.primary);
  if (rawPrimary.c >= MIN_CHROMATIC_SWATCH_CHROMA) return rawPrimary;
  return mostChromaticOklch(palette) ?? rawPrimary;
}

function resolveChromaticAnchor(palette: ArtworkPalette, threshold: number): OklchColor | null {
  const rawPrimary = rgbToOklch(palette.primary);
  if (rawPrimary.c >= threshold) return rawPrimary;
  const fallback = mostChromaticOklch(palette);
  return fallback && fallback.c >= threshold ? fallback : null;
}

function mostChromaticOklch(palette: ArtworkPalette): OklchColor | null {
  const candidates = [
    rgbToOklch(palette.primary),
    rgbToOklch(palette.secondary),
    rgbToOklch(palette.highlight),
  ];
  return candidates.reduce((best, candidate) => (candidate.c > best.c ? candidate : best));
}

function harmonizeAnalogousHue(
  anchor: OklchColor,
  candidate: OklchColor,
  fallbackShiftDeg: number,
): OklchColor {
  if (anchor.c < ACHROMATIC_CHROMA_THRESHOLD && candidate.c < ACHROMATIC_CHROMA_THRESHOLD) {
    return { l: candidate.l, c: 0, h: anchor.h };
  }
  // Preserve authentic monochrome/vintage-sepia temperature without introducing off-hue corners.
  if (anchor.c < LOW_CHROMA_ANALOGOUS_CUTOFF) {
    return {
      l: anchor.l,
      c: Math.min(Math.max(candidate.c, anchor.c * 0.85), anchor.c),
      h: anchor.h,
    };
  }
  const signedDelta = signedHueDelta(anchor.h, candidate.h);
  const absDelta = Math.abs(signedDelta);
  const needsSeparation = absDelta < MIN_HUE_SEPARATION_DEG || candidate.c < ACHROMATIC_CHROMA_THRESHOLD;
  if (!needsSeparation) {
    const clampedDelta = clamp(signedDelta, -54, 54);
    return {
      l: candidate.l,
      c: candidate.c,
      h: (anchor.h + clampedDelta + 360) % 360,
    };
  }

  // Avoid shifting yellow-gold covers toward chartreuse-green; rotate them toward warm amber.
  const normalizedHue = ((anchor.h % 360) + 360) % 360;
  const directionAdjustedShift = normalizedHue >= YELLOW_ZONE_MIN_DEG
    && normalizedHue <= YELLOW_ZONE_MAX_DEG
    && fallbackShiftDeg > 0
    ? -fallbackShiftDeg * 0.85
    : fallbackShiftDeg;
  return {
    l: anchor.l,
    c: Math.max(candidate.c, anchor.c * 0.9),
    h: (anchor.h + directionAdjustedShift + 360) % 360,
  };
}

function resolveDistinctFlowTone(
  anchor: OklchColor,
  sample: OklchColor,
  fallbackShiftDeg: number,
  avoid?: OklchColor,
): OklchColor {
  if (anchor.c < ACHROMATIC_CHROMA_THRESHOLD) return { l: anchor.l, c: 0, h: anchor.h };
  const farFromAnchor = hueDistance(anchor.h, sample.h) >= MIN_HUE_SEPARATION_DEG;
  const farFromAvoid = !avoid || avoid.c < ACHROMATIC_CHROMA_THRESHOLD || hueDistance(avoid.h, sample.h) >= MIN_HUE_SEPARATION_DEG;
  if (sample.c >= MIN_CHROMATIC_SWATCH_CHROMA && farFromAnchor && farFromAvoid) return sample;
  return harmonizeAnalogousHue(anchor, sample, fallbackShiftDeg);
}

function mapOklchStop(
  source: OklchColor,
  scheme: PlaybackThemeScheme,
  stop: OklchStopConfig,
): RgbColor {
  const isAchromatic = source.c < ACHROMATIC_CHROMA_THRESHOLD;
  const hue = scheme === "dark" && !isAchromatic
    ? warmShiftDarkYellowHue(source.h)
    : source.h;
  const chroma = isAchromatic
    ? 0
    : Math.min(effectiveChroma(source) * stop.chromaScale, stop.maxChroma);
  return oklchToSrgb({ l: stop.lightness, c: chroma, h: hue });
}

/**
 * Darkened sRGB yellow/yellow-green (OKLCH h ~ 74..118 deg) perceptually reads
 * as muddy olive/khaki. Nudge those hues warmly toward rich bronze-amber in
 * dark mode while leaving true forest greens (>= 124 deg) untouched.
 */
function warmShiftDarkYellowHue(hue: number): number {
  const normalized = ((hue % 360) + 360) % 360;
  if (normalized < 72 || normalized > 122) return normalized;

  const center = 98;
  const halfWidth = normalized <= center ? center - 72 : 122 - center;
  const weight = Math.max(0, 1 - Math.abs(normalized - center) / halfWidth);
  const smoothWeight = weight * weight * (3 - 2 * weight);
  return (normalized - 32 * smoothWeight + 360) % 360;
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

function toHexByte(value: number): string {
  return clampByte(Math.round(value)).toString(16).padStart(2, "0");
}
