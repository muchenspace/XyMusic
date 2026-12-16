import { computed, nextTick, onScopeDispose, provide, ref, shallowRef, watch, type ComputedRef, type InjectionKey, type Ref } from "vue";
import type { PlaybackSnapshot } from "../../application/ports/PlaybackSnapshotRepository";
import type { ReadonlyTrack } from "../../domain/music";
import { useApplicationServices } from "../services";
import { useDesktopWindowStore } from "../stores/desktopWindowStore";
import { usePlayerStore } from "../stores/playerStore";

export interface HandoffSource {
  artwork: HTMLElement;
  surface: HTMLElement;
}

export interface HandoffTarget {
  backdrop: HTMLElement;
  cover: DOMRectReadOnly;
}

export const handoffLayoutTrack: InjectionKey<ComputedRef<ReadonlyTrack | undefined>> = Symbol("handoffLayoutTrack");

const duration = 480;
const easing = "cubic-bezier(.25,.32,.18,1)";

// While the claim is pending, scale only the existing glass. No full-window
// layer, destination measurement or artwork resize is needed on pointer release.
function beginExpansion(source: HandoffSource, signal: AbortSignal) {
  const image = source.artwork;
  const preview = source.surface.animate([
    { scale: "1 1" }, { scale: "1.045 1.12" },
  ], { duration: 190, easing: "cubic-bezier(.18,.85,.32,1.08)", fill: "both" });
  const animations = [preview];
  signal.addEventListener("abort", () => {
    for (const animation of animations) animation.cancel();
    image.style.removeProperty("width");
    image.style.removeProperty("height");
  }, { once: true });

  return ({ backdrop, cover: end }: HandoffTarget) => {
    const page = backdrop.getBoundingClientRect();
    const pill = source.surface.getBoundingClientRect();
    const start = image.getBoundingClientRect();
    if (!page.width || !page.height) return;

    // Move only the sheet's vertical center. The horizontal center stays on
    // the window axis regardless of the sidebar and the album column.
    const offsetY = pill.top + pill.height / 2 - (page.top + page.height / 2);
    const scaleX = pill.width / page.width;
    const scaleY = pill.height / page.height;
    const timing = { duration, easing, fill: "both" } as const;
    const expansion = backdrop.animate([
      { transform: `translate3d(0,${offsetY}px,0) scale(${scaleX},${scaleY})` },
      { transform: "translate3d(0,0,0) scale(1,1)" },
    ], timing);
    animations.push(expansion);
    const fade = [{ opacity: 1 }, { opacity: 0 }];
    if (!end.width || !start.width) {
      // Narrow windows only show lyrics, so there is no album to land on.
      animations.push(image.animate(fade, { duration: 115, fill: "forwards" }));
      return expansion.finished;
    }

    // Only the outline expands from the center. The cover goes directly
    // to its own column, without crossing the center and reversing direction.
    image.style.width = image.style.height = `${end.width}px`;
    const dx = end.left + end.width / 2 - (start.left + start.width / 2);
    const dy = end.top + end.height / 2 - (start.top + start.height / 2);
    const cover = image.animate([
      { transform: `translate3d(0,0,0) scale(${start.width / end.width})` },
      { transform: `translate3d(${dx}px,${dy}px,0) scale(1)` },
    ], timing);
    animations.push(cover, image.animate(fade, {
      delay: duration - 90, duration: 90, fill: "forwards",
    }));
    return expansion.finished;
  };
}

export function useHandoffTransition(
  candidate: Readonly<Ref<PlaybackSnapshot | null>>,
  accept: () => Promise<boolean>,
  getTarget: () => HandoffTarget | undefined,
) {
  const player = usePlayerStore();
  const handoff = useApplicationServices().playbackHandoff;
  const desktop = useDesktopWindowStore();
  const held = shallowRef<PlaybackSnapshot | null>(null);
  const opening = ref(false);
  const snapshot = computed(() => held.value ?? candidate.value);
  provide(handoffLayoutTrack, computed(() => {
    const offer = snapshot.value;
    return offer?.tracks[offer.currentIndex];
  }));
  let flight: AbortController | undefined;

  function finish() {
    flight?.abort();
    flight = undefined;
    held.value = null;
    opening.value = false;
  }

  onScopeDispose(finish);

  async function resume(source: HandoffSource) {
    const offer = candidate.value;
    if (!offer || flight) return;
    const track = offer.tracks[offer.currentIndex];
    if (!track) return;

    const controller = new AbortController();
    const { signal } = controller;
    flight = controller;
    try {
      // accept() clears the original offer immediately, even on a cold audio start.
      held.value = offer;
      const needsPage = !player.lyricsOpen || desktop.miniMode;
      const reduced = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
      const reveal = needsPage && !reduced ? beginExpansion(source, signal) : undefined;
      const previousQueue = player.queueVersion;
      window.addEventListener("blur", finish, { signal });
      document.addEventListener("visibilitychange", () => {
        if (document.hidden) finish();
      }, { signal });
      const accepted = accept().catch(() => false);
      if (!needsPage) return;
      // The claim is asynchronous. Wait for the selected queue, not for
      // the audio stream to finish buffering, and cancel on a rejected claim.
      const selected = new Promise<boolean>((resolve) => {
        const stop = watch(() => player.queueVersion, () => resolve(true), { once: true });
        signal.addEventListener("abort", () => { stop(); resolve(false); }, { once: true });
        if (player.queueVersion !== previousQueue) resolve(true);
      });
      if (!await Promise.race([accepted, selected]) || signal.aborted) return;
      const queue = player.queueVersion;
      const isTarget = () => player.queueVersion === queue && player.currentTrack?.id === track.id
        && player.currentIndex === offer.currentIndex;
      if (queue === previousQueue || !handoff.appliedToQueue(offer.pauseId, queue) || !isTarget()) return;
      const stop = watch([isTarget, () => player.lyricsOpen, () => desktop.miniMode], ([matches, open, mini]) => {
        if (!matches || (opening.value && (!open || mini))) finish();
      }, { flush: "sync" });
      signal.addEventListener("abort", stop, { once: true });
      void accepted.then(ok => {
        if (ok || signal.aborted) return;
        const shouldClose = opening.value && player.lyricsOpen && isTarget();
        finish();
        if (shouldClose) player.toggleLyrics();
      });
      if (desktop.miniMode) await desktop.setMiniMode(false);
      if (signal.aborted || desktop.miniMode || !isTarget() || player.lyricsOpen) return;

      opening.value = !reduced;
      player.toggleLyrics();
      await nextTick();
      if (signal.aborted || !reveal) return;
      const target = getTarget();
      if (!target) return;
      window.addEventListener("resize", finish, { signal });
      await reveal(target);
    } catch (error) {
      if (!signal.aborted) throw error;
    } finally {
      if (flight === controller) finish();
    }
  }

  return { snapshot, busy: computed(() => held.value !== null), opening, resume };
}
