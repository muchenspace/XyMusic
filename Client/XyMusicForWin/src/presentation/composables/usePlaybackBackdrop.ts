import { computed, onScopeDispose, provide, ref, watch, type ComputedRef, type InjectionKey } from "vue";
import type { PlayerBackdropMode } from "../../application/ports/UserInterfacePreferences";
import { wrapAmbientFlowSeconds } from "../../domain/ambientFlow";
import type { PlaybackBackdropColors, PlaybackThemeScheme } from "../../domain/artworkPalette";
import { AmbientFlowRenderer } from "../components/ui/ambientFlowRenderer";
import { usePlaybackBackdropStore } from "../stores/playbackBackdropStore";

export interface PlaybackBackdropOptions {
  readonly theme: () => PlaybackThemeScheme;
  readonly mode: () => PlayerBackdropMode;
}

export interface PlayerBackdrop {
  readonly style: Record<string, string>;
  readonly drift: "running" | "paused" | undefined;
}

export interface PlaybackBackdropState {
  readonly hasAlbumBackdrop: ComputedRef<boolean>;
  readonly style: ComputedRef<Record<string, string>>;
  readonly player: ComputedRef<PlayerBackdrop | undefined>;
}

const MIN_FRAME_INTERVAL_MS = 1000 / 60 - 0.5;
const MAX_FRAME_DELTA_MS = 100;

export const playbackFlowKey: InjectionKey<(canvas: HTMLCanvasElement) => () => void> = Symbol("playback-flow");

function providePlaybackFlow(
  player: ComputedRef<PlayerBackdrop | undefined>,
  colors: ComputedRef<PlaybackBackdropColors | null>,
  webglAvailable: { value: boolean },
): void {
  const store = usePlaybackBackdropStore();
  const renderer = new AmbientFlowRenderer((available) => {
    webglAvailable.value = available;
  });
  let frame: number | undefined;
  let previous: number | undefined;
  let elapsedSeconds = 0;
  let pendingMs = 0;

  function renderFrame(deltaMs: number): void {
    if (!colors.value || !renderer.targetCount) return;
    renderer.setBackdrop(colors.value, store.layout.angleDeg);
    renderer.render(elapsedSeconds, deltaMs);
  }

  function tick(now: number): void {
    const rawDeltaMs = previous === undefined ? 0 : now - previous;
    const deltaMs = Math.max(0, Math.min(MAX_FRAME_DELTA_MS, rawDeltaMs));
    previous = now;
    elapsedSeconds = wrapAmbientFlowSeconds(elapsedSeconds + deltaMs / 1000);
    pendingMs += deltaMs;
    if (pendingMs >= MIN_FRAME_INTERVAL_MS) {
      const stepMs = pendingMs;
      pendingMs = 0;
      if (!renderer.render(elapsedSeconds, stepMs)) {
        stop();
        return;
      }
    }
    frame = window.requestAnimationFrame(tick);
  }

  function stop(): void {
    if (frame !== undefined) window.cancelAnimationFrame(frame);
    frame = undefined;
    previous = undefined;
    pendingMs = 0;
  }

  function sync(): void {
    if (!renderer.targetCount || player.value?.drift !== "running" || !renderer.isAvailable) {
      stop();
      return;
    }
    if (frame === undefined) {
      pendingMs = MIN_FRAME_INTERVAL_MS;
      frame = window.requestAnimationFrame(tick);
    }
  }

  provide(playbackFlowKey, (canvas) => {
    const detach = renderer.attach({ canvas });
    if (colors.value && player.value?.drift) renderFrame(0);
    sync();
    return () => {
      detach();
      sync();
    };
  });

  watch([colors, () => store.layout.angleDeg], () => {
    if (!colors.value) {
      renderer.setBackdrop(null, 0);
      stop();
      return;
    }
    if (player.value?.drift) {
      renderer.setBackdrop(colors.value, store.layout.angleDeg);
      if (frame === undefined) renderFrame(0);
    }
  });

  watch(() => player.value?.drift, (drift) => {
    if (drift && renderer.isAvailable && renderer.targetCount) renderFrame(0);
    sync();
  }, { flush: "post" });

  onScopeDispose(() => {
    stop();
    renderer.dispose();
  });
}

export function usePlaybackBackdrop(options: PlaybackBackdropOptions): PlaybackBackdropState {
  const store = usePlaybackBackdropStore();
  const colors = computed(() => store.resolveColors(options.theme()));
  const style = computed(() => store.resolveStyle(colors.value));
  const reduced = window.matchMedia("(prefers-reduced-motion: reduce)");
  const visible = ref(!document.hidden);
  const reducedMotion = ref(reduced.matches);
  const webglAvailable = ref(true);

  const syncVisibility = () => { visible.value = !document.hidden; };
  const syncMotion = () => { reducedMotion.value = reduced.matches; };
  reduced.addEventListener("change", syncMotion);
  document.addEventListener("visibilitychange", syncVisibility);
  onScopeDispose(() => {
    reduced.removeEventListener("change", syncMotion);
    document.removeEventListener("visibilitychange", syncVisibility);
  });

  const player = computed<PlayerBackdrop | undefined>(() => {
    const mode = options.mode();
    if (mode === "theme" || !store.palette) return undefined;
    if (mode === "static" || reducedMotion.value || !webglAvailable.value) {
      return { style: style.value, drift: undefined };
    }
    return { style: style.value, drift: visible.value ? "running" : "paused" };
  });

  providePlaybackFlow(player, colors, webglAvailable);

  return {
    player,
    hasAlbumBackdrop: computed(() => store.palette !== null),
    style,
  };
}
