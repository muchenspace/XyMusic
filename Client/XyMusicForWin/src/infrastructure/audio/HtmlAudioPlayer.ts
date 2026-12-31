import type { CancellationSignal } from "../../application/ports/Cancellation";
import type {
  AudioPlayer,
  AudioSnapshot,
  AudioSourceMetadata,
} from "../../application/ports/AudioPlayer";

interface PendingLoad {
  id: number;
  reject: (reason: unknown) => void;
  cleanup: () => void;
}

interface TransitionGains {
  previousAudio: HTMLAudioElement;
  nextAudio: HTMLAudioElement;
  previous: number;
  next: number;
}

export class HtmlAudioPlayer implements AudioPlayer {
  private audio = new Audio();
  private preloadAudio = new Audio();
  private loadSequence = 0;
  private transitionSequence = 0;
  private pendingLoad: PendingLoad | null = null;
  private preloadController: AbortController | null = null;
  private transitionController: AbortController | null = null;
  private transitionGains: TransitionGains | null = null;
  private updateTimer: number | null = null;
  private lastProgressUpdateAt = 0;
  private listened = 0;
  private playingSince: number | null = null;

  listeningTimeMs(): number {
    return this.listened + (this.playingSince === null ? 0 : performance.now() - this.playingSince);
  }

  private readonly resumeListening = () => {
    if (!this.audio.paused && !this.audio.seeking) this.playingSince ??= performance.now();
  };

  private readonly resumeAfterSeek = () => {
    // A seek within buffered audio can finish without a new "playing" event.
    if (this.audio.readyState >= HAVE_FUTURE_DATA && !this.audio.ended && !this.audio.error) {
      this.resumeListening();
    }
  };

  private readonly suspendListening = () => {
    this.listened = this.listeningTimeMs();
    this.playingSince = null;
  };

  private lastEmittedSnapshot: AudioSnapshot | null = null;
  private preparedUrl = "";
  private configuredVolume = 1;
  private readonly updateListeners = new Set<(snapshot: AudioSnapshot) => void>();
  private readonly endedListeners = new Set<() => void>();
  private readonly errorListeners = new Set<(message: string) => void>();
  private readonly bufferingListeners = new Set<() => void>();
  private readonly knownDurations = new WeakMap<HTMLAudioElement, number>();

  private readonly emitSnapshot = (): boolean => {
    const snapshot = this.snapshot();
    if (this.lastEmittedSnapshot
      && this.lastEmittedSnapshot.currentTime === snapshot.currentTime
      && this.lastEmittedSnapshot.duration === snapshot.duration
      && this.lastEmittedSnapshot.paused === snapshot.paused) return false;
    this.lastEmittedSnapshot = snapshot;
    for (const listener of this.updateListeners) listener(snapshot);
    return true;
  };

  private readonly emitProgressUpdate = () => {
    if (!this.updateListeners.size || this.audio.paused) return;
    const now = performance.now();
    if (now - this.lastProgressUpdateAt < progressInterval()) return;
    this.lastProgressUpdateAt = now;
    this.emitSnapshot();
  };

  private readonly emitImmediateUpdate = () => {
    if (this.emitSnapshot()) this.lastProgressUpdateAt = performance.now();
  };

  private readonly handlePlay = () => {
    this.emitImmediateUpdate();
    this.startUpdateLoop();
  };

  private readonly handlePause = () => {
    this.emitImmediateUpdate();
    this.stopUpdateLoop();
  };

  private readonly handleDurationChange = () => {
    this.emitImmediateUpdate();
  };

  private readonly emitEnded = () => {
    this.stopUpdateLoop();
    this.emitImmediateUpdate();
    for (const listener of this.endedListeners) listener();
  };

  private readonly emitError = () => {
    if (this.pendingLoad || !this.audio.hasAttribute("src")) return;
    this.stopUpdateLoop();
    const message = this.audio.error?.message || "音频播放失败";
    for (const listener of this.errorListeners) listener(message);
  };

  private readonly emitBuffering = () => {
    if (this.audio.paused || this.audio.currentTime < MIN_REBUFFER_POSITION_SECONDS || this.audio.readyState >= HAVE_FUTURE_DATA) return;
    for (const listener of this.bufferingListeners) listener();
  };

  constructor() {
    this.bindActiveAudio(this.audio);
  }

  async load(url: string, signal?: CancellationSignal, metadata?: AudioSourceMetadata): Promise<void> {
    if (!url.trim()) throw new Error("音频地址为空");
    if (signal?.aborted) throw signal.reason ?? abortError();

    this.clearPreloaded();
    this.cancelPendingLoad();
    const id = ++this.loadSequence;
    this.suspendListening();
    this.audio.pause();
    this.stopUpdateLoop();
    this.audio.volume = this.configuredVolume;

    await new Promise<void>((resolve, reject) => {
      let timeout: number | undefined;
      const cleanup = () => {
        this.audio.removeEventListener("loadedmetadata", ready);
        this.audio.removeEventListener("canplay", ready);
        this.audio.removeEventListener("error", failed);
        signal?.removeEventListener("abort", aborted);
        if (timeout !== undefined) window.clearTimeout(timeout);
      };
      const settle = (action: () => void) => {
        if (this.pendingLoad?.id !== id) return;
        this.pendingLoad = null;
        cleanup();
        action();
      };
      const ready = () => {
        if (id !== this.loadSequence || this.audio.readyState < HAVE_METADATA) return;
        settle(resolve);
      };
      const failed = () => {
        if (id !== this.loadSequence) return;
        settle(() => reject(new Error(this.audio.error?.message || "音频加载失败")));
      };
      const aborted = () => {
        if (id !== this.loadSequence) return;
        settle(() => reject(signal?.reason ?? abortError()));
        this.audio.pause();
        this.clearSource();
      };

      this.pendingLoad = { id, reject, cleanup };
      this.audio.addEventListener("loadedmetadata", ready);
      this.audio.addEventListener("canplay", ready);
      this.audio.addEventListener("error", failed);
      signal?.addEventListener("abort", aborted, { once: true });
      timeout = window.setTimeout(() => {
        if (id !== this.loadSequence) return;
        settle(() => reject(new Error("音频加载超时，请重试")));
        this.audio.pause();
        this.clearSource();
      }, AUDIO_LOAD_TIMEOUT_MS);

      try {
        this.setSource(this.audio, url, metadata);
        if (this.audio.readyState >= HAVE_METADATA) ready();
      } catch (error) {
        settle(() => reject(error));
        this.clearSource();
      }
    });
  }

  async play(): Promise<void> {
    await this.audio.play();
    this.startUpdateLoop();
  }

  async preload(url: string, signal?: CancellationSignal, metadata?: AudioSourceMetadata): Promise<void> {
    if (!url.trim()) return;
    if (signal?.aborted) throw signal.reason ?? abortError();
    this.clearPreloaded();
    const audio = this.preloadAudio;
    const controller = new AbortController();
    const forwardAbort = () => controller.abort(signal?.reason ?? abortError());
    signal?.addEventListener("abort", forwardAbort, { once: true });
    this.preloadController = controller;
    try {
      await waitUntilPlayable(audio, controller.signal, () => this.setSource(audio, url, metadata));
      if (this.preloadController !== controller || controller.signal.aborted) throw controller.signal.reason ?? abortError();
      this.preparedUrl = url;
    } catch (cause) {
      if (this.preloadController === controller) this.clearSource(audio);
      throw cause;
    } finally {
      signal?.removeEventListener("abort", forwardAbort);
      if (this.preloadController === controller) this.preloadController = null;
    }
  }

  async activatePreloaded(fadeSeconds: number, onActivated?: () => void): Promise<boolean> {
    const url = this.preparedUrl;
    if (!url) return false;
    this.releaseTransitionAudio();
    const transition = ++this.transitionSequence;
    const controller = new AbortController();
    this.transitionController = controller;
    this.preparedUrl = "";
    const previousAudio = this.audio;
    const nextAudio = this.preloadAudio;
    const fadeMs = previousAudio.paused ? 0 : Math.max(0, Math.min(5, fadeSeconds)) * 1_000;
    const gains: TransitionGains | null = fadeMs
      ? { previousAudio, nextAudio, previous: 1, next: 0 }
      : null;
    if (gains) {
      this.transitionGains = gains;
      this.applyTransitionVolumes(gains);
    } else nextAudio.volume = this.configuredVolume;
    try {
      await nextAudio.play();
    } catch {
      if (this.transitionController !== controller) return false;
      nextAudio.pause();
      this.clearSource(nextAudio);
      nextAudio.volume = this.configuredVolume;
      if (this.transitionGains === gains) this.transitionGains = null;
      if (this.transitionController === controller) this.transitionController = null;
      return false;
    }
    // The same element may already belong to a newer preload.
    if (this.transitionController !== controller) return false;
    if (!nextAudio.hasAttribute("src")) {
      this.releaseTransitionAudio();
      return false;
    }

    this.stopUpdateLoop();
    this.unbindActiveAudio(previousAudio);
    this.audio = nextAudio;
    this.preloadAudio = previousAudio;
    this.bindActiveAudio(this.audio);
    this.resumeListening();
    onActivated?.();
    this.emitImmediateUpdate();
    this.startUpdateLoop();

    if (gains) {
      this.applyTransitionVolumes(gains);
      await crossfadeVolume(fadeMs, controller.signal, (progress) => {
        if (this.transitionGains !== gains) return;
        gains.previous = 1 - progress;
        gains.next = progress;
        this.applyTransitionVolumes(gains);
      });
    }
    if (!controller.signal.aborted && this.transitionSequence === transition) {
      previousAudio.pause();
      this.clearSource(previousAudio);
      previousAudio.volume = this.configuredVolume;
      this.audio.volume = this.configuredVolume;
    }
    if (this.transitionGains?.previousAudio === previousAudio) this.transitionGains = null;
    if (this.transitionController === controller) this.transitionController = null;
    return true;
  }

  clearPreloaded(): void {
    this.preloadController?.abort(abortError());
    this.preloadController = null;
    this.cancelTransition();
    this.preparedUrl = "";
    this.preloadAudio.pause();
    this.clearSource(this.preloadAudio);
    this.preloadAudio.volume = this.configuredVolume;
    this.audio.volume = this.configuredVolume;
  }

  pause(): void {
    this.suspendListening();
    this.releaseTransitionAudio();
    this.audio.pause();
    this.stopUpdateLoop();
  }

  stop(): void {
    this.suspendListening();
    this.cancelTransition();
    this.loadSequence += 1;
    this.cancelPendingLoad();
    this.preloadController?.abort(abortError());
    this.preloadController = null;
    this.audio.pause();
    this.stopUpdateLoop();
    this.clearSource();
    this.clearPreloaded();
  }

  seek(seconds: number): void {
    if (!Number.isFinite(seconds)) return;
    this.releaseTransitionAudio();
    this.audio.currentTime = Math.max(0, seconds);
    if (this.audio.seeking) this.suspendListening();
    this.emitImmediateUpdate();
  }

  setVolume(volume: number): void {
    if (!Number.isFinite(volume)) return;
    this.configuredVolume = Math.max(0, Math.min(1, volume));
    if (this.transitionGains) this.applyTransitionVolumes(this.transitionGains);
    else {
      this.audio.volume = this.configuredVolume;
      this.preloadAudio.volume = this.configuredVolume;
    }
  }

  snapshot(): AudioSnapshot {
    const nativeDuration = finiteValue(this.audio.duration);
    const knownDuration = finiteValue(this.knownDurations.get(this.audio) ?? 0);
    return {
      currentTime: finiteValue(this.audio.currentTime),
      duration: knownDuration || nativeDuration,
      paused: this.audio.paused,
    };
  }

  onUpdate(listener: (snapshot: AudioSnapshot) => void): () => void {
    this.updateListeners.add(listener);
    if (!this.audio.paused) this.startUpdateLoop();
    return () => {
      this.updateListeners.delete(listener);
      if (!this.updateListeners.size) this.stopUpdateLoop();
    };
  }

  onEnded(listener: () => void): () => void {
    this.endedListeners.add(listener);
    return () => this.endedListeners.delete(listener);
  }

  onError(listener: (message: string) => void): () => void {
    this.errorListeners.add(listener);
    return () => this.errorListeners.delete(listener);
  }

  onBuffering(listener: () => void): () => void {
    this.bufferingListeners.add(listener);
    return () => this.bufferingListeners.delete(listener);
  }

  private cancelPendingLoad(): void {
    const pending = this.pendingLoad;
    if (!pending) return;
    this.pendingLoad = null;
    pending.cleanup();
    pending.reject(abortError());
  }

  private setSource(
    audio: HTMLAudioElement,
    url: string,
    metadata?: AudioSourceMetadata,
  ): void {
    const duration = finiteValue(metadata?.duration ?? 0);
    if (duration > 0) this.knownDurations.set(audio, duration);
    else this.knownDurations.delete(audio);
    audio.preload = "auto";
    audio.src = url;
    audio.load();
  }

  private clearSource(audio: HTMLAudioElement = this.audio): void {
    this.knownDurations.delete(audio);
    if (!audio.hasAttribute("src")) return;
    // load() resets the position. Seeking first can start a redundant range request.
    audio.removeAttribute("src");
    try {
      audio.load();
    } catch {
      // The source is already detached; a browser-specific load error is harmless here.
    }
  }

  private bindActiveAudio(audio: HTMLAudioElement): void {
    audio.addEventListener("playing", this.resumeListening);
    audio.addEventListener("seeked", this.resumeAfterSeek);
    for (const event of ["pause", "waiting", "seeking", "ended", "error", "emptied"]) {
      audio.addEventListener(event, this.suspendListening);
    }
    audio.addEventListener("timeupdate", this.emitProgressUpdate);
    audio.addEventListener("durationchange", this.handleDurationChange);
    audio.addEventListener("play", this.handlePlay);
    audio.addEventListener("pause", this.handlePause);
    audio.addEventListener("ended", this.emitEnded);
    audio.addEventListener("error", this.emitError);
    audio.addEventListener("waiting", this.emitBuffering);
  }

  private unbindActiveAudio(audio: HTMLAudioElement): void {
    this.suspendListening();
    audio.removeEventListener("playing", this.resumeListening);
    audio.removeEventListener("seeked", this.resumeAfterSeek);
    for (const event of ["pause", "waiting", "seeking", "ended", "error", "emptied"]) {
      audio.removeEventListener(event, this.suspendListening);
    }
    audio.removeEventListener("timeupdate", this.emitProgressUpdate);
    audio.removeEventListener("durationchange", this.handleDurationChange);
    audio.removeEventListener("play", this.handlePlay);
    audio.removeEventListener("pause", this.handlePause);
    audio.removeEventListener("ended", this.emitEnded);
    audio.removeEventListener("error", this.emitError);
    audio.removeEventListener("waiting", this.emitBuffering);
  }

  private startUpdateLoop(): void {
    if (this.updateTimer !== null || this.audio.paused || !this.updateListeners.size) return;
    document.addEventListener("visibilitychange", this.handleVisibilityChange);
    this.lastProgressUpdateAt = performance.now();
    const tick = () => {
      this.updateTimer = null;
      this.emitProgressUpdate();
      if (this.audio.paused || !this.updateListeners.size) {
        this.stopUpdateLoop();
        return;
      }
      if (this.updateTimer !== null) return;
      const remaining = Math.max(1, Math.ceil(progressInterval() - (performance.now() - this.lastProgressUpdateAt)));
      this.updateTimer = window.setTimeout(tick, remaining);
    };
    this.updateTimer = window.setTimeout(tick, Math.ceil(progressInterval()));
  }

  private readonly handleVisibilityChange = () => {
    this.stopUpdateLoop();
    this.emitImmediateUpdate();
    this.startUpdateLoop();
  };

  private stopUpdateLoop(): void {
    document.removeEventListener("visibilitychange", this.handleVisibilityChange);
    if (this.updateTimer !== null) window.clearTimeout(this.updateTimer);
    this.updateTimer = null;
  }

  private cancelTransition(): void {
    this.transitionSequence += 1;
    this.transitionController?.abort(abortError());
    this.transitionController = null;
    this.transitionGains = null;
  }

  private releaseTransitionAudio(): void {
    if (!this.transitionController) return;
    this.cancelTransition();
    this.preloadAudio.pause();
    this.clearSource(this.preloadAudio);
    this.preloadAudio.volume = this.configuredVolume;
    this.audio.volume = this.configuredVolume;
  }

  private applyTransitionVolumes(gains: TransitionGains): void {
    gains.previousAudio.volume = normalizedAudioVolume(this.configuredVolume * gains.previous);
    gains.nextAudio.volume = normalizedAudioVolume(this.configuredVolume * gains.next);
  }
}

function finiteValue(value: number): number {
  return Number.isFinite(value) && value > 0 ? value : 0;
}

function abortError(): DOMException {
  return new DOMException("音频加载已取消", "AbortError");
}

const HAVE_FUTURE_DATA = 3;
const HAVE_METADATA = 1;
const AUDIO_LOAD_TIMEOUT_MS = 30_000;
const MIN_REBUFFER_POSITION_SECONDS = 3;

function progressInterval(): number {
  return document.hidden ? 250 : 1_000 / 15;
}

async function waitUntilPlayable(
  audio: HTMLAudioElement,
  signal: CancellationSignal | undefined,
  startSource: () => void,
): Promise<void> {
  if (signal?.aborted) throw signal.reason ?? abortError();
  await new Promise<void>((resolve, reject) => {
    let settled = false;
    const cleanup = () => {
      audio.removeEventListener("loadedmetadata", ready);
      audio.removeEventListener("canplay", ready);
      audio.removeEventListener("error", failed);
      signal?.removeEventListener("abort", aborted);
      window.clearTimeout(timer);
    };
    const settle = (action: () => void) => {
      if (settled) return;
      settled = true;
      cleanup();
      action();
    };
    // The owner detaches the source only while this preload is still current.
    const fail = (cause: unknown) => settle(() => reject(cause));
    const ready = () => settle(resolve);
    const failed = () => fail(new Error(audio.error?.message || "下一首预加载失败"));
    const aborted = () => fail(signal?.reason ?? abortError());
    const timer = window.setTimeout(() => fail(new Error("下一首预加载超时，请重试")), AUDIO_LOAD_TIMEOUT_MS);
    audio.addEventListener("loadedmetadata", ready, { once: true });
    audio.addEventListener("canplay", ready, { once: true });
    audio.addEventListener("error", failed, { once: true });
    signal?.addEventListener("abort", aborted, { once: true });
    try {
      audio.preload = "auto";
      startSource();
      if (audio.readyState >= HAVE_METADATA) ready();
    } catch (cause) {
      fail(cause);
    }
  });
}

async function crossfadeVolume(
  durationMs: number,
  signal: CancellationSignal,
  update: (progress: number) => void,
): Promise<boolean> {
  if (signal.aborted) return false;
  const startedAt = performance.now();
  return await new Promise<boolean>((resolve) => {
    // Audio continues when a hidden WebView stops issuing animation frames.
    // Sample elapsed time so a delayed timer never extends the gain ramp.
    let timer: number | undefined;
    let settled = false;
    const finish = (completed: boolean) => {
      if (settled) return;
      settled = true;
      window.clearTimeout(timer);
      signal.removeEventListener("abort", aborted);
      resolve(completed);
    };
    const aborted = () => finish(false);
    const step = () => {
      if (signal.aborted) { finish(false); return; }
      const elapsed = performance.now() - startedAt;
      const progress = Math.max(0, Math.min(1, elapsed / durationMs));
      update(progress);
      if (progress >= 1) finish(true);
      else timer = window.setTimeout(step, Math.min(16, Math.ceil(durationMs - elapsed)));
    };
    signal.addEventListener("abort", aborted, { once: true });
    step();
  });
}

export function normalizedAudioVolume(value: number): number {
  if (!Number.isFinite(value)) return 0;
  return Math.max(0, Math.min(1, value));
}
