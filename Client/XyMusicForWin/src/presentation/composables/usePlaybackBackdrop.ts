import { computed, onBeforeUnmount, ref, watch, type ComputedRef } from "vue";
import {
  resolvePlaybackBackdropTheme,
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

export function usePlaybackBackdrop(options: PlaybackBackdropOptions): PlaybackBackdropState {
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
        artworkPalette?.cancel();
        return;
      }

      const normalizedUrl = typeof coverUrl === "string" ? coverUrl.trim() : "";
      if (!normalizedUrl || !artworkPalette) {
        generation += 1;
        artworkPalette?.cancel();
        currentPalette.value = null;
        return;
      }

      const cached = artworkPalette.peek(normalizedUrl, coverCacheKey);
      if (cached) {
        generation += 1;
        artworkPalette.cancel();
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
    artworkPalette?.cancel();
  });

  const colors = computed<PlaybackBackdropColors | null>(() => (
    currentPalette.value ? resolvePlaybackBackdropTheme(currentPalette.value, options.theme()) : null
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
    palette: computed(() => currentPalette.value),
    colors,
    hasAlbumBackdrop: computed(() => colors.value !== null),
    style,
  };
}
