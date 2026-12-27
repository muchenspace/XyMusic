import { ARTWORK_SAMPLE_EDGE, MAX_ARTWORK_COLORS, artworkPalette, type ArtworkPalette } from "./artworkPalette";
import { rgbToOklab, type OklabColor, type RgbColor } from "./perceptualColor";

const MAX_CLUSTERS = 8;
const MAX_PASSES = 4;
const MIN_SEED_DISTANCE_SQUARED = 0.045 ** 2;
const MERGE_DISTANCE_SQUARED = 0.065 ** 2;
const FRAME_TOLERANCE = 12;
const FRAME_EDGE_FRACTION = 0.4;
const SPATIAL_GRID = 4;

/** Input is the visible square in unpremultiplied sRGB. Rows are tightly packed RGBA. */
export function analyzeArtwork(pixels: Uint8ClampedArray, edge: number): ArtworkPalette | null {
  if (!Number.isInteger(edge) || edge < 1 || edge > ARTWORK_SAMPLE_EDGE || pixels.length !== edge * edge * 4) {
    throw new RangeError("Invalid artwork sample");
  }
  const frame = detectFrame(pixels, edge);
  const samples: Sample[] = [];
  for (let y = frame; y < edge - frame; y++) {
    for (let x = frame; x < edge - frame; x++) {
      const offset = (y * edge + x) * 4;
      const mass = pixels[offset + 3];
      if (!mass) continue;
      const color = { r: pixels[offset], g: pixels[offset + 1], b: pixels[offset + 2] };
      const cell = Math.floor(y * SPATIAL_GRID / edge) * SPATIAL_GRID + Math.floor(x * SPATIAL_GRID / edge);
      samples.push({ ...rgbToOklab(color), color, mass, cell: 1 << cell });
    }
  }
  if (!samples.length) return null;
  return reduceClusters(cluster(samples));
}

// A frame must surround the subject on all four sides. Never discard a neutral field
// merely because it is neutral, or enlarge a small logo to fill the screen.
function detectFrame(pixels: Uint8ClampedArray, edge: number): number {
  const reference = pixels[0];
  if (reference > 24 && reference < 231) return 0;
  const matches = (x: number, y: number) => {
    const i = (y * edge + x) * 4;
    return pixels[i + 3] === 255 && Math.abs(pixels[i] - reference) <= FRAME_TOLERANCE
      && Math.abs(pixels[i + 1] - reference) <= FRAME_TOLERANCE
      && Math.abs(pixels[i + 2] - reference) <= FRAME_TOLERANCE;
  };
  const limit = Math.floor((1 - FRAME_EDGE_FRACTION) * edge / 2);
  for (let d = 0; d <= limit; d++) {
    const far = edge - d - 1;
    for (let i = d; i <= far; i++) {
      if (!matches(i, d) || !matches(i, far) || !matches(d, i) || !matches(far, i)) return d;
    }
  }
  return 0;
}

interface Sample extends OklabColor {
  readonly color: RgbColor;
  readonly mass: number;
  readonly cell: number;
}

function distance(x: OklabColor, y: OklabColor): number {
  return (x.l - y.l) ** 2 + (x.a - y.a) ** 2 + (x.b - y.b) ** 2;
}

class Cluster {
  l = 0;
  a = 0;
  b = 0;
  mass = 0;
  cells = 0;
  nearest = Infinity;

  sample: Sample;

  constructor(sample: Sample) {
    this.sample = sample;
  }

  add(point: Sample, d: number): void {
    this.l += point.l * point.mass;
    this.a += point.a * point.mass;
    this.b += point.b * point.mass;
    this.mass += point.mass;
    this.cells |= point.cell;
    if (d < this.nearest) {
      this.nearest = d;
      this.sample = point;
    }
  }

  center(): OklabColor {
    return { l: this.l / this.mass, a: this.a / this.mass, b: this.b / this.mass };
  }
}

/** The incremental farthest-first seed pass also performs the first assignment.
 * Only the newly added center needs to be checked on each sweep. */
function cluster(points: readonly Sample[]): Cluster[] {
  const nearest = new Float64Array(points.length).fill(Infinity);
  const labels = new Uint8Array(points.length);
  let seed = points[0];
  const clusters: Cluster[] = [];
  for (let k = 0; k < MAX_CLUSTERS; k++) {
    clusters.push(new Cluster(seed));
    let maxError = MIN_SEED_DISTANCE_SQUARED;
    const center = seed;
    for (let i = 0; i < points.length; i++) {
      const point = points[i];
      const d = distance(point, center);
      if (d < nearest[i]) {
        nearest[i] = d;
        labels[i] = k;
      }
      const error = nearest[i] * (point.mass / 255);
      if (error > maxError) {
        maxError = error;
        seed = point;
      }
    }
    if (maxError === MIN_SEED_DISTANCE_SQUARED) break;
  }
  for (let i = 0; i < points.length; i++) clusters[labels[i]].add(points[i], nearest[i]);
  let active = clusters;
  for (let pass = 1; pass < MAX_PASSES; pass++) {
    const centers = active.map(c => c.center());
    const next = active.map(c => new Cluster(c.sample));
    let changed = false;
    for (let i = 0; i < points.length; i++) {
      const point = points[i];
      let best = 0;
      let min = distance(point, centers[0]);
      for (let j = 1; j < centers.length; j++) {
        const d = distance(point, centers[j]);
        if (d < min) {
          min = d;
          best = j;
        }
      }
      if (labels[i] !== best) changed = true;
      labels[i] = best;
      next[best].add(point, min);
    }
    active = next.filter(c => c.mass > 0);
    if (!changed) break;
  }
  return active;
}

function coverage(mask: number): number {
  let count = 0;
  for (let n = mask; n; n &= n - 1) count++;
  return count;
}

function byArea(x: Cluster, y: Cluster): number {
  return y.mass - x.mass || coverage(y.cells) - coverage(x.cells)
    || x.sample.color.r - y.sample.color.r || x.sample.color.g - y.sample.color.g || x.sample.color.b - y.sample.color.b;
}

/** Fold close shades into the larger real sample. Redistribute any fourth and
 * subsequent clusters to their nearest retained color so no area disappears. */
function reduceClusters(clusters: Cluster[]): ArtworkPalette {
  const kept: Cluster[] = [];
  let total = 0;
  for (const item of clusters.sort(byArea)) {
    total += item.mass;
    let nearest: Cluster | undefined;
    let min = Infinity;
    for (const candidate of kept) {
      const d = distance(item.sample, candidate.sample);
      if (d < min) {
        min = d;
        nearest = candidate;
      }
    }
    if (nearest && (min < MERGE_DISTANCE_SQUARED || kept.length === MAX_ARTWORK_COLORS)) {
      nearest.mass += item.mass;
      nearest.cells |= item.cells;
    } else {
      kept.push(item);
    }
  }
  return artworkPalette(kept.sort(byArea).map(c => ({ color: c.sample.color, weight: c.mass / total })));
}
