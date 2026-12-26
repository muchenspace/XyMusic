import {
  computeAmbientFlowPhases,
  computeFlowCoverCrop,
  interpolateFlowPalette,
  resolveAmbientFlowPaletteLinear,
  type AmbientFlowPaletteLinear,
} from "../../../domain/ambientFlow";
import type { PlaybackBackdropColors } from "../../../domain/artworkPalette";

export const AMBIENT_FLOW_TEXTURE_SIZE = 320;
const MAX_TARGET_CANVAS_EDGE = 384;
const TRANSITION_DURATION_MS = 520;

const VERTEX_SHADER_SOURCE = `
attribute vec2 aPosition;
void main() {
  gl_Position = vec4(aPosition, 0.0, 1.0);
}
`;

const FRAGMENT_SHADER_SOURCE = `
precision highp float;
uniform float uSize;
uniform vec4 uPhases;
uniform float uAngle;
uniform vec3 uBaseStart;
uniform vec3 uBaseEnd;
uniform vec3 uPrimary;
uniform vec3 uAccent;
uniform vec3 uHighlight;

vec3 linearToSrgb(vec3 c) {
  vec3 clamped = clamp(c, 0.0, 1.0);
  vec3 low = clamped * 12.92;
  vec3 high = 1.055 * pow(max(clamped, vec3(0.0001)), vec3(1.0 / 2.4)) - 0.055;
  return mix(low, high, step(vec3(0.0031308), clamped));
}

float hashDither(vec2 coord) {
  return fract(sin(dot(coord, vec2(12.9898, 78.233))) * 43758.5453) - 0.5;
}

void main() {
  vec2 p = (gl_FragCoord.xy - 0.5 * uSize) / uSize;
  p.y = -p.y;
  float ca = cos(uAngle);
  float sa = sin(uAngle);
  vec2 q = vec2(ca * p.x - sa * p.y, sa * p.x + ca * p.y);

  // Full-bleed 3-stage curl-warp aurora silk: zero dead corners, zero polka-dot blobs.
  vec2 u = q * 1.7;
  vec2 v = vec2(
    u.x + 0.42 * sin(2.1 * u.y + uPhases.x) + 0.24 * cos(1.7 * u.x - uPhases.y),
    u.y + 0.42 * cos(1.9 * u.x - uPhases.z) + 0.24 * sin(2.2 * u.y + uPhases.w)
  );
  vec2 w = vec2(
    v.x + 0.28 * sin(2.8 * v.y - uPhases.y + 0.6) + 0.14 * cos(3.4 * v.x + uPhases.z),
    v.y + 0.28 * cos(2.6 * v.x + uPhases.w - 0.5) + 0.14 * sin(3.2 * v.y - uPhases.x)
  );

  float flowA = 0.5 + 0.5 * sin(1.85 * w.x + 1.25 * w.y + uPhases.z);
  float flowB = 0.5 + 0.5 * cos(1.55 * w.y - 1.75 * w.x - uPhases.y);
  float flowC = 0.5 + 0.5 * sin(2.35 * w.x - 2.05 * w.y + uPhases.x + 1.2);
  float baseMix = 0.5 + 0.5 * sin(1.3 * q.x + 1.1 * q.y + uPhases.w);

  vec3 lin = mix(uBaseStart, uBaseEnd, baseMix);
  lin = mix(lin, uPrimary, smoothstep(0.08, 0.92, flowA));
  lin = mix(lin, uAccent, smoothstep(0.18, 0.88, flowB) * 0.92);

  float ribbon = 0.5 + 0.5 * sin(2.1 * w.y + 1.4 * w.x - uPhases.w + 0.8 * sin(2.6 * v.x + uPhases.y));
  float sheen = (ribbon * ribbon) * (0.6 + 0.4 * flowC);
  lin = mix(lin, uHighlight, sheen * 0.88);

  float baseLum = dot(uBaseStart, vec3(0.2126, 0.7152, 0.0722));
  float isLight = step(0.35, baseLum);
  vec3 crestColor = mix(min(uHighlight * 1.12, vec3(1.0)), mix(uHighlight, vec3(1.0), 0.34), isLight);
  float crest = pow(max(0.5 + 0.5 * cos(2.6 * w.x - 1.9 * w.y + uPhases.x - 0.7), 0.0001), 2.6);
  lin = mix(lin, crestColor, crest * 0.46);

  vec3 srgb = linearToSrgb(lin) + hashDither(gl_FragCoord.xy) / 255.0;
  gl_FragColor = vec4(clamp(srgb, 0.0, 1.0), 1.0);
}
`;

export interface FlowSurfaceBinding {
  readonly canvas: HTMLCanvasElement;
  readonly verticalAnchor?: number;
}

interface TargetSurface {
  readonly canvas: HTMLCanvasElement;
  readonly context: CanvasRenderingContext2D;
  readonly verticalAnchor: number;
  width: number;
  height: number;
  visible: boolean;
}

interface UniformLocations {
  size: WebGLUniformLocation | null;
  phases: WebGLUniformLocation | null;
  angle: WebGLUniformLocation | null;
  baseStart: WebGLUniformLocation | null;
  baseEnd: WebGLUniformLocation | null;
  primary: WebGLUniformLocation | null;
  accent: WebGLUniformLocation | null;
  highlight: WebGLUniformLocation | null;
}

/**
 * Single shared WebGL fragment-shader host driving all visible dynamic playback surfaces via
 * GPU-to-GPU aspect-preserving cover blits. Zero CPU pixel loops, zero RAM-to-GPU texture uploads,
 * and automatic fallback when WebGL is unavailable or lost.
 */
export class AmbientFlowRenderer {
  private readonly targets = new Map<HTMLCanvasElement, TargetSurface>();
  private readonly observer: ResizeObserver | null;
  private sourceCanvas: HTMLCanvasElement | null = null;
  private gl: WebGLRenderingContext | null = null;
  private program: WebGLProgram | null = null;
  private buffer: WebGLBuffer | null = null;
  private uniforms: UniformLocations | null = null;
  private unavailable = false;
  private hasRendered = false;
  private contextLost = false;
  private onLost: ((event: Event) => void) | null = null;
  private onRestored: (() => void) | null = null;

  private activePalette: AmbientFlowPaletteLinear | null = null;
  private fromPalette: AmbientFlowPaletteLinear | null = null;
  private toPalette: AmbientFlowPaletteLinear | null = null;
  private currentAngleRad = 0;
  private fromAngleRad = 0;
  private toAngleRad = 0;
  private transitionElapsedMs = TRANSITION_DURATION_MS;
  private lastColorsRef: PlaybackBackdropColors | null = null;
  private lastAngleDeg = Number.NaN;
  private lastElapsedSeconds = 0;

  constructor(
    private readonly onAvailabilityChange?: (available: boolean) => void,
    private readonly onVisibilityChange?: () => void,
  ) {
    this.observer = typeof ResizeObserver === "function"
      ? new ResizeObserver((entries) => {
        let visibilityChanged = false;
        let needsRedraw = false;
        for (const entry of entries) {
          const target = this.targets.get(entry.target as HTMLCanvasElement);
          if (!target) continue;
          const wasVisible = target.visible;
          if (syncTargetSize(target, entry.contentRect.width, entry.contentRect.height)) {
            needsRedraw = true;
          }
          if (wasVisible !== target.visible) visibilityChanged = true;
        }
        if (visibilityChanged) this.onVisibilityChange?.();
        if (needsRedraw && this.hasRendered && !this.contextLost && this.hasVisibleTarget) {
          this.render(this.lastElapsedSeconds, 0);
        }
      })
      : null;
  }

  get targetCount(): number {
    return this.targets.size;
  }

  get hasVisibleTarget(): boolean {
    for (const target of this.targets.values()) {
      if (target.visible) return true;
    }
    return false;
  }

  get isAvailable(): boolean {
    return !this.unavailable && !this.contextLost;
  }

  setBackdrop(colors: PlaybackBackdropColors | null, angleDeg: number): void {
    if (!colors) {
      this.lastColorsRef = null;
      this.lastAngleDeg = Number.NaN;
      this.activePalette = null;
      this.fromPalette = null;
      this.toPalette = null;
      this.transitionElapsedMs = TRANSITION_DURATION_MS;
      return;
    }
    if (colors === this.lastColorsRef && angleDeg === this.lastAngleDeg) return;
    this.lastColorsRef = colors;
    this.lastAngleDeg = angleDeg;

    const nextPalette = resolveAmbientFlowPaletteLinear(colors);
    const nextAngleRad = (angleDeg * Math.PI) / 180;
    if (!this.activePalette) {
      this.activePalette = nextPalette;
      this.fromPalette = nextPalette;
      this.toPalette = nextPalette;
      this.currentAngleRad = nextAngleRad;
      this.fromAngleRad = nextAngleRad;
      this.toAngleRad = nextAngleRad;
      this.transitionElapsedMs = TRANSITION_DURATION_MS;
      return;
    }
    this.fromPalette = this.activePalette;
    this.toPalette = nextPalette;
    this.fromAngleRad = this.currentAngleRad;
    this.toAngleRad = nextAngleRad;
    this.transitionElapsedMs = 0;
  }

  attach(binding: FlowSurfaceBinding): () => void {
    const context = binding.canvas.getContext("2d", { alpha: false });
    if (!context) return () => undefined;

    const rectWidth = binding.canvas.clientWidth || AMBIENT_FLOW_TEXTURE_SIZE;
    const rectHeight = binding.canvas.clientHeight || AMBIENT_FLOW_TEXTURE_SIZE;
    const target: TargetSurface = {
      canvas: binding.canvas,
      context,
      verticalAnchor: binding.verticalAnchor ?? 0.5,
      width: 0,
      height: 0,
      visible: false,
    };
    syncTargetSize(target, rectWidth, rectHeight);
    this.targets.set(binding.canvas, target);
    this.observer?.observe(binding.canvas);

    if (this.hasRendered && this.toPalette && !this.contextLost && target.visible) {
      this.render(this.lastElapsedSeconds, 0);
    }

    return () => {
      this.observer?.unobserve(binding.canvas);
      this.targets.delete(binding.canvas);
    };
  }

  render(elapsedSeconds: number, deltaMs: number): boolean {
    if (!this.hasVisibleTarget || !this.toPalette || this.unavailable || this.contextLost) return false;
    if (!this.ensureWebGl()) return false;

    this.lastElapsedSeconds = elapsedSeconds;
    const gl = this.gl!;
    const uniforms = this.uniforms!;
    const palette = this.stepTransition(deltaMs);
    const flow = computeAmbientFlowPhases(elapsedSeconds);

    gl.useProgram(this.program);
    gl.bindBuffer(gl.ARRAY_BUFFER, this.buffer);
    gl.viewport(0, 0, AMBIENT_FLOW_TEXTURE_SIZE, AMBIENT_FLOW_TEXTURE_SIZE);
    gl.uniform1f(uniforms.size, AMBIENT_FLOW_TEXTURE_SIZE);
    gl.uniform4f(uniforms.phases, flow.t1, flow.t2, flow.t3, flow.t4);
    gl.uniform1f(uniforms.angle, this.currentAngleRad);
    gl.uniform3f(uniforms.baseStart, palette.baseStart.r, palette.baseStart.g, palette.baseStart.b);
    gl.uniform3f(uniforms.baseEnd, palette.baseEnd.r, palette.baseEnd.g, palette.baseEnd.b);
    gl.uniform3f(uniforms.primary, palette.primary.r, palette.primary.g, palette.primary.b);
    gl.uniform3f(uniforms.accent, palette.accent.r, palette.accent.g, palette.accent.b);
    gl.uniform3f(uniforms.highlight, palette.highlight.r, palette.highlight.g, palette.highlight.b);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

    this.hasRendered = true;
    this.renderTargets();
    return true;
  }

  dispose(): void {
    this.observer?.disconnect();
    this.targets.clear();
    if (this.sourceCanvas && this.onLost) {
      this.sourceCanvas.removeEventListener("webglcontextlost", this.onLost);
    }
    if (this.sourceCanvas && this.onRestored) {
      this.sourceCanvas.removeEventListener("webglcontextrestored", this.onRestored);
    }
    this.onLost = null;
    this.onRestored = null;
    this.releaseGlResources();
    this.sourceCanvas = null;
    this.gl = null;
  }

  private stepTransition(deltaMs: number): AmbientFlowPaletteLinear {
    if (!this.fromPalette || !this.toPalette) return this.toPalette!;
    if (this.transitionElapsedMs >= TRANSITION_DURATION_MS) {
      this.activePalette = this.toPalette;
      this.currentAngleRad = this.toAngleRad;
      return this.toPalette;
    }
    this.transitionElapsedMs = Math.min(TRANSITION_DURATION_MS, this.transitionElapsedMs + Math.max(0, deltaMs));
    const progress = this.transitionElapsedMs / TRANSITION_DURATION_MS;
    const eased = 1 - (1 - progress) ** 3;
    const blended = interpolateFlowPalette(this.fromPalette, this.toPalette, eased);
    this.activePalette = blended;
    this.currentAngleRad = this.fromAngleRad + shortestAngleDeltaRad(this.fromAngleRad, this.toAngleRad) * eased;
    return blended;
  }

  private renderTargets(): void {
    if (!this.sourceCanvas || !this.hasRendered || this.contextLost) return;
    for (const target of this.targets.values()) this.blitTarget(target);
  }

  private blitTarget(target: TargetSurface): void {
    if (!this.sourceCanvas || !this.hasRendered || this.contextLost) return;
    if (!target.visible || target.width <= 0 || target.height <= 0) return;
    const crop = computeFlowCoverCrop(
      AMBIENT_FLOW_TEXTURE_SIZE,
      target.width,
      target.height,
      target.verticalAnchor,
    );
    target.context.drawImage(
      this.sourceCanvas,
      crop.sx,
      crop.sy,
      crop.sw,
      crop.sh,
      0,
      0,
      target.width,
      target.height,
    );
  }

  private ensureWebGl(): boolean {
    if (this.gl && this.program && this.buffer && this.uniforms) return true;
    if (this.unavailable) return false;
    try {
      const canvas = this.sourceCanvas ?? document.createElement("canvas");
      canvas.width = AMBIENT_FLOW_TEXTURE_SIZE;
      canvas.height = AMBIENT_FLOW_TEXTURE_SIZE;
      if (!this.sourceCanvas) {
        this.onLost = (event: Event) => {
          event.preventDefault();
          this.contextLost = true;
          this.hasRendered = false;
          this.releaseGlResources();
          this.onAvailabilityChange?.(false);
        };
        this.onRestored = () => {
          this.contextLost = false;
          this.onAvailabilityChange?.(this.ensureWebGl());
        };
        canvas.addEventListener("webglcontextlost", this.onLost);
        canvas.addEventListener("webglcontextrestored", this.onRestored);
        this.sourceCanvas = canvas;
      }

      const gl = canvas.getContext("webgl", {
        alpha: false,
        antialias: false,
        depth: false,
        stencil: false,
        powerPreference: "low-power",
      });
      if (!gl) return this.markUnavailable();

      const program = createFlowProgram(gl);
      if (!program) return this.markUnavailable();

      const buffer = gl.createBuffer();
      if (!buffer) {
        gl.deleteProgram(program);
        return this.markUnavailable();
      }
      gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
      gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
      const positionLocation = gl.getAttribLocation(program, "aPosition");
      gl.enableVertexAttribArray(positionLocation);
      gl.vertexAttribPointer(positionLocation, 2, gl.FLOAT, false, 0, 0);

      this.gl = gl;
      this.program = program;
      this.buffer = buffer;
      this.uniforms = {
        size: gl.getUniformLocation(program, "uSize"),
        phases: gl.getUniformLocation(program, "uPhases"),
        angle: gl.getUniformLocation(program, "uAngle"),
        baseStart: gl.getUniformLocation(program, "uBaseStart"),
        baseEnd: gl.getUniformLocation(program, "uBaseEnd"),
        primary: gl.getUniformLocation(program, "uPrimary"),
        accent: gl.getUniformLocation(program, "uAccent"),
        highlight: gl.getUniformLocation(program, "uHighlight"),
      };
      return true;
    } catch {
      return this.markUnavailable();
    }
  }

  private markUnavailable(): boolean {
    this.unavailable = true;
    this.releaseGlResources();
    this.onAvailabilityChange?.(false);
    return false;
  }

  private releaseGlResources(): void {
    if (this.gl) {
      if (this.buffer) this.gl.deleteBuffer(this.buffer);
      if (this.program) this.gl.deleteProgram(this.program);
    }
    this.buffer = null;
    this.program = null;
    this.uniforms = null;
  }
}

function syncTargetSize(target: TargetSurface, rawWidth: number, rawHeight: number): boolean {
  if (rawWidth <= 0 || rawHeight <= 0) {
    target.visible = false;
    return false;
  }
  const wasHidden = !target.visible;
  target.visible = true;
  const scale = Math.min(1, MAX_TARGET_CANVAS_EDGE / Math.max(rawWidth, rawHeight));
  const nextWidth = Math.max(1, Math.round(rawWidth * scale));
  const nextHeight = Math.max(1, Math.round(rawHeight * scale));
  const sizeChanged = nextWidth !== target.width || nextHeight !== target.height;
  if (sizeChanged) {
    target.width = target.canvas.width = nextWidth;
    target.height = target.canvas.height = nextHeight;
  }
  return wasHidden || sizeChanged;
}

function createFlowProgram(gl: WebGLRenderingContext): WebGLProgram | null {
  const vertex = compileShader(gl, gl.VERTEX_SHADER, VERTEX_SHADER_SOURCE);
  const fragment = compileShader(gl, gl.FRAGMENT_SHADER, FRAGMENT_SHADER_SOURCE);
  if (!vertex || !fragment) {
    if (vertex) gl.deleteShader(vertex);
    if (fragment) gl.deleteShader(fragment);
    return null;
  }
  const program = gl.createProgram();
  if (!program) {
    gl.deleteShader(vertex);
    gl.deleteShader(fragment);
    return null;
  }
  gl.attachShader(program, vertex);
  gl.attachShader(program, fragment);
  gl.linkProgram(program);
  gl.deleteShader(vertex);
  gl.deleteShader(fragment);
  if (!gl.getProgramParameter(program, gl.LINK_STATUS)) {
    gl.deleteProgram(program);
    return null;
  }
  return program;
}

function compileShader(gl: WebGLRenderingContext, type: number, source: string): WebGLShader | null {
  const shader = gl.createShader(type);
  if (!shader) return null;
  gl.shaderSource(shader, source);
  gl.compileShader(shader);
  if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS)) {
    gl.deleteShader(shader);
    return null;
  }
  return shader;
}

function shortestAngleDeltaRad(from: number, to: number): number {
  const twoPi = Math.PI * 2;
  let diff = (to - from) % twoPi;
  if (diff > Math.PI) diff -= twoPi;
  if (diff < -Math.PI) diff += twoPi;
  return diff;
}
