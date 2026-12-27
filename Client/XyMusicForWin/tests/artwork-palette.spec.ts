import { readFileSync } from 'node:fs';
import path from 'node:path';
import {describe,expect,it} from 'vitest';
import { artworkPalette, type ArtworkPalette } from '../src/domain/artworkPalette';
import { analyzeArtwork } from '../src/domain/artworkPaletteAnalyzer';
import { contrastRatio, oklchToSrgb, relativeLuminance, rgbToOklch, type RgbColor } from '../src/domain/perceptualColor';
import { createPlaybackBackdropLayout, hexToRgb, resolvePlaybackBackdropTheme, resolvePlaybackSurfaceTint, rgbToHex } from '../src/presentation/utils/playbackBackdropTheme';
import { resolveAmbientFlowPalette, sampleAmbientFlowRgb } from '../src/presentation/utils/ambientFlow';

function rgb(hex: string): RgbColor {
  const color = hexToRgb(hex);
  if (!color) throw new Error(`Invalid color ${hex}`);
  return color;
}

function fromRegions(edge: number, regions: string, layout = 'bands'): ArtworkPalette | null {
  const pixels = new Uint8ClampedArray(edge * edge * 4);
  const blocks = regions.split(' ').map(token => {
    const [rgba, amount] = token.split(':');
    const { r, g, b } = rgb(rgba.slice(0, 6));
    return { bytes: [r, g, b, parseInt(rgba.slice(6), 16)], count: Number(amount) };
  });
  if (layout === 'frame') {
    const border = blocks[0].count;
    expect(blocks[1].count).toBe(edge - border * 2);
    for (let i = 0; i < edge * edge; i++) {
      const x = i % edge, y = Math.floor(i / edge);
      const frame = Math.min(x, y, edge - 1 - x, edge - 1 - y) < border;
      pixels.set(blocks[frame ? 0 : 1].bytes, i * 4);
    }
  } else {
    let i = 0;
    for (const { bytes, count } of blocks) {
      for (let k = 0; k < count; k++) pixels.set(bytes, 4 * i++);
    }
    expect(i).toBe(edge * edge);
  }
  return analyzeArtwork(pixels, edge);
}

function hueDistance(a: number, b: number): number {
  return Math.abs((a - b + 540) % 360 - 180);
}

const fixtures = readFileSync(path.resolve(import.meta.dirname, '../../testdata/artwork-palette.csv'), 'utf8')
  .trim().split(/\r?\n/).slice(1).map(line => line.split(','));

function mono(color: RgbColor): ArtworkPalette {
  return artworkPalette([{ color, weight: 1 }]);
}

describe('weighted visible artwork', () => {
  it.each(fixtures)('matches the shared swatches and alpha weights for %s', (_name, dimension, layout, regions, expected) => {
    const result = fromRegions(Number(dimension), regions, layout);
    if (expected === 'empty') {
      expect(result).toBeNull();
      return;
    }
    const swatches = expected.split(' ');
    expect(result).toHaveLength(swatches.length);
    expect(Object.isFrozen(result)).toBe(true);
    for (const [i, entry] of swatches.entries()) {
      const [hex, weight] = entry.split(':');
      expect(result?.[i]?.color).toEqual(rgb(hex));
      expect(result?.[i]?.weight).toBeCloseTo(Number(weight), 6);
    }
  });

  it('rejects invalid buffers, unbounded work, invalid channels and bad weights', () => {
    for (const edge of [0, 0.5, 65, -1, NaN]) expect(() => analyzeArtwork(new Uint8ClampedArray(0), edge)).toThrow(RangeError);
    expect(() => analyzeArtwork(new Uint8ClampedArray(12), 2)).toThrow(RangeError);
    expect(() => artworkPalette([])).toThrow(RangeError);
    expect(() => artworkPalette([{ color: rgb('123456'), weight: 0.5 }])).toThrow(RangeError);
    expect(() => mono({ r: 256, g: 25, b: -1 })).toThrow(RangeError);
    expect(() => artworkPalette([{ color: rgb('123456'), weight: NaN }])).toThrow(RangeError);
  });

  it('keeps real representative samples for pastel, navy, lavender, monochrome and multicolor covers', () => {
    const pastel = fromRegions(10, 'a8e6dcff:26 9edfd5ff:24 b2ebe1ff:20 e8dfd3ff:12 2b3a42ff:10 a64b2aff:5 e5b293ff:3')!;
    const navy = fromRegions(10, '1b2434ff:50 141518ff:38 e62e3dff:12')!;
    const lavender = fromRegions(10, 'f8f8f8ff:73 b89cc8ff:18 39e639ff:9')!;
    const portrait = fromRegions(10, '121214ff:50 ececeeff:42 d92638ff:5 d8a488ff:3')!;
    const azure = fromRegions(10, '1e1f22ff:37 8f867dff:35 1d74e6ff:28')!;
    expect(pastel[0].color.g).toBeGreaterThan(pastel[0].color.r);
    expect(pastel[0].weight).toBeGreaterThanOrEqual(0.7);
    expect(navy[0].color.b).toBeGreaterThan(navy[0].color.r);
    expect(lavender[1]?.color).toEqual(rgb('b89cc8'));
    expect(azure.some(s => rgbToHex(s.color) === '#1d74e6' && s.weight === 0.28)).toBe(true);
    for (const scheme of ['dark', 'light'] as const) {
      const tint = rgb(resolvePlaybackSurfaceTint(portrait, scheme)!);
      expect(rgbToOklch(tint).c).toBeLessThan(0.005);
      const mint = rgb(resolvePlaybackSurfaceTint(pastel, scheme)!);
      expect(mint.g).toBeGreaterThan(mint.r);
    }
  });

  it('uses spatial spread to break equal-area ties and leaves a one-sided border intact', () => {
    const pixels = new Uint8ClampedArray(64 * 4);
    for (let y = 0; y < 8; y++) for (let x = 0; x < 8; x++) {
      const wide = x % 2 === 0 && (y < 2 || y > 5);
      const compact = x < 4 && y >= 2 && y < 6;
      pixels.set(wide ? [255, 0, 0, 255] : compact ? [0, 0, 255, 255] : [0, 0, 0, 0], 4 * (8 * y + x));
    }
    expect(analyzeArtwork(pixels, 8)?.[0].color).toEqual(rgb('ff0000'));
    const bordered = fromRegions(10, 'fcfcfcff:28 1e5cb0ff:52 3e94d6ff:20')!;
    expect(bordered[0].color.b).toBeGreaterThan(bordered[0].color.r + 80);
    expect(bordered[1]?.weight).toBeCloseTo(0.28);
  });
});

describe('hue-preserving playback tones', () => {
  it('uses real color weights, smoothly across the former 8% and secondary cutoffs', () => {
    const shares = [1, 7, 8, 9, 25, 26, 30, 45];
    for (const pct of shares) {
      const source = fromRegions(10, `888888ff:${100 - pct} e62e3dff:${pct}`)!;
      const colors = resolvePlaybackBackdropTheme(source, 'dark');
      const flow = resolveAmbientFlowPalette(colors);
      expect(flow.secondaryGain).toBeCloseTo(2 * pct / 100, 6);
      expect(flow.accentGain).toBe(0);
      expect(rgbToOklch(rgb(colors.start)).c).toBeLessThan(0.001);
      expect(colors.glow).toContain((pct * 0.018).toFixed(5));
    }
  });

  it('keeps grayscale neutral, sepia warm and quiet pastels restrained', () => {
    const monoCover = fromRegions(10, '2a2c2aff:50 ccccceff:50')!;
    const sepia = fromRegions(10, '2e2a24ff:40 b0a28eff:50 d6d6e2ff:10')!;
    for (const scheme of ['dark', 'light'] as const) {
      const neutral = resolvePlaybackBackdropTheme(monoCover, scheme);
      for (const stop of [neutral.base, neutral.start, neutral.center, neutral.end, neutral.flowPrimary, neutral.flowAccent, neutral.flowHighlight]) {
        expect(rgbToOklch(rgb(stop)).c).toBeLessThan(0.01);
      }
      const tones = resolvePlaybackBackdropTheme(sepia, scheme);
      for (const stop of [tones.start, tones.center, tones.end]) {
        const color = rgb(stop);
        expect(color.r).toBeGreaterThanOrEqual(color.b);
        expect(rgbToOklch(color).c).toBeLessThanOrEqual(0.04);
      }
      const pastel = rgb('ebeedf');
      const flow = rgb(resolvePlaybackBackdropTheme(mono(pastel), scheme).flowPrimary);
      expect(rgbToOklch(flow).c).toBeLessThanOrEqual(rgbToOklch(pastel).c + 0.002);
    }
  });

  it.each(['light', 'dark'] as const)('keeps the final %s animation within three degrees across all hue families', scheme => {
    const light = scheme === 'light';
    const ink = rgb(light ? '0f172a' : 'f3f3f1');
    const covers = ['1c52e4','e0c64a','e62e3d','2a9d8f','00a5e4','1aa45a','d620b8','dc1824','40545c'].map(rgb);
    for (let h = 0; h < 360; h += 5) covers.push(oklchToSrgb({ l: 0.68, c: 0.3, h }));
    for (const original of covers) {
      const palette = mono(original);
      const h = rgbToOklch(original).h;
      const colors = resolvePlaybackBackdropTheme(palette, scheme);
      const linear = resolveAmbientFlowPalette(colors);
      const angles: number[] = [];
      let minimumContrast = Infinity;
      for (let seconds = 0; seconds < 60; seconds += 3) {
        for (let y = 0; y < 8; y++) for (let x = 0; x < 8; x++) {
          const color = sampleAmbientFlowRgb(linear, (x + 0.5) / 8, (y + 0.5) / 8, 320, 320, 1.5, seconds);
          minimumContrast = Math.min(minimumContrast, contrastRatio(color, ink));
          const lch = rgbToOklch(color);
          if (lch.c >= 0.03) angles.push(hueDistance(h, lch.h));
        }
      }
      angles.sort((a, b) => a - b);
      if (rgbToOklch(original).c < 0.03) {
        expect(rgbToOklch(rgb(colors.flowPrimary)).c).toBeLessThan(0.03);
        expect(rgb(colors.flowPrimary).b).toBeGreaterThan(rgb(colors.flowPrimary).r);
      } else {
        expect(angles.length).toBeGreaterThan(0);
        expect(angles[Math.floor(angles.length * 0.95)], `${scheme} ${rgbToHex(original)}`).toBeLessThanOrEqual(3);
      }
      expect(minimumContrast).toBeGreaterThanOrEqual(4.5);
      const stops = [colors.start, colors.center, colors.end, colors.base].map(rgb);
      for (const stop of stops) {
        expect(contrastRatio(stop, ink)).toBeGreaterThanOrEqual(light ? 10 : 6.4);
        expect(rgbToOklch(stop).c).toBeLessThanOrEqual(light ? 0.12 : 0.13);
        if (light) {
          expect(relativeLuminance(stop)).toBeGreaterThanOrEqual(0.54);
          expect(relativeLuminance(stop)).toBeLessThanOrEqual(0.99);
          expect(contrastRatio(stop, rgb('1b4269'))).toBeGreaterThanOrEqual(5.8);
        } else {
          expect(relativeLuminance(stop)).toBeLessThanOrEqual(0.1);
          expect(contrastRatio(stop, rgb('ffffff'))).toBeGreaterThanOrEqual(7);
        }
      }
      const lobes = [colors.end, colors.flowPrimary, colors.flowAccent, colors.flowHighlight].map(rgb);
      for (const color of lobes) expect(contrastRatio(color, ink)).toBeGreaterThanOrEqual(4.5);
      const levels = lobes.map(c => rgbToOklch(c).l);
      expect(Math.max(...levels) - Math.min(...levels)).toBeGreaterThan(0.24);
      const tint = rgb(resolvePlaybackSurfaceTint(palette, scheme)!);
      expect(contrastRatio(tint, ink)).toBeGreaterThanOrEqual(light ? 14 : 12);
    }
    expect(resolvePlaybackSurfaceTint(null, scheme)).toBeNull();
  });

  it('rotates fresh gradients at least 85 degrees and keeps lights on the start hemisphere', () => {
    const first = createPlaybackBackdropLayout(null, () => 0.15);
    const second = createPlaybackBackdropLayout(first.angleDeg, () => 0.25);
    expect(hueDistance(first.angleDeg, second.angleDeg)).toBeGreaterThanOrEqual(85);
    for (const layout of [first, second]) {
      expect(layout.angleDeg).toBeGreaterThanOrEqual(0);
      expect(layout.angleDeg).toBeLessThan(360);
      const rad = layout.angleDeg * Math.PI / 180;
      for (const [x, y] of [[layout.orb1X, layout.orb1Y], [layout.orb2X, layout.orb2Y]]) {
        expect(x).toBeGreaterThanOrEqual(8);
        expect(x).toBeLessThanOrEqual(92);
        expect(y).toBeGreaterThanOrEqual(10);
        expect(y).toBeLessThanOrEqual(90);
        expect((x - 50) * -Math.sin(rad) + (y - 50) * Math.cos(rad)).toBeGreaterThan(0);
      }
    }
  });
});
