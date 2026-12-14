import { describe, expect, it } from "vitest";
import {
  cycleSecondaryLyricsMode,
  resolveActiveSecondaryTrack,
  resolveSecondaryLyricText,
} from "../src/domain/secondaryLyrics";

describe("secondary lyrics domain state machine", () => {
  it("resolves active track according to preference and available tracks", () => {
    expect(resolveActiveSecondaryTrack("translation", false, false)).toBe("none");
    expect(resolveActiveSecondaryTrack("translation", true, false)).toBe("translation");
    expect(resolveActiveSecondaryTrack("translation", false, true)).toBe("romanization");
    expect(resolveActiveSecondaryTrack("translation", true, true)).toBe("translation");

    expect(resolveActiveSecondaryTrack("romanization", false, false)).toBe("none");
    expect(resolveActiveSecondaryTrack("romanization", true, false)).toBe("translation");
    expect(resolveActiveSecondaryTrack("romanization", false, true)).toBe("romanization");
    expect(resolveActiveSecondaryTrack("romanization", true, true)).toBe("romanization");

    expect(resolveActiveSecondaryTrack("off", true, true)).toBe("none");
  });

  it("cycles dual-track lyrics through translation -> romanization -> off -> translation", () => {
    expect(cycleSecondaryLyricsMode("translation", true, true)).toBe("romanization");
    expect(cycleSecondaryLyricsMode("romanization", true, true)).toBe("off");
    expect(cycleSecondaryLyricsMode("off", true, true)).toBe("translation");
  });

  it("toggles single-track lyrics without redundant intermediate states", () => {
    expect(cycleSecondaryLyricsMode("translation", true, false)).toBe("off");
    expect(cycleSecondaryLyricsMode("romanization", true, false)).toBe("off");
    expect(cycleSecondaryLyricsMode("off", true, false)).toBe("translation");

    expect(cycleSecondaryLyricsMode("translation", false, true)).toBe("off");
    expect(cycleSecondaryLyricsMode("romanization", false, true)).toBe("off");
    expect(cycleSecondaryLyricsMode("off", false, true)).toBe("romanization");
  });

  it("resolves at most one secondary line per lyric row", () => {
    const line = { time: 1, text: "夢ならば", translation: "要是这是场梦", romanization: "yu me na ra ba" };
    expect(resolveSecondaryLyricText(line, "translation")).toBe("要是这是场梦");
    expect(resolveSecondaryLyricText(line, "romanization")).toBe("yu me na ra ba");
    expect(resolveSecondaryLyricText(line, "none")).toBeUndefined();
  });
});
