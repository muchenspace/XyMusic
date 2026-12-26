import { readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";

const baseStyles = readFileSync(path.resolve(import.meta.dirname, "../src/styles/base.css"), "utf8");
const backdropStyles = readFileSync(path.resolve(import.meta.dirname, "../src/styles/album-backdrop.css"), "utf8");
const contentStyles = readFileSync(path.resolve(import.meta.dirname, "../src/styles/content.css"), "utf8");
const desktopLyricsStyles = readFileSync(path.resolve(import.meta.dirname, "../src/styles/desktop-lyrics.css"), "utf8");
const overlayStyles = readFileSync(path.resolve(import.meta.dirname, "../src/styles/overlays.css"), "utf8");
const shellStyles = readFileSync(path.resolve(import.meta.dirname, "../src/styles/shell.css"), "utf8");
const glassStyles = readFileSync(path.resolve(import.meta.dirname, "../src/styles/glass.css"), "utf8");
const tokenStyles = readFileSync(path.resolve(import.meta.dirname, "../src/styles/tokens.css"), "utf8");

describe("rendering style guards", () => {
  it("keeps intrinsic-size containment off variable-height grid cards", () => {
    for (const selector of [".collection-card", ".artist-card", ".playlist-library-card"]) {
      const declarations = declarationsFor(contentStyles, selector);
      expect(declarations).not.toMatch(/\bcontent-visibility\s*:/u);
      expect(declarations).not.toMatch(/\bcontain-intrinsic-size\s*:/u);
    }
  });

  it("retains content visibility for fixed-height discovery rows", () => {
    const declarations = declarationsFor(contentStyles, ".random-track-card");
    expect(declarations).toMatch(/\bcontent-visibility\s*:\s*auto/u);
    expect(declarations).toMatch(/\bcontain-intrinsic-size\s*:/u);
  });

  it("keeps intrinsic-size containment off variable-height lyric lines", () => {
    const declarations = declarationsForRelatedSelectors(overlayStyles, ".lyric-line");
    expect(declarations).not.toMatch(/\bcontent-visibility\s*:/u);
    expect(declarations).not.toMatch(/\bcontain-intrinsic-size\s*:/u);
  });

  it("wraps unbroken playback lyrics in both the source and highlight layers", () => {
    for (const selector of [
      ".lyric-line strong",
      ".lyric-line-words",
      ".word-by-word-lyric-overlay-copy",
    ]) {
      expect(declarationsFor(overlayStyles, selector)).toMatch(/\boverflow-wrap\s*:\s*anywhere/u);
    }
  });

  it("wraps unbroken desktop lyrics in both the source and highlight layers", () => {
    for (const selector of [
      ".desktop-lyric-line p",
      ".desktop-lyric-words",
      ".word-by-word-lyric-overlay-copy",
    ]) {
      expect(declarationsFor(desktopLyricsStyles, selector)).toMatch(/\boverflow-wrap\s*:\s*anywhere/u);
    }
  });

  it("keeps the outgoing desktop lyric from resizing the current grid row", () => {
    const outgoing = declarationsFor(desktopLyricsStyles, ".desktop-lyric-line-outgoing");
    expect(outgoing).toMatch(/\bposition\s*:\s*absolute/u);
    expect(outgoing).toMatch(/\btop\s*:\s*var\(--desktop-lyrics-copy-padding-start\)/u);
    expect(declarationsFor(desktopLyricsStyles, ".desktop-lyric-line-current"))
      .toMatch(/\bgrid-area\s*:\s*current/u);
  });

  it("keeps checkbox controls out of text-input sizing rules", () => {
    const textInputSelector = 'input:not([type="range"], [type="checkbox"], [type="radio"])';
    const inputSelectors = [...baseStyles.matchAll(/input:not\([^)]*\)/gu)].map((match) => match[0]);
    expect(inputSelectors.length).toBeGreaterThan(0);
    expect(new Set(inputSelectors)).toEqual(new Set([textInputSelector]));

    const checkbox = declarationsFor(baseStyles, 'input[type="checkbox"]');
    expect(checkbox).toMatch(/\bwidth\s*:\s*16px/u);
    expect(checkbox).toMatch(/\bheight\s*:\s*16px/u);
    expect(checkbox).toMatch(/\bmin-height\s*:\s*16px/u);
    expect(checkbox).toMatch(/\bpadding\s*:\s*0/u);
  });

  it("prevents playlist row actions from shrinking below their declared size", () => {
    expect(declarationsFor(contentStyles, ".track-actions button"))
      .toMatch(/\bflex\s*:\s*0\s+0\s+26px/u);
    expect(declarationsFor(contentStyles, ".track-actions"))
      .toMatch(/\bgap\s*:\s*2px/u);
  });

  it("keeps playlist drag feedback elevated while other rows move without bounce", () => {
    const dragging = declarationsFor(contentStyles, ".track-row.dragging");
    expect(dragging).toMatch(/\bbackground\s*:\s*color-mix/u);
    expect(dragging).toMatch(/\bbox-shadow\s*:\s*var\(--shadow-md\)/u);
    expect(dragging).toMatch(/\bscale\s*:\s*1\.012/u);
    expect(dragging).toMatch(/\btransform\s*:\s*translateY\(var\(--track-drag-offset-y/u);

    expect(dragging).not.toMatch(/\btransform\s+\d+ms/u);
    expect(declarationsFor(contentStyles, ".track-row.dragging.settling"))
      .toMatch(/\btransform\s+140ms\s+cubic-bezier\(0\.2,\s*0,\s*0,\s*1\)/u);
  });

  it("keeps play buttons anchored to the corner of their own cover as the grid scrolls", () => {
    expect(declarationsFor(contentStyles, ".cover-frame")).toContain("place-items: end");
    expect(declarationsFor(contentStyles, ".cover-frame .cover-play")).toContain("margin: 10px");
    expect(declarationsForRelatedSelectors(contentStyles, ".cover-play")).not.toContain("position: sticky");
    expect(declarationsFor(contentStyles, ".collection-card .cover-play")).toBe("");
  });

  it("reserves a separate row for the player so it cannot cover the scrollable content", () => {
    expect(declarationsFor(shellStyles, ".player-dock")).toContain("bottom: var(--bar-bottom)");
    expect(declarationsFor(shellStyles, ".player-dock")).toContain("margin-inline: auto");
    expect(declarationsFor(shellStyles, ".app-shell")).toMatch(/--bar-clearance:.*--bar-height.*--bar-bottom/u);
    expect(declarationsFor(shellStyles, ".app-shell.has-player"))
      .toContain("grid-template-rows: var(--titlebar-height) minmax(0, 1fr) var(--bar-clearance)");
    expect(declarationsFor(shellStyles, ".main-view")).toContain("grid-row: 2");
    expect(declarationsFor(contentStyles, ".has-player .page-content")).not.toContain("--bar-clearance");
  });

  it("fits the playback gradient to the lyrics menu without a neutral glass fill covering it", () => {
    const lyricsView = readFileSync(path.resolve(import.meta.dirname, "../src/presentation/components/LyricsView.vue"), "utf8");
    expect(lyricsView).toMatch(/class="lyrics-context-menu"[\s\S]+?<AlbumBackdropLayers v-if="backdrop"/u);
    const menu = declarationsFor(overlayStyles, ".lyrics-context-menu")
      + declarationsFor(backdropStyles, ".album-backdrop-layer")
      + declarationsFor(backdropStyles, ".lyrics-context-menu .album-backdrop-layer");
    expect(menu).toContain("background-color: var(--lyrics-backdrop-base)");
    expect(menu).toContain("linear-gradient(");
    expect(menu.match(/radial-gradient\(/gu)).toHaveLength(2);
    expect(menu).toContain("background-size: 100% 100%");
    expect(menu).toContain("background-repeat: no-repeat");
    expect(menu).not.toContain("--glass-fill:");
    expect(lyricsView).not.toContain("<GlassSurface");
    expect(declarationsFor(glassStyles, ".glass-surface")).toContain("var(--glass-fill, var(--glass-panel))");
  });

  it("drives dynamic flow through a single GPU WebGL renderer with isotropic cover blits and no CPU pixel loops", () => {
    for (const panel of [".journal-dialog", ".player-popup", ".player-glass", ".queue-colors", ".lyrics-context-menu"]) {
      expect(declarationsFor(backdropStyles, `${panel} .album-backdrop-layer`)).toContain("background-size: 100% 100%");
    }
    const motion = readFileSync(path.resolve(import.meta.dirname, "../src/presentation/composables/usePlaybackBackdrop.ts"), "utf8");
    const renderer = readFileSync(path.resolve(import.meta.dirname, "../src/presentation/components/ui/ambientFlowRenderer.ts"), "utf8");
    expect(motion).toContain("prefers-reduced-motion: reduce");
    expect(motion).toContain('player.value?.drift !== "running"');
    expect(motion).toContain("cancelAnimationFrame");
    expect(motion).toContain("AmbientFlowRenderer");
    expect(motion).not.toContain("putImageData");
    expect(motion).not.toMatch(/(?:\.style\.|getBoundingClientRect|toDataURL|setInterval)/u);
    expect(renderer).toContain('getContext("webgl"');
    expect(renderer).toContain("computeFlowCoverCrop");
    expect(renderer).toContain("webglcontextlost");
    expect(renderer).not.toContain("putImageData");
    expect(renderer).not.toContain("setInterval");
    expect(backdropStyles).not.toMatch(/@keyframes|animation:/u);
    expect(declarationsFor(backdropStyles, ".album-backdrop-layer[data-drift]")).toContain("background-image: none");
    expect(declarationsFor(backdropStyles, ".album-flow")).toContain("transform: translateZ(0)");
    expect(declarationsFor(backdropStyles, ".album-flow")).not.toMatch(/background|filter|opacity/u);
  });

  it("stretches the precomputed lyric fades over the viewport without rasterizing gradient masks", () => {
    const viewport = declarationsFor(overlayStyles, ".lyrics-scroll-frame");
    const plain = declarationsFor(overlayStyles, ".lyrics-scroll-frame.plain");
    expect(viewport).toContain('mask-image: url("../assets/lyrics-fade-synced.png")');
    expect(plain).toContain('mask-image: url("../assets/lyrics-fade-plain.png")');
    expect(viewport).toContain("mask-size: 100% 100.2%");
    expect(viewport).toContain("mask-position: center");
    expect(viewport).toContain("mask-repeat: no-repeat");
    expect(`${viewport}${plain}`).not.toContain("gradient(");
  });

  it("keeps the dock on an opaque theme base, subtle when collapsed alone, and full-strength same-source when expanded or window-matched", () => {
    expect(tokenStyles.match(/--player-glass:\s*#[0-9a-f]{6};/gu)).toHaveLength(2);
    expect(tokenStyles).not.toMatch(/--glass-(start|end)/u);
    expect(declarationsFor(shellStyles, ".player-glass")).not.toContain("backdrop-filter");
    expect(declarationsFor(shellStyles, ".player-popup")).toContain("background: var(--surface-solid)");
    const strength = (selector: string) => Number(/opacity: ([.\d]+)/u.exec(declarationsFor(shellStyles, selector))?.[1]);
    const home = strength(".player-glass .album-backdrop-layers");
    expect(home).toBeGreaterThan(0);
    expect(home).toBeLessThanOrEqual(0.3);
    expect(declarationsFor(shellStyles, ".expanded .player-glass .album-backdrop-layers")).toContain("opacity: 1");
    expect(declarationsFor(shellStyles, ".is-full-backdrop .player-glass .album-backdrop-layers")).toContain("opacity: 1");
  });

  it("reveals the optional playback gradient through crossfade layers", () => {
    expect(declarationsFor(overlayStyles, ".lyrics-view")).toContain("padding-bottom: var(--bar-clearance)");
    expect(backdropStyles).not.toContain("--lyrics-backdrop-controls");
    expect(backdropStyles).not.toContain(":has(");
    expect(tokenStyles).not.toMatch(/@property\s+--lyrics-(?:backdrop|orb)/u);
    const layerGradient = declarationsFor(backdropStyles, ".album-backdrop-layer");
    expect(layerGradient).toContain("linear-gradient(");
    expect(layerGradient.match(/radial-gradient\(/gu)).toHaveLength(2);
    expect(declarationsFor(backdropStyles, ".window-shell")).not.toContain("gradient(");
    expect(declarationsFor(backdropStyles, ".window-shell.has-album-backdrop")).toBe("");
    expect(declarationsFor(backdropStyles, ".window-shell > .album-backdrop-layers")).not.toContain("opacity:");
    expect(declarationsFor(backdropStyles, ".window-shell.lyrics-opaque > .album-backdrop-layers")).toContain("display: none");
    expect(declarationsFor(glassStyles, ".window-shell")).toContain("background: var(--bg)");
    expect(declarationsFor(glassStyles, ".window-shell")).not.toContain("radial-gradient(");
    expect(declarationsFor(shellStyles, ".player-glass")).toContain("var(--player-glass)");
    expect(declarationsFor(glassStyles, ".glass-surface")).toContain("pointer-events: none");
    expect(declarationsFor(shellStyles, ".sidebar")).toContain("var(--glass-pane)");
    expect(declarationsFor(shellStyles, ".has-player .main-view")).not.toContain("mask-image");
    expect(declarationsFor(shellStyles, ".player-art .artwork-image")).not.toContain("clip-path");
    expect(declarationsFor(overlayStyles, ".lyrics-scroll")).not.toContain("mask-image");
    expect(declarationsFor(overlayStyles, ".lyrics-scroll-frame")).toContain("mask-image");
    for (const surface of [".topbar", ".main-view"]) {
      expect(declarationsFor(shellStyles, surface)).toContain("background: transparent");
    }
  });
});

function declarationsFor(styles: string, selector: string): string {
  const declarations: string[] = [];
  const rules = styles.replace(/\/\*[\s\S]*?\*\//gu, "");
  for (const match of rules.matchAll(/([^{}]+)\{([^{}]*)\}/gu)) {
    if (match[1]!.split(",").map((candidate) => candidate.trim()).includes(selector)) {
      declarations.push(match[2]!);
    }
  }
  return declarations.join("\n");
}

function declarationsForRelatedSelectors(styles: string, selector: string): string {
  const declarations: string[] = [];
  for (const match of styles.matchAll(/([^{}]+)\{([^{}]*)\}/gu)) {
    if (match[1]!.includes(selector)) declarations.push(match[2]!);
  }
  return declarations.join("\n");
}
