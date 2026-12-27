import { linearChannelToSrgbByte, lmsRootToLinear, rgbToLmsRoot, type LmsRoot, type RgbColor } from "../../domain/perceptualColor";
import { hexToRgb, type PlaybackBackdropColors } from "./playbackBackdropTheme";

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

export interface AmbientFlowPalette {
  readonly baseStart: LmsRoot;
  readonly baseEnd: LmsRoot;
  readonly primary: LmsRoot;
  readonly accent: LmsRoot;
  readonly highlight: LmsRoot;
  readonly secondaryGain: number;
  readonly accentGain: number;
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

function decodeTone(hex: string): LmsRoot {
  const rgb = hexToRgb(hex);
  if (!rgb) throw new RangeError("Invalid backdrop color");
  return rgbToLmsRoot(rgb);
}

export function resolveAmbientFlowPalette(colors: PlaybackBackdropColors): AmbientFlowPalette {
  return {
    baseStart: decodeTone(colors.start),
    baseEnd: decodeTone(colors.center),
    primary: decodeTone(colors.flowPrimary),
    accent: decodeTone(colors.flowAccent),
    highlight: decodeTone(colors.flowHighlight),
    // The top layer covers part of the secondary layer. Normalize over the remaining area.
    secondaryGain: 2 * colors.secondaryWeight / (1 - colors.accentWeight),
    accentGain: 3 * colors.accentWeight,
  };
}

function smoothstep(edge0: number, edge1: number, x: number): number {
  const t = Math.max(0, Math.min(1, (x - edge0) / (edge1 - edge0)));
  return t * t * (3 - 2 * t);
}

function mixTone(a: LmsRoot, b: LmsRoot, amount: number): LmsRoot {
  const t = Math.max(0, Math.min(1, amount));
  return {
    l: a.l + (b.l - a.l) * t,
    m: a.m + (b.m - a.m) * t,
    s: a.s + (b.s - a.s) * t,
  };
}

/**
 * CPU reference mirror of the full-bleed 3-stage curl-warp iridescent aurora shader, used by
 * unit tests to verify vibrant full-frame color flow, brisk motion, contrast, and exact loops.
 */
export function sampleAmbientFlowRgb(
  colors: AmbientFlowPalette,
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

  const ribbon = 0.5 + 0.5 * Math.sin(2.1 * wy + 1.4 * wx - t4 + 0.8 * Math.sin(2.6 * vx + t2));
  const crest = 0.5 + 0.5 * Math.cos(2.6 * wx - 1.9 * wy + t1 - 0.7);
  const base = mixTone(colors.baseStart, colors.baseEnd, baseMix);
  let col = mixTone(base, colors.primary, smoothstep(0.12, 0.88, flowA * 0.75 + ribbon * 0.25));
  col = mixTone(col, colors.accent, smoothstep(0.18, 0.88, flowB) * colors.secondaryGain);
  col = mixTone(col, colors.highlight, smoothstep(0.16, 0.84, ribbon * 0.7 + flowC * 0.3) * colors.accentGain);
  const gain = 0.9 + 0.1 * crest * crest;
  const [r, g, b] = lmsRootToLinear(col);
  return { r: linearChannelToSrgbByte(r * gain), g: linearChannelToSrgbByte(g * gain), b: linearChannelToSrgbByte(b * gain) };
}

export function interpolateFlowPalette(
  from: AmbientFlowPalette,
  to: AmbientFlowPalette,
  amount: number,
): AmbientFlowPalette {
  return {
    baseStart: mixTone(from.baseStart, to.baseStart, amount),
    baseEnd: mixTone(from.baseEnd, to.baseEnd, amount),
    primary: mixTone(from.primary, to.primary, amount),
    accent: mixTone(from.accent, to.accent, amount),
    highlight: mixTone(from.highlight, to.highlight, amount),
    secondaryGain: from.secondaryGain + (to.secondaryGain - from.secondaryGain) * amount,
    accentGain: from.accentGain + (to.accentGain - from.accentGain) * amount,
  };
}
