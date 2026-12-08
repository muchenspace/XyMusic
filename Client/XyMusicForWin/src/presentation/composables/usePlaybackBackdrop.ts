import { computed, onBeforeUnmount, ref, watch, type ComputedRef } from "vue";
import {
  resolvePlaybackBackdropTheme,
  resolvePlaybackSurfaceTint,
  type ArtworkPalette,
  type PlaybackBackdropColors,
  type PlaybackThemeScheme,
} from "../../domain/artworkPalette";
import { useApplicationServices } from "../services";

export interface PlaybackBackdropOptions {
  readonly active: () => boolean;
  readonly coverUrl: () => string | null | undefined;
  readonly coverCacheKey?: () => string | null | undefined;
  readonly theme: () => PlaybackThemeScheme;
}

export interface PlaybackBackdropState {
  readonly palette: ComputedRef<ArtworkPalette | null>;
  readonly colors: ComputedRef<PlaybackBackdropColors | null>;
  readonly hasAlbumBackdrop: ComputedRef<boolean>;
  readonly style: ComputedRef<Record<string, string>>;
}

export interface PlaybackSurfaceTintState {
  readonly palette: ComputedRef<ArtworkPalette | null>;
  readonly tint: ComputedRef<string | null>;
  readonly hasTint: ComputedRef<boolean>;
  readonly style: ComputedRef<Record<string, string>>;
}

interface ArtworkPaletteLoadOptions {
  readonly active: () => boolean;
  readonly coverUrl: () => string | null | undefined;
  readonly coverCacheKey?: () => string | null | undefined;
  readonly cancelOnInactive: boolean;
}

function useArtworkPaletteState(options: ArtworkPaletteLoadOptions): ComputedRef<ArtworkPalette | null> {
  const services = useApplicationServices();
  const artworkPalette = services.artworkPalette;
  const currentPalette = ref<ArtworkPalette | null>(null);
  let generation = 0;

  watch(
    [
      options.active,
      options.coverUrl,
      () => options.coverCacheKey?.() ?? null,
    ],
    ([active, coverUrl, coverCacheKey]) => {
      if (!active) {
        generation += 1;
        if (options.cancelOnInactive) artworkPalette?.cancel();
        return;
      }

      const normalizedUrl = typeof coverUrl === "string" ? coverUrl.trim() : "";
      if (!normalizedUrl || !artworkPalette) {
        generation += 1;
        if (options.cancelOnInactive) artworkPalette?.cancel();
        currentPalette.value = null;
        return;
      }

      const cached = artworkPalette.peek(normalizedUrl, coverCacheKey);
      if (cached) {
        generation += 1;
        if (options.cancelOnInactive) artworkPalette.cancel();
        currentPalette.value = cached;
        return;
      }

      const requestGeneration = ++generation;
      void artworkPalette.load(normalizedUrl, coverCacheKey).then((outcome) => {
        if (requestGeneration !== generation || !options.active() || outcome.kind === "stale") return;
        currentPalette.value = outcome.palette;
      });
    },
    { immediate: true },
  );

  onBeforeUnmount(() => {
    generation += 1;
    if (options.cancelOnInactive) artworkPalette?.cancel();
  });

  return computed(() => currentPalette.value);
}

export function usePlaybackBackdrop(options: PlaybackBackdropOptions): PlaybackBackdropState {
  const palette = useArtworkPaletteState({
    active: options.active,
    coverUrl: options.coverUrl,
    coverCacheKey: options.coverCacheKey,
    cancelOnInactive: true,
  });

  const colors = computed<PlaybackBackdropColors | null>(() => (
    palette.value ? resolvePlaybackBackdropTheme(palette.value, options.theme()) : null
  ));

  const style = computed<Record<string, string>>((): Record<string, string> => {
    const resolved = colors.value;
    if (!resolved) return {};
    return {
      "--lyrics-backdrop-base": resolved.base,
      "--lyrics-backdrop-start": resolved.start,
      "--lyrics-backdrop-center": resolved.center,
      "--lyrics-backdrop-highlight": resolved.highlight,
      "--lyrics-backdrop-end": resolved.end,
      "--lyrics-backdrop-controls": resolved.controls,
      "--lyrics-backdrop-glow": resolved.glow,
    };
  });

  return {
    palette,
    colors,
    hasAlbumBackdrop: computed(() => colors.value !== null),
    style,
  };
}

export function usePlaybackSurfaceTint(options: PlaybackBackdropOptions): PlaybackSurfaceTintState {
  const palette = useArtworkPaletteState({
    active: options.active,
    coverUrl: options.coverUrl,
    coverCacheKey: options.coverCacheKey,
    cancelOnInactive: false,
  });

  const tint = computed<string | null>(() => resolvePlaybackSurfaceTint(palette.value, options.theme()));

  const style = computed<Record<string, string>>((): Record<string, string> => (
    tint.value ? { "--player-surface-tint": tint.value } : {}
  ));

  return {
    palette,
    tint,
    hasTint: computed(() => tint.value !== null),
    style,
  };
}
