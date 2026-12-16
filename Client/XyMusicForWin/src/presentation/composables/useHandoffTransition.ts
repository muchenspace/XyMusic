import { computed, nextTick, onScopeDispose, ref, shallowRef, watch, type Ref } from "vue";
import type { PlaybackSnapshot } from "../../application/ports/PlaybackSnapshotRepository";
import { useDesktopWindowStore } from "../stores/desktopWindowStore";
import { usePlayerStore } from "../stores/playerStore";

export interface HandoffSource {
  capsule: HTMLElement;
  artwork: HTMLElement;
  surface: HTMLElement;
}

export interface HandoffTarget {
  layer: HTMLElement;
  cover: DOMRectReadOnly;
}

const duration = 480;
const easing = "cubic-bezier(.22,.76,.2,1)";

// Start the outline in the click handler, before queue projection or page layout.
// The capsule is centered even as a mini window returns to its normal size.
function beginExpansion(source: HandoffSource, signal: AbortSignal) {
  const pill = source.capsule.getBoundingClientRect();
  const image = source.artwork;
  const thumbnail = image.getBoundingClientRect();
  const windowWidth = window.innerWidth;
  const side = `calc(50% - ${pill.width / 2}px)`;
  const frames = [
    { clipPath: `inset(${pill.top}px ${side} calc(100% - ${pill.bottom}px) ${side} round ${pill.height / 2}px)` },
    { clipPath: "inset(0px 0px 0px 0px round 0px)" },
  ];
  const timing = { duration, easing, fill: "both" } as const;
  const outline = source.surface.animate(frames, timing);
  const animations = [outline];
  signal.addEventListener("abort", () => {
    for (const animation of animations) animation.cancel();
    image.style.removeProperty("width");
    image.style.removeProperty("height");
  }, { once: true });

  return ({ layer, cover: end }: HandoffTarget) => {
    const slot = image.getBoundingClientRect();
    const start = windowWidth === window.innerWidth ? thumbnail : slot;
    const clip = layer.animate(frames, timing);
    // Reuse the current frame instead of playing the reveal a second time.
    if (outline.startTime !== null) clip.startTime = outline.startTime;
    const fade = [{ opacity: 1 }, { opacity: 0 }];
    animations.push(clip, source.surface.animate(fade, { duration: 145, fill: "forwards" }));
    if (!end.width || !start.width || !slot.width) {
      // Narrow windows only show lyrics, so there is no album to land on.
      animations.push(image.animate(fade, { duration: 115, fill: "forwards" }));
      return clip.finished;
    }

    // The pressed scale is already in the captured rectangle. Paint at full
    // resolution, then transform the cover relative to its unscaled slot.
    image.style.width = image.style.height = `${end.width}px`;
    const position = (box: DOMRectReadOnly) =>
      `translate(${box.left - slot.left}px, ${box.top - slot.top}px) scale(${box.width / end.width})`;
    const cover = image.animate([
      { transform: position(start), borderRadius: "33.33%" },
      { transform: position(end), borderRadius: "4%" },
    ], timing);
    animations.push(cover, image.animate(fade, {
      delay: duration - 90, duration: 90, fill: "forwards",
    }));
    return cover.finished;
  };
}

export function useHandoffTransition(
  candidate: Readonly<Ref<PlaybackSnapshot | null>>,
  accept: () => Promise<boolean>,
  getTarget: () => HandoffTarget | undefined,
) {
  const player = usePlayerStore();
  const desktop = useDesktopWindowStore();
  const held = shallowRef<PlaybackSnapshot | null>(null);
  const opening = ref(false);
  const snapshot = computed(() => held.value ?? candidate.value);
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
      const accepted = accept().catch(() => false);
      const queue = player.queueVersion;
      const isTarget = () => player.queueVersion === queue && player.currentTrack?.id === track.id;
      if (!needsPage || queue === previousQueue || !isTarget()) return;
      const stop = watch([isTarget, () => player.lyricsOpen, () => desktop.miniMode], ([matches, open, mini]) => {
        if (!matches || (opening.value && (!open || mini))) finish();
      }, { flush: "sync" });
      signal.addEventListener("abort", stop, { once: true });
      window.addEventListener("blur", finish, { signal });
      document.addEventListener("visibilitychange", () => {
        if (document.hidden) finish();
      }, { signal });

      // The audio session publishes the selected queue before streaming starts.
      // Never wait for the stream to buffer before giving visual feedback.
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
