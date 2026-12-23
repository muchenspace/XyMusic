<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, provide, ref, type Ref, watch } from "vue";
import { ChevronDown, Languages, Minus, Plus } from "@lucide/vue";
import { DEFAULT_PLAYBACK_LYRICS_COLORS } from "../../application/ports/UserInterfacePreferences";
import type { PlaybackThemeScheme } from "../../domain/artworkPalette";
import type { LyricLine, Lyrics } from "../../domain/music";
import {
  resolveLyricLineIndex,
  resolveLyricPlaybackRenderPlan,
} from "../../domain/lyricsTimeline";
import { usePlaybackBackdrop } from "../composables/usePlaybackBackdrop";
import { useLyricRows } from "../composables/useLyricRows";
import { useSmoothLyricsPlaybackPosition } from "../composables/useSmoothLyricsPlaybackPosition";
import { useLyricsStore } from "../stores/lyricsStore";
import { usePlayerStore } from "../stores/playerStore";
import { useDesktopWindowStore } from "../stores/desktopWindowStore";
import { trackSubtitle } from "../utils/trackSubtitle";
import LyricsLineContent from "./LyricsLineContent.vue";
import AlbumBackdropLayers from "./ui/AlbumBackdropLayers.vue";
import GlassSurface from "./ui/GlassSurface.vue";
import { lyricsPlaybackPositionKey } from "./lyricsPlaybackPosition";
import {
  LYRIC_BASELINE_MAX_FRAME_COUNT,
  LYRIC_LAYOUT_STABILITY_EPSILON_PX,
  LYRIC_REQUIRED_STABLE_FRAMES,
  LYRIC_SEEK_ACK_TIMEOUT_MS,
  canonicalLyricTargetIndex,
  correctionDurationMs,
  fastOutSlowIn,
  lyricLayoutDeltaHasSettled,
  lyricLineTransitionEmphasis,
  lyricSeekBaselineIndex,
  lyricTransitionDurationMs,
  lyricTransitionIsSettled,
  lyricTransitionMode,
  noBounceSpring,
  retargetLyricEmphasis,
  settledLyricEmphasis,
  type LyricEmphasisTransition,
  type LyricTransitionMode,
} from "./lyricsTransition";

const player = usePlayerStore();
const props = withDefaults(defineProps<{
  fullscreen?: boolean;
  theme?: PlaybackThemeScheme;
  handoffOpening?: boolean;
}>(), {
  fullscreen: false,
  theme: "dark",
});
const emit = defineEmits<{ "update:opaque": [opaque: boolean] }>();
const lyricsStore = useLyricsStore();
const surfacePhase = ref<"closed" | "fading" | "open">("closed");
const surfaceOpaque = computed(() => Boolean(player.currentTrack) && player.lyricsOpen && surfacePhase.value === "open");
watch(surfaceOpaque, (opaque) => emit("update:opaque", opaque), { immediate: true });
const lyricsDeferred = ref(false);
let lyricsDeferFrame: number | null = null;
let closeFallbackTimer = 0;

function cancelLyricsDeferFrame(): void {
  if (lyricsDeferFrame !== null) window.cancelAnimationFrame(lyricsDeferFrame);
  lyricsDeferFrame = null;
}

function clearCloseFallbackTimer(): void {
  if (closeFallbackTimer !== 0) window.clearTimeout(closeFallbackTimer);
  closeFallbackTimer = 0;
}

function settleSurfacePhase(event?: TransitionEvent): void {
  if (event?.propertyName && event.propertyName !== "opacity") return;
  clearCloseFallbackTimer();
  surfacePhase.value = player.lyricsOpen ? "open" : "closed";
}

// The session can fetch lyrics while the sheet expands. Mount and position
// the rows on the frame after the reveal completes so teardown and layout don't collide.
const followLyrics = computed(() => player.lyricsOpen && !props.handoffOpening && !lyricsDeferred.value);
watch(() => props.handoffOpening, (opening, wasOpening) => {
  cancelLyricsDeferFrame();
  if (opening) {
    clearCloseFallbackTimer();
    lyricsDeferred.value = true;
    surfacePhase.value = "fading";
    return;
  }
  if (player.lyricsOpen) {
    clearCloseFallbackTimer();
    surfacePhase.value = "open";
    if (wasOpening && typeof window.requestAnimationFrame === "function") {
      lyricsDeferFrame = window.requestAnimationFrame(() => {
        lyricsDeferFrame = null;
        lyricsDeferred.value = false;
      });
    } else {
      lyricsDeferred.value = false;
    }
    return;
  }
  lyricsDeferred.value = false;
  if (wasOpening) surfacePhase.value = "closed";
}, { immediate: true });

watch(() => player.lyricsOpen, (open) => {
  clearCloseFallbackTimer();
  if (open) {
    if (!props.handoffOpening && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches) {
      surfacePhase.value = "open";
    }
    return;
  }
  if (surfacePhase.value === "closed") return;
  if (document.hidden || window.matchMedia?.("(prefers-reduced-motion: reduce)").matches) {
    surfacePhase.value = "closed";
    return;
  }
  // Guarantee teardown even if WebView2 drops transitionend/transitioncancel.
  closeFallbackTimer = window.setTimeout(() => {
    closeFallbackTimer = 0;
    if (!player.lyricsOpen) surfacePhase.value = "closed";
  }, SURFACE_CLOSE_FALLBACK_MS);
});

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
  if (player.lyricsOpen) return followLyrics.value ? readSurfaceContent() : null;
  return surfacePhase.value !== "closed" ? previous ?? null : null;
});
const surfaceMounted = computed(() => Boolean(player.currentTrack) && (player.lyricsOpen || surfacePhase.value !== "closed"));
const playbackBackdrop = usePlaybackBackdrop({
  theme: () => props.theme,
});
const usesDefaultDarkLyricText = computed(
  () => lyricsStore.colors.dark.textColor.toLowerCase() === DEFAULT_PLAYBACK_LYRICS_COLORS.dark.textColor,
);
const usesDefaultDarkLyricHighlight = computed(
  () => lyricsStore.colors.dark.highlightColor.toLowerCase() === DEFAULT_PLAYBACK_LYRICS_COLORS.dark.highlightColor,
);
const usesDefaultLightLyricText = computed(
  () => lyricsStore.colors.light.textColor.toLowerCase() === DEFAULT_PLAYBACK_LYRICS_COLORS.light.textColor,
);
const usesDefaultLightLyricHighlight = computed(
  () => lyricsStore.colors.light.highlightColor.toLowerCase() === DEFAULT_PLAYBACK_LYRICS_COLORS.light.highlightColor,
);
// The scheduler and the line observer usually ask about the same line. Keep
// the exact interval so that a seek in either direction misses the cache.
let indexedLyrics: Lyrics | null = null;
let indexedLine = -1;
let indexedStart = -Infinity;
let indexedEnd = Infinity;
function lineAt(lyrics: Lyrics | null, seconds: number): number {
  if (lyrics !== indexedLyrics || seconds < indexedStart || seconds >= indexedEnd) {
    indexedLyrics = lyrics;
    indexedLine = resolveLyricLineIndex(lyrics, seconds);
    indexedStart = lyrics?.lines[indexedLine]?.time ?? -Infinity;
    indexedEnd = lyrics?.synchronized ? lyrics.lines[indexedLine + 1]?.time ?? Infinity : Infinity;
  }
  return indexedLine;
}

const lineTransitionActive = ref(false);
const displayedPlaybackTime = useSmoothLyricsPlaybackPosition({
  currentTime: () => player.currentTime,
  isPlaying: () => player.isPlaying && !player.loading,
  isActive: () => followLyrics.value,
  discontinuityToken: () => `${player.positionDiscontinuityVersion}:${player.currentTrack?.id ?? ""}`,
  renderPlan: (positionSeconds) => {
    const lyrics = lyricsStore.lyrics;
    const plan = resolveLyricPlaybackRenderPlan(lyrics, positionSeconds, lineAt(lyrics, positionSeconds));
    return !plan.requiresAnimationFrame && lineTransitionActive.value
      ? { requiresAnimationFrame: true, nextChangeAtSeconds: plan.nextChangeAtSeconds }
      : plan;
  },
  renderPlanDependencies: () => [lyricsStore.lyrics, lineTransitionActive.value],
});
provide(lyricsPlaybackPositionKey, displayedPlaybackTime);
const windowControls = useDesktopWindowStore();
const lyricsScrollElement = ref<HTMLElement | null>(null);
const lineElements: Array<HTMLElement | undefined> = [];
const lyricRows = useLyricRows(
  () => surfaceContent.value?.lyrics?.lines,
  lyricsScrollElement,
  index => lineElements[index],
  shiftLyricCoordinates,
);
const lineEmphasisStates: Ref<number>[] = [];
const lyricsMenuElement = ref<HTMLElement | null>(null);
const lyricsMenu = ref({ open: false, x: 0, y: 0 });
const activeIndex = ref(-1);
const lineTimelineRevision = ref(0);
const draggingLyrics = ref(false);
let lyricsMenuReturnFocus: HTMLElement | null = null;
let autoFollowPaused = false;
let autoFollowTimer = 0;
let lastAutoFollowLineIndex: number | null = null;
let lyricFollowAnimationFrame: number | null = null;
let lyricFollowAnimationGeneration = 0;
let lyricLayoutStabilizationFrame: number | null = null;
let lyricLayoutStabilizationGeneration = 0;
let lyricLayoutStabilization: LyricLayoutStabilization | null = null;
let pendingLyricSeek: PendingLyricSeek | null = null;
let pendingLyricSeekTimer = 0;
let explicitLyricSeek: ExplicitLyricSeek | null = null;
let scrollPointerId: number | null = null;
let scrollPointerStartY = 0;
let scrollPointerStartTop = 0;
let scrollPointerMoved = false;
let scrollPointerCaptured = false;
let manualScrollFrame: number | null = null;
let pendingManualScrollTop: number | null = null;
let manualScrollListenersAttached = false;
let suppressLyricClick = false;
let suppressClickTimer = 0;
let observedLineIndex = -1;
let activeLineIndex = -1;
let activeLyrics = lyricsStore.lyrics;
let emphasisTransition: LyricEmphasisTransition = settledLyricEmphasis(-1);
let emphasisPhase = 0;
let animatedLinePosition = -1;
let settledLinePosition = -1;
let transitionPhaseVelocity = 0;
let transitionPreviousProgress = 0;
let sharedTransition: SharedLineTransition | null = null;
let alignmentCorrection: AlignmentCorrection | null = null;
const emphasizedLineIndices = new Set<number>();
const transitionLines = new Set<number>();
let sampledTransition: LyricEmphasisTransition | null = null;

interface SharedLineTransition {
  generation: number;
  startedAt: number;
  lastFrameAt: number | null;
  durationMs: number;
  startEmphasisPhase: number;
  targetEmphasisPhase: number;
  startLinePosition: number;
  targetLineIndex: number;
  startScrollTop: number;
  targetScrollTop: number;
  preserveVelocity: boolean;
  initialPhaseVelocity: number;
}

interface AlignmentCorrection {
  generation: number;
  targetLineIndex: number;
  startedAt: number;
  durationMs: number;
  startScrollTop: number;
  targetScrollTop: number;
  pass: number;
}

interface LyricLayoutStabilization {
  generation: number;
  targetLineIndex: number;
  frameCount: number;
  stableFrameCount: number;
  previousDelta: number | null;
}

interface PendingLyricSeek {
  sourceIndex: number;
  targetIndex: number;
  requestedAtMs: number;
}

interface ExplicitLyricSeek {
  sourceIndex: number;
  targetIndex: number;
  phase: "stabilizing" | "animating" | "correcting";
}

const secondaryLyricsMenuLabel = computed(() => {
  if (lyricsStore.hasSecondaryLyrics) {
    if (lyricsStore.activeSecondaryTrack === "translation") return "译文";
    if (lyricsStore.activeSecondaryTrack === "romanization") return "音译";
    return "关";
  }
  if (lyricsStore.secondaryLyricsMode === "translation") return "译文";
  if (lyricsStore.secondaryLyricsMode === "romanization") return "音译";
  return "关";
});

const focusableSelector = [
  "button:not([disabled])",
  "input:not([disabled])",
  "select:not([disabled])",
  "textarea:not([disabled])",
  "[href]",
  "[tabindex]:not([tabindex='-1'])",
].join(",");

function toggleMaximizeWindow(): void {
  if (props.fullscreen) return;
  void windowControls.toggleMaximize().catch(() => undefined);
}

function syncLineTimeline(lyrics: Lyrics | null): void {
  const previous = activeLyrics;
  if (lyrics === previous) return;
  activeLyrics = lyrics;

  // A cache refresh can replace every line without changing where playback is.
  // Keep the current scroll anchor, transition and per-line refs in that case.
  if (
    previous && lyrics
    && previous.trackId === lyrics.trackId
    && previous.synchronized === lyrics.synchronized
    && previous.timing === lyrics.timing
    && previous.lines.length === lyrics.lines.length
    && previous.lines.every((line, index) => line.time === lyrics.lines[index]?.time)
  ) return;

  resetLineTransitionState();
  lineElements.length = 0;
  lineEmphasisStates.length = 0;
  activeLineIndex = -1;
  // A different timeline needs a new baseline even if the active index is unchanged.
  lineTimelineRevision.value += 1;
}

function updateActivePosition(): void {
  const lyrics = lyricsStore.lyrics;
  syncLineTimeline(lyrics);
  const playbackTime = displayedPlaybackTime.value;
  const nextObservedLineIndex = lineAt(lyrics, playbackTime);
  observedLineIndex = nextObservedLineIndex;
  if (lyricLayoutStabilization || explicitLyricSeek) return;
  const visualIndex = visualIndexAfterPendingSeek(nextObservedLineIndex);
  if (visualIndex === null) return;
  commitActiveLineIndex(visualIndex);
  if (visualIndex !== nextObservedLineIndex && !pendingLyricSeek && !lyricLayoutStabilization) {
    void nextTick(() => {
      if (!pendingLyricSeek && !lyricLayoutStabilization && observedLineIndex === nextObservedLineIndex) {
        commitActiveLineIndex(nextObservedLineIndex);
      }
    });
  }
}

function commitActiveLineIndex(nextActiveLineIndex: number): boolean {
  const previousActiveLineIndex = activeLineIndex;
  if (nextActiveLineIndex !== previousActiveLineIndex) {
    activeLineIndex = nextActiveLineIndex;
    if (previousActiveLineIndex < 0 && sharedTransition === null && !explicitLyricSeek && !lyricLayoutStabilization) {
      emphasisTransition = settledLyricEmphasis(nextActiveLineIndex);
      emphasisPhase = 0;
      animatedLinePosition = nextActiveLineIndex;
      settledLinePosition = nextActiveLineIndex;
      if (nextActiveLineIndex >= 0) setLineEmphasis(nextActiveLineIndex, 1);
    }
    setLineElementActivity(lineElements[previousActiveLineIndex], false);
    setLineElementActivity(lineElements[nextActiveLineIndex], true);
  }
  if (activeIndex.value === nextActiveLineIndex) return false;
  activeIndex.value = nextActiveLineIndex;
  return true;
}

function visualIndexAfterPendingSeek(currentIndex: number): number | null {
  const request = pendingLyricSeek;
  if (!request) return currentIndex;
  const baselineIndex = lyricSeekBaselineIndex(request.sourceIndex, request.targetIndex, currentIndex);
  if (baselineIndex !== null) {
    clearPendingLyricSeek();
    explicitLyricSeek = {
      sourceIndex: request.sourceIndex,
      targetIndex: baselineIndex,
      phase: "stabilizing",
    };
    prepareLyricLayoutStabilization(baselineIndex);
    void beginExplicitSeekLayoutStabilization(baselineIndex);
    return baselineIndex;
  }
  if (monotonicNow() - request.requestedAtMs < LYRIC_SEEK_ACK_TIMEOUT_MS) return null;
  clearPendingLyricSeek();
  return currentIndex;
}

function emphasisStateForLine(index: number): Readonly<Ref<number>> {
  let emphasisState = lineEmphasisStates[index];
  if (!emphasisState) {
    const initial = index === activeLineIndex && sharedTransition === null
      ? 1
      : lyricLineTransitionEmphasis(emphasisPhase, index, emphasisTransition);
    emphasisState = ref(initial);
    lineEmphasisStates[index] = emphasisState;
  }
  return emphasisState;
}

function setLineElement(index: number, element: unknown): void {
  const lineElement = element instanceof HTMLElement ? element : undefined;
  lineElements[index] = lineElement;
  if (lineElement) {
    setLineElementActivity(lineElement, index === activeLineIndex);
    applyLineElementEmphasis(lineElement, emphasisStateForLine(index).value);
  }
}

function shiftLyricCoordinates(delta: number): void {
  for (const transition of [sharedTransition, alignmentCorrection]) {
    if (!transition) continue;
    transition.startScrollTop += delta;
    transition.targetScrollTop += delta;
  }
  if (scrollPointerId !== null) scrollPointerStartTop += delta;
  if (pendingManualScrollTop !== null) pendingManualScrollTop += delta;
}

function setLineElementActivity(element: HTMLElement | undefined, active: boolean): void {
  if (!element) return;
  element.classList.toggle("active", active);
  if (active) element.setAttribute("aria-current", "true");
  else element.removeAttribute("aria-current");
}

function setLineEmphasis(index: number, emphasis: number): void {
  if (index < 0) return;
  const value = Math.max(0, Math.min(1, Number.isFinite(emphasis) ? emphasis : 0));
  let state = lineEmphasisStates[index];
  if (!state) {
    state = ref(value);
    lineEmphasisStates[index] = state;
  } else {
    if (state.value === value && (value === 0 || emphasizedLineIndices.has(index))) return;
    state.value = value;
  }
  const element = lineElements[index];
  if (element) applyLineElementEmphasis(element, value);
  if (value > 0) emphasizedLineIndices.add(index);
  else emphasizedLineIndices.delete(index);
}

function applyLineElementEmphasis(element: HTMLElement, emphasis: number): void {
  if (emphasis > 0) element.style.setProperty("--lyric-line-emphasis", String(emphasis));
  else element.style.removeProperty("--lyric-line-emphasis");
}

watch(
  () => followLyrics.value
    ? [displayedPlaybackTime.value, lyricsStore.lyrics] as const
    : null,
  (visiblePlayback) => {
    if (visiblePlayback) updateActivePosition();
  },
  { immediate: true },
);

async function scrollToActiveLine(index = activeIndex.value, forceAnimation = false): Promise<void> {
  if (!player.lyricsOpen || index < 0) return;
  if (!autoFollowPaused) lyricRows.reveal(index);
  await nextTick();
  if (!player.lyricsOpen || index !== activeIndex.value) return;
  if (explicitLyricSeek || lyricLayoutStabilization) return;
  const scroll = lyricsScrollElement.value;
  const lineElement = lineElements[index];
  if (!scroll || !lineElement) {
    snapLineTransition(index, null);
    return;
  }
  const reducedMotion = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches ?? false;
  const previousIndex = lastAutoFollowLineIndex;
  const previousTime = previousIndex === null ? null : lyricsStore.lyrics?.lines[previousIndex]?.time ?? null;
  const nextTime = lyricsStore.lyrics?.lines[index]?.time ?? null;
  const mode: LyricTransitionMode = reducedMotion
    ? "snap"
    : forceAnimation
      ? "animate"
      : lyricTransitionMode(previousIndex, index, previousTime, nextTime);
  const targetTop = centeredLyricScrollTop(scroll, lineElement);
  if (mode === "snap") {
    snapLineTransition(index, autoFollowPaused ? null : targetTop);
  } else {
    scheduleLyricLineTransition(index, autoFollowPaused ? null : targetTop);
  }
  lastAutoFollowLineIndex = index;
}

function centeredLyricScrollTop(scroll: HTMLElement, lineElement: HTMLElement): number {
  const scrollRect = scroll.getBoundingClientRect();
  const lineRect = lineElement.getBoundingClientRect();
  const target = scroll.scrollTop
    + (lineRect.top - scrollRect.top)
    - (scroll.clientHeight - lineRect.height) / 2;
  const maximum = Math.max(0, scroll.scrollHeight - scroll.clientHeight);
  return Math.max(0, Math.min(maximum, target));
}

function snapLineTransition(index: number, targetTop: number | null): void {
  cancelLyricFollowFrameOnly();
  sharedTransition = null;
  alignmentCorrection = null;
  emphasisTransition = settledLyricEmphasis(index);
  emphasisPhase = 0;
  animatedLinePosition = index;
  settledLinePosition = index;
  transitionPhaseVelocity = 0;
  transitionPreviousProgress = 0;
  if (targetTop !== null && lyricsScrollElement.value) lyricsScrollElement.value.scrollTop = targetTop;
  applyTransitionEmphasis(index);
  refreshLineTransitionActivity();
}

function scheduleLyricLineTransition(index: number, targetTop: number | null): void {
  if (lyricLayoutStabilization) return;
  const scroll = lyricsScrollElement.value;
  if (!scroll) {
    snapLineTransition(index, null);
    return;
  }
  lineTransitionActive.value = true;
  const startLinePosition = Number.isFinite(animatedLinePosition)
    ? animatedLinePosition
    : index;
  const wasInterrupted = sharedTransition !== null
    || Math.abs(settledLinePosition - startLinePosition) > 0.01;
  emphasisTransition = retargetLyricEmphasis(emphasisTransition, emphasisPhase, index);
  const startScrollTop = scroll.scrollTop;
  const resolvedTargetTop = targetTop ?? startScrollTop;
  const durationMs = lyricTransitionDurationMs(index - startLinePosition, resolvedTargetTop - startScrollTop);
  const generation = ++lyricFollowAnimationGeneration;
  cancelLyricFollowFrameOnly();
  alignmentCorrection = null;
  sharedTransition = {
    generation,
    startedAt: monotonicNow(),
    lastFrameAt: null,
    durationMs,
    startEmphasisPhase: emphasisTransition.startPhase,
    targetEmphasisPhase: emphasisTransition.endPhase,
    startLinePosition,
    targetLineIndex: index,
    startScrollTop,
    targetScrollTop: resolvedTargetTop,
    preserveVelocity: wasInterrupted,
    initialPhaseVelocity: transitionPhaseVelocity,
  };
  transitionPreviousProgress = 0;
  requestSharedTransitionFrame(generation);
}

function requestSharedTransitionFrame(generation: number): void {
  if (lyricFollowAnimationFrame !== null) return;
  lyricFollowAnimationFrame = requestLyricFollowFrame((timestamp) => runSharedTransitionFrame(generation, timestamp));
}

function runSharedTransitionFrame(generation: number, timestamp: number): void {
  if (generation !== lyricFollowAnimationGeneration) return;
  lyricFollowAnimationFrame = null;
  if (sharedTransition) {
    runLineTransitionFrame(sharedTransition, timestamp);
  } else if (alignmentCorrection) {
    runAlignmentCorrectionFrame(alignmentCorrection, timestamp);
  }
}

function runLineTransitionFrame(transition: SharedLineTransition, timestamp: number): void {
  if (transition.generation !== lyricFollowAnimationGeneration || sharedTransition !== transition) return;
  const frameDeltaMs = Math.min(50, Math.max(1, timestamp - (transition.lastFrameAt ?? transition.startedAt)));
  // Use the actual delay to the first refresh, bounded like subsequent velocity samples.
  if (transition.lastFrameAt === null) transition.startedAt = timestamp - frameDeltaMs;
  transition.lastFrameAt = timestamp;
  const elapsedMs = Math.max(0, timestamp - transition.startedAt);
  const rawProgress = Math.min(1, elapsedMs / transition.durationMs);
  const easedProgress = transition.preserveVelocity
    ? noBounceSpring(elapsedMs / 1_000, transition.initialPhaseVelocity)
    : fastOutSlowIn(rawProgress);
  const previousProgress = transitionPreviousProgress;
  transitionPreviousProgress = easedProgress;
  transitionPhaseVelocity = Math.max(0, easedProgress - previousProgress)
    / Math.max(frameDeltaMs / 1_000, 0.001);
  emphasisPhase = transition.startEmphasisPhase
    + (transition.targetEmphasisPhase - transition.startEmphasisPhase) * easedProgress;
  animatedLinePosition = transition.startLinePosition
    + (transition.targetLineIndex - transition.startLinePosition) * easedProgress;
  applyTransitionEmphasis(transition.targetLineIndex);

  const scroll = lyricsScrollElement.value;
  if (scroll && !autoFollowPaused) {
    scroll.scrollTop = transition.startScrollTop
      + (transition.targetScrollTop - transition.startScrollTop) * easedProgress;
  }
  const completed = transition.preserveVelocity
    ? (elapsedMs >= 300 && 1 - easedProgress <= 0.001) || elapsedMs >= 1_000
    : rawProgress >= 1;
  if (!completed) {
    requestSharedTransitionFrame(transition.generation);
    return;
  }

  const targetIndex = transition.targetLineIndex;
  sharedTransition = null;
  emphasisTransition = settledLyricEmphasis(targetIndex);
  emphasisPhase = 0;
  animatedLinePosition = targetIndex;
  settledLinePosition = targetIndex;
  transitionPhaseVelocity = 0;
  transitionPreviousProgress = 0;
  applyTransitionEmphasis(targetIndex);
  if (explicitLyricSeek?.targetIndex === targetIndex && explicitLyricSeek.phase === "animating") {
    explicitLyricSeek.phase = "correcting";
  }
  if (!autoFollowPaused) {
    startAlignmentCorrection(targetIndex, transition.durationMs, transition.generation, timestamp);
  } else {
    refreshLineTransitionActivity();
    finishExplicitSeekTransition(targetIndex, transition.generation);
  }
}

function applyTransitionEmphasis(targetIndex: number): void {
  if (sampledTransition !== emphasisTransition) {
    sampledTransition = emphasisTransition;
    transitionLines.clear();
    for (const index of emphasizedLineIndices) transitionLines.add(index);
    for (const index of emphasisTransition.startEmphasis.keys()) transitionLines.add(index);
    transitionLines.add(emphasisTransition.targetLineIndex);
  }
  transitionLines.add(targetIndex);
  for (const index of transitionLines) {
    if (index >= 0) setLineEmphasis(index, lyricLineTransitionEmphasis(emphasisPhase, index, emphasisTransition));
  }
}

function startAlignmentCorrection(
  targetIndex: number,
  transitionDuration: number,
  generation: number,
  startedAt: number,
  pass = 0,
): void {
  const scroll = lyricsScrollElement.value;
  const line = lineElements[targetIndex];
  if (!scroll || !line || autoFollowPaused || pass >= LYRIC_LAYOUT_CORRECTION_MAX_PASSES) {
    refreshLineTransitionActivity();
    finishExplicitSeekTransition(targetIndex, generation);
    return;
  }
  const targetTop = centeredLyricScrollTop(scroll, line);
  if (Math.abs(targetTop - scroll.scrollTop) <= LYRIC_LAYOUT_STABILITY_EPSILON_PX) {
    scroll.scrollTop = targetTop;
    refreshLineTransitionActivity();
    finishExplicitSeekTransition(targetIndex, generation);
    return;
  }
  alignmentCorrection = {
    generation,
    targetLineIndex: targetIndex,
    startedAt,
    durationMs: correctionDurationMs(transitionDuration),
    startScrollTop: scroll.scrollTop,
    targetScrollTop: targetTop,
    pass,
  };
  requestSharedTransitionFrame(generation);
  refreshLineTransitionActivity();
}

function runAlignmentCorrectionFrame(correction: AlignmentCorrection, timestamp: number): void {
  if (correction.generation !== lyricFollowAnimationGeneration || alignmentCorrection !== correction) return;
  const scroll = lyricsScrollElement.value;
  if (!scroll || autoFollowPaused) {
    alignmentCorrection = null;
    refreshLineTransitionActivity();
    return;
  }
  const progress = Math.min(1, Math.max(0, timestamp - correction.startedAt) / correction.durationMs);
  scroll.scrollTop = correction.startScrollTop
    + (correction.targetScrollTop - correction.startScrollTop) * fastOutSlowIn(progress);
  if (progress < 1) {
    requestSharedTransitionFrame(correction.generation);
    return;
  }
  scroll.scrollTop = correction.targetScrollTop;
  alignmentCorrection = null;
  startAlignmentCorrection(
    correction.targetLineIndex,
    correction.durationMs,
    correction.generation,
    timestamp,
    correction.pass + 1,
  );
}

function cancelLyricFollowFrameOnly(): void {
  if (lyricFollowAnimationFrame !== null) {
    cancelLyricFollowFrame(lyricFollowAnimationFrame);
    lyricFollowAnimationFrame = null;
  }
}

function cancelLyricFollowAnimation(): void {
  lyricFollowAnimationGeneration += 1;
  cancelLyricFollowFrameOnly();
  sharedTransition = null;
  alignmentCorrection = null;
  transitionPreviousProgress = 0;
  refreshLineTransitionActivity();
}

function prepareLyricLayoutStabilization(targetLineIndex: number): void {
  cancelLyricLayoutStabilization();
  lyricLayoutStabilization = {
    generation: lyricLayoutStabilizationGeneration,
    targetLineIndex,
    frameCount: 0,
    stableFrameCount: 0,
    previousDelta: null,
  };
  refreshLineTransitionActivity();
}

function startLyricLayoutStabilization(stabilization: LyricLayoutStabilization): void {
  if (lyricLayoutStabilization !== stabilization) return;
  requestLyricLayoutStabilizationFrame(stabilization);
}

function requestLyricLayoutStabilizationFrame(stabilization: LyricLayoutStabilization): void {
  if (lyricLayoutStabilizationFrame !== null || lyricLayoutStabilization !== stabilization) return;
  const generation = stabilization.generation;
  lyricLayoutStabilizationFrame = requestLyricFollowFrame(() => {
    if (
      generation !== lyricLayoutStabilizationGeneration
      || lyricLayoutStabilization !== stabilization
    ) return;
    lyricLayoutStabilizationFrame = null;
    runLyricLayoutStabilizationFrame(stabilization);
  });
}

function runLyricLayoutStabilizationFrame(stabilization: LyricLayoutStabilization): void {
  const currentDelta = centeredLyricDelta(stabilization.targetLineIndex);
  stabilization.frameCount += 1;
  if (lyricLayoutDeltaHasSettled(stabilization.previousDelta, currentDelta)) {
    stabilization.stableFrameCount += 1;
  } else {
    stabilization.stableFrameCount = 0;
  }
  stabilization.previousDelta = currentDelta;
  if (
    stabilization.stableFrameCount >= LYRIC_REQUIRED_STABLE_FRAMES
    || stabilization.frameCount >= LYRIC_BASELINE_MAX_FRAME_COUNT
  ) {
    finishLyricLayoutStabilization(stabilization);
    return;
  }
  requestLyricLayoutStabilizationFrame(stabilization);
}

function centeredLyricDelta(targetLineIndex: number): number | null {
  const scroll = lyricsScrollElement.value;
  const line = lineElements[targetLineIndex];
  if (!scroll || !line) return null;
  const scrollRect = scroll.getBoundingClientRect();
  const lineRect = line.getBoundingClientRect();
  const delta = lineRect.top + lineRect.height / 2
    - (scrollRect.top + scroll.clientHeight / 2);
  return Number.isFinite(delta) ? delta : null;
}

function finishLyricLayoutStabilization(stabilization: LyricLayoutStabilization): void {
  if (lyricLayoutStabilization !== stabilization) return;
  lyricLayoutStabilization = null;
  lyricLayoutStabilizationFrame = null;
  refreshLineTransitionActivity();
  if (
    explicitLyricSeek?.phase === "stabilizing"
    && explicitLyricSeek.targetIndex === stabilization.targetLineIndex
  ) {
    startExplicitSeekTransition(explicitLyricSeek);
  } else {
    updateActivePosition();
  }
}

function cancelLyricLayoutStabilization(): void {
  lyricLayoutStabilizationGeneration += 1;
  if (lyricLayoutStabilizationFrame !== null) {
    cancelLyricFollowFrame(lyricLayoutStabilizationFrame);
    lyricLayoutStabilizationFrame = null;
  }
  lyricLayoutStabilization = null;
  refreshLineTransitionActivity();
}

function refreshLineTransitionActivity(): void {
  lineTransitionActive.value = sharedTransition !== null
    || alignmentCorrection !== null
    || lyricLayoutStabilization !== null;
}

async function beginExplicitSeekLayoutStabilization(targetIndex: number): Promise<void> {
  lyricRows.reveal(targetIndex);
  await nextTick();
  const seek = explicitLyricSeek;
  const stabilization = lyricLayoutStabilization;
  if (
    !player.lyricsOpen
    || !seek
    || seek.phase !== "stabilizing"
    || seek.targetIndex !== targetIndex
    || stabilization?.targetLineIndex !== targetIndex
  ) return;
  startLyricLayoutStabilization(stabilization);
}

function startExplicitSeekTransition(seek: ExplicitLyricSeek): void {
  if (explicitLyricSeek !== seek || seek.phase !== "stabilizing") return;
  const scroll = lyricsScrollElement.value;
  const line = lineElements[seek.targetIndex];
  if (!scroll || !line) {
    snapLineTransition(seek.targetIndex, null);
    finishExplicitSeekTransition(seek.targetIndex, lyricFollowAnimationGeneration);
    return;
  }
  const targetTop = centeredLyricScrollTop(scroll, line);
  const reducedMotion = window.matchMedia?.("(prefers-reduced-motion: reduce)").matches ?? false;
  const alreadySettled = Math.abs(targetTop - scroll.scrollTop) <= LYRIC_LAYOUT_STABILITY_EPSILON_PX
    && lyricTransitionIsSettled(
      animatedLinePosition,
      emphasisPhase,
      seek.targetIndex,
      emphasisTransition,
    );
  if (reducedMotion || alreadySettled) {
    snapLineTransition(seek.targetIndex, targetTop);
    lastAutoFollowLineIndex = seek.targetIndex;
    finishExplicitSeekTransition(seek.targetIndex, lyricFollowAnimationGeneration);
    return;
  }
  seek.phase = "animating";
  lastAutoFollowLineIndex = seek.targetIndex;
  scheduleLyricLineTransition(seek.targetIndex, targetTop);
}

function finishExplicitSeekTransition(targetIndex: number, generation: number): void {
  const seek = explicitLyricSeek;
  if (!seek || seek.targetIndex !== targetIndex || generation !== lyricFollowAnimationGeneration) return;
  explicitLyricSeek = null;
  refreshLineTransitionActivity();
  updateActivePosition();
}

function requestLyricFollowFrame(callback: FrameRequestCallback): number {
  if (typeof window.requestAnimationFrame === "function") return window.requestAnimationFrame(callback);
  return window.setTimeout(() => callback(monotonicNow()), LYRIC_FOLLOW_FRAME_INTERVAL_MS);
}

function cancelLyricFollowFrame(handle: number): void {
  if (typeof window.cancelAnimationFrame === "function") window.cancelAnimationFrame(handle);
  else window.clearTimeout(handle);
}

function markSeekForAutoFollow(targetIndex: number): void {
  explicitLyricSeek = null;
  cancelLyricFollowAnimation();
  cancelLyricLayoutStabilization();
  clearPendingLyricSeek();
  pendingLyricSeek = {
    sourceIndex: activeLineIndex >= 0 ? activeLineIndex : targetIndex,
    targetIndex,
    requestedAtMs: monotonicNow(),
  };
  pendingLyricSeekTimer = window.setTimeout(() => {
    pendingLyricSeekTimer = 0;
    if (!pendingLyricSeek) return;
    pendingLyricSeek = null;
    if (observedLineIndex < 0) return;
    const activeIndexChanged = commitActiveLineIndex(observedLineIndex);
    if (!activeIndexChanged) void scrollToActiveLine(observedLineIndex);
  }, LYRIC_SEEK_ACK_TIMEOUT_MS);
}

function clearPendingLyricSeek(): void {
  pendingLyricSeek = null;
  if (pendingLyricSeekTimer !== 0) window.clearTimeout(pendingLyricSeekTimer);
  pendingLyricSeekTimer = 0;
}

watch([activeIndex, followLyrics, lineTimelineRevision], ([index, open]) => {
  if (open) void scrollToActiveLine(index);
}, { immediate: true });

watch(() => player.lyricsOpen, (open) => {
  resetAutoFollow();
  if (!open) {
    lyricsStore.flushPreferences();
    closeLyricsMenu(false);
  }
});

function seek(line: LyricLine, index: number, event: MouseEvent) {
  if (suppressLyricClick) {
    event.preventDefault();
    event.stopPropagation();
    return;
  }
  if (line.time !== null) {
    const targetIndex = canonicalLyricTargetIndex(lyricsStore.lyrics?.lines ?? [], index);
    markSeekForAutoFollow(targetIndex);
    autoFollowPaused = false;
    window.clearTimeout(autoFollowTimer);
    player.seekTo(line.time);
  }
}

function closeOnEscape(event: KeyboardEvent) {
  if (event.key !== "Escape") return;
  if (lyricsMenu.value.open) {
    event.preventDefault();
    closeLyricsMenu();
    return;
  }
  if (player.lyricsOpen) {
    event.preventDefault();
    player.toggleLyrics();
  }
}

const formatTime = (seconds: number) => {
  const value = Number.isFinite(seconds) && seconds > 0 ? seconds : 0;
  return `${Math.floor(value / 60)}:${String(Math.floor(value % 60)).padStart(2, "0")}`;
};

async function openLyricsMenu(event: MouseEvent) {
  lyricsMenuReturnFocus = event.currentTarget instanceof HTMLElement ? event.currentTarget : null;
  lyricsMenu.value = { open: true, x: event.clientX, y: event.clientY };
  await nextTick();
  const menu = lyricsMenuElement.value;
  if (!menu) return;
  const gap = 10;
  lyricsMenu.value = {
    open: true,
    x: Math.max(gap, Math.min(event.clientX, window.innerWidth - menu.offsetWidth - gap)),
    y: Math.max(gap, Math.min(event.clientY, window.innerHeight - menu.offsetHeight - gap)),
  };
  await nextTick();
  menu.querySelector<HTMLElement>("button")?.focus();
}

function closeLyricsMenu(restoreFocus = true): void {
  if (!lyricsMenu.value.open) return;
  lyricsMenu.value.open = false;
  const returnFocus = lyricsMenuReturnFocus;
  lyricsMenuReturnFocus = null;
  if (!restoreFocus || !returnFocus) return;
  void nextTick(() => {
    if (player.lyricsOpen && returnFocus.isConnected) returnFocus.focus({ preventScroll: true });
  });
}

function closeLyricsMenuFromOutside(event: PointerEvent) {
  if (!lyricsMenu.value.open || lyricsMenuElement.value?.contains(event.target as Node)) return;
  const clickedElement = event.target instanceof HTMLElement ? event.target : null;
  closeLyricsMenu(!clickedElement?.closest(focusableSelector));
}

function closeLyricsMenuOnResize(): void {
  closeLyricsMenu();
}

function pauseAutoFollow(): void {
  const cancelledExplicitSeek = explicitLyricSeek !== null || pendingLyricSeek !== null;
  autoFollowPaused = true;
  window.clearTimeout(autoFollowTimer);
  clearPendingLyricSeek();
  explicitLyricSeek = null;
  cancelLyricLayoutStabilization();
  if (cancelledExplicitSeek) {
    cancelLyricFollowAnimation();
    updateActivePosition();
    if (activeLineIndex >= 0) snapLineTransition(activeLineIndex, null);
  } else if (alignmentCorrection) {
    alignmentCorrection = null;
    cancelLyricFollowFrameOnly();
    refreshLineTransitionActivity();
  }
  autoFollowTimer = window.setTimeout(() => {
    autoFollowTimer = 0;
    autoFollowPaused = false;
    void resumeAutoFollowToActiveLine();
  }, AUTO_FOLLOW_RESUME_MS);
}

async function resumeAutoFollowToActiveLine(): Promise<void> {
  const index = activeIndex.value;
  if (!player.lyricsOpen || index < 0) return;
  await scrollToActiveLine(index, true);
}

function handleLyricsWheel(event: WheelEvent): void {
  if (!event.ctrlKey) {
    pauseAutoFollow();
    return;
  }
  event.preventDefault();
  if (event.deltaY === 0) return;
  lyricsStore.adjustFont(event.deltaY < 0 ? 0.1 : -0.1);
}

function handleLyricNavigation(event: KeyboardEvent): void {
  if (event.defaultPrevented || event.ctrlKey || event.altKey || event.metaKey) return;
  if (["Tab", "Home", "End", "PageUp", "PageDown", "ArrowUp", "ArrowDown"].includes(event.key)) {
    pauseAutoFollow();
  }
}

function resetAutoFollow(): void {
  window.clearTimeout(autoFollowTimer);
  window.clearTimeout(suppressClickTimer);
  cancelLyricFollowAnimation();
  cancelLyricLayoutStabilization();
  explicitLyricSeek = null;
  clearPendingLyricSeek();
  cancelPendingManualScrollFrame();
  detachManualScrollListeners();
  if (scrollPointerCaptured && scrollPointerId !== null) {
    try {
      lyricsScrollElement.value?.releasePointerCapture?.(scrollPointerId);
    } catch {
      // The element can lose capture when the lyrics view is closed mid-drag.
    }
  }
  autoFollowTimer = 0;
  suppressClickTimer = 0;
  autoFollowPaused = false;
  lastAutoFollowLineIndex = null;
  scrollPointerId = null;
  scrollPointerMoved = false;
  scrollPointerCaptured = false;
  suppressLyricClick = false;
  draggingLyrics.value = false;
  if (activeLineIndex >= 0) snapLineTransition(activeLineIndex, null);
}

function resetLineTransitionState(): void {
  cancelLyricFollowAnimation();
  cancelLyricLayoutStabilization();
  clearPendingLyricSeek();
  explicitLyricSeek = null;
  [...emphasizedLineIndices].forEach((index) => setLineEmphasis(index, 0));
  emphasizedLineIndices.clear();
  sampledTransition = null;
  transitionLines.clear();
  emphasisTransition = settledLyricEmphasis(-1);
  emphasisPhase = 0;
  animatedLinePosition = -1;
  settledLinePosition = -1;
  observedLineIndex = -1;
  transitionPhaseVelocity = 0;
  transitionPreviousProgress = 0;
  lastAutoFollowLineIndex = null;
}

function beginManualScroll(event: PointerEvent): void {
  const scroll = lyricsScrollElement.value;
  if (event.button !== 0 || !scroll || scrollPointerId !== null) return;
  scrollPointerId = event.pointerId;
  scrollPointerStartY = event.clientY;
  scrollPointerStartTop = scroll.scrollTop;
  scrollPointerMoved = false;
  scrollPointerCaptured = false;
  attachManualScrollListeners();
}

function trackManualScroll(event: PointerEvent): void {
  const scroll = lyricsScrollElement.value;
  if (!scroll || scrollPointerId !== event.pointerId) return;
  const delta = event.clientY - scrollPointerStartY;
  if (!scrollPointerMoved && Math.abs(delta) < DRAG_THRESHOLD_PX) return;
  if (!scrollPointerMoved) {
    scrollPointerMoved = true;
    if (typeof scroll.setPointerCapture === "function") {
      scroll.setPointerCapture(event.pointerId);
      scrollPointerCaptured = true;
    }
  }
  draggingLyrics.value = true;
  scheduleManualScroll(scrollPointerStartTop - delta);
  pauseAutoFollow();
  event.preventDefault();
}

function endManualScroll(event: PointerEvent): void {
  if (scrollPointerId !== event.pointerId) return;
  if (scrollPointerCaptured) lyricsScrollElement.value?.releasePointerCapture?.(event.pointerId);
  cancelPendingManualScrollFrame();
  if (scrollPointerMoved) {
    pauseAutoFollow();
    suppressLyricClick = true;
    window.clearTimeout(suppressClickTimer);
    suppressClickTimer = window.setTimeout(() => {
      suppressClickTimer = 0;
      suppressLyricClick = false;
    });
  }
  scrollPointerId = null;
  scrollPointerMoved = false;
  scrollPointerCaptured = false;
  draggingLyrics.value = false;
  detachManualScrollListeners();
}

function attachManualScrollListeners(): void {
  if (manualScrollListenersAttached) return;
  manualScrollListenersAttached = true;
  window.addEventListener("pointermove", trackManualScroll);
  window.addEventListener("pointerup", endManualScroll);
  window.addEventListener("pointercancel", endManualScroll);
}

function detachManualScrollListeners(): void {
  if (!manualScrollListenersAttached) return;
  manualScrollListenersAttached = false;
  window.removeEventListener("pointermove", trackManualScroll);
  window.removeEventListener("pointerup", endManualScroll);
  window.removeEventListener("pointercancel", endManualScroll);
}

function scheduleManualScroll(scrollTop: number): void {
  pendingManualScrollTop = scrollTop;
  if (manualScrollFrame !== null) return;
  manualScrollFrame = window.requestAnimationFrame(() => {
    manualScrollFrame = null;
    const nextScrollTop = pendingManualScrollTop;
    pendingManualScrollTop = null;
    const scroll = lyricsScrollElement.value;
    if (!scroll || scrollPointerId === null || !scrollPointerMoved || nextScrollTop === null) return;
    scroll.scrollTop = nextScrollTop;
  });
}

function cancelPendingManualScrollFrame(): void {
  if (manualScrollFrame !== null) window.cancelAnimationFrame(manualScrollFrame);
  manualScrollFrame = null;
  pendingManualScrollTop = null;
}

onMounted(() => {
  window.addEventListener("keydown", closeOnEscape);
  window.addEventListener("pointerdown", closeLyricsMenuFromOutside);
  window.addEventListener("resize", closeLyricsMenuOnResize);
});
onBeforeUnmount(() => {
  emit("update:opaque", false);
  cancelLyricsDeferFrame();
  clearCloseFallbackTimer();
  lyricsStore.flushPreferences();
  window.removeEventListener("keydown", closeOnEscape);
  window.removeEventListener("pointerdown", closeLyricsMenuFromOutside);
  window.removeEventListener("resize", closeLyricsMenuOnResize);
  resetAutoFollow();
  resetLineTransitionState();
});

const AUTO_FOLLOW_RESUME_MS = 4_000;
const DRAG_THRESHOLD_PX = 4;
const LYRIC_FOLLOW_FRAME_INTERVAL_MS = 16;
const LYRIC_LAYOUT_CORRECTION_MAX_PASSES = 4;
const SURFACE_CLOSE_FALLBACK_MS = 520;

function monotonicNow(): number {
  const timestamp = typeof performance !== "undefined" ? performance.now() : Date.now();
  return Number.isFinite(timestamp) ? timestamp : Date.now();
}
</script>

<template>
  <div
    class="lyrics-surface"
    :class="{ visible: player.lyricsOpen, opaque: surfaceOpaque, 'from-capsule': handoffOpening }"
    :inert="!player.lyricsOpen || undefined"
    @transitionstart.self="surfacePhase = 'fading'"
    @transitionend.self="settleSurfacePhase"
    @transitioncancel.self="settleSurfacePhase"
  >
    <section
      v-if="surfaceMounted"
      class="lyrics-view"
      :style="playbackBackdrop.style.value"
      :class="{ 'has-album-backdrop': playbackBackdrop.hasAlbumBackdrop.value }"
    >
      <AlbumBackdropLayers
        :backdrop-style="playbackBackdrop.hasAlbumBackdrop.value ? playbackBackdrop.style.value : undefined"
        :instant="handoffOpening"
      />
      <div v-if="props.fullscreen" class="lyrics-titlebar-drag-region" aria-hidden="true"></div>
      <div v-else class="lyrics-titlebar-drag-region" data-tauri-drag-region aria-hidden="true" @dblclick="toggleMaximizeWindow"></div>
      <button type="button" class="icon-button lyrics-collapse" aria-label="收起播放页" title="收起播放页 (Esc)" @click="player.toggleLyrics">
        <ChevronDown :size="22" />
      </button>
      <div class="lyrics-stage">
        <div class="lyrics-content">
          <div class="lyrics-album">
            <slot />
            <h2>{{ player.currentTrack!.title }}</h2>
            <span>{{ trackSubtitle(player.currentTrack!, true) }}</span>
          </div>

          <div v-if="!surfaceContent" aria-hidden="true"></div>
          <div v-else-if="surfaceContent.loading" class="lyrics-loading" role="status" aria-label="正在加载歌词"><span></span><span></span><span></span><span></span></div>
          <div
            v-else-if="surfaceContent.lyrics?.lines.length"
            class="lyrics-scroll-frame"
            :class="{ plain: !surfaceContent.lyrics.synchronized }"
          >
            <div
              ref="lyricsScrollElement"
              class="lyrics-scroll"
              :class="{
                plain: !surfaceContent.lyrics.synchronized,
                dragging: draggingLyrics,
                'uses-default-dark-text': usesDefaultDarkLyricText,
                'uses-default-dark-highlight': usesDefaultDarkLyricHighlight,
                'uses-default-light-text': usesDefaultLightLyricText,
                'uses-default-light-highlight': usesDefaultLightLyricHighlight,
              }"
              :style="{
                '--lyric-scale': lyricsStore.fontScale,
                '--playback-lyric-text-dark': lyricsStore.colors.dark.textColor,
                '--playback-lyric-highlight-dark': lyricsStore.colors.dark.highlightColor,
                '--playback-lyric-text-light': lyricsStore.colors.light.textColor,
                '--playback-lyric-highlight-light': lyricsStore.colors.light.highlightColor,
              }"
              tabindex="0"
              aria-label="歌词，右键可调整显示设置"
              :data-line-count="surfaceContent.lyrics.lines.length"
              @wheel="handleLyricsWheel"
              @keydown="handleLyricNavigation"
              @pointerdown="beginManualScroll"
              @contextmenu.capture.prevent="openLyricsMenu"
            >
              <div v-if="lyricRows.before.value" aria-hidden="true" :style="{ height: `${lyricRows.before.value}px` }"></div>
              <button
                v-for="{ line, index } in lyricRows.rows.value"
                :key="`${surfaceContent.lyrics.trackId}-${line.time ?? 'plain'}-${index}`"
                :ref="(element) => setLineElement(index, element)"
                type="button"
                class="lyric-line"
                :data-line-index="index"
                :disabled="line.time === null"
                :aria-label="line.time === null ? line.text : `${line.text}，跳转到${formatTime(line.time)}`"
                @focus="lyricRows.onFocus(index)"
                @click="seek(line, index, $event)"
              >
                <LyricsLineContent
                  :line-emphasis-state="emphasisStateForLine(index)"
                  :line="line"
                  :next-line-time="surfaceContent.lyrics.lines[index + 1]?.time"
                  :active-secondary-track="surfaceContent.secondary"
                  :timing="surfaceContent.lyrics.timing"
                />
              </button>
              <div v-if="lyricRows.after.value" aria-hidden="true" :style="{ height: `${lyricRows.after.value}px` }"></div>
            </div>
          </div>
          <div v-else class="lyrics-empty" role="status"><Languages :size="30" /><p>{{ surfaceContent.error || "这首歌曲暂无歌词" }}</p></div>
        </div>
      </div>

      <div
        v-if="lyricsMenu.open"
        ref="lyricsMenuElement"
        class="lyrics-context-menu"
        role="menu"
        aria-label="歌词字号"
        :style="{ left: `${lyricsMenu.x}px`, top: `${lyricsMenu.y}px` }"
        @contextmenu.prevent
        @keydown.esc.stop.prevent="closeLyricsMenu()"
      >
        <GlassSurface :radius="13" />
        <span>歌词显示</span>
        <div class="lyrics-menu-row">
          <span>字号</span>
          <div class="lyrics-size-control">
            <button type="button" title="减小歌词" aria-label="减小歌词" :disabled="lyricsStore.fontScale <= 0.85" @click="lyricsStore.adjustFont(-0.1)"><Minus :size="16" /></button>
            <strong>{{ Math.round(lyricsStore.fontScale * 100) }}%</strong>
            <button type="button" title="增大歌词" aria-label="增大歌词" :disabled="lyricsStore.fontScale >= 1.25" @click="lyricsStore.adjustFont(0.1)"><Plus :size="16" /></button>
          </div>
        </div>
        <button type="button" class="lyrics-menu-action" role="menuitem" @click="lyricsStore.cycleSecondaryLyricsMode"><Languages :size="16" /><span>翻译 / 音译</span><strong>{{ secondaryLyricsMenuLabel }}</strong></button>
      </div>
    </section>
  </div>
</template>

<style scoped>
.lyrics-surface.from-capsule,
.from-capsule .lyrics-album > :not(.lyrics-cover-space) {
  transition: none;
}
</style>
