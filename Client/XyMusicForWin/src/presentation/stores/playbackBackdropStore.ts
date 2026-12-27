import { computed, onScopeDispose, ref, shallowRef, watch } from "vue";
import { defineStore } from "pinia";
import {
  createPlaybackBackdropLayout,
  resolvePlaybackBackdropTheme,
  resolvePlaybackSurfaceTint,
  type PlaybackBackdropColors,
  type PlaybackBackdropLayout,
  type PlaybackThemeScheme,
} from "../utils/playbackBackdropTheme";
import type { ArtworkPalette } from "../../domain/artworkPalette";
import { useApplicationServices } from "../services";
import { usePlayerStore } from "./playerStore";

/**
 * Share one palette across the main window, lyrics and mini player. Keep the
 * gradient layout stable until the selected track changes.
 */
export const usePlaybackBackdropStore = defineStore("playback-backdrop", () => {
  const services = useApplicationServices();
  const artworkPalette = services.artworkPalette;
  const player = usePlayerStore();

  const palette = shallowRef<ArtworkPalette | null>(null);
  const layout = ref<PlaybackBackdropLayout>(createPlaybackBackdropLayout());
  let generation = 0;
  let hasInflightLoad = false;
  let selectedLayout = layout.value;

  watch(
    [() => player.currentTrack?.id, () => player.currentTrack?.coverUrl?.trim(), () => player.currentTrack?.coverCacheKey],
    ([trackId, normalizedUrl, coverCacheKey], [previousId]) => {
      if (trackId === undefined) {
        generation += 1;
        if (hasInflightLoad) artworkPalette?.cancel();
        hasInflightLoad = false;
        palette.value = null;
        return;
      }

      if (trackId !== previousId) selectedLayout = createPlaybackBackdropLayout(selectedLayout.angleDeg);
      const nextLayout = selectedLayout;

      if (!normalizedUrl || !artworkPalette) {
        generation += 1;
        if (hasInflightLoad) artworkPalette?.cancel();
        hasInflightLoad = false;
        layout.value = nextLayout;
        palette.value = null;
        return;
      }

      const cached = artworkPalette.peek(normalizedUrl, coverCacheKey);
      if (cached !== undefined) {
        generation += 1;
        if (hasInflightLoad) artworkPalette.cancel();
        hasInflightLoad = false;
        layout.value = nextLayout;
        palette.value = cached;
        return;
      }

      const requestGeneration = ++generation;
      hasInflightLoad = true;
      void artworkPalette.load(normalizedUrl, coverCacheKey).then((outcome) => {
        if (requestGeneration === generation) hasInflightLoad = false;
        if (requestGeneration !== generation || outcome.kind === "cancelled") return;
        layout.value = nextLayout;
        palette.value = outcome.kind === "resolved" ? outcome.palette : null;
        if (outcome.kind === "failed") services.diagnostics.warn("artwork", "Cover palette extraction failed");
      });
    },
    { immediate: true },
  );

  onScopeDispose(() => {
    generation += 1;
    if (hasInflightLoad) artworkPalette?.cancel();
    hasInflightLoad = false;
  });

  function resolveColors(scheme: PlaybackThemeScheme): PlaybackBackdropColors | null {
    return palette.value ? resolvePlaybackBackdropTheme(palette.value, scheme) : null;
  }

  function resolveStyle(resolved: PlaybackBackdropColors | null): Record<string, string> {
    if (!resolved) return {};
    const path = layout.value;
    return {
      "--lyrics-backdrop-base": resolved.base,
      "--lyrics-backdrop-start": resolved.start,
      "--lyrics-backdrop-center": resolved.center,
      "--lyrics-backdrop-highlight": resolved.highlight,
      "--lyrics-backdrop-end": resolved.end,
      "--lyrics-backdrop-glow": resolved.glow,
      "--lyrics-backdrop-angle": `${path.angleDeg}deg`,
      "--lyrics-orb-1-x": `${path.orb1X}%`,
      "--lyrics-orb-1-y": `${path.orb1Y}%`,
      "--lyrics-orb-2-x": `${path.orb2X}%`,
      "--lyrics-orb-2-y": `${path.orb2Y}%`,
    };
  }

  function resolveSurfaceTint(scheme: PlaybackThemeScheme): string | null {
    return resolvePlaybackSurfaceTint(palette.value, scheme);
  }

  return {
    palette: computed(() => palette.value),
    layout: computed(() => layout.value),
    resolveColors,
    resolveStyle,
    resolveSurfaceTint,
  };
});
