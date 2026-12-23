import { computed, onScopeDispose, reactive, ref, shallowReactive, shallowRef, toRef } from "vue";
import { defineStore } from "pinia";
import type { ReadonlyTrack, Track } from "../../domain/music";
import type { PlaybackSource } from "../../domain/playbackState";
import { derivePlayMode, type PlayMode } from "../../application/playbackMode";
import type { PlaybackTerminalEvent } from "../../application/ports/PlaybackSession";
import { useApplicationServices } from "../services";

/**
 * Vue projection of the application playback session. The session publishes
 * immutable snapshots. The queue projection reuses rows by source identity and
 * tracks optimistic favorites in presentation. Scalar fields stay shallow so
 * progress ticks do not rerender queue and track consumers.
 */
export const usePlayerStore = defineStore("player", () => {
  const session = useApplicationServices().playbackSession;
  let previous = session.state();
  const playbackState = shallowReactive({ ...previous });
  const fields = Object.keys(previous) as Array<keyof typeof previous>;
  const favoriteOverrides = new Map<string, boolean>();
  let projectedBySource = new WeakMap<ReadonlyTrack, Track>();
  const queue = shallowRef<readonly Track[]>(Object.freeze(previous.queue.map(projectTrack)));
  const queueOpen = ref(false);
  const lyricsOpen = ref(false);
  const queueVersion = toRef(playbackState, "queueVersion");
  const source = toRef(playbackState, "source");
  const playbackIntentVersion = toRef(playbackState, "playbackIntentVersion");
  const positionDiscontinuityVersion = toRef(playbackState, "positionDiscontinuityVersion");
  const currentIndex = toRef(playbackState, "currentIndex");
  const isPlaying = toRef(playbackState, "isPlaying");
  const loading = toRef(playbackState, "loading");
  const progress = toRef(playbackState, "progress");
  const currentTime = toRef(playbackState, "currentTime");
  const duration = toRef(playbackState, "duration");
  const shuffled = toRef(playbackState, "shuffled");
  const repeatMode = toRef(playbackState, "repeatMode");
  const currentTrack = computed(() => currentIndex.value >= 0 ? queue.value[currentIndex.value] : undefined);
  const activeAlbumId = computed(() => (
    currentTrack.value && source.value?.kind === "album" ? source.value.id : undefined
  ));
  const activePlaylistId = computed(() => (
    currentTrack.value && source.value?.kind === "playlist" ? source.value.id : undefined
  ));
  const playMode = computed<PlayMode>(() => derivePlayMode(repeatMode.value, shuffled.value));
  const volume = computed({
    get: () => playbackState.volume,
    set: (value: number) => session.setVolume(value),
  });
  const crossfadeSeconds = computed({
    get: () => playbackState.crossfadeSeconds,
    set: (value: number) => session.setCrossfadeSeconds(value),
  });
  const notificationsEnabled = computed({
    get: () => playbackState.notificationsEnabled,
    set: (value: boolean) => session.setNotificationsEnabled(value),
  });
  const error = toRef(playbackState, "error");

  const unsubscribe = session.subscribe((state) => {
    const queueSource = previous.queue;
    if (state.queue !== queueSource) {
      // The session only appends when a queue grows without changing its revision.
      const appended = state.queueVersion === previous.queueVersion && state.queue.length > queueSource.length;
      const projected = appended
        ? queue.value.concat(state.queue.slice(queueSource.length).map(projectTrack))
        : state.queue.map(projectTrack);
      queue.value = Object.freeze(projected);
    }
    for (const key of fields) {
      if (!Object.is(previous[key], state[key])) updateField(key, state[key]);
    }
    previous = state;
  });

  function updateField<K extends keyof typeof playbackState>(key: K, value: typeof playbackState[K]): void {
    playbackState[key] = value;
  }

  function setFavorite(trackId: string, favorite: boolean): void {
    favoriteOverrides.set(trackId, favorite);
    for (const track of queue.value) {
      if (track.id === trackId) track.liked = favorite;
    }
  }

  function projectTrack(source: ReadonlyTrack): Track {
    const cached = projectedBySource.get(source);
    if (cached) return cached;
    const track = reactive({
      ...source,
      artistIds: [...source.artistIds],
      liked: favoriteOverrides.get(source.id) ?? source.liked,
    });
    projectedBySource.set(source, track);
    return track;
  }

  function clearFavoriteOverrides(): void {
    favoriteOverrides.clear();
    projectedBySource = new WeakMap();
  }

  function toggleQueue(): void {
    queueOpen.value = !queueOpen.value;
    if (queueOpen.value) lyricsOpen.value = false;
  }

  function toggleLyrics(): void {
    lyricsOpen.value = !lyricsOpen.value;
    if (lyricsOpen.value) queueOpen.value = false;
  }

  function closeOverlays(): void {
    queueOpen.value = false;
    lyricsOpen.value = false;
  }

  function reset(): void {
    clearFavoriteOverrides();
    session.reset();
    closeOverlays();
  }

  function restoreState(ownerKey: string): boolean {
    clearFavoriteOverrides();
    return session.restoreState(ownerKey);
  }

  function setPlayMode(mode: PlayMode): void {
    session.setPlayMode(mode);
  }

  function cyclePlayMode(): void {
    session.cyclePlayMode();
  }

  onScopeDispose(() => {
    unsubscribe();
  });

  return {
    queue,
    queueVersion,
    source,
    activeAlbumId,
    activePlaylistId,
    playbackIntentVersion,
    positionDiscontinuityVersion,
    currentIndex,
    currentTrack,
    isPlaying,
    loading,
    progress,
    currentTime,
    duration,
    volume,
    queueOpen,
    lyricsOpen,
    shuffled,
    repeatMode,
    playMode,
    crossfadeSeconds,
    notificationsEnabled,
    error,
    setFavorite,
    seed: (tracks: Track[]) => session.seed(tracks),
    restoreState,
    clearPersistedState: () => session.clearPersistedState(),
    flushPlayerPreferences: () => session.flushPlayerPreferences(),
    play: (track: Track, tracks?: Track[]) => session.play(track, tracks),
    playAt: (index: number) => session.playAt(index),
    playFromIndex: (tracks: Track[], index: number, terminalEvent?: PlaybackTerminalEvent | null, nextSource?: PlaybackSource | null) => session.playFromIndex(tracks, index, terminalEvent, nextSource),
    startQueue: (tracks: Track[], index: number, terminalEvent?: PlaybackTerminalEvent | null, nextSource?: PlaybackSource | null) => session.startQueue(tracks, index, terminalEvent, nextSource),
    appendToQueue: (revision: number, tracks: Track[]) => session.appendToQueue(revision, tracks),
    setQueueExtending: (revision: number, extending: boolean) => session.setQueueExtending(revision, extending),
    toggle: () => session.toggle(),
    next: () => session.next(),
    previous: () => session.previous(),
    seek: (percent: number) => session.seek(percent),
    seekTo: (seconds: number) => session.seekTo(seconds),
    removeFromQueue: (trackId: string) => session.removeFromQueue(trackId),
    removeFromQueueAt: (index: number) => session.removeFromQueueAt(index),
    keepCurrentTrack: () => session.keepCurrentTrack(),
    clearQueue: () => session.clearQueue(),
    stopPlayback: (terminalEvent?: PlaybackTerminalEvent | null) => session.stopPlayback(terminalEvent),
    reset,
    toggleQueue,
    toggleLyrics,
    closeOverlays,
    setPlayMode,
    cyclePlayMode,
  };
});
