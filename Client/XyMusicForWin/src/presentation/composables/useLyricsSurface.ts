import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { useLyricsStore } from "../stores/lyricsStore";
import { usePlayerStore } from "../stores/playerStore";
import { rowCapacity } from "./useLyricRows";

const SURFACE_DEADLINE_MS = 520;

export function useLyricsSurface(handoffOpening: () => boolean, lyricsScrollElement: Ref<HTMLElement | null>) {
  const player = usePlayerStore();
  const lyricsStore = useLyricsStore();
  const motion = window.matchMedia("(prefers-reduced-motion: reduce)");
  const surfacePhase = ref<"closed" | "fading" | "open">("closed");
  const surfaceOpaque = computed(() => Boolean(player.currentTrack) && player.lyricsOpen && surfacePhase.value === "open");
  const lyricsDeferred = ref(false);
  let surfaceDeadline = 0;

  function clearSurfaceDeadline(): void {
    if (surfaceDeadline !== 0) window.clearTimeout(surfaceDeadline);
    surfaceDeadline = 0;
  }

  function settleSurfacePhase(event?: TransitionEvent): void {
    if (event?.propertyName && event.propertyName !== "opacity") return;
    clearSurfaceDeadline();
    surfacePhase.value = player.lyricsOpen ? "open" : "closed";
  }

  function handleSurfaceCancellation(event: TransitionEvent): void {
    const surface = event.currentTarget;
    if (event.propertyName !== "opacity" || !(surface instanceof HTMLElement) || handoffOpening()) return;
    // When a reverse starts before its first painted frame, there may be no
    // replacement transition and therefore no end event.
    if (surface.getAnimations().some(animation =>
      animation instanceof CSSTransition && animation.transitionProperty === "opacity" && animation.playState !== "finished",
    )) return;
    const target = player.lyricsOpen ? "1" : "0";
    if (getComputedStyle(surface).opacity === target) settleSurfacePhase();
  }

  const showContent = computed(() => player.lyricsOpen && !handoffOpening() && !lyricsDeferred.value);
  const followLyrics = computed(() => showContent.value && !lyricsStore.loading);
  watch([() => player.lyricsOpen, handoffOpening], ([open, handoff], [wasOpen, wasHandoff], cleanup) => {
    clearSurfaceDeadline();
    lyricsDeferred.value = false;
    if (handoff) {
      surfacePhase.value = "fading";
      return;
    }
    const instant = document.hidden || motion.matches;
    if (!open && surfacePhase.value === "closed") return;
    if (instant || wasHandoff || wasOpen === undefined) {
      surfacePhase.value = open ? "open" : "closed";
    } else {
      surfacePhase.value = "fading";
      // Bound the lifetime of the outgoing DOM when WebView2 suspends painting.
      surfaceDeadline = window.setTimeout(settleSurfacePhase, SURFACE_DEADLINE_MS);
    }
    if (!open) return;
    // A cold response can land before the first paint. Give the cover that paint,
    // then mount the latest result. A handoff has already painted its reveal.
    const cached = lyricsStore.lyrics;
    const largeWordWindow = !lyricsScrollElement.value && cached?.timing === "WORD"
      && cached.lines.length > rowCapacity(window.innerHeight);
    if (!instant && (wasHandoff || lyricsStore.loading || largeWordWindow)) {
      lyricsDeferred.value = true;
      const reveal = () => { lyricsDeferred.value = false; };
      let frame = window.requestAnimationFrame(wasHandoff ? reveal : () => {
        frame = window.requestAnimationFrame(reveal);
      });
      cleanup(() => window.cancelAnimationFrame(frame));
    }
  }, { immediate: true });

  // Keep the last painted lyrics through the exit fade. A late response still
  // populates the store for the next open or the independent desktop window.
  function readSurfaceContent() {
    return {
      lyrics: lyricsStore.lyrics,
      loading: lyricsStore.loading,
      error: lyricsStore.error,
      secondary: lyricsStore.activeSecondaryTrack,
    };
  }
  const surfaceContent = computed<ReturnType<typeof readSurfaceContent> | null>((previous) => {
    if (player.lyricsOpen) return showContent.value ? readSurfaceContent() : null;
    return surfacePhase.value !== "closed" ? previous ?? null : null;
  });
  const surfaceMounted = computed(() => Boolean(player.currentTrack) && (player.lyricsOpen || surfacePhase.value !== "closed"));

  onScopeDispose(clearSurfaceDeadline);
  return {
    surfacePhase, surfaceOpaque, surfaceContent, surfaceMounted, followLyrics, motion,
    settleSurfacePhase, handleSurfaceCancellation,
  };
}
