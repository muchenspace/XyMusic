<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from "vue";
import { Lock, Minus, Pause, Play, Plus, SkipBack, SkipForward, X } from "@lucide/vue";
import {
  DEFAULT_DESKTOP_LYRICS_HIGHLIGHT_COLOR,
  DEFAULT_DESKTOP_LYRICS_TEXT_COLOR,
} from "../application/ports/UserInterfacePreferences";
import type { Lyrics } from "../domain/music";
import { resolveLyricsActiveSecondaryTrack, resolveSecondaryLyricText } from "../domain/secondaryLyrics";
import type { DesktopLyricsBridge, DesktopLyricsUnlisten } from "../application/ports/DesktopLyricsBridge";
import type {
  DesktopLyricsActionPayload,
  DesktopLyricsClockPayload,
  DesktopLyricsStatePayload,
  DesktopLyricsStylePayload,
} from "./protocol";
import {
  DESKTOP_LYRICS_PROTOCOL_VERSION,
  clockFromState,
  createDesktopLyricsColorAction,
  createDesktopLyricsAction,
  createDesktopLyricsFontScaleAction,
  createDesktopLyricsLockAction,
} from "./protocol";
import {
  buildDesktopLyricsFrame,
  estimatePlaybackSeconds,
  type DesktopLyricsFrame,
} from "./timeline";
import { sampleLyricCorrection } from "../shared/lyrics/transition";
import {
  cancelAnimationOrTimeoutFrame,
  monotonicNow,
  requestAnimationOrTimeoutFrame,
} from "../ui/frameClock";
import {
  LYRIC_PLAYBACK_POSITION_CORRECTION_EPSILON_SECONDS,
  LYRIC_PLAYBACK_POSITION_CORRECTION_MS,
  LYRIC_PLAYBACK_POSITION_SNAP_THRESHOLD_SECONDS,
  createLyricWordProgressSampler,
  resolveLyricLineIndex,
  resolveLyricPlaybackRenderPlan,
} from "../domain/lyricsTimeline";
import WordByWordLyricText from "../ui/WordByWordLyricText.vue";

const MIN_WAKE_DELAY_MS = 4;
const READY_RETRY_INITIAL_DELAY_MS = 250;
const READY_RETRY_MAX_DELAY_MS = 4_000;

const props = defineProps<{
  bridge: DesktopLyricsBridge;
  initialState?: DesktopLyricsStatePayload | null;
}>();

interface LocalDesktopLyricsClock extends DesktopLyricsClockPayload {
  sourceAnchoredAtMs: number;
}

interface DesktopPlaybackPositionCorrection {
  offsetSeconds: number;
  startedAtMs: number;
}

const initialState = isSupportedState(props.initialState) ? props.initialState : null;
const state = shallowRef<DesktopLyricsStatePayload | null>(initialState);
const clock = shallowRef<LocalDesktopLyricsClock | null>(initialState ? localClock(clockFromState(initialState)) : null);
const displayedSeconds = ref(clock.value?.positionSeconds ?? 0);
const optimisticLocked = ref(false);
const optimisticFontScale = ref<number | null>(null);
const bridge = props.bridge;
const unlisteners: DesktopLyricsUnlisten[] = [];
let disposed = false;
let animationFrame: number | null = null;
let wakeTimer: number | null = null;
let readyRetryTimer: number | null = null;
let readyRetryDelay = READY_RETRY_INITIAL_DELAY_MS;
let playbackScheduleGeneration = 0;
let stateRevision = initialState?.revision ?? -1;
let latestTimelineSample: LocalDesktopLyricsClock | null = clock.value;
let activeTransportEpoch: string | null = initialState?.transportEpoch ?? null;
const retiredTransportEpochs = new Set<string>();
let stateHandshakeComplete = initialState !== null;
let bridgeConnected = false;
let playbackPositionCorrection: DesktopPlaybackPositionCorrection | null = null;
let lastRenderedPlaybackSeconds = clock.value?.positionSeconds ?? 0;

const locked = computed(() => Boolean(state.value?.locked || optimisticLocked.value));
const isPlaying = computed(() => Boolean(clock.value?.isPlaying ?? state.value?.isPlaying));
const renderActive = computed(() => state.value?.renderActive === true);
const fontScale = computed(() => clamp(optimisticFontScale.value ?? state.value?.fontScale ?? 1, 0.75, 1.5));
const rootStyle = computed<Record<string, string | number>>(() => ({
  "--desktop-lyric-scale": fontScale.value,
  "--desktop-lyric-text": state.value?.textColor || DEFAULT_DESKTOP_LYRICS_TEXT_COLOR,
  "--desktop-lyric-highlight": state.value?.highlightColor || DEFAULT_DESKTOP_LYRICS_HIGHLIGHT_COLOR,
}));
const matchedLyrics = computed(() => {
  const lyrics = state.value?.lyrics;
  return lyrics && lyrics.trackId === clock.value?.trackId ? lyrics : null;
});
const activeIndex = computed(() => resolveLyricLineIndex(matchedLyrics.value, displayedSeconds.value));
type LyricSlots = Pick<DesktopLyricsFrame, "activeIndex" | "current" | "top" | "bottom" | "activeSlot"> & {
  lyrics: Lyrics;
};
// The dual slots only change at a line boundary or when their document is replaced.
// Word fills read the live time independently of these stable line objects.
const frame = computed<LyricSlots | null>((previous) => {
  const lyrics = matchedLyrics.value;
  const currentClock = clock.value;
  if (!lyrics || !currentClock) return null;
  if (lyrics === previous?.lyrics && previous.activeIndex === activeIndex.value) return previous;
  const { current, top, bottom, activeSlot } = buildDesktopLyricsFrame(
    lyrics,
    { ...currentClock, isPlaying: false, positionSeconds: displayedSeconds.value },
  );
  return { lyrics, activeIndex: activeIndex.value, current, top, bottom, activeSlot };
});
const currentLine = computed(() => frame.value?.current ?? null);
const topLine = computed(() => frame.value?.top ?? null);
const bottomLine = computed(() => frame.value?.bottom ?? null);
const activeSlot = computed(() => frame.value?.activeSlot ?? null);
const activeSecondaryTrack = computed(() => resolveLyricsActiveSecondaryTrack(
  state.value?.secondaryLyricsMode ?? "off",
  state.value?.lyrics ?? null,
));
const topSecondaryText = computed(() => resolveSecondaryLyricText(topLine.value?.line, activeSecondaryTrack.value));
const bottomSecondaryText = computed(() => resolveSecondaryLyricText(bottomLine.value?.line, activeSecondaryTrack.value));
const wordSampler = computed(() => {
  const line = currentLine.value;
  const lyrics = matchedLyrics.value;
  if (lyrics?.timing !== "WORD" || !line?.line.words?.length) return null;
  return createLyricWordProgressSampler(line.line.words, lyrics.lines[line.index + 1]?.time);
});
const emptyProgress: readonly number[] = [];
const wordProgresses = computed(() => wordSampler.value?.(displayedSeconds.value) ?? emptyProgress);
const getWordProgresses = () => wordProgresses.value;

const activeStyle = { "--desktop-lyric-line-emphasis": 1, "--desktop-lyric-word-emphasis": 1 };
const upcomingStyle = { "--desktop-lyric-line-emphasis": 0, "--desktop-lyric-word-emphasis": 0 };
const emptyMessage = computed(() => {
  if (!state.value?.track) return "等待播放";
  return state.value.lyrics?.lines.length ? "等待歌词" : "暂无歌词";
});

function clearProtocolState(): void {
  state.value = null;
  clock.value = null;
  playbackPositionCorrection = null;
  lastRenderedPlaybackSeconds = 0;
  displayedSeconds.value = 0;
  stateRevision = -1;
  latestTimelineSample = null;
  activeTransportEpoch = null;
  optimisticLocked.value = false;
  optimisticFontScale.value = null;
  stateHandshakeComplete = false;
  stopPlaybackUpdates();
  if (bridgeConnected) requestReady();
}

function acceptTransportEpoch(incomingEpoch: string): boolean {
  if (incomingEpoch === activeTransportEpoch) return true;
  if (retiredTransportEpochs.has(incomingEpoch)) return false;

  if (activeTransportEpoch) retiredTransportEpochs.add(activeTransportEpoch);
  activeTransportEpoch = incomingEpoch;
  stateRevision = -1;
  latestTimelineSample = null;
  clock.value = null;
  playbackPositionCorrection = null;
  lastRenderedPlaybackSeconds = 0;
  return true;
}

function applyState(payload: DesktopLyricsStatePayload): void {
  if (disposed) return;
  if (payload.version !== DESKTOP_LYRICS_PROTOCOL_VERSION) {
    clearProtocolState();
    return;
  }
  if (!isSupportedState(payload) || !acceptTransportEpoch(payload.transportEpoch)) return;
  if (payload.revision <= stateRevision) return;
  stateRevision = payload.revision;
  state.value = payload;
  stateHandshakeComplete = true;
  stopReadyRetries();
  const stateClock = localClock(clockFromState(payload));
  if (!clock.value || clock.value.trackId !== stateClock.trackId) {
    latestTimelineSample = stateClock;
    applyTimelineClock(stateClock, true);
  } else if (claimTimelineSample(stateClock)) {
    applyTimelineClock(stateClock);
  }
  optimisticLocked.value = false;
  optimisticFontScale.value = null;
  schedulePlaybackUpdate(true);
}

function applyStyle(payload: DesktopLyricsStylePayload): void {
  if (disposed) return;
  if (payload.version !== DESKTOP_LYRICS_PROTOCOL_VERSION) {
    clearProtocolState();
    return;
  }
  if (!state.value || !isSupportedStyle(payload) || payload.transportEpoch !== activeTransportEpoch) return;
  if (payload.revision <= stateRevision) return;
  stateRevision = payload.revision;
  state.value = {
    ...state.value,
    revision: payload.revision,
    fontScale: payload.fontScale,
    textColor: payload.textColor,
    highlightColor: payload.highlightColor,
  };
  optimisticFontScale.value = null;
}

function applyClock(payload: DesktopLyricsClockPayload): void {
  if (disposed) return;
  if (payload.version !== DESKTOP_LYRICS_PROTOCOL_VERSION) {
    clearProtocolState();
    return;
  }
  if (!validTimelineSample(payload) || payload.transportEpoch !== activeTransportEpoch) return;
  const expectedTrackId = state.value?.track?.id ?? state.value?.lyrics?.trackId ?? null;
  if (payload.trackId !== expectedTrackId) return;
  const nextClock = localClock(payload);
  if (!claimTimelineSample(nextClock)) return;
  applyTimelineClock(nextClock, clock.value?.trackId !== nextClock.trackId);
  schedulePlaybackUpdate(true);
}

function applyTimelineClock(nextClock: LocalDesktopLyricsClock, forceSnap = false): void {
  const timestamp = monotonicNow();
  const previousClock = clock.value;
  const displayedPosition = previousClock
    ? renderedDesktopPlaybackSeconds(previousClock, timestamp)
    : estimatePlaybackSeconds(nextClock, timestamp);
  const targetPosition = estimatePlaybackSeconds(nextClock, timestamp);
  const positionError = targetPosition - displayedPosition;
  const shouldSnap = forceSnap
    || !previousClock
    || previousClock.positionDiscontinuityVersion !== nextClock.positionDiscontinuityVersion
    || !nextClock.isPlaying
    || previousClock.isPlaying !== nextClock.isPlaying
    || Math.abs(positionError) > LYRIC_PLAYBACK_POSITION_SNAP_THRESHOLD_SECONDS;

  if (shouldSnap) {
    playbackPositionCorrection = null;
    lastRenderedPlaybackSeconds = targetPosition;
  } else {
    const correctionOffset = displayedPosition - targetPosition;
    playbackPositionCorrection = Math.abs(correctionOffset) > LYRIC_PLAYBACK_POSITION_CORRECTION_EPSILON_SECONDS
      ? { offsetSeconds: correctionOffset, startedAtMs: timestamp }
      : null;
    lastRenderedPlaybackSeconds = displayedPosition;
  }
  clock.value = nextClock;
}

function renderedDesktopPlaybackSeconds(
  playbackClock: LocalDesktopLyricsClock,
  timestamp: number,
): number {
  const basePosition = estimatePlaybackSeconds(playbackClock, timestamp);
  const activeCorrection = playbackPositionCorrection;
  let candidate = basePosition;
  if (activeCorrection) {
    const sampled = sampleLyricCorrection(
      activeCorrection.offsetSeconds,
      activeCorrection.startedAtMs,
      timestamp,
      LYRIC_PLAYBACK_POSITION_CORRECTION_MS,
    );
    candidate += sampled.remainingOffsetSeconds;
    if (sampled.finished) playbackPositionCorrection = null;
  }
  const rendered = playbackClock.isPlaying
    ? Math.max(lastRenderedPlaybackSeconds, candidate)
    : candidate;
  lastRenderedPlaybackSeconds = Math.max(0, rendered);
  return lastRenderedPlaybackSeconds;
}

function sendAction(action: DesktopLyricsActionPayload): void {
  void Promise.resolve().then(() => bridge.emitAction(action)).catch(() => undefined);
}

function requestReady(): void {
  if (disposed) return;
  sendAction(createDesktopLyricsAction("ready", Date.now()));
  if (!stateHandshakeComplete) scheduleReadyRetry();
}

function scheduleReadyRetry(): void {
  if (readyRetryTimer !== null || disposed || stateHandshakeComplete) return;
  const delay = readyRetryDelay;
  readyRetryDelay = Math.min(readyRetryDelay * 2, READY_RETRY_MAX_DELAY_MS);
  readyRetryTimer = window.setTimeout(() => {
    readyRetryTimer = null;
    if (!stateHandshakeComplete) requestReady();
  }, delay);
}

function stopReadyRetries(): void {
  if (readyRetryTimer !== null) window.clearTimeout(readyRetryTimer);
  readyRetryTimer = null;
  readyRetryDelay = READY_RETRY_INITIAL_DELAY_MS;
}

function requestPrevious(): void {
  sendAction(createDesktopLyricsAction("previous", Date.now()));
}

function requestTogglePlayback(): void {
  sendAction(createDesktopLyricsAction("toggle-playback", Date.now()));
}

function requestNext(): void {
  sendAction(createDesktopLyricsAction("next", Date.now()));
}

function requestFontScale(delta: number): void {
  const nextScale = clamp(fontScale.value + delta, 0.75, 1.5);
  optimisticFontScale.value = nextScale;
  sendAction(createDesktopLyricsFontScaleAction(nextScale, Date.now()));
}

function requestColor(action: "set-text-color" | "set-highlight-color", event: Event): void {
  sendAction(createDesktopLyricsColorAction(action, (event.target as HTMLInputElement).value, Date.now()));
}

function requestLock(): void {
  optimisticLocked.value = true;
  sendAction(createDesktopLyricsLockAction(Date.now()));
}

function requestClose(): void {
  sendAction(createDesktopLyricsAction("close", Date.now()));
}

function schedulePlaybackUpdate(reset = false, frameTimestamp?: number): void {
  if (reset) stopPlaybackUpdates();
  if (animationFrame !== null || wakeTimer !== null || disposed
    || !renderActive.value || document.visibilityState === "hidden" || !clock.value) return;

  const timestamp = Number.isFinite(frameTimestamp) ? frameTimestamp! : monotonicNow();
  const playbackSeconds = renderedDesktopPlaybackSeconds(clock.value, timestamp);
  displayedSeconds.value = playbackSeconds;
  if (!isPlaying.value || !matchedLyrics.value) return;
  const plan = resolveLyricPlaybackRenderPlan(matchedLyrics.value, playbackSeconds, activeIndex.value);
  if (plan.requiresAnimationFrame || playbackPositionCorrection !== null) {
    const generation = playbackScheduleGeneration;
    animationFrame = requestPlaybackFrame((timestamp) => {
      if (generation !== playbackScheduleGeneration) return;
      animationFrame = null;
      if (!canRenderTimeline()) return;
      schedulePlaybackUpdate(false, timestamp);
    });
    return;
  }
  if (plan.nextChangeAtSeconds === null) return;
  const delay = Math.max(MIN_WAKE_DELAY_MS, Math.ceil((plan.nextChangeAtSeconds - playbackSeconds) * 1_000));
  const generation = playbackScheduleGeneration;
  wakeTimer = window.setTimeout(() => {
    if (generation !== playbackScheduleGeneration) return;
    wakeTimer = null;
    if (!canRenderTimeline()) return;
    schedulePlaybackUpdate();
  }, delay);
}

function stopPlaybackUpdates(): void {
  playbackScheduleGeneration += 1;
  if (animationFrame !== null) {
    cancelPlaybackFrame(animationFrame);
    animationFrame = null;
  }
  if (wakeTimer !== null) window.clearTimeout(wakeTimer);
  wakeTimer = null;
}

function canRenderTimeline(): boolean {
  return !disposed
    && renderActive.value
    && isPlaying.value
    && (typeof document === "undefined" || document.visibilityState !== "hidden");
}

function handleVisibilityChange(): void {
  if (document.visibilityState === "hidden") {
    stopPlaybackUpdates();
    return;
  }
  schedulePlaybackUpdate(true);
}

onMounted(() => {
  void connectBridgeListeners();
});

onBeforeUnmount(() => {
  disposed = true;
  stopPlaybackUpdates();
  stopReadyRetries();
  document.removeEventListener("visibilitychange", handleVisibilityChange);
  unlisteners.splice(0).forEach((unlisten) => unlisten());
});

async function connectBridgeListeners(): Promise<void> {
  const registrations = [
    bridge.onState(applyState).then(retainUnlistener),
    bridge.onStyle(applyStyle).then(retainUnlistener),
    bridge.onClock(applyClock).then(retainUnlistener),
  ];
  await Promise.allSettled(registrations);
  if (disposed) return;
  bridgeConnected = true;
  document.addEventListener("visibilitychange", handleVisibilityChange);
  schedulePlaybackUpdate(true);
  requestReady();
}

function retainUnlistener(unlisten: DesktopLyricsUnlisten): void {
  if (disposed) {
    unlisten();
    return;
  }
  unlisteners.push(unlisten);
}

function clamp(value: number, minimum: number, maximum: number): number {
  if (!Number.isFinite(value)) return minimum;
  return Math.max(minimum, Math.min(maximum, value));
}

function localClock(clock: DesktopLyricsClockPayload): LocalDesktopLyricsClock {
  return {
    ...clock,
    anchoredAtMs: monotonicNow(),
    sourceAnchoredAtMs: clock.anchoredAtMs,
  };
}

function claimTimelineSample(next: LocalDesktopLyricsClock): boolean {
  const previous = latestTimelineSample;
  if (previous && next.revision <= previous.revision) return false;
  // Preference changes can carry the same playback sample in a newer envelope.
  latestTimelineSample = next;
  return !previous || !sameDesktopPlaybackSample(previous, next);
}

function sameDesktopPlaybackSample(
  current: LocalDesktopLyricsClock,
  next: LocalDesktopLyricsClock,
): boolean {
  return current.trackId === next.trackId
    && current.isPlaying === next.isPlaying
    && current.positionSeconds === next.positionSeconds
    && current.sourceAnchoredAtMs === next.sourceAnchoredAtMs
    && current.positionDiscontinuityVersion === next.positionDiscontinuityVersion;
}

function validTimelineSample(value: DesktopLyricsClockPayload | DesktopLyricsStatePayload): boolean {
  return Number.isSafeInteger(value.revision) && value.revision > 0
    && Number.isSafeInteger(value.positionDiscontinuityVersion) && value.positionDiscontinuityVersion >= 0
    && Number.isFinite(value.anchoredAtMs) && Number.isFinite(value.positionSeconds);
}

function isSupportedState(
  value: DesktopLyricsStatePayload | null | undefined,
): value is DesktopLyricsStatePayload {
  return value?.version === DESKTOP_LYRICS_PROTOCOL_VERSION
    && typeof value.transportEpoch === "string" && value.transportEpoch.trim().length > 0
    && typeof value.renderActive === "boolean"
    && typeof value.textColor === "string" && typeof value.highlightColor === "string"
    && validTimelineSample(value);
}

function isSupportedStyle(
  value: DesktopLyricsStylePayload | null | undefined,
): value is DesktopLyricsStylePayload {
  return value?.version === DESKTOP_LYRICS_PROTOCOL_VERSION
    && typeof value.transportEpoch === "string" && value.transportEpoch.trim().length > 0
    && Number.isSafeInteger(value.revision) && value.revision > 0
    && typeof value.fontScale === "number" && Number.isFinite(value.fontScale)
    && typeof value.textColor === "string" && typeof value.highlightColor === "string";
}

function requestPlaybackFrame(callback: FrameRequestCallback): number {
  return requestAnimationOrTimeoutFrame(callback);
}

function cancelPlaybackFrame(handle: number): void {
  cancelAnimationOrTimeoutFrame(handle);
}

</script>

<template>
  <main
    class="desktop-lyrics-app"
    :class="{ 'is-locked': locked, 'is-empty': !currentLine }"
    :style="rootStyle"
    :aria-label="locked ? '桌面歌词，已锁定' : '桌面歌词'"
  >
    <section class="desktop-lyrics-surface">
      <div v-if="!locked" class="desktop-lyrics-drag-region" data-tauri-drag-region aria-hidden="true"></div>
      <nav v-if="!locked" class="desktop-lyrics-toolbar" aria-label="桌面歌词控制">
        <button type="button" title="上一首" aria-label="上一首" @click="requestPrevious">
          <SkipBack :size="17" fill="currentColor" aria-hidden="true" />
        </button>
        <button
          type="button"
          :title="isPlaying ? '暂停' : '播放'"
          :aria-label="isPlaying ? '暂停' : '播放'"
          @click="requestTogglePlayback"
        >
          <Pause v-if="isPlaying" :size="18" fill="currentColor" aria-hidden="true" />
          <Play v-else :size="18" fill="currentColor" aria-hidden="true" />
        </button>
        <button type="button" title="下一首" aria-label="下一首" @click="requestNext">
          <SkipForward :size="17" fill="currentColor" aria-hidden="true" />
        </button>
        <span class="desktop-lyrics-toolbar-divider" aria-hidden="true"></span>
        <button type="button" title="减小字号" aria-label="减小桌面歌词字号" @click="requestFontScale(-0.05)">
          <Minus :size="17" aria-hidden="true" />
        </button>
        <button type="button" title="增大字号" aria-label="增大桌面歌词字号" @click="requestFontScale(0.05)">
          <Plus :size="17" aria-hidden="true" />
        </button>
        <input class="desktop-lyrics-color-input" type="color" :value="state?.textColor || DEFAULT_DESKTOP_LYRICS_TEXT_COLOR" title="普通文字颜色" aria-label="普通文字颜色" @input="requestColor('set-text-color', $event)" />
        <input class="desktop-lyrics-color-input is-highlight" type="color" :value="state?.highlightColor || DEFAULT_DESKTOP_LYRICS_HIGHLIGHT_COLOR" title="高亮文字颜色" aria-label="高亮文字颜色" @input="requestColor('set-highlight-color', $event)" />
        <span class="desktop-lyrics-toolbar-divider" aria-hidden="true"></span>
        <button type="button" title="锁定并启用鼠标穿透" aria-label="锁定桌面歌词" @click="requestLock">
          <Lock :size="16" aria-hidden="true" />
        </button>
        <button type="button" title="隐藏桌面歌词" aria-label="隐藏桌面歌词" @click="requestClose">
          <X :size="18" aria-hidden="true" />
        </button>
      </nav>

      <div
        v-if="currentLine"
        class="desktop-lyrics-copy"
        data-tauri-drag-region
        aria-live="off"
      >

        <div
          v-if="topLine"
          class="desktop-lyric-line desktop-lyric-slot-top"
          :class="{
            'desktop-lyric-line-current is-active': activeSlot === 'top' || (activeSlot === null && topLine.index === 0),
            'desktop-lyric-line-next is-upcoming': activeSlot === 'bottom',
            'has-started': topLine.started,
          }"
          :style="activeSlot === 'bottom' ? upcomingStyle : activeStyle"
          data-tauri-drag-region
        >
          <p class="desktop-lyric-primary" data-tauri-drag-region>
            <WordByWordLyricText
              v-if="state?.lyrics?.timing === 'WORD' && (activeSlot === 'top' || activeSlot === null) && wordSampler"
              :text="topLine.line.text"
              :words="topLine.line.words ?? []"
              :get-progresses="getWordProgresses"
              container-class="desktop-lyric-words"
              highlight-color="color-mix(in srgb, var(--desktop-lyric-highlight) calc(var(--desktop-lyric-word-emphasis, 0) * 100%), var(--desktop-lyric-idle))"
            >
              <span
                v-for="(word, wordIndex) in topLine.line.words"
                :key="`${word.time}-${wordIndex}`"
                v-memo="[word]"
                class="desktop-lyric-word"
                dir="auto"
                data-tauri-drag-region
              >{{ word.text }}</span>
            </WordByWordLyricText>
            <span v-else data-tauri-drag-region>{{ topLine.line.text }}</span>
          </p>
          <p
            v-if="topSecondaryText"
            class="desktop-lyric-translation"
            data-tauri-drag-region
          >{{ topSecondaryText }}</p>
        </div>
        <div v-else class="desktop-lyric-line desktop-lyric-slot-top desktop-lyric-placeholder" aria-hidden="true">&nbsp;</div>

        <div
          v-if="bottomLine"
          class="desktop-lyric-line desktop-lyric-slot-bottom"
          :class="{
            'desktop-lyric-line-current is-active': activeSlot === 'bottom',
            'desktop-lyric-line-next is-upcoming': activeSlot !== 'bottom',
            'has-started': bottomLine.started,
          }"
          :style="activeSlot === 'bottom' ? activeStyle : upcomingStyle"
          data-tauri-drag-region
        >
          <p class="desktop-lyric-primary" data-tauri-drag-region>
            <WordByWordLyricText
              v-if="state?.lyrics?.timing === 'WORD' && activeSlot === 'bottom' && wordSampler"
              :text="bottomLine.line.text"
              :words="bottomLine.line.words ?? []"
              :get-progresses="getWordProgresses"
              container-class="desktop-lyric-words"
              highlight-color="color-mix(in srgb, var(--desktop-lyric-highlight) calc(var(--desktop-lyric-word-emphasis, 0) * 100%), var(--desktop-lyric-idle))"
            >
              <span
                v-for="(word, wordIndex) in bottomLine.line.words"
                :key="`${word.time}-${wordIndex}`"
                v-memo="[word]"
                class="desktop-lyric-word"
                dir="auto"
                data-tauri-drag-region
              >{{ word.text }}</span>
            </WordByWordLyricText>
            <span v-else data-tauri-drag-region>{{ bottomLine.line.text }}</span>
          </p>
          <p
            v-if="bottomSecondaryText"
            class="desktop-lyric-translation"
            data-tauri-drag-region
          >{{ bottomSecondaryText }}</p>
        </div>
        <div v-else class="desktop-lyric-line desktop-lyric-slot-bottom desktop-lyric-placeholder" aria-hidden="true">&nbsp;</div>
      </div>

      <div v-else class="desktop-lyrics-empty" data-tauri-drag-region role="status">
        <strong data-tauri-drag-region>{{ emptyMessage }}</strong>
        <span v-if="state?.track" data-tauri-drag-region>{{ state.track.title }} · {{ state.track.artist }}</span>
      </div>
    </section>
  </main>
</template>

<style src="../styles/desktop-lyrics.css"></style>
