import { readdirSync, readFileSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";

const sourceRoot = path.resolve(import.meta.dirname, "../src");
const layerRoots = ["domain", "application", "infrastructure", "presentation", "desktop-lyrics", "ui"] as const;
const forbiddenImports: Record<(typeof layerRoots)[number], ReadonlySet<string>> = {
  domain: new Set(["application", "infrastructure", "presentation", "desktop-lyrics", "ui", "bootstrap"]),
  application: new Set(["infrastructure", "presentation", "desktop-lyrics", "ui", "bootstrap"]),
  infrastructure: new Set(["presentation", "desktop-lyrics", "ui", "bootstrap"]),
  presentation: new Set(["infrastructure", "bootstrap"]),
  "desktop-lyrics": new Set(["infrastructure", "presentation", "bootstrap"]),
  ui: new Set(["application", "infrastructure", "presentation", "desktop-lyrics", "bootstrap"]),
};
// shared may depend on domain only; everything above domain is off-limits.
const sharedForbiddenImports: ReadonlySet<string> = new Set([
  "ui",
  "bootstrap",
  "application",
  "infrastructure",
  "presentation",
  "desktop-lyrics",
]);

describe("source architecture boundaries", () => {
  it("rejects cycles, including type exports, worker entry points and dynamic imports", () => {
    const files = sourceFiles(sourceRoot);
    const modules = new Set(files.map(file => path.normalize(file)));
    const graph = new Map<string, string[]>();
    for (const file of files) {
      const source = readFileSync(file, "utf8");
      const dependencies: string[] = [];
      for (const match of source.matchAll(/(?:\bfrom\s*|\bimport\s*(?:\(\s*)?|\bnew URL\(\s*)["'](\.{1,2}\/[^"']+)["']/gu)) {
        const base = path.resolve(path.dirname(file), match[1]!);
        const target = [base, base + ".ts", base + ".vue", path.join(base, "index.ts")].find(item => modules.has(item));
        if (target) dependencies.push(target);
      }
      graph.set(file, dependencies);
    }
    const seen = new Set<string>();
    const stack: string[] = [];
    const cycles: string[][] = [];
    function visit(file: string): void {
      const start = stack.indexOf(file);
      if (start >= 0) {
        cycles.push([...stack.slice(start), file].map(relative));
        return;
      }
      if (seen.has(file)) return;
      seen.add(file);
      stack.push(file);
      for (const dependency of graph.get(file) ?? []) visit(dependency);
      stack.pop();
    }
    files.forEach(visit);
    expect(cycles).toEqual([]);
  });

  it("releases background activity and page listeners when the root is unmounted", () => {
    const main = readFileSync(path.join(sourceRoot, "main.ts"), "utf8");
    for (const effect of ["queueLoading.cancel", "playbackHandoff.detach", "lyricsCache.clear", "lyricsPreferencePersistence.dispose"]) {
      expect(main).toContain(`services.${effect}()`);
    }
  });

  it("isolates host calls, UI frameworks and HTTP status decisions from the core", () => {
    const violations: string[] = [];
    for (const layer of ["domain", "application", "shared"]) {
      for (const file of sourceFiles(path.join(sourceRoot, layer))) {
        const text = readFileSync(file, "utf8");
        if (/\b(?:crypto|document|navigator|window)\.\w+|\b(?:Date\.now|Math\.random|new Date|new AbortController)\(\s*\)|\.status\s*[!=<>]+\s*[45]\d\d\b/u.test(text)
          || /\b(?:AbortSignal|RequestInit|Response|Window|MediaSession|EventTarget)\b/u.test(text)
          || /(?:from\s*|import\s*\(\s*)["'][^.]/u.test(text)) violations.push(relative(file));
      }
    }
    expect(violations).toEqual([]);
  });

  it("keeps artwork math, extraction and rendering in their owning layers", () => {
    const violations: string[] = [];
    for (const layer of ["domain", "application"]) {
      for (const file of sourceFiles(path.join(sourceRoot, layer))) {
        if (!/artworkPalette|perceptualColor/iu.test(file)) continue;
        const text = readFileSync(file, "utf8");
        if (/\b(?:Worker|OffscreenCanvas|ImageData|ImageBitmap|AbortSignal|WebGL\w*|PlaybackBackdropColors|PlaybackThemeScheme|HTMLElement)\b|rgba\(|--lyrics-backdrop/u.test(text)) {
          violations.push(relative(file));
        }
      }
    }
    const extractor = readFileSync(path.join(sourceRoot, "infrastructure/media/BrowserArtworkPaletteExtractor.ts"), "utf8");
    expect(extractor).toContain("new Worker(");
    expect(extractor).not.toMatch(/analyzeArtwork|drawImage|getImageData/u);
    expect(readFileSync(path.join(sourceRoot, "main.ts"), "utf8")).toContain("services.artworkPalette.dispose()");
    expect(violations).toEqual([]);
  });

  it("isolates native lyrics state from Tauri, OS and serialization details", () => {
    const core = readFileSync(path.resolve(sourceRoot, "../src-tauri/src/lyrics_state.rs"), "utf8");
    expect(core).not.toMatch(/\b(?:tauri|windows|serde|serde_json|keyring)::|#\[serde\b/u);
  });

  it("keeps dependencies pointing inward", () => {
    const violations: string[] = [];
    for (const sourceLayer of layerRoots) {
      for (const file of sourceFiles(path.join(sourceRoot, sourceLayer))) {
        for (const specifier of relativeImports(readFileSync(file, "utf8"))) {
          const target = path.resolve(path.dirname(file), specifier);
          const targetLayer = path.relative(sourceRoot, target).split(path.sep)[0] ?? "";
          if (forbiddenImports[sourceLayer].has(targetLayer)) {
            violations.push(`${relative(file)} imports ${targetLayer} through ${specifier}`);
          }
        }
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps browser persistence and network IO in infrastructure", () => {
    const violations: string[] = [];
    for (const layer of ["domain", "application", "presentation", "desktop-lyrics"] as const) {
      for (const file of sourceFiles(path.join(sourceRoot, layer))) {
        const source = readFileSync(file, "utf8");
        if (/\b(?:localStorage|sessionStorage)\b|\bfetch\s*\(/u.test(source)) violations.push(relative(file));
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps browser exception constructors out of inner layers", () => {
    const violations: string[] = [];
    for (const layer of ["domain", "application"] as const) {
      for (const file of sourceFiles(path.join(sourceRoot, layer))) {
        if (/\bDOMException\b/u.test(readFileSync(file, "utf8"))) violations.push(relative(file));
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps browser file selection out of application contracts", () => {
    const violations: string[] = [];
    for (const layer of ["domain", "application"] as const) {
      for (const file of sourceFiles(path.join(sourceRoot, layer))) {
        if (/\b(?:Blob|File|FileList|HTMLInputElement)\b/u.test(readFileSync(file, "utf8"))) violations.push(relative(file));
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps playback orchestration out of the player store", () => {
    const playerStore = readFileSync(path.join(sourceRoot, "presentation/stores/playerStore.ts"), "utf8");

    expect(playerStore).not.toMatch(/\b(?:AudioPlayer|PlaybackUseCases|PlaybackStateUseCases|PlaybackGrantCache|PlayerPreferences|Notifier|Diagnostics|DesktopIntegration|DesktopMediaSessionCoordinator|PlaybackDesktopIntegration|onMediaAction|updateMediaMetadata|updateMediaPlayback)\b/u);
    expect(playerStore).not.toMatch(/\b(?:window|crypto)\b|services\.(?:audio|playback|playbackGrants|playbackPersistence|playbackPreferences|desktopPlayback|notifier|diagnostics)\b/u);
    expect(playerStore).not.toMatch(/\bsession\.dispose\s*\(/u);
  });

  it("keeps playback snapshots application-owned and favorite mutations in the projection", () => {
    const playbackPort = readFileSync(path.join(sourceRoot, "application/ports/PlaybackSession.ts"), "utf8");
    const playerStore = readFileSync(path.join(sourceRoot, "presentation/stores/playerStore.ts"), "utf8");
    const musicActions = readFileSync(path.join(sourceRoot, "presentation/composables/useMusicActions.ts"), "utf8");

    expect(playbackPort).toMatch(/export type PlaybackQueue = readonly ReadonlyTrack\[\]/u);
    expect(playbackPort).toMatch(/readonly queue: PlaybackQueue/u);
    expect(playerStore).toContain("favoriteOverrides");
    expect(playerStore).toContain("function setFavorite");
    expect(musicActions).not.toMatch(/\btrack\.liked\s*=/u);
  });

  it("keeps mini mode commands and state outside the playback session", () => {
    const session = readFileSync(path.join(sourceRoot, "application/services/PlaybackSession.ts"), "utf8");
    const playbackPort = readFileSync(path.join(sourceRoot, "application/ports/PlaybackSession.ts"), "utf8");
    const app = readFileSync(path.join(sourceRoot, "App.vue"), "utf8");

    expect(session).not.toMatch(/\b(?:DesktopWindow|DesktopWindowController|miniMode|setMiniMode)\b/u);
    expect(playbackPort).not.toMatch(/\b(?:miniMode|setMiniMode)\b/u);
    expect(app).toContain("desktopWindow.miniMode && session.session");
  });

  it("keeps desktop-lyrics orchestration out of the Pinia store", () => {
    const desktopLyricsStore = readFileSync(path.join(sourceRoot, "presentation/stores/desktopLyricsStore.ts"), "utf8");

    expect(desktopLyricsStore).toContain("desktopLyricsController");
    expect(desktopLyricsStore).not.toMatch(/\b(?:DesktopLyrics|UserInterfacePreferences|SerialTaskQueue)\b/u);
    expect(desktopLyricsStore).not.toMatch(/\bwindow\b|services\.(?:desktopLyrics|uiPreferences)\b/u);
    expect(desktopLyricsStore).not.toMatch(/\bcontroller\.dispose\s*\(/u);
  });

  it("keeps native window observation out of presentation", () => {
    const violations: string[] = [];
    for (const layer of ["presentation", "desktop-lyrics"] as const) {
      for (const file of sourceFiles(path.join(sourceRoot, layer))) {
        const source = readFileSync(file, "utf8");
        if (/\bDesktopWindow\b|\.desktopWindow\b|\bonResized\s*\(|\.(?:isMaximized|isFullscreen)\s*\(/u.test(source)) {
          violations.push(relative(file));
        }
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps Tauri APIs behind infrastructure adapters", () => {
    const violations: string[] = [];
    for (const layer of ["domain", "application", "presentation", "desktop-lyrics"] as const) {
      for (const file of sourceFiles(path.join(sourceRoot, layer))) {
        const source = readFileSync(file, "utf8");
        if (/from\s*["']@tauri-apps\//u.test(source) || /import\s*\(\s*["']@tauri-apps\//u.test(source)) {
          violations.push(relative(file));
        }
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps runtime detection and clipboard access behind presentation-facing ports", () => {
    const violations: string[] = [];
    for (const layer of ["presentation", "desktop-lyrics"] as const) {
      for (const file of sourceFiles(path.join(sourceRoot, layer))) {
        const source = readFileSync(file, "utf8");
        if (/\b__TAURI_INTERNALS__\b|\bnavigator\.(?:clipboard|userAgent)\b/u.test(source)) {
          violations.push(relative(file));
        }
      }
    }

    expect(violations).toEqual([]);
  });

  it("exposes the playback session rather than its workflow collaborators", () => {
    const services = readFileSync(path.join(sourceRoot, "application/services.ts"), "utf8");

    expect(services).toMatch(/\bplaybackSession:\s*PlaybackSession\b/u);
    expect(services).not.toMatch(/\b(?:audio|playbackGrants|playbackPersistence|playbackPreferences|desktopPlayback|notifier):\b/u);
    expect(services).toMatch(/\bdesktopLyricsController:\s*DesktopLyricsController\b/u);
    expect(services).not.toMatch(/\bdesktopLyrics:\s*DesktopLyrics\b/u);
    expect(services).toMatch(/\bdesktopWindowController:\s*DesktopWindowController\b/u);
    expect(services).toContain('from "./ports/DesktopWindowController"');
    expect(services).not.toMatch(/\bdesktopWindow:\s*DesktopWindow\b/u);
  });

  it("disposes presentation stores before application services at the composition root", () => {
    const main = readFileSync(path.join(sourceRoot, "main.ts"), "utf8");

    expect(main).toMatch(/\bdisposePinia\(pinia\);/u);
    expect(main.indexOf("disposePinia(pinia)")).toBeLessThan(main.indexOf("services.playbackSession.dispose()"));
  });

  it("keeps shared dependencies below application and out of host APIs", () => {
    const violations: string[] = [];
    for (const file of sourceFiles(path.join(sourceRoot, "shared"))) {
      const source = readFileSync(file, "utf8");
      for (const specifier of relativeImports(source)) {
        const target = path.resolve(path.dirname(file), specifier);
        const targetLayer = path.relative(sourceRoot, target).split(path.sep)[0] ?? "";
        if (sharedForbiddenImports.has(targetLayer)) {
          violations.push(`${relative(file)} imports ${targetLayer} through ${specifier}`);
        }
      }
      if (/\b(?:localStorage|sessionStorage)\b|\bfetch\s*\(|\b__TAURI_INTERNALS__\b|\bnavigator\.(?:clipboard|userAgent)\b/u.test(source)) {
        violations.push(`${relative(file)} touches a host API`);
      }
      if (/from\s*["']@tauri-apps\//u.test(source) || /import\s*\(\s*["']@tauri-apps\//u.test(source)) {
        violations.push(`${relative(file)} imports @tauri-apps`);
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps application port contracts free of framework and outer-layer imports", () => {
    const violations: string[] = [];
    for (const file of sourceFiles(path.join(sourceRoot, "application/ports"))) {
      const source = readFileSync(file, "utf8");
      if (/from\s*["'](?:vue|pinia)["']/u.test(source)
        || /from\s*["'][^"']*\/infrastructure(?:\/|["'])/u.test(source)
        || /from\s*["'][^"']*\/presentation(?:\/|["'])/u.test(source)
        || /from\s*["'][^"']*\/desktop-lyrics(?:\/|["'])/u.test(source)
        || /from\s*["']@tauri-apps\//u.test(source)) {
        violations.push(relative(file));
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps infrastructure independent from presentation and desktop-lyrics", () => {
    const violations: string[] = [];
    for (const file of sourceFiles(path.join(sourceRoot, "infrastructure"))) {
      const source = readFileSync(file, "utf8");
      for (const specifier of relativeImports(source)) {
        const target = path.resolve(path.dirname(file), specifier);
        const targetLayer = path.relative(sourceRoot, target).split(path.sep)[0] ?? "";
        if (targetLayer === "presentation" || targetLayer === "desktop-lyrics") {
          violations.push(`${relative(file)} imports ${targetLayer} through ${specifier}`);
        }
      }
    }

    expect(violations).toEqual([]);
  });

  it("keeps dynamic imports inside the same layer boundaries", () => {
    const violations: string[] = [];
    const dynamicPattern = /import\s*\(\s*["'](\.{1,2}\/[^"']+)["']\s*\)/gu;
    for (const sourceLayer of layerRoots) {
      for (const file of sourceFiles(path.join(sourceRoot, sourceLayer))) {
        const source = readFileSync(file, "utf8");
        for (const match of source.matchAll(dynamicPattern)) {
          const target = path.resolve(path.dirname(file), match[1]!);
          const targetLayer = path.relative(sourceRoot, target).split(path.sep)[0] ?? "";
          if (forbiddenImports[sourceLayer].has(targetLayer)) {
            violations.push(`${relative(file)} dynamically imports ${targetLayer} through ${match[1]}`);
          }
        }
      }
    }
    for (const file of sourceFiles(path.join(sourceRoot, "shared"))) {
      const source = readFileSync(file, "utf8");
      for (const match of source.matchAll(dynamicPattern)) {
        const target = path.resolve(path.dirname(file), match[1]!);
        const targetLayer = path.relative(sourceRoot, target).split(path.sep)[0] ?? "";
        if (sharedForbiddenImports.has(targetLayer)) {
          violations.push(`${relative(file)} dynamically imports ${targetLayer} through ${match[1]}`);
        }
      }
    }

    expect(violations).toEqual([]);
  });
});

function sourceFiles(directory: string): string[] {
  return readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    const candidate = path.join(directory, entry.name);
    if (entry.isDirectory()) return sourceFiles(candidate);
    return entry.isFile() && (entry.name.endsWith(".ts") || entry.name.endsWith(".vue")) ? [candidate] : [];
  });
}

function relativeImports(source: string): string[] {
  const imports: string[] = [];
  const pattern = /(?:from\s*|import\s*)["'](\.{1,2}\/[^"']+)["']/gu;
  for (const match of source.matchAll(pattern)) imports.push(match[1]!);
  return imports;
}

function relative(file: string): string {
  return path.relative(sourceRoot, file).replaceAll(path.sep, "/");
}
