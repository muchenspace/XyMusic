import { afterEach, describe, expect, it, vi } from "vitest";
import { HtmlAudioPlayer, normalizedAudioVolume } from "../src/infrastructure/audio/HtmlAudioPlayer";


describe("HTML audio volume normalization", () => {
  it.each([
    [-0.000288, 0],
    [0, 0],
    [0.72, 0.72],
    [1, 1],
    [1.000001, 1],
    [Number.NaN, 0],
    [Number.POSITIVE_INFINITY, 0],
  ])("normalizes %s to %s", (input, expected) => {
    expect(normalizedAudioVolume(input)).toBe(expected);
  });
});

describe("HTML audio preloading", () => {
  it("excludes pauses, seeks and stalls from listening time", async () => {
    vi.useFakeTimers({ toFake: ["performance", "setTimeout", "clearTimeout"] });
    const audio = stubAudio();
    const player = new HtmlAudioPlayer();
    await player.play();
    audio[0]!.dispatchEvent(new Event("playing"));
    vi.advanceTimersByTime(2300);
    audio[0]!.dispatchEvent(new Event("waiting"));
    vi.advanceTimersByTime(8000);
    audio[0]!.currentTime = 120;
    audio[0]!.dispatchEvent(new Event("playing"));
    vi.advanceTimersByTime(500);
    audio[0]!.dispatchEvent(new Event("seeking"));
    vi.advanceTimersByTime(700);
    audio[0]!.dispatchEvent(new Event("playing"));
    vi.advanceTimersByTime(200);
    player.pause();
    vi.advanceTimersByTime(5000);
    expect(player.listeningTimeMs()).toBe(3000);
  });

  it("resumes a buffered seek even without another playing event, and never counts waiting or paused time", async () => {
    vi.useFakeTimers({ toFake: ["performance", "setTimeout", "clearTimeout"] });
    const elements = stubAudio();
    const player = new HtmlAudioPlayer();
    const audio = elements[0]!;
    audio.readyState = 4;
    await player.play();
    audio.dispatchEvent(new Event("playing"));
    vi.advanceTimersByTime(350);
    audio.seeking = true;
    player.seek(80);
    audio.dispatchEvent(new Event("seeking"));
    vi.advanceTimersByTime(230);
    audio.seeking = false;
    audio.dispatchEvent(new Event("seeked"));
    vi.advanceTimersByTime(12000);
    expect(player.listeningTimeMs()).toBe(12350);
    audio.dispatchEvent(new Event("seeking"));
    audio.readyState = 2;
    audio.dispatchEvent(new Event("seeked"));
    vi.advanceTimersByTime(5000);
    expect(player.listeningTimeMs()).toBe(12350);
    audio.readyState = 4;
    audio.dispatchEvent(new Event("playing"));
    vi.advanceTimersByTime(650);
    player.pause();
    audio.dispatchEvent(new Event("seeked"));
    vi.advanceTimersByTime(2000);
    expect(player.listeningTimeMs()).toBe(13000);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  it("completes a background fade without any animation frames and releases the previous source", async () => {
    vi.useFakeTimers({ toFake: ["performance", "setTimeout", "clearTimeout"] });
    vi.spyOn(document, "hidden", "get").mockReturnValue(true);
    vi.stubGlobal("requestAnimationFrame", vi.fn());
    const elements = stubAudio();
    const player = new HtmlAudioPlayer();
    const previous = elements[0]!;
    const next = elements[1]!;
    previous.readyState = next.readyState = 3;
    await player.load("first");
    await player.play();
    await player.preload("second");
    const transition = player.activatePreloaded(0.1);
    await vi.advanceTimersByTimeAsync(50);
    expect(previous.volume).toBeCloseTo(0.52);
    expect(next.volume).toBeCloseTo(0.48);
    await vi.advanceTimersByTimeAsync(50);
    expect(await transition).toBe(true);
    expect(next.volume).toBe(1);
    expect(previous.src).toBe("");
    expect(vi.getTimerCount()).toBe(0);
    player.stop();
  });

  it("never calls load on an already empty audio source", async () => {
    const elements = stubAudio();
    const player = new HtmlAudioPlayer();
    const loads = elements.map(element => vi.spyOn(element, "load"));
    for (const audio of elements) audio.readyState = 3;
    player.clearPreloaded();
    player.stop();
    await player.load("first");
    await player.play();
    player.clearPreloaded();
    await player.preload("second");
    for (const load of loads) expect(load).toHaveBeenCalledOnce();
    player.stop();
    player.stop();
    for (const load of loads) expect(load).toHaveBeenCalledTimes(2);
  });

  it("ignores a late activation failure on an element that has been reused", async () => {
    const elements = stubAudio();
    const player = new HtmlAudioPlayer();
    const next = elements[1]!;
    next.readyState = 3;
    await player.preload("old");
    let reject!: (cause: Error) => void;
    vi.spyOn(next, "play").mockImplementationOnce(() => new Promise<void>((_, fail) => { reject = fail; }));
    const stale = player.activatePreloaded(0);
    await player.preload("replacement");
    reject(new Error("superseded"));
    await expect(stale).resolves.toBe(false);
    expect(next.src).toBe("replacement");
    await expect(player.activatePreloaded(0)).resolves.toBe(true);
    player.stop();
  });

  it("keeps the new media source when the superseded preload rejects", async () => {
    const audioElements = stubAudio();
    const player = new HtmlAudioPlayer();
    const preloadAudio = audioElements[1]!;
    const controller = new AbortController();
    const obsolete = player.preload("https://example.test/obsolete.mp3", controller.signal);
    const cancelled = expect(obsolete).rejects.toMatchObject({ name: "AbortError" });
    controller.abort();
    const replacement = player.preload("https://example.test/replacement.mp3");
    await cancelled;

    expect(preloadAudio?.src).toBe("https://example.test/replacement.mp3");
    preloadAudio?.dispatchEvent(new Event("loadedmetadata"));
    await replacement;
    expect(await player.activatePreloaded(0)).toBe(true);
    player.stop();
  });

  it("leaves a ready preload in place when an already cancelled request arrives", async () => {
    const audioElements = stubAudio();
    const player = new HtmlAudioPlayer();
    const preloadAudio = audioElements[1]!;
    const prepared = player.preload("https://example.test/ready.mp3");
    preloadAudio.dispatchEvent(new Event("loadedmetadata"));
    await prepared;
    const stale = new AbortController();
    stale.abort();

    await expect(player.preload("https://example.test/stale.mp3", stale.signal)).rejects.toMatchObject({ name: "AbortError" });

    expect(preloadAudio.src).toBe("https://example.test/ready.mp3");
    expect(await player.activatePreloaded(0)).toBe(true);
    player.stop();
  });
});

describe("HTML audio progress updates", () => {
  afterEach(() => {
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it("uses the desktop clock cadence while hidden and resynchronizes on return", async () => {
    vi.useFakeTimers({ toFake: ["performance", "setTimeout", "clearTimeout"] });
    const hidden = vi.spyOn(document, "hidden", "get").mockReturnValue(true);
    const audio = stubAudio();
    const player = new HtmlAudioPlayer();
    const update = vi.fn();
    const unsubscribe = player.onUpdate(update);
    await player.play();
    update.mockClear();
    for (let i = 1; i <= 100; i++) {
      audio[0]!.currentTime = i / 100;
      vi.advanceTimersByTime(10);
    }
    expect(update).toHaveBeenCalledTimes(4);
    hidden.mockReturnValue(false);
    audio[0]!.currentTime = 1.05;
    document.dispatchEvent(new Event("visibilitychange"));
    expect(update).toHaveBeenLastCalledWith(expect.objectContaining({ currentTime: 1.05 }));
    unsubscribe();
    expect(vi.getTimerCount()).toBe(0);
    player.stop();
  });

  it("coalesces dense native timeupdate events with the synthetic progress loop", async () => {
    vi.useFakeTimers({ toFake: ["Date", "performance", "setTimeout", "clearTimeout"] });
    const audioElements = stubAudio();
    const player = new HtmlAudioPlayer();
    const updates: Array<{ currentTime: number; duration: number; paused: boolean }> = [];
    player.onUpdate((snapshot) => updates.push(snapshot));
    const audio = audioElements[0]!;

    await player.play();
    expect(updates).toEqual([{ currentTime: 0, duration: 180, paused: false }]);
    updates.splice(0);

    for (let tick = 1; tick <= 20; tick += 1) {
      vi.advanceTimersByTime(5);
      audio.currentTime = tick / 100;
      audio.dispatchEvent(new Event("timeupdate"));
    }

    expect(updates).toHaveLength(1);

    audio.duration = 240;
    audio.dispatchEvent(new Event("durationchange"));
    expect(updates).toHaveLength(2);
    expect(updates[1]).toMatchObject({ duration: 240, paused: false });

    player.seek(42);
    expect(updates).toHaveLength(3);
    expect(updates[2]).toMatchObject({ currentTime: 42, paused: false });

    player.pause();
    expect(updates).toHaveLength(4);
    vi.advanceTimersByTime(1_000);
    expect(updates).toHaveLength(4);
  });

  it("uses the synthetic progress loop when native timeupdate events are sparse", async () => {
    vi.useFakeTimers({ toFake: ["Date", "performance", "setTimeout", "clearTimeout"] });
    const audioElements = stubAudio();
    const player = new HtmlAudioPlayer();
    const updates: Array<{ currentTime: number; duration: number; paused: boolean }> = [];
    player.onUpdate((snapshot) => updates.push(snapshot));
    const audio = audioElements[0]!;

    await player.play();
    updates.splice(0);
    audio.currentTime = 0.5;
    vi.advanceTimersByTime(67);

    expect(updates).toEqual([{ currentTime: 0.5, duration: 180, paused: false }]);
  });

  it("does not reschedule the synthetic loop after its last listener unsubscribes during an update", async () => {
    vi.useFakeTimers({ toFake: ["Date", "performance", "setTimeout", "clearTimeout"] });
    const audioElements = stubAudio();
    const player = new HtmlAudioPlayer();
    const audio = audioElements[0]!;
    let updates = 0;
    let unsubscribe = () => undefined;
    unsubscribe = player.onUpdate(() => {
      updates += 1;
      if (updates === 2) unsubscribe();
    });

    await player.play();
    audio.currentTime = 0.5;
    vi.advanceTimersByTime(67);

    expect(updates).toBe(2);
    expect(vi.getTimerCount()).toBe(0);
  });
});

function stubAudio(): FakeAudioElement[] {
  const audioElements: FakeAudioElement[] = [];
  vi.stubGlobal("Audio", function FakeAudioConstructor() {
    const audio = new FakeAudioElement();
    audioElements.push(audio);
    return audio;
  });
  return audioElements;
}

class FakeAudioElement extends EventTarget {
  currentTime = 0;
  duration = 180;
  paused = true;
  seeking = false;
  volume = 1;
  readyState = 0;
  error: MediaError | null = null;
  preload = "";
  private readonly attributes = new Set<string>();
  private source = "";

  get src(): string {
    return this.source;
  }

  set src(value: string) {
    this.source = value;
    if (value) this.attributes.add("src");
    else this.attributes.delete("src");
  }

  async play(): Promise<void> {
    this.paused = false;
    this.dispatchEvent(new Event("play"));
  }

  pause(): void {
    if (this.paused) return;
    this.paused = true;
    this.dispatchEvent(new Event("pause"));
  }

  load(): void {}

  hasAttribute(name: string): boolean {
    return this.attributes.has(name);
  }

  removeAttribute(name: string): void {
    this.attributes.delete(name);
    if (name === "src") this.source = "";
  }
}
