import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { mount, type VueWrapper } from "@vue/test-utils";
import { createPinia } from "pinia";
import { nextTick } from "vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { LYRICS_PREFERENCE_PERSIST_DEBOUNCE_MS } from "../src/application/services/LyricsPreferencePersistence";
import type { ApplicationServices } from "../src/application/services";
import { LyricsCacheService } from "../src/application/services/LyricsCacheService";
import type { Lyrics, Track } from "../src/domain/music";
import { FakePlaybackSession } from "./support/FakePlaybackSession";
import { createTestLyricsPreferencePersistence } from "./support/lyricsPreferencePersistence";
import LyricsView from "../src/presentation/components/LyricsView.vue";
import { correctionDurationMs, fastOutSlowIn, lyricTransitionDurationMs } from "../src/presentation/components/lyricsTransition";
import WordByWordLyricText from "../src/ui/WordByWordLyricText.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { useLyricsStore } from "../src/presentation/stores/lyricsStore";
import { usePlayerStore } from "../src/presentation/stores/playerStore";

const originalScrollIntoView = Object.getOwnPropertyDescriptor(HTMLElement.prototype, "scrollIntoView");
const scrollIntoView = vi.fn();

describe("playback lyrics wheel controls", () => {
  beforeEach(() => {
    scrollIntoView.mockReset();
    Object.defineProperty(HTMLElement.prototype, "scrollIntoView", {
      configurable: true,
      writable: true,
      value: scrollIntoView,
    });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    vi.useRealTimers();
    if (originalScrollIntoView) Object.defineProperty(HTMLElement.prototype, "scrollIntoView", originalScrollIntoView);
    else Reflect.deleteProperty(HTMLElement.prototype, "scrollIntoView");
  });

  it("keeps the same entrance through loading, lyrics and empty states", async () => {
    const frames = captureRevealFrames();
    const { wrapper, lyrics, player } = await mountLyricsView({ timing: "LINE", loading: true });
    try {
      const panel = wrapper.get(".lyrics-panel").element;
      expect(wrapper.find(".lyric-line").exists()).toBe(false);
      await frames.advance();
      await frames.advance();
      expect(wrapper.get(".lyrics-loading").element.parentElement).toBe(panel);
      lyrics.loading = false;
      await nextTick();
      expect(wrapper.get(".lyrics-scroll-frame").element.parentElement).toBe(panel);
      lyrics.lyrics = null;
      await nextTick();
      expect(wrapper.get(".lyrics-empty").element.parentElement).toBe(panel);
      await wrapper.get(".lyrics-surface").trigger("transitionend");
      player.lyricsOpen = false;
      await wrapper.get(".lyrics-surface").trigger("transitionend");
      expect(wrapper.find(".lyrics-panel").exists()).toBe(false);
    } finally {
      wrapper.unmount();
    }
  });

  it("leaves the first paint for the cover even on a fast response and uses the latest position", async () => {
    const frames = captureRevealFrames();
    const { wrapper, lyrics, playbackSession, player } = await mountLyricsView({ timing: "LINE", loading: true });
    try {
      lyrics.loading = false;
      await frames.advance();
      expect(wrapper.find(".lyric-line").exists()).toBe(false);
      playbackSession.update({ currentTime: 1.2 });
      await frames.advance();
      expect(wrapper.get(".lyric-line.active").text()).toBe("second line");
      expect(frames.pending.size).toBe(0);
      player.lyricsOpen = false;
      await nextTick();
      player.lyricsOpen = true;
      await nextTick();
      expect(wrapper.get(".lyric-line.active").text()).toBe("second line");
      expect(frames.pending.size).toBe(0);
    } finally {
      wrapper.unmount();
    }
  });

  it("cancels pending reveals on close and unmount and lets handoff own its opening frames", async () => {
    const frames = captureRevealFrames();
    const { wrapper, lyrics, player } = await mountLyricsView({ timing: "LINE", loading: true });
    try {
      await frames.advance();
      expect(frames.pending.size).toBe(1);
      player.lyricsOpen = false;
      await nextTick();
      expect(frames.pending.size).toBe(0);
      lyrics.loading = false;
      player.lyricsOpen = true;
      await wrapper.setProps({ handoffOpening: true });
      expect(wrapper.find(".lyric-line").exists()).toBe(false);
      expect(frames.pending.size).toBe(0);
      await wrapper.setProps({ handoffOpening: false });
      expect(wrapper.find(".lyric-line").exists()).toBe(false);
      await frames.advance();
      expect(wrapper.get(".lyric-line.active").text()).toBe("first line");
      await wrapper.setProps({ handoffOpening: true });
      await wrapper.setProps({ handoffOpening: false });
      expect(frames.pending.size).toBe(1);
    } finally {
      wrapper.unmount();
    }
    expect(frames.pending.size).toBe(0);
  });

  it("sizes a medium timeline to the live panel even after it previously fit in full", async () => {
    let resize!: (height: number) => void;
    const disconnect = vi.fn();
    vi.stubGlobal("ResizeObserver", class {
      constructor(callback: ResizeObserverCallback) {
        resize = height => callback([{ contentRect: { height } } as ResizeObserverEntry], this as unknown as ResizeObserver);
      }
      observe() {}
      disconnect = disconnect;
    });
    const lines = Array.from({ length: 60 }, (_, index) => ({ time: index, text: `line ${index}` }));
    const { wrapper, playbackSession } = await mountLyricsView({ timing: "LINE", lines, currentTime: 55 });
    try {
      const rows = () => wrapper.findAll(".lyric-line");
      const active = () => wrapper.get(".lyric-line.active").text();
      resize(720);
      await nextTick();
      expect(rows()).toHaveLength(47);
      expect(active()).toBe("line 55");
      resize(1_500);
      await nextTick();
      expect(rows()).toHaveLength(60);
      const scroll = installScrollMetrics(wrapper);
      Object.defineProperty(scroll, "scrollHeight", { value: 60 * 80 });
      scroll.scrollTop = 55 * 80;
      resize(500);
      await nextTick();
      expect(rows()).toHaveLength(42);
      expect(active()).toBe("line 55");
      playbackSession.seekTo(0);
      await nextTick();
      await nextTick();
      expect(active()).toBe("line 0");
      expect(rows()).toHaveLength(42);
    } finally {
      wrapper.unmount();
    }
    expect(disconnect).toHaveBeenCalledOnce();
  });

  it("bounds long timelines and targets the original line across seeks, reopening and timeline replacement", async () => {
    const lines = Array.from({ length: 2_000 }, (_, index) => ({
      time: index / 16, text: `line ${index}`, translation: index % 2 ? "副歌词" : undefined,
    }));
    const mounted = await mountLyricsView({ timing: "LINE", lines, currentTime: 100 });
    try {
      const { wrapper, playbackSession, player, lyrics } = mounted;
      const active = () => wrapper.get(".lyric-line.active").attributes("data-line-index");
      expect(wrapper.findAll(".lyric-line").length).toBeLessThan(80);
      expect(active()).toBe("1600");
      playbackSession.seekTo(120);
      await nextTick();
      await nextTick();
      expect(active()).toBe("1920");
      expect(wrapper.get(".lyric-line.active").text()).toBe("line 1920");
      player.lyricsOpen = false;
      await nextTick();
      player.lyricsOpen = true;
      await nextTick();
      await nextTick();
      expect(active()).toBe("1920");
      playbackSession.seekTo(1);
      await nextTick();
      await nextTick();
      expect(active()).toBe("16");
      lyrics.lyrics = { ...lyrics.lyrics!, lines: lines.slice(0, 30) };
      await nextTick();
      expect(wrapper.findAll(".lyric-line")).toHaveLength(30);
      expect(active()).toBe("16");
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("fills a word-timed window in bounded frames and cancels the fill on close", async () => {
    const frames = captureRevealFrames();
    const lines = Array.from({ length: 2_000 }, (_, time) => ({
      time, text: "line", words: [{ time, text: "line", endTime: time + 1 }],
    }));
    const { wrapper, player } = await mountLyricsView({ timing: "WORD", lines, currentTime: 840 });
    try {
      await frames.advance();
      await frames.advance();
      const rows = () => wrapper.findAll(".lyric-line").length;
      const active = () => wrapper.get(".lyric-line.active").attributes("data-line-index");
      const initial = rows();
      expect(initial).toBeLessThan(32);
      expect(active()).toBe("840");
      expect(frames.pending.size).toBe(0);
      await wrapper.get(".lyrics-surface").trigger("transitionend");
      await frames.advance();
      await frames.advance();
      expect(rows()).toBeGreaterThan(initial);
      expect(active()).toBe("840");
      player.lyricsOpen = false;
      await nextTick();
      expect(frames.pending.size).toBe(0);
    } finally {
      wrapper.unmount();
    }
  });

  it("prevents Ctrl+wheel defaults while coalescing font-size persistence", async () => {
    vi.useFakeTimers();
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      const scroll = mounted.wrapper.get(".lyrics-scroll").element;
      const increase = new WheelEvent("wheel", { cancelable: true, ctrlKey: true, deltaY: -100 });
      scroll.dispatchEvent(increase);
      await nextTick();

      expect(increase.defaultPrevented).toBe(true);
      expect(mounted.lyrics.fontScale).toBe(1.1);
      expect(mounted.writeLyricsFontScale).not.toHaveBeenCalled();

      const decrease = new WheelEvent("wheel", { cancelable: true, ctrlKey: true, deltaY: 100 });
      scroll.dispatchEvent(decrease);
      await nextTick();

      expect(decrease.defaultPrevented).toBe(true);
      expect(mounted.lyrics.fontScale).toBe(1);
      expect(mounted.writeLyricsFontScale).not.toHaveBeenCalled();

      vi.advanceTimersByTime(LYRICS_PREFERENCE_PERSIST_DEBOUNCE_MS);
      expect(mounted.writeLyricsFontScale).toHaveBeenCalledExactlyOnceWith(1);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("binds both theme palettes to playback lyric CSS variables", async () => {
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      const style = mounted.wrapper.get(".lyrics-scroll").attributes("style");
      expect(style).toContain("--playback-lyric-text-dark: #8e98a3");
      expect(style).toContain("--playback-lyric-highlight-dark: #d7e6f3");
      expect(style).toContain("--playback-lyric-text-light: #626a74");
      expect(style).toContain("--playback-lyric-highlight-light: #1b4269");
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("keeps ordinary wheel scrolling and pauses automatic lyric following", async () => {
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      scrollIntoView.mockClear();
      const scroll = mounted.wrapper.get(".lyrics-scroll").element;
      const wheel = new WheelEvent("wheel", { cancelable: true, deltaY: 100 });
      scroll.dispatchEvent(wheel);

      expect(wheel.defaultPrevented).toBe(false);
      expect(mounted.writeLyricsFontScale).not.toHaveBeenCalled();

      mounted.playbackSession.update({ currentTime: 1.5 });
      await nextTick();
      await nextTick();

      expect(scrollIntoView).not.toHaveBeenCalled();
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("animates back to the current lyric when automatic following resumes", async () => {
    vi.useFakeTimers();
    const animationFrames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      animationFrames.push(callback);
      return animationFrames.length;
    });
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "current line" },
        { time: 1, text: "second line" },
        { time: 2, text: "third line" },
      ],
    });
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      animationFrames.splice(0);
      scroll.scrollTop = 180;
      scroll.dispatchEvent(new WheelEvent("wheel", { cancelable: true, deltaY: 100 }));

      vi.advanceTimersByTime(4_000);
      await nextTick();
      await nextTick();

      expect(scroll.scrollTop).toBe(180);
      expect(animationFrames).toHaveLength(1);

      animationFrames.shift()?.(16);
      expect(scroll.scrollTop).toBeLessThan(180);
      expect(scroll.scrollTop).toBeGreaterThan(0);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it.each([60, 90, 120, 144])("uses the actual %i Hz interval for the first movement and correction", async (hz) => {
    vi.useFakeTimers({ toFake: ["performance"] });
    const frames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => frames.push(callback));
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      const interval = 1_000 / hz;
      const duration = lyricTransitionDurationMs(1, 70);
      mounted.playbackSession.update({ currentTime: 1.1 });
      await nextTick();
      await nextTick();
      expect(frames).toHaveLength(1);
      frames.shift()!(interval);
      expect(scroll.scrollTop).toBeCloseTo(70 * fastOutSlowIn(interval / duration), 5);
      frames.shift()!(100);
      expect(scroll.scrollTop).toBeCloseTo(70 * fastOutSlowIn(100 / duration), 5);

      // Simulate delayed text reflow shifting the target by another 20px.
      mounted.wrapper.findAll(".lyric-line")[1]!.element.getBoundingClientRect = () => rect(100 - scroll.scrollTop, 80);
      frames.shift()!(duration);
      expect(scroll.scrollTop).toBeCloseTo(70);
      frames.shift()!(duration + interval);
      expect(scroll.scrollTop).toBeCloseTo(70 + 20 * fastOutSlowIn(interval / correctionDurationMs(duration)), 5);
      frames.shift()!(duration + correctionDurationMs(duration));
      expect(scroll.scrollTop).toBeCloseTo(90);
      expect(frames).toHaveLength(0);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("ignores an interrupted frame after seeking back across a cached line boundary", async () => {
    vi.useFakeTimers({ toFake: ["performance"] });
    const frames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => frames.push(callback));
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      mounted.playbackSession.update({ currentTime: 1.1 });
      await nextTick();
      await nextTick();
      frames.shift()!(20);
      const stale = frames.shift()!;
      expect(scroll.scrollTop).toBeGreaterThan(0);
      mounted.playbackSession.update({ currentTime: 0.9, positionDiscontinuityVersion: 1 });
      await nextTick();
      await nextTick();
      expect(mounted.wrapper.get(".lyric-line.active").text()).toBe("first line");
      expect(scroll.scrollTop).toBe(0);
      stale(40);
      expect(scroll.scrollTop).toBe(0);
      expect(frames).toHaveLength(0);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("smoothly chases adjacent and dense lyric targets without native scrolling", async () => {
    const animationFrames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      animationFrames.push(callback);
      return animationFrames.length;
    });
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "first line" },
        { time: 0.1, text: "second line" },
        { time: 0.2, text: "third line" },
        { time: 0.3, text: "fourth line" },
      ],
    });
    try {
      await nextTick();
      await nextTick();
      const scroll = installScrollMetrics(mounted.wrapper);
      scrollIntoView.mockClear();

      mounted.playbackSession.update({ currentTime: 0.1 });
      await nextTick();
      await nextTick();
      await nextTick();

      expect(scrollIntoView).not.toHaveBeenCalled();
      expect(animationFrames).toHaveLength(1);
      animationFrames.shift()?.(16);
      const firstFrameTop = scroll.scrollTop;
      expect(firstFrameTop).toBeGreaterThan(0);
      expect(firstFrameTop).toBeLessThan(70);

      mounted.playbackSession.update({ currentTime: 0.2 });
      await nextTick();
      await nextTick();
      // A browser may still deliver a cancelled callback selected before the retarget. The
      // generation guard ignores it; the next live frame continues from the visible position.
      for (let index = 0; index < 2 && scroll.scrollTop <= firstFrameTop; index += 1) {
        animationFrames.shift()?.(32);
      }
      expect(scroll.scrollTop).toBeGreaterThan(firstFrameTop);
      expect(scroll.scrollTop).toBeLessThan(150);

      for (let index = 0; index < 120 && animationFrames.length; index += 1) {
        animationFrames.shift()?.(48 + index * 16);
      }
      expect(scroll.scrollTop).toBeCloseTo(150, 1);

      mounted.playbackSession.update({ currentTime: 0.3 });
      await nextTick();
      await nextTick();
      expect(scrollIntoView).not.toHaveBeenCalled();
      expect(animationFrames).toHaveLength(1);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("snaps only for a non-dense line jump", async () => {
    const animationFrames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      animationFrames.push(callback);
      return animationFrames.length;
    });
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "first line" },
        { time: 1, text: "second line" },
        { time: 5, text: "third line" },
        { time: 6, text: "fourth line" },
      ],
    });
    try {
      await nextTick();
      await nextTick();
      installScrollMetrics(mounted.wrapper);
      scrollIntoView.mockClear();

      mounted.playbackSession.update({ currentTime: 5 });
      await nextTick();
      await nextTick();
      await nextTick();

      expect(scrollIntoView).not.toHaveBeenCalled();
      expect(animationFrames).toHaveLength(0);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("animates the first advance after reopening and refreshing cached lyrics", async () => {
    const frames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => frames.push(callback));
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      mounted.player.lyricsOpen = false;
      await nextTick();
      mounted.player.lyricsOpen = true;
      await nextTick();
      await nextTick();
      const scroll = installScrollMetrics(mounted.wrapper);
      const cached = mounted.lyrics.lyrics!;
      const refresh = () => {
        mounted.lyrics.lyrics = { ...cached, lines: cached.lines.map((line) => ({ ...line })) };
      };
      refresh();
      await nextTick();
      await nextTick();
      expect(frames).toHaveLength(0);

      mounted.playbackSession.update({ currentTime: 1.1 });
      await nextTick();
      await nextTick();
      expect(scroll.scrollTop).toBe(0);
      expect(frames).toHaveLength(1);
      frames.shift()!(16);
      const firstTop = scroll.scrollTop;
      expect(firstTop).toBeGreaterThan(0);
      expect(firstTop).toBeLessThan(70);

      // A response arriving mid-transition must not cancel or finish the animation.
      refresh();
      await nextTick();
      await nextTick();
      expect(scroll.scrollTop).toBe(firstTop);
      frames.shift()!(32);
      expect(scroll.scrollTop).toBeGreaterThan(firstTop);
      expect(scroll.scrollTop).toBeLessThan(70);
      frames.shift()!(600);
      expect(scroll.scrollTop).toBeCloseTo(70, 1);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("keeps the exit frame stable when lyrics arrive and uses the result on reversal", async () => {
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      const surface = mounted.wrapper.get(".lyrics-surface");
      await surface.trigger("transitionstart");
      await surface.trigger("transitionend");
      expect(surface.classes()).toContain("opaque");
      const original = mounted.wrapper.get(".lyrics-view").element;
      mounted.player.lyricsOpen = false;
      await nextTick();
      expect(surface.classes()).not.toContain("opaque");
      mounted.lyrics.lyrics = {
        ...mounted.lyrics.lyrics!,
        lines: [{ text: "fresh lyrics", time: 0 }],
      };
      await nextTick();
      expect(surface.text()).toContain("first line");
      expect(surface.text()).not.toContain("fresh lyrics");
      mounted.player.lyricsOpen = true;
      await nextTick();
      expect(mounted.wrapper.get(".lyrics-view").element).toBe(original);
      expect(surface.text()).toContain("fresh lyrics");
      mounted.player.lyricsOpen = false;
      await surface.trigger("transitionend");
      expect(mounted.wrapper.find(".lyrics-view").exists()).toBe(false);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("does not let an interrupted entrance unmount the reversing surface", async () => {
    const { wrapper, player } = await mountLyricsView({ timing: "LINE" });
    try {
      const surface = wrapper.get(".lyrics-surface");
      const original = wrapper.get(".lyrics-view").element;
      player.lyricsOpen = false;
      await surface.trigger("transitioncancel");
      expect(wrapper.get(".lyrics-view").element).toBe(original);
      player.lyricsOpen = true;
      await surface.trigger("transitioncancel");
      expect(surface.classes()).not.toContain("opaque");
      await surface.trigger("transitionend");
      expect(surface.classes()).toContain("opaque");
      expect(wrapper.get(".lyrics-view").element).toBe(original);
    } finally {
      wrapper.unmount();
    }
  });

  it("finishes a cancelled reversal when opacity is already at its destination", async () => {
    const { wrapper, player } = await mountLyricsView({ timing: "LINE" });
    try {
      const surface = wrapper.get<HTMLElement>(".lyrics-surface");
      document.body.append(surface.element);
      const getAnimations = vi.fn(() => []);
      Object.defineProperty(surface.element, "getAnimations", { value: getAnimations });
      const cancelOpacity = async () => {
        const event = new Event("transitioncancel");
        Object.defineProperty(event, "propertyName", { value: "opacity" });
        surface.element.dispatchEvent(event);
        await nextTick();
      };
      player.lyricsOpen = false;
      await nextTick();
      surface.element.style.opacity = "0.65";
      await cancelOpacity();
      expect(wrapper.find(".lyrics-view").exists()).toBe(true);
      player.lyricsOpen = true;
      await nextTick();
      surface.element.style.opacity = "1";
      await cancelOpacity();
      expect(getAnimations).toHaveBeenCalledTimes(2);
      expect(getComputedStyle(surface.element).opacity).toBe("1");
      expect(surface.classes()).toContain("opaque");
    } finally {
      wrapper.element.remove();
      wrapper.unmount();
    }
  });

  it("reanchors a changed timeline even when the same line index is active", async () => {
    const mounted = await mountLyricsView({ timing: "LINE", currentTime: 1.5 });
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      const cached = mounted.lyrics.lyrics!;
      mounted.lyrics.lyrics = {
        ...cached,
        lines: [{ ...cached.lines[0]!, time: 0.25 }, cached.lines[1]!],
      };
      await nextTick();
      await nextTick();
      expect(scroll.scrollTop).toBeCloseTo(70, 1);
      expect(mounted.wrapper.findAll(".lyric-line")[1]!.classes()).toContain("active");
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("restores auto-follow without using browser smooth scrolling when lyrics reload", async () => {
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      const reloadedLyrics = mounted.lyrics.lyrics;
      expect(reloadedLyrics).not.toBeNull();
      scrollIntoView.mockClear();

      mounted.lyrics.lyrics = null;
      await nextTick();
      mounted.lyrics.lyrics = reloadedLyrics;
      await nextTick();
      await nextTick();

      expect(scrollIntoView).not.toHaveBeenCalled();
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("restores auto-follow when reloaded lyrics begin after the current position", async () => {
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      mounted.lyrics.lyrics = null;
      await nextTick();
      mounted.lyrics.lyrics = {
        trackId: "track-1",
        source: "lrc",
        synchronized: true,
        timing: "LINE",
        lines: [
          { time: 5, text: "first delayed line" },
          { time: 6, text: "second delayed line" },
        ],
      };
      await nextTick();
      await nextTick();
      scrollIntoView.mockClear();

      mounted.playbackSession.update({ currentTime: 5 });
      await nextTick();
      await nextTick();

      expect(scrollIntoView).not.toHaveBeenCalled();
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("attaches global manual-scroll listeners only during an active lyric gesture", async () => {
    const addEventListener = vi.spyOn(window, "addEventListener");
    const removeEventListener = vi.spyOn(window, "removeEventListener");
    const mounted = await mountLyricsView({ timing: "LINE" });
    try {
      expect(listenerCalls(addEventListener, "pointermove")).toHaveLength(0);
      expect(listenerCalls(addEventListener, "pointerup")).toHaveLength(0);
      expect(listenerCalls(addEventListener, "pointercancel")).toHaveLength(0);

      const scroll = mounted.wrapper.get(".lyrics-scroll").element;
      scroll.dispatchEvent(pointerEvent("pointerdown", { pointerId: 7, clientY: 40 }));

      expect(listenerCalls(addEventListener, "pointermove")).toHaveLength(1);
      expect(listenerCalls(addEventListener, "pointerup")).toHaveLength(1);
      expect(listenerCalls(addEventListener, "pointercancel")).toHaveLength(1);

      window.dispatchEvent(pointerEvent("pointerup", { pointerId: 7, clientY: 40 }));

      expect(listenerCalls(removeEventListener, "pointermove")).toHaveLength(1);
      expect(listenerCalls(removeEventListener, "pointerup")).toHaveLength(1);
      expect(listenerCalls(removeEventListener, "pointercancel")).toHaveLength(1);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("coalesces manual lyric scrolling and cancels pending frames on gesture end and unmount", async () => {
    const mounted = await mountLyricsView({ timing: "LINE" });
    const animationFrames: FrameRequestCallback[] = [];
    const cancelAnimationFrame = vi.fn();
    let nextFrameHandle = 0;
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      animationFrames.push(callback);
      nextFrameHandle += 1;
      return nextFrameHandle;
    });
    vi.stubGlobal("cancelAnimationFrame", cancelAnimationFrame);

    try {
      const scroll = mounted.wrapper.get(".lyrics-scroll").element;
      scroll.scrollTop = 100;
      scroll.dispatchEvent(pointerEvent("pointerdown", { pointerId: 8, clientY: 10 }));

      const firstMove = pointerEvent("pointermove", { pointerId: 8, clientY: 20 });
      window.dispatchEvent(firstMove);
      const latestMove = pointerEvent("pointermove", { pointerId: 8, clientY: 50 });
      window.dispatchEvent(latestMove);

      expect(firstMove.defaultPrevented).toBe(true);
      expect(latestMove.defaultPrevented).toBe(true);
      expect(animationFrames).toHaveLength(1);
      expect(scroll.scrollTop).toBe(100);

      animationFrames[0]?.(16);
      expect(scroll.scrollTop).toBe(60);

      window.dispatchEvent(pointerEvent("pointermove", { pointerId: 8, clientY: 70 }));
      expect(animationFrames).toHaveLength(2);

      window.dispatchEvent(pointerEvent("pointerup", { pointerId: 8, clientY: 70 }));
      expect(cancelAnimationFrame).toHaveBeenCalledWith(2);
      animationFrames[1]?.(32);
      expect(scroll.scrollTop).toBe(60);

      scroll.dispatchEvent(pointerEvent("pointerdown", { pointerId: 9, clientY: 10 }));
      window.dispatchEvent(pointerEvent("pointermove", { pointerId: 9, clientY: 30 }));
      expect(animationFrames).toHaveLength(3);

      mounted.wrapper.unmount();
      expect(cancelAnimationFrame).toHaveBeenCalledWith(3);
      animationFrames[2]?.(48);
      expect(scroll.scrollTop).toBe(60);
    } finally {
      if (mounted.wrapper.exists()) mounted.wrapper.unmount();
    }
  });

  it("renders explicit word timing without the removed line-progress layer", async () => {
    const mounted = await mountLyricsView({
      timing: "WORD",
      lines: [{
        time: 0,
        text: "first second",
        words: [{ time: 0, endTime: 1, text: "first" }, { time: 1, endTime: 2, text: " second" }],
      }],
    });
    try {
      expect(mounted.wrapper.findAll(".lyric-line-fill")).toHaveLength(0);
      expect(mounted.wrapper.findAll(".lyric-word")).toHaveLength(2);
      const line = mounted.wrapper.getComponent(WordByWordLyricText);
      expect(line.props("getProgresses")()).toEqual([0, 0]);

      mounted.playbackSession.update({ currentTime: 1.2 });
      await nextTick();
      expect(line.props("getProgresses")()[0]).toBe(1);
      expect(line.props("getProgresses")()[1]).toBeCloseTo(0.2);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("keeps outgoing word progress on the shared line-transition clock", async () => {
    // The synthetic frame timestamps below start at the same origin as performance.now().
    vi.useFakeTimers({ toFake: ["performance"] });
    const animationFrames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      animationFrames.push(callback);
      return animationFrames.length;
    });
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({
      timing: "WORD",
      currentTime: 1.2,
      lines: [
        {
          time: 0,
          text: "first second",
          words: [{ time: 0, endTime: 1, text: "first" }, { time: 1, endTime: 2, text: " second" }],
        },
        {
          time: 3,
          text: "third fourth",
          words: [{ time: 3, endTime: 4, text: "third" }, { time: 4, endTime: 5, text: " fourth" }],
        },
      ],
    });
    try {
      expect(mounted.player.isPlaying).toBe(false);
      const first = mounted.wrapper.getComponent(WordByWordLyricText);
      expect(first.props("getProgresses")()[1]).toBeCloseTo(0.2);
      expect(mounted.wrapper.findAllComponents(WordByWordLyricText)).toHaveLength(1);

      mounted.playbackSession.update({ currentTime: 3.2 });
      await nextTick();
      await nextTick();

      expect(first.props("getProgresses")()).toEqual([1, 1]);
      expect(mounted.wrapper.findAllComponents(WordByWordLyricText)).toHaveLength(1);

      animationFrames.shift()?.(16);
      await nextTick();
      const transitioning = mounted.wrapper.findAllComponents(WordByWordLyricText);
      expect(transitioning).toHaveLength(2);
      expect(transitioning[1]!.props("getProgresses")()[0]).toBeCloseTo(0.2);

      for (let frame = 0; frame < 80 && animationFrames.length; frame += 1) {
        animationFrames.shift()?.(32 + frame * 16);
        await nextTick();
      }
      await nextTick();
      expect(mounted.wrapper.findAllComponents(WordByWordLyricText)).toHaveLength(1);
      expect(mounted.wrapper.getComponent(WordByWordLyricText).props("getProgresses")()[0]).toBeCloseTo(0.2);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("moves the word highlight after another track replaces the same row indices", async () => {
    vi.useFakeTimers();
    const frames = captureRevealFrames();
    const lines = (name: string) => [0, 3].map(time => ({
      time, text: name, words: [{ time, text: name, endTime: time + 1 }],
    }));
    const { wrapper, lyrics, playbackSession } = await mountLyricsView({
      timing: "WORD", lines: lines("first"), currentTime: 0.5,
    });
    try {
      lyrics.lyrics = { ...lyrics.lyrics!, trackId: "second", lines: lines("second") };
      await nextTick();
      await nextTick();
      expect(wrapper.getComponent(WordByWordLyricText).props("text")).toBe("second");
      playbackSession.update({ currentTime: 3.2 });
      await nextTick();
      await nextTick();
      for (let n = 0; n < 80 && frames.pending.size; n++) {
        vi.advanceTimersByTime(16);
        await frames.advance();
      }
      expect(frames.pending.size).toBe(0);
      expect(wrapper.findAllComponents(WordByWordLyricText)).toHaveLength(1);
      expect(wrapper.get(".lyric-line.active .lyric-word").text()).toBe("second");
      expect(wrapper.getComponent(WordByWordLyricText).props("getProgresses")()[0]).toBeCloseTo(0.2);
    } finally {
      wrapper.unmount();
    }
  });

  it("keeps the committed highlight while a lyric seek waits for its target acknowledgement", async () => {
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "first line" },
        { time: 1, text: "intermediate line" },
        { time: 2, text: "third line" },
        { time: 3, text: "target line" },
      ],
    });
    const seekTo = vi.spyOn(mounted.playbackSession, "seekTo").mockImplementation(() => undefined);
    try {
      expect(mounted.wrapper.findAll(".lyric-line")[0]?.classes()).toContain("active");
      await mounted.wrapper.findAll(".lyric-line")[3]!.trigger("click");

      mounted.playbackSession.update({ currentTime: 1.1 });
      await nextTick();
      await nextTick();

      const waitingLines = mounted.wrapper.findAll(".lyric-line");
      expect(waitingLines[0]?.classes()).toContain("active");
      expect(waitingLines[1]?.classes()).not.toContain("active");

      mounted.playbackSession.update({ currentTime: 3.1 });
      await nextTick();
      await nextTick();

      expect(mounted.wrapper.findAll(".lyric-line")[3]?.classes()).toContain("active");
    } finally {
      seekTo.mockRestore();
      mounted.wrapper.unmount();
    }
  });

  it("settles an interrupted transition when a lyric seek acknowledgement times out", async () => {
    vi.useFakeTimers();
    const animationFrames = new Map<number, FrameRequestCallback>();
    let nextFrameHandle = 0;
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      nextFrameHandle += 1;
      animationFrames.set(nextFrameHandle, callback);
      return nextFrameHandle;
    });
    vi.stubGlobal("cancelAnimationFrame", (handle: number) => {
      animationFrames.delete(handle);
    });
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "timeout source" },
        { time: 0.1, text: "timeout current" },
        { time: 0.2, text: "timeout target" },
      ],
    });
    const seekTo = vi.spyOn(mounted.playbackSession, "seekTo").mockImplementation(() => undefined);
    const runNextFrame = (timestamp: number): boolean => {
      const next = animationFrames.entries().next().value as [number, FrameRequestCallback] | undefined;
      if (!next) return false;
      animationFrames.delete(next[0]);
      next[1](timestamp);
      return true;
    };
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      mounted.playbackSession.update({ currentTime: 0.1 });
      await nextTick();
      await nextTick();
      expect(runNextFrame(16)).toBe(true);
      const interruptedTop = scroll.scrollTop;
      expect(interruptedTop).toBeGreaterThan(0);
      expect(interruptedTop).toBeLessThan(70);

      await mounted.wrapper.findAll(".lyric-line")[2]!.trigger("click");
      expect(animationFrames.size).toBe(0);
      vi.advanceTimersByTime(1_500);
      await nextTick();
      await nextTick();
      expect(animationFrames.size).toBe(1);

      for (let frame = 0; frame < 100 && animationFrames.size; frame += 1) {
        runNextFrame(32 + frame * 16);
      }
      const lines = mounted.wrapper.findAll(".lyric-line");
      expect(scroll.scrollTop).toBeCloseTo(70, 1);
      expect(Number((lines[0]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"))).toBe(0);
      expect(Number((lines[1]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"))).toBe(1);
    } finally {
      seekTo.mockRestore();
      mounted.wrapper.unmount();
    }
  });

  it("animates a lyric seek while the restored track is still paused", async () => {
    const animationFrames: FrameRequestCallback[] = [];
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      animationFrames.push(callback);
      return animationFrames.length;
    });
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "paused source" },
        { time: 1, text: "paused second" },
        { time: 2, text: "paused third" },
        { time: 3, text: "paused target" },
      ],
    });
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      expect(mounted.player.isPlaying).toBe(false);

      await mounted.wrapper.findAll(".lyric-line")[3]!.trigger("click");
      await nextTick();
      await nextTick();

      expect(mounted.playbackSession.state().currentTime).toBe(3);
      expect(mounted.playbackSession.state().isPlaying).toBe(false);
      expect(mounted.wrapper.findAll(".lyric-line")[3]?.classes()).toContain("active");
      expect(scroll.scrollTop).toBe(0);

      animationFrames.shift()?.(16);
      animationFrames.shift()?.(32);
      animationFrames.shift()?.(48);
      expect(scroll.scrollTop).toBe(0);

      animationFrames.shift()?.(64);
      const animatingLines = mounted.wrapper.findAll(".lyric-line");
      const sourceEmphasis = Number((animatingLines[0]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"));
      const targetEmphasis = Number((animatingLines[3]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"));
      expect(scroll.scrollTop).toBeGreaterThan(0);
      expect(scroll.scrollTop).toBeLessThan(230);
      expect(sourceEmphasis).toBeGreaterThan(0);
      expect(sourceEmphasis).toBeLessThan(1);
      expect(targetEmphasis).toBeGreaterThan(0);
      expect(targetEmphasis).toBeLessThan(1);

      for (let frame = 0; frame < 80 && animationFrames.length; frame += 1) {
        animationFrames.shift()?.(80 + frame * 16);
      }
      expect(scroll.scrollTop).toBeCloseTo(230, 1);
      expect(Number((animatingLines[3]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"))).toBe(1);
      expect(mounted.playbackSession.state().isPlaying).toBe(false);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("retargets an in-flight paused lyric seek from its visible frame", async () => {
    const animationFrames = new Map<number, FrameRequestCallback>();
    let nextFrameHandle = 0;
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      nextFrameHandle += 1;
      animationFrames.set(nextFrameHandle, callback);
      return nextFrameHandle;
    });
    vi.stubGlobal("cancelAnimationFrame", (handle: number) => {
      animationFrames.delete(handle);
    });
    const runNextFrame = (timestamp: number): boolean => {
      const next = animationFrames.entries().next().value as [number, FrameRequestCallback] | undefined;
      if (!next) return false;
      animationFrames.delete(next[0]);
      next[1](timestamp);
      return true;
    };
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "retarget source" },
        { time: 1, text: "retarget first" },
        { time: 2, text: "retarget second" },
        { time: 3, text: "retarget final" },
      ],
    });
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      await mounted.wrapper.findAll(".lyric-line")[2]!.trigger("click");
      await nextTick();
      await nextTick();

      expect(runNextFrame(16)).toBe(true);
      expect(runNextFrame(32)).toBe(true);
      expect(runNextFrame(48)).toBe(true);
      expect(runNextFrame(64)).toBe(true);
      const interruptedTop = scroll.scrollTop;
      expect(interruptedTop).toBeGreaterThan(0);
      expect(interruptedTop).toBeLessThan(150);

      await mounted.wrapper.findAll(".lyric-line")[3]!.trigger("click");
      await nextTick();
      await nextTick();
      expect(mounted.wrapper.findAll(".lyric-line")[3]?.classes()).toContain("active");

      expect(runNextFrame(80)).toBe(true);
      expect(runNextFrame(96)).toBe(true);
      expect(runNextFrame(112)).toBe(true);
      expect(runNextFrame(128)).toBe(true);
      expect(scroll.scrollTop).toBeGreaterThan(interruptedTop);
      expect(scroll.scrollTop).toBeLessThan(230);

      for (let frame = 0; frame < 120 && animationFrames.size; frame += 1) {
        runNextFrame(144 + frame * 16);
      }
      const lines = mounted.wrapper.findAll(".lyric-line");
      expect(scroll.scrollTop).toBeCloseTo(230, 1);
      expect(Number((lines[2]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"))).toBe(0);
      expect(Number((lines[3]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"))).toBe(1);
      expect(animationFrames.size).toBe(0);
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("cancels a paused lyric seek cleanly when manual dragging starts", async () => {
    const animationFrames = new Map<number, FrameRequestCallback>();
    let nextFrameHandle = 0;
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      nextFrameHandle += 1;
      animationFrames.set(nextFrameHandle, callback);
      return nextFrameHandle;
    });
    vi.stubGlobal("cancelAnimationFrame", (handle: number) => {
      animationFrames.delete(handle);
    });
    const runNextFrame = (timestamp: number): boolean => {
      const next = animationFrames.entries().next().value as [number, FrameRequestCallback] | undefined;
      if (!next) return false;
      animationFrames.delete(next[0]);
      next[1](timestamp);
      return true;
    };
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "drag source" },
        { time: 1, text: "drag second" },
        { time: 2, text: "drag third" },
        { time: 3, text: "drag target" },
      ],
    });
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      await mounted.wrapper.findAll(".lyric-line")[3]!.trigger("click");
      await nextTick();
      await nextTick();
      runNextFrame(16);
      runNextFrame(32);
      runNextFrame(48);
      runNextFrame(64);
      const interruptedTop = scroll.scrollTop;
      const staleTransition = animationFrames.values().next().value as FrameRequestCallback | undefined;
      expect(interruptedTop).toBeGreaterThan(0);
      expect(staleTransition).toBeDefined();

      scroll.dispatchEvent(pointerEvent("pointerdown", { pointerId: 18, clientY: 100 }));
      window.dispatchEvent(pointerEvent("pointermove", { pointerId: 18, clientY: 80 }));

      const lines = mounted.wrapper.findAll(".lyric-line");
      expect(lines[3]?.classes()).toContain("active");
      expect(Number((lines[0]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"))).toBe(0);
      expect(Number((lines[3]!.element as HTMLElement).style.getPropertyValue("--lyric-line-emphasis"))).toBe(1);
      expect(animationFrames.size).toBe(1);

      staleTransition?.(80);
      expect(scroll.scrollTop).toBe(interruptedTop);
      expect(runNextFrame(96)).toBe(true);
      expect(scroll.scrollTop).toBeCloseTo(interruptedTop + 20, 5);
      expect(animationFrames.size).toBe(0);
      window.dispatchEvent(pointerEvent("pointerup", { pointerId: 18, clientY: 80 }));
    } finally {
      mounted.wrapper.unmount();
    }
  });

  it("holds later lyric commits through the seek animation after two stable frames", async () => {
    const animationFrames: FrameRequestCallback[] = [];
    let nextFrameHandle = 0;
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      animationFrames.push(callback);
      nextFrameHandle += 1;
      return nextFrameHandle;
    });
    vi.stubGlobal("cancelAnimationFrame", () => undefined);
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "source line" },
        { time: 1, text: "seek target" },
        { time: 1.1, text: "next dense line" },
      ],
    });
    const seekTo = vi.spyOn(mounted.playbackSession, "seekTo").mockImplementation(() => undefined);
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      await mounted.wrapper.findAll(".lyric-line")[1]!.trigger("click");
      mounted.playbackSession.update({ currentTime: 1.01 });
      await nextTick();
      await nextTick();

      expect(mounted.wrapper.findAll(".lyric-line")[1]?.classes()).toContain("active");
      expect(animationFrames).toHaveLength(1);

      mounted.playbackSession.update({ currentTime: 1.11 });
      await nextTick();
      await nextTick();
      expect(mounted.wrapper.findAll(".lyric-line")[1]?.classes()).toContain("active");

      animationFrames.shift()?.(16);
      animationFrames.shift()?.(32);
      expect(mounted.wrapper.findAll(".lyric-line")[1]?.classes()).toContain("active");

      animationFrames.shift()?.(48);
      expect(mounted.wrapper.findAll(".lyric-line")[1]?.classes()).toContain("active");
      expect(mounted.wrapper.findAll(".lyric-line")[2]?.classes()).not.toContain("active");

      animationFrames.shift()?.(64);
      expect(scroll.scrollTop).toBeGreaterThan(0);
      expect(scroll.scrollTop).toBeLessThan(70);
      for (let frame = 0; frame < 80; frame += 1) {
        const callback = animationFrames.shift();
        if (!callback) break;
        callback(80 + frame * 16);
        await nextTick();
        if (mounted.wrapper.findAll(".lyric-line")[2]?.classes().includes("active")) break;
      }
      await nextTick();
      await nextTick();
      expect(mounted.wrapper.findAll(".lyric-line")[2]?.classes()).toContain("active");
      expect(animationFrames).toHaveLength(1);
    } finally {
      seekTo.mockRestore();
      mounted.wrapper.unmount();
    }
  });

  it("starts the seek animation after an unstable baseline reaches frame eight", async () => {
    const animationFrames: Array<{ handle: number; callback: FrameRequestCallback }> = [];
    const cancelAnimationFrame = vi.fn();
    let nextFrameHandle = 0;
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      nextFrameHandle += 1;
      animationFrames.push({ handle: nextFrameHandle, callback });
      return nextFrameHandle;
    });
    vi.stubGlobal("cancelAnimationFrame", cancelAnimationFrame);
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "source line" },
        { time: 1, text: "unstable target" },
        { time: 1.1, text: "latest line" },
      ],
    });
    const seekTo = vi.spyOn(mounted.playbackSession, "seekTo").mockImplementation(() => undefined);
    try {
      const scroll = installScrollMetrics(mounted.wrapper);
      const target = mounted.wrapper.findAll(".lyric-line")[1]!.element as HTMLElement;
      let layoutShift = 0;
      target.getBoundingClientRect = () => rect(80 + layoutShift - scroll.scrollTop, 80);

      await mounted.wrapper.findAll(".lyric-line")[1]!.trigger("click");
      mounted.playbackSession.update({ currentTime: 1.01 });
      await nextTick();
      await nextTick();
      mounted.playbackSession.update({ currentTime: 1.11 });
      await nextTick();

      for (let frame = 1; frame < 8; frame += 1) {
        layoutShift = frame * 2;
        animationFrames.shift()?.callback(frame * 16);
        expect(mounted.wrapper.findAll(".lyric-line")[1]?.classes()).toContain("active");
      }

      layoutShift = 16;
      animationFrames.shift()?.callback(128);
      expect(mounted.wrapper.findAll(".lyric-line")[1]?.classes()).toContain("active");
      expect(mounted.wrapper.findAll(".lyric-line")[2]?.classes()).not.toContain("active");

      const beforeAnimation = scroll.scrollTop;
      animationFrames.shift()?.callback(144);
      expect(scroll.scrollTop).toBeGreaterThan(beforeAnimation);
      for (let frame = 0; frame < 80; frame += 1) {
        const pendingFrame = animationFrames.shift();
        if (!pendingFrame) break;
        pendingFrame.callback(160 + frame * 16);
        await nextTick();
        if (mounted.wrapper.findAll(".lyric-line")[2]?.classes().includes("active")) break;
      }
      await nextTick();
      await nextTick();
      expect(mounted.wrapper.findAll(".lyric-line")[2]?.classes()).toContain("active");

    } finally {
      seekTo.mockRestore();
      if (mounted.wrapper.exists()) mounted.wrapper.unmount();
    }
  });

  it("cancels a pending seek-layout frame on unmount and ignores its stale callback", async () => {
    const animationFrames: Array<{ handle: number; callback: FrameRequestCallback }> = [];
    const cancelAnimationFrame = vi.fn();
    let nextFrameHandle = 0;
    vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
      nextFrameHandle += 1;
      animationFrames.push({ handle: nextFrameHandle, callback });
      return nextFrameHandle;
    });
    vi.stubGlobal("cancelAnimationFrame", cancelAnimationFrame);
    const mounted = await mountLyricsView({
      timing: "LINE",
      lines: [
        { time: 0, text: "source line" },
        { time: 1, text: "seek target" },
        { time: 1.1, text: "later line" },
      ],
    });
    const seekTo = vi.spyOn(mounted.playbackSession, "seekTo").mockImplementation(() => undefined);
    try {
      installScrollMetrics(mounted.wrapper);
      await mounted.wrapper.findAll(".lyric-line")[1]!.trigger("click");
      mounted.playbackSession.update({ currentTime: 1.01 });
      await nextTick();
      await nextTick();
      mounted.playbackSession.update({ currentTime: 1.11 });
      await nextTick();

      const pendingFrame = animationFrames.shift();
      expect(pendingFrame).toBeDefined();
      mounted.wrapper.unmount();
      expect(cancelAnimationFrame).toHaveBeenCalledWith(pendingFrame!.handle);

      pendingFrame!.callback(16);
      await nextTick();
      expect(animationFrames).toHaveLength(0);
    } finally {
      seekTo.mockRestore();
      if (mounted.wrapper.exists()) mounted.wrapper.unmount();
    }
  });

});

function captureRevealFrames() {
  const pending = new Map<number, FrameRequestCallback>();
  let id = 0;
  vi.stubGlobal("requestAnimationFrame", (callback: FrameRequestCallback) => {
    pending.set(++id, callback);
    return id;
  });
  vi.stubGlobal("cancelAnimationFrame", (handle: number) => pending.delete(handle));
  return {
    pending,
    async advance() {
      expect(pending.size).toBe(1);
      const [handle, callback] = [...pending][0]!;
      pending.delete(handle);
      callback(performance.now());
      await nextTick();
    },
  };
}

async function mountLyricsView(options: {
  timing: Lyrics["timing"];
  lines?: Lyrics["lines"];
  currentTime?: number;
  loading?: boolean;
}): Promise<{
  wrapper: VueWrapper;
  player: ReturnType<typeof usePlayerStore>;
  playbackSession: FakePlaybackSession;
  lyrics: ReturnType<typeof useLyricsStore>;
  writeLyricsFontScale: ReturnType<typeof vi.fn>;
}> {
  const pinia = createPinia();
  const writeLyricsFontScale = vi.fn();
  const playbackSession = new FakePlaybackSession({
    state: {
      queue: [track()],
      currentIndex: 0,
      currentTime: options.currentTime ?? 0,
      duration: 180,
    },
  });
  const services = createServices(writeLyricsFontScale, playbackSession);
  const wrapper = mount(LyricsView, {
    global: {
      plugins: [pinia],
      provide: { [applicationServicesKey as symbol]: services },
    },
  });
  const player = usePlayerStore(pinia);
  const lyrics = useLyricsStore(pinia);
  lyrics.loading = Boolean(options.loading);
  player.lyricsOpen = true;
  lyrics.lyrics = {
    trackId: "track-1",
    source: "lrc",
    synchronized: true,
    timing: options.timing,
    lines: options.lines ?? [
      { time: 0, text: "first line" },
      { time: 1, text: "second line" },
    ],
  };
  await nextTick();
  await nextTick();
  return { wrapper, player, playbackSession, lyrics, writeLyricsFontScale };
}

function createServices(
  writeLyricsFontScale: (value: number) => void,
  playbackSession: FakePlaybackSession,
): ApplicationServices {
  const uiPreferences = {
    readLyrics: () => ({
      fontScale: 1,
      secondaryLyricsMode: "translation",
      colors: {
        dark: { textColor: "#8e98a3", highlightColor: "#d7e6f3" },
        light: { textColor: "#626a74", highlightColor: "#1b4269" },
      },
    }),
    writeLyricsFontScale,
    writeLyricsSecondaryMode() {},
    writeLyricsTextColor() {},
    writeLyricsHighlightColor() {},
  };
  return {
    catalog: { lyrics: vi.fn(async () => null) },
    lyricsCache: new LyricsCacheService(createCancellation, { getLyrics: vi.fn(async () => null) }),
    playbackSession,
    desktopWindowController: {
      state: () => ({ maximized: false, fullscreen: false }),
      subscribe: () => () => undefined,
      toggleMaximize: vi.fn(async () => undefined),
    },
    uiPreferences,
    lyricsPreferencePersistence: createTestLyricsPreferencePersistence(uiPreferences),
  } as unknown as ApplicationServices;
}

function track(): Track {
  return {
    id: "track-1",
    title: "Track",
    artist: "Artist",
    artistIds: ["artist-1"],
    album: "Album",
    coverUrl: "",
    duration: 180,
    liked: false,
    publishedAt: "2026-07-18T00:00:00.000Z",
  };
}

function pointerEvent(type: string, options: { pointerId: number; clientY: number; button?: number }): PointerEvent {
  const event = new MouseEvent(type, {
    bubbles: true,
    cancelable: true,
    button: options.button ?? 0,
    clientY: options.clientY,
  });
  Object.defineProperty(event, "pointerId", { value: options.pointerId });
  return event as PointerEvent;
}


function listenerCalls(spy: ReturnType<typeof vi.spyOn>, type: string): unknown[][] {
  return spy.mock.calls.filter(([eventType]) => eventType === type);
}

function installScrollMetrics(wrapper: VueWrapper): HTMLElement {
  const scroll = wrapper.get(".lyrics-scroll").element as HTMLElement;
  Object.defineProperty(scroll, "clientHeight", { configurable: true, value: 100 });
  Object.defineProperty(scroll, "scrollHeight", { configurable: true, value: 1_000 });
  scroll.getBoundingClientRect = () => rect(0, 100);
  wrapper.findAll(".lyric-line").forEach((line, index) => {
    line.element.getBoundingClientRect = () => rect(index * 80 - scroll.scrollTop, 80);
  });
  return scroll;
}

function rect(top: number, height: number): DOMRect {
  return {
    x: 0,
    y: top,
    width: 240,
    height,
    top,
    right: 240,
    bottom: top + height,
    left: 0,
    toJSON: () => ({}),
  } as DOMRect;
}
