import { computed, onScopeDispose, ref, watch } from "vue";
import { defineStore } from "pinia";
import {
  createPlaybackBackdropLayout,
  resolvePlaybackBackdropTheme,
  resolvePlaybackSurfaceTint,
  type ArtworkPalette,
  type PlaybackBackdropColors,
  type PlaybackBackdropLayout,
  type PlaybackThemeScheme,
} from "../../domain/artworkPalette";
import type { Track } from "../../domain/music";
import { useApplicationServices } from "../services";
import { usePlayerStore } from "./playerStore";

/**
 * Single presentation source of truth for playback backdrop colors and randomized
 * gradient geometry. Computes once per track switch (never on lyrics-view open/close)
 * so the docked PlayerBar and full-screen LyricsView always share the exact same
 * full-viewport gradient canvas without extraction races or bottom-bar seams.
 */
export const usePlaybackBackdropStore = defineStore("playback-backdrop", () => {
  const services = useApplicationServices();
  const artworkPalette = services.artworkPalette;
  const player = usePlayerStore();

  const palette = ref<ArtworkPalette | null>(null);
  const layout = ref<PlaybackBackdropLayout>(createPlaybackBackdropLayout());
  let generation = 0;
  let hasInflightLoad = false;
  let lastTrackRef: Track | undefined;
  let lastAssignedAngleDeg: number | null = null;

  watch(
    () => player.currentTrack,
    (track) => {
      if (!track) {
        generation += 1;
        if (hasInflightLoad) artworkPalette?.cancel();
        hasInflightLoad = false;
        lastTrackRef = undefined;
        palette.value = null;
        return;
      }

      if (track === lastTrackRef) return;
      lastTrackRef = track;

      const nextLayout = createPlaybackBackdropLayout(lastAssignedAngleDeg);
      lastAssignedAngleDeg = nextLayout.angleDeg;

      const normalizedUrl = typeof track.coverUrl === "string" ? track.coverUrl.trim() : "";
      const coverCacheKey = track.coverCacheKey ?? null;

      if (!normalizedUrl || !artworkPalette) {
        generation += 1;
        if (hasInflightLoad) artworkPalette?.cancel();
        hasInflightLoad = false;
        layout.value = nextLayout;
        palette.value = null;
        return;
      }

      const cached = artworkPalette.peek(normalizedUrl, coverCacheKey);
      if (cached) {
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
        if (requestGeneration !== generation || outcome.kind === "stale") return;
        layout.value = nextLayout;
        palette.value = outcome.palette;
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

  function resolveStyle(scheme: PlaybackThemeScheme): Record<string, string> {
    const resolved = resolveColors(scheme);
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

  function resolveSurfaceTintStyle(scheme: PlaybackThemeScheme): Record<string, string> {
    const tint = resolveSurfaceTint(scheme);
    return tint ? { "--player-surface-tint": tint } : {};
  }

  return {
    palette: computed(() => palette.value),
    layout: computed(() => layout.value),
    resolveColors,
    resolveStyle,
    resolveSurfaceTint,
    resolveSurfaceTintStyle,
  };
});
