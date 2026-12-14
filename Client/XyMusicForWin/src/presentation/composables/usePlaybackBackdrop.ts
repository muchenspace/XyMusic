import { computed, type ComputedRef } from "vue";
import type {
  ArtworkPalette,
  PlaybackBackdropColors,
  PlaybackThemeScheme,
} from "../../domain/artworkPalette";
import { usePlaybackBackdropStore } from "../stores/playbackBackdropStore";

export interface PlaybackBackdropOptions {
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

export function usePlaybackBackdrop(options: PlaybackBackdropOptions): PlaybackBackdropState {
  const store = usePlaybackBackdropStore();
  const colors = computed<PlaybackBackdropColors | null>(() => store.resolveColors(options.theme()));
  const style = computed<Record<string, string>>(() => store.resolveStyle(options.theme()));

  return {
    palette: computed(() => store.palette),
    colors,
    hasAlbumBackdrop: computed(() => store.palette !== null),
    style,
  };
}

export function usePlaybackSurfaceTint(options: PlaybackBackdropOptions): PlaybackSurfaceTintState {
  const store = usePlaybackBackdropStore();
  const tint = computed<string | null>(() => store.resolveSurfaceTint(options.theme()));
  const style = computed<Record<string, string>>(() => store.resolveSurfaceTintStyle(options.theme()));

  return {
    palette: computed(() => store.palette),
    tint,
    hasTint: computed(() => tint.value !== null),
    style,
  };
}
