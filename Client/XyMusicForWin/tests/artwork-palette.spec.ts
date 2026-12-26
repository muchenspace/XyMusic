import { describe, expect, it } from "vitest";
import {
  contrastRatio,
  createPlaybackBackdropLayout,
  extractArtworkPaletteFromPixels,
  hexToRgb,
  relativeLuminance,
  resolvePlaybackBackdropTheme,
  resolvePlaybackSurfaceTint,
  rgbToOklch,
  type ArtworkPalette,
  type RgbColor,
} from "../src/domain/artworkPalette";

describe("domain artwork palette extraction and OKLCH theme calibration", () => {
  it("returns null for empty, invalid, or fully transparent pixel buffers", () => {
    expect(extractArtworkPaletteFromPixels(new Uint8ClampedArray(0), 0, 0)).toBeNull();
    expect(extractArtworkPaletteFromPixels(new Uint8ClampedArray(12), 2, 2)).toBeNull();
    const transparent = new Uint8ClampedArray(4 * 4 * 4);
    expect(extractArtworkPaletteFromPixels(transparent, 4, 4)).toBeNull();
  });

  it("extracts dominant artwork color while ignoring near-white border noise and keeps analogous harmony", () => {
    const pixels = buildColorRegions(16, 16, [
      { ratio: 0.28, color: { r: 252, g: 252, b: 252 } },
      { ratio: 0.52, color: { r: 30, g: 92, b: 176 } },
      { ratio: 0.2, color: { r: 62, g: 148, b: 214 } },
    ]);

    const palette = extractArtworkPaletteFromPixels(pixels, 16, 16);
    expect(palette).not.toBeNull();
    expect(palette!.primary.b).toBeGreaterThan(palette!.primary.r + 80);

    const dark = resolvePlaybackBackdropTheme(palette!, "dark");
    const primaryHue = rgbToOklch(hexToRgb(dark.start)!).h;
    for (const stopHex of [dark.center, dark.highlight, dark.end]) {
      expect(hueDistance(primaryHue, rgbToOklch(hexToRgb(stopHex)!).h)).toBeLessThanOrEqual(55);
    }
  });

  it("keeps pure monochrome covers strictly neutral and preserves warm vintage sepia covers without green or purple corners", () => {
    const pureMonoPixels = buildColorRegions(16, 16, [
      { ratio: 0.5, color: { r: 42, g: 44, b: 42 } },
      { ratio: 0.5, color: { r: 204, g: 204, b: 206 } },
    ]);
    const pureMonoPalette = extractArtworkPaletteFromPixels(pureMonoPixels, 16, 16)!;
    for (const scheme of ["dark", "light"] as const) {
      const backdrop = resolvePlaybackBackdropTheme(pureMonoPalette, scheme);
      for (const stopHex of [backdrop.base, backdrop.start, backdrop.center, backdrop.highlight, backdrop.end,
        backdrop.flowPrimary, backdrop.flowAccent, backdrop.flowHighlight]) {
        expect(rgbToOklch(hexToRgb(stopHex)!).c).toBeLessThan(0.01);
      }
    }

    const vintageSepiaPixels = buildColorRegions(16, 16, [
      { ratio: 0.4, color: { r: 46, g: 42, b: 36 } },
      { ratio: 0.5, color: { r: 176, g: 162, b: 142 } },
      { ratio: 0.1, color: { r: 214, g: 214, b: 226 } },
    ]);
    const sepiaPalette = extractArtworkPaletteFromPixels(vintageSepiaPixels, 16, 16)!;

    const darkSepia = resolvePlaybackBackdropTheme(sepiaPalette, "dark");
    const darkStart = hexToRgb(darkSepia.start)!;
    const darkStartOklch = rgbToOklch(darkStart);
    expect(darkStart.r).toBeGreaterThan(darkStart.b);
    expect(darkStartOklch.c).toBeGreaterThanOrEqual(0.01);
    expect(darkStartOklch.c).toBeLessThanOrEqual(0.04);
    for (const stopHex of [darkSepia.center, darkSepia.highlight, darkSepia.end]) {
      const stopRgb = hexToRgb(stopHex)!;
      expect(stopRgb.r).toBeGreaterThanOrEqual(stopRgb.b);
      expect(hueDistance(darkStartOklch.h, rgbToOklch(stopRgb).h)).toBeLessThanOrEqual(25);
    }

    const lightSepia = resolvePlaybackBackdropTheme(sepiaPalette, "light");
    const lightStart = hexToRgb(lightSepia.start)!;
    expect(lightStart.r).toBeGreaterThan(lightStart.b);
    expect(rgbToOklch(lightStart).c).toBeGreaterThanOrEqual(0.008);
    expect(rgbToOklch(lightStart).c).toBeLessThanOrEqual(0.036);
  });

  it("warm-shifts dark-mode golden-yellow covers into bronze-amber instead of muddy olive while keeping true greens green", () => {
    const goldenPixels = buildColorRegions(16, 16, [
      { ratio: 0.4, color: { r: 36, g: 30, b: 22 } },
      { ratio: 0.48, color: { r: 224, g: 198, b: 74 } },
      { ratio: 0.12, color: { r: 214, g: 122, b: 38 } },
    ]);
    const goldenPalette = extractArtworkPaletteFromPixels(goldenPixels, 16, 16)!;
    const goldenDark = resolvePlaybackBackdropTheme(goldenPalette, "dark");
    const goldenStart = hexToRgb(goldenDark.start)!;
    const goldenStartOklch = rgbToOklch(goldenStart);

    expect(goldenStart.r).toBeGreaterThan(goldenStart.g);
    expect(goldenStartOklch.h).toBeLessThan(78);

    const greenPalette: ArtworkPalette = {
      primary: { r: 26, g: 164, b: 90 },
      secondary: { r: 16, g: 108, b: 70 },
      highlight: { r: 86, g: 214, b: 138 },
    };
    const greenDark = resolvePlaybackBackdropTheme(greenPalette, "dark");
    const greenStart = hexToRgb(greenDark.start)!;
    expect(greenStart.g).toBeGreaterThan(greenStart.r);
    expect(greenStart.g).toBeGreaterThan(greenStart.b);
  });

  it("separates vivid moving orbs across light and dark themes while keeping lyrics legible, even for muted artwork", () => {
    const muted = { r: 64, g: 84, b: 92 };
    const covers = [...extremeSamplePalettes().map(sample => sample.palette), {
      primary: muted, secondary: muted, highlight: muted,
    }];
    for (const palette of covers) {
      for (const scheme of ["light", "dark"] as const) {
        const colors = resolvePlaybackBackdropTheme(palette, scheme);
        const text = hexToRgb(scheme === "light" ? "#0f172a" : "#f3f3f1")!;
        const flowLobes = [colors.end, colors.flowPrimary, colors.flowAccent, colors.flowHighlight];
        const lightnessValues = flowLobes.map((hex) => rgbToOklch(hexToRgb(hex)!).l);
        for (const hex of flowLobes) {
          expect(contrastRatio(hexToRgb(hex)!, text)).toBeGreaterThanOrEqual(4.5);
        }
        // Strong lightness span guarantees visibly distinct moving orbs instead of a flat wash.
        expect(Math.max(...lightnessValues) - Math.min(...lightnessValues)).toBeGreaterThan(0.24);
      }
    }
  });

  it("keeps dark-theme backdrops deep, harmonious, seamless, and high-contrast across all hues", () => {
    const white = hexToRgb("#ffffff")!;
    const darkText = hexToRgb("#f3f3f1")!;

    for (const sample of extremeSamplePalettes()) {
      const backdrop = resolvePlaybackBackdropTheme(sample.palette, "dark");
      const startOklch = rgbToOklch(hexToRgb(backdrop.start)!);

      for (const stopHex of [backdrop.base, backdrop.start, backdrop.center, backdrop.highlight, backdrop.end]) {
        const stopRgb = hexToRgb(stopHex)!;
        const stopOklch = rgbToOklch(stopRgb);
        expect(relativeLuminance(stopRgb)).toBeLessThanOrEqual(0.1);
        expect(contrastRatio(stopRgb, white)).toBeGreaterThanOrEqual(7.0);
        expect(contrastRatio(stopRgb, darkText)).toBeGreaterThanOrEqual(6.4);
        expect(stopOklch.c).toBeLessThanOrEqual(0.13);
        if (sample.chromatic && startOklch.c >= 0.02 && stopOklch.c >= 0.02) {
          expect(hueDistance(startOklch.h, stopOklch.h)).toBeLessThanOrEqual(55);
        }
      }

      if (sample.chromatic) {
        expect(startOklch.c).toBeGreaterThanOrEqual(0.04);
      }
      expect(relativeLuminance(hexToRgb(backdrop.start)!)).toBeGreaterThan(relativeLuminance(hexToRgb(backdrop.end)!));
    }
  });

  it("keeps light-theme backdrops clearly album-colored yet luminous, seamless, and readable across all hues", () => {
    const lightText = hexToRgb("#0f172a")!;
    const lightHighlightLyric = hexToRgb("#1b4269")!;

    for (const sample of extremeSamplePalettes()) {
      const backdrop = resolvePlaybackBackdropTheme(sample.palette, "light");
      const startOklch = rgbToOklch(hexToRgb(backdrop.start)!);

      for (const stopHex of [backdrop.base, backdrop.start, backdrop.center, backdrop.highlight, backdrop.end]) {
        const stopRgb = hexToRgb(stopHex)!;
        const stopOklch = rgbToOklch(stopRgb);
        expect(relativeLuminance(stopRgb)).toBeGreaterThanOrEqual(0.54);
        expect(relativeLuminance(stopRgb)).toBeLessThanOrEqual(0.99);
        expect(contrastRatio(stopRgb, lightText)).toBeGreaterThanOrEqual(10.0);
        expect(contrastRatio(stopRgb, lightHighlightLyric)).toBeGreaterThanOrEqual(5.8);
        expect(stopOklch.c).toBeLessThanOrEqual(0.12);
      }

      if (sample.chromatic) {
        expect(startOklch.c).toBeGreaterThanOrEqual(0.035);
      }
      expect(relativeLuminance(hexToRgb(backdrop.end)!)).toBeGreaterThan(relativeLuminance(hexToRgb(backdrop.start)!));
    }
  });

  it("uses 70/30 additive area-dominant scoring so pastel and dark-muted covers resist small vivid accents while keeping monochrome clean", () => {
    const pastelMintWithSmallOrangeHair = buildColorRegions(20, 20, [
      { ratio: 0.26, color: { r: 168, g: 230, b: 220 } },
      { ratio: 0.24, color: { r: 158, g: 223, b: 213 } },
      { ratio: 0.2, color: { r: 178, g: 235, b: 225 } },
      { ratio: 0.12, color: { r: 232, g: 223, b: 211 } },
      { ratio: 0.1, color: { r: 43, g: 58, b: 66 } },
      { ratio: 0.05, color: { r: 166, g: 75, b: 42 } },
      { ratio: 0.03, color: { r: 229, g: 178, b: 147 } },
    ]);
    const mintPalette = extractArtworkPaletteFromPixels(pastelMintWithSmallOrangeHair, 20, 20)!;
    const mintDark = resolvePlaybackBackdropTheme(mintPalette, "dark");
    expect(mintPalette.primary.g).toBeGreaterThan(mintPalette.primary.r);
    expect(mintPalette.secondary.g).toBeGreaterThan(mintPalette.secondary.r);
    for (const stopHex of [mintDark.start, mintDark.center, mintDark.highlight, mintDark.end]) {
      const rgb = hexToRgb(stopHex)!;
      expect(rgb.g).toBeGreaterThan(rgb.r);
    }
    const mintDarkTint = hexToRgb(resolvePlaybackSurfaceTint(mintPalette, "dark")!)!;
    expect(mintDarkTint.g).toBeGreaterThan(mintDarkTint.r);

    const darkMutedNavyWithSmallRedLogo = buildColorRegions(20, 20, [
      { ratio: 0.5, color: { r: 27, g: 36, b: 52 } },
      { ratio: 0.38, color: { r: 20, g: 21, b: 24 } },
      { ratio: 0.12, color: { r: 230, g: 46, b: 61 } },
    ]);
    const navyPalette = extractArtworkPaletteFromPixels(darkMutedNavyWithSmallRedLogo, 20, 20)!;
    expect(navyPalette.primary.b).toBeGreaterThan(navyPalette.primary.r);

    const whiteBorderLavenderWithNeonSticker = buildColorRegions(20, 20, [
      { ratio: 0.73, color: { r: 248, g: 248, b: 248 } },
      { ratio: 0.18, color: { r: 184, g: 156, b: 200 } },
      { ratio: 0.09, color: { r: 57, g: 230, b: 57 } },
    ]);
    const lavenderPalette = extractArtworkPaletteFromPixels(whiteBorderLavenderWithNeonSticker, 20, 20)!;
    expect(lavenderPalette.primary.b).toBeGreaterThan(lavenderPalette.primary.g);

    const monochromePortraitWithSmallRose = buildColorRegions(20, 20, [
      { ratio: 0.5, color: { r: 18, g: 18, b: 20 } },
      { ratio: 0.42, color: { r: 236, g: 236, b: 238 } },
      { ratio: 0.05, color: { r: 217, g: 38, b: 56 } },
      { ratio: 0.03, color: { r: 216, g: 164, b: 136 } },
    ]);
    const monoPalette = extractArtworkPaletteFromPixels(monochromePortraitWithSmallRose, 20, 20)!;
    const monoDarkTint = hexToRgb(resolvePlaybackSurfaceTint(monoPalette, "dark")!)!;
    const monoLightTint = hexToRgb(resolvePlaybackSurfaceTint(monoPalette, "light")!)!;
    expect(rgbToOklch(monoDarkTint).c).toBeLessThan(0.005);
    expect(rgbToOklch(monoLightTint).c).toBeLessThan(0.005);
    expect(relativeLuminance(monoLightTint)).toBeLessThan(relativeLuminance(hexToRgb("#f8fafc")!));

    const muddyWallWithComparableAzureSubject = buildColorRegions(20, 20, [
      { ratio: 0.37, color: { r: 30, g: 31, b: 34 } },
      { ratio: 0.35, color: { r: 143, g: 134, b: 125 } },
      { ratio: 0.28, color: { r: 29, g: 116, b: 230 } },
    ]);
    const azurePalette = extractArtworkPaletteFromPixels(muddyWallWithComparableAzureSubject, 20, 20)!;
    expect(azurePalette.primary.b).toBeGreaterThan(azurePalette.primary.r + 100);
  });

  it("resolves restrained uniform surface tints with strong contrast in both themes", () => {
    const white = hexToRgb("#ffffff")!;
    const lightText = hexToRgb("#0f172a")!;
    const bluePalette: ArtworkPalette = {
      primary: { r: 30, g: 107, b: 214 },
      secondary: { r: 42, g: 157, b: 143 },
      highlight: { r: 114, g: 200, b: 232 },
    };

    const darkTint = hexToRgb(resolvePlaybackSurfaceTint(bluePalette, "dark")!)!;
    const lightTint = hexToRgb(resolvePlaybackSurfaceTint(bluePalette, "light")!)!;

    expect(darkTint.b).toBeGreaterThan(darkTint.r);
    expect(contrastRatio(darkTint, white)).toBeGreaterThanOrEqual(12.0);
    expect(lightTint.b).toBeGreaterThan(lightTint.r);
    expect(contrastRatio(lightTint, lightText)).toBeGreaterThanOrEqual(14.0);
    expect(resolvePlaybackSurfaceTint(null, "dark")).toBeNull();
  });

  it("generates fresh randomized backdrop paths rotated at least 85 deg while keeping glows on the start hemisphere", () => {
    const first = createPlaybackBackdropLayout(null, () => 0.15);
    const second = createPlaybackBackdropLayout(first.angleDeg, () => 0.25);

    expect(hueDistance(first.angleDeg, second.angleDeg)).toBeGreaterThanOrEqual(85);
    for (const layout of [first, second]) {
      expect(layout.angleDeg).toBeGreaterThanOrEqual(0);
      expect(layout.angleDeg).toBeLessThan(360);
      const rad = (layout.angleDeg * Math.PI) / 180;
      const startDirX = -Math.sin(rad);
      const startDirY = Math.cos(rad);
      for (const [x, y] of [[layout.orb1X, layout.orb1Y], [layout.orb2X, layout.orb2Y]] as const) {
        expect(x).toBeGreaterThanOrEqual(8);
        expect(x).toBeLessThanOrEqual(92);
        expect(y).toBeGreaterThanOrEqual(10);
        expect(y).toBeLessThanOrEqual(90);
        // Dot product with the start-pole direction stays positive (never washes over the end pole).
        expect((x - 50) * startDirX + (y - 50) * startDirY).toBeGreaterThan(0);
      }
    }
  });
});

function buildColorRegions(
  width: number,
  height: number,
  regions: ReadonlyArray<{ ratio: number; color: RgbColor }>,
): Uint8ClampedArray {
  const total = width * height;
  const pixels = new Uint8ClampedArray(total * 4);
  let cursor = 0;

  regions.forEach((region, index) => {
    const end = index === regions.length - 1
      ? total
      : Math.min(total, cursor + Math.round(total * region.ratio));
    for (let pixel = cursor; pixel < end; pixel += 1) {
      const offset = pixel * 4;
      pixels[offset] = region.color.r;
      pixels[offset + 1] = region.color.g;
      pixels[offset + 2] = region.color.b;
      pixels[offset + 3] = 255;
    }
    cursor = end;
  });

  return pixels;
}

function extremeSamplePalettes(): ReadonlyArray<{ name: string; chromatic: boolean; palette: ArtworkPalette }> {
  const make = (primary: RgbColor, secondary: RgbColor, highlight: RgbColor): ArtworkPalette => ({
    primary,
    secondary,
    highlight,
  });
  return [
    { name: "crimson", chromatic: true, palette: make({ r: 220, g: 24, b: 36 }, { r: 132, g: 18, b: 42 }, { r: 255, g: 112, b: 86 }) },
    { name: "amber-yellow", chromatic: true, palette: make({ r: 245, g: 205, b: 28 }, { r: 196, g: 132, b: 20 }, { r: 255, g: 235, b: 110 }) },
    { name: "emerald", chromatic: true, palette: make({ r: 24, g: 168, b: 92 }, { r: 14, g: 102, b: 78 }, { r: 96, g: 224, b: 148 }) },
    { name: "cobalt-blue", chromatic: true, palette: make({ r: 28, g: 82, b: 228 }, { r: 20, g: 46, b: 148 }, { r: 86, g: 164, b: 255 }) },
    { name: "magenta", chromatic: true, palette: make({ r: 214, g: 32, b: 184 }, { r: 120, g: 26, b: 136 }, { r: 246, g: 118, b: 224 }) },
    { name: "discordant-clash", chromatic: true, palette: make({ r: 208, g: 40, b: 48 }, { r: 30, g: 170, b: 150 }, { r: 80, g: 120, b: 240 }) },
    { name: "near-black", chromatic: false, palette: make({ r: 10, g: 10, b: 12 }, { r: 22, g: 24, b: 28 }, { r: 44, g: 48, b: 54 }) },
    { name: "near-white", chromatic: false, palette: make({ r: 248, g: 248, b: 246 }, { r: 228, g: 228, b: 226 }, { r: 255, g: 255, b: 255 }) },
  ];
}

function hueDistance(left: number, right: number): number {
  const diff = Math.abs(left - right) % 360;
  return diff > 180 ? 360 - diff : diff;
}
