export interface RgbColor {
  readonly r: number;
  readonly g: number;
  readonly b: number;
}

export interface OklchColor {
  readonly l: number;
  readonly c: number;
  readonly h: number;
}

export interface OklabColor {
  readonly l: number;
  readonly a: number;
  readonly b: number;
}

// A channel only has 256 possible inputs. Decode once, including for the pixel hot loop.
const LINEAR = Float64Array.from({ length: 256 }, (_, value) => srgbChannelToLinear(value));

export interface LmsRoot {
  readonly l: number;
  readonly m: number;
  readonly s: number;
}

// OKLab is a linear transform of cube-root LMS. Interpolating these components
// gives the same result and saves the inverse matrix on every GPU fragment.
export function rgbToLmsRoot({ r: red, g: green, b: blue }: RgbColor): LmsRoot {
  const r = LINEAR[red];
  const g = LINEAR[green];
  const b = LINEAR[blue];

  const l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
  const m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
  const s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);

  return { l, m, s };
}

export function rgbToOklab(color: RgbColor): OklabColor {
  const { l, m, s } = rgbToLmsRoot(color);
  const okL = 0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s;
  const okA = 1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s;
  const okB = 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s;

  return { l: okL, a: okA, b: okB };
}

export function rgbToOklch(color: RgbColor): OklchColor {
  const { l: okL, a: okA, b: okB } = rgbToOklab(color);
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
  const r = LINEAR[color.r];
  const g = LINEAR[color.g];
  const b = LINEAR[color.b];
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
}

export function contrastRatio(left: RgbColor, right: RgbColor): number {
  const l1 = relativeLuminance(left);
  const l2 = relativeLuminance(right);
  const lighter = Math.max(l1, l2);
  const darker = Math.min(l1, l2);
  return (lighter + 0.05) / (darker + 0.05);
}

function oklchToLinearRgb(okL: number, okC: number, okH: number): [number, number, number] {
  const radians = (okH * Math.PI) / 180;
  const okA = okC * Math.cos(radians);
  const okB = okC * Math.sin(radians);

  const l_ = okL + 0.3963377774 * okA + 0.2158037573 * okB;
  const m_ = okL - 0.1055613458 * okA - 0.0638541728 * okB;
  const s_ = okL - 0.0894841775 * okA - 1.291485548 * okB;

  return lmsRootToLinear({ l: l_, m: m_, s: s_ });
}

export function lmsRootToLinear({ l: l_, m: m_, s: s_ }: LmsRoot): [number, number, number] {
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

export function linearChannelToSrgbByte(linear: number): number {
  const clamped = clamp(linear, 0, 1);
  const encoded = clamped <= 0.0031308
    ? 12.92 * clamped
    : 1.055 * (clamped ** (1 / 2.4)) - 0.055;
  return clampByte(Math.round(encoded * 255));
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
