import type { PlaybackBackdropColors, RgbColor } from "./artworkPalette";
import { hexToRgb } from "./artworkPalette";

export const AMBIENT_FLOW_CYCLE_SECONDS = 60;
export const AMBIENT_FLOW_CROSSFADE_MS = 520;

const TWO_PI = 2 * Math.PI;
const BASE_OMEGA = TWO_PI / AMBIENT_FLOW_CYCLE_SECONDS;
const OMEGA_1 = BASE_OMEGA * 12; // 5.0s
const OMEGA_2 = BASE_OMEGA * 9;  // 6.67s
const OMEGA_3 = BASE_OMEGA * 7;  // 8.57s
const OMEGA_4 = BASE_OMEGA * 5;  // 12.0s

export interface AmbientFlowPhases {
  readonly t1: number;
  readonly t2: number;
  readonly t3: number;
  readonly t4: number;
}

export interface FlowCropRect {
  readonly sx: number;
  readonly sy: number;
  readonly sw: number;
  readonly sh: number;
}

export interface LinearColor {
  readonly r: number;
  readonly g: number;
  readonly b: number;
}

export interface AmbientFlowPaletteLinear {
  readonly baseStart: LinearColor;
  readonly baseEnd: LinearColor;
  readonly primary: LinearColor;
  readonly accent: LinearColor;
  readonly highlight: LinearColor;
}

export function wrapAmbientFlowSeconds(seconds: number): number {
  if (!Number.isFinite(seconds)) return 0;
  const wrapped = seconds % AMBIENT_FLOW_CYCLE_SECONDS;
  return wrapped < 0 ? wrapped + AMBIENT_FLOW_CYCLE_SECONDS : wrapped;
}

/** Coprime harmonic phases (5.0s-12.0s) forming continuous curling aurora currents; wraps cleanly every 60s. */
export function computeAmbientFlowPhases(seconds: number): AmbientFlowPhases {
  const t = wrapAmbientFlowSeconds(seconds);
  return {
    t1: t * OMEGA_1,
    t2: t * OMEGA_2,
    t3: t * OMEGA_3,
    t4: t * OMEGA_4,
  };
}

/**
 * Computes an isotropic CSS-cover crop rectangle inside a square GPU texture so wide capsules
 * and tall drawers never squash flowing aurora currents into distorted stripes.
 */
export function computeFlowCoverCrop(
  sourceSize: number,
  targetWidth: number,
  targetHeight: number,
  verticalAnchor = 0.5,
): FlowCropRect {
  const size = Math.max(1, sourceSize);
  const width = Math.max(1, targetWidth);
  const height = Math.max(1, targetHeight);
  const clampedAnchor = Math.max(0, Math.min(1, verticalAnchor));

  if (width >= height) {
    const sh = Math.max(1, Math.min(size, size * (height / width)));
    const sy = (size - sh) * clampedAnchor;
    return { sx: 0, sy, sw: size, sh };
  }

  const sw = Math.max(1, Math.min(size, size * (width / height)));
  const sx = (size - sw) * 0.5;
  return { sx, sy: 0, sw, sh: size };
}

export function srgbChannelToLinearFast(value: number): number {
  const c = Math.max(0, Math.min(1, value));
  return c * (c * (c * 0.305306011 + 0.682171111) + 0.012522878);
}

export function linearChannelToSrgbExact(value: number): number {
  const c = Math.max(0, Math.min(1, value));
  return c <= 0.0031308 ? 12.92 * c : 1.055 * (c ** (1 / 2.4)) - 0.055;
}

export function toLinearColor(hex: string): LinearColor {
  const rgb = hexToRgb(hex) ?? { r: 0, g: 0, b: 0 };
  return {
    r: srgbChannelToLinearFast(rgb.r / 255),
    g: srgbChannelToLinearFast(rgb.g / 255),
    b: srgbChannelToLinearFast(rgb.b / 255),
  };
}

export function resolveAmbientFlowPaletteLinear(colors: PlaybackBackdropColors): AmbientFlowPaletteLinear {
  return {
    baseStart: toLinearColor(colors.start),
    baseEnd: toLinearColor(colors.center),
    primary: toLinearColor(colors.flowPrimary),
    accent: toLinearColor(colors.flowAccent),
    highlight: toLinearColor(colors.flowHighlight),
  };
}

function smoothstep(edge0: number, edge1: number, x: number): number {
  const t = Math.max(0, Math.min(1, (x - edge0) / (edge1 - edge0)));
  return t * t * (3 - 2 * t);
}

function mixLinear(a: LinearColor, b: LinearColor, amount: number): LinearColor {
  const t = Math.max(0, Math.min(1, amount));
  return {
    r: a.r + (b.r - a.r) * t,
    g: a.g + (b.g - a.g) * t,
    b: a.b + (b.b - a.b) * t,
  };
}

/**
 * CPU reference mirror of the full-bleed 3-stage curl-warp iridescent aurora shader, used by
 * unit tests to verify vibrant full-frame color flow, brisk motion, contrast, and exact loops.
 */
export function sampleAmbientFlowRgb(
  colors: AmbientFlowPaletteLinear,
  normX: number,
  normY: number,
  width: number,
  height: number,
  angleRad: number,
  seconds: number,
): RgbColor {
  const scale = Math.max(1, width, height);
  const px = (normX - 0.5) * width / scale;
  const py = (normY - 0.5) * height / scale;
  const ca = Math.cos(angleRad);
  const sa = Math.sin(angleRad);
  const qx = ca * px - sa * py;
  const qy = sa * px + ca * py;

  const { t1, t2, t3, t4 } = computeAmbientFlowPhases(seconds);
  const ux = qx * 1.7;
  const uy = qy * 1.7;
  const vx = ux + 0.42 * Math.sin(2.1 * uy + t1) + 0.24 * Math.cos(1.7 * ux - t2);
  const vy = uy + 0.42 * Math.cos(1.9 * ux - t3) + 0.24 * Math.sin(2.2 * uy + t4);
  const wx = vx + 0.28 * Math.sin(2.8 * vy - t2 + 0.6) + 0.14 * Math.cos(3.4 * vx + t3);
  const wy = vy + 0.28 * Math.cos(2.6 * vx + t4 - 0.5) + 0.14 * Math.sin(3.2 * vy - t1);

  const flowA = 0.5 + 0.5 * Math.sin(1.85 * wx + 1.25 * wy + t3);
  const flowB = 0.5 + 0.5 * Math.cos(1.55 * wy - 1.75 * wx - t2);
  const flowC = 0.5 + 0.5 * Math.sin(2.35 * wx - 2.05 * wy + t1 + 1.2);
  const baseMix = 0.5 + 0.5 * Math.sin(1.3 * qx + 1.1 * qy + t4);

  let col = mixLinear(colors.baseStart, colors.baseEnd, baseMix);
  col = mixLinear(col, colors.primary, smoothstep(0.08, 0.92, flowA));
  col = mixLinear(col, colors.accent, smoothstep(0.18, 0.88, flowB) * 0.92);

  const ribbon = 0.5 + 0.5 * Math.sin(2.1 * wy + 1.4 * wx - t4 + 0.8 * Math.sin(2.6 * vx + t2));
  const sheen = (ribbon ** 2) * (0.6 + 0.4 * flowC);
  col = mixLinear(col, colors.highlight, sheen * 0.88);

  const baseLum = 0.2126 * colors.baseStart.r + 0.7152 * colors.baseStart.g + 0.0722 * colors.baseStart.b;
  const crestColor: LinearColor = baseLum >= 0.35
    ? {
      r: colors.highlight.r + (1 - colors.highlight.r) * 0.34,
      g: colors.highlight.g + (1 - colors.highlight.g) * 0.34,
      b: colors.highlight.b + (1 - colors.highlight.b) * 0.34,
    }
    : {
      r: Math.min(1, colors.highlight.r * 1.12),
      g: Math.min(1, colors.highlight.g * 1.12),
      b: Math.min(1, colors.highlight.b * 1.12),
    };
  const crest = (0.5 + 0.5 * Math.cos(2.6 * wx - 1.9 * wy + t1 - 0.7)) ** 2.6;
  col = mixLinear(col, crestColor, crest * 0.46);

  return {
    r: Math.round(linearChannelToSrgbExact(col.r) * 255),
    g: Math.round(linearChannelToSrgbExact(col.g) * 255),
    b: Math.round(linearChannelToSrgbExact(col.b) * 255),
  };
}

export function interpolateFlowPalette(
  from: AmbientFlowPaletteLinear,
  to: AmbientFlowPaletteLinear,
  amount: number,
): AmbientFlowPaletteLinear {
  return {
    baseStart: mixLinear(from.baseStart, to.baseStart, amount),
    baseEnd: mixLinear(from.baseEnd, to.baseEnd, amount),
    primary: mixLinear(from.primary, to.primary, amount),
    accent: mixLinear(from.accent, to.accent, amount),
    highlight: mixLinear(from.highlight, to.highlight, amount),
  };
}
