import { describe, expect, it } from "vitest";
import {
  createWordHighlightClip,
  localWordHighlightFragment,
  prepareWordHighlights,
  validateTimedWordText,
  wordHighlightClipPath,
  wordHighlightRects,
} from "../src/shared/lyrics/wordByWordLyric";

describe("word-by-word lyric layout", () => {
  it("accepts only contiguous timed words that cover the complete line", () => {
    const valid = validateTimedWordText("A e\u0301!", [
      { text: "A " },
      { text: "e\u0301" },
      { text: "!" },
    ]);
    expect(valid?.words.map((word) => [word.startOffset, word.endOffset])).toEqual([
      [0, 2],
      [2, 4],
      [4, 5],
    ]);
    expect(validateTimedWordText("A e\u0301!", [{ text: "A e" }, { text: "\u0301!" }])).toBeNull();
    expect(validateTimedWordText("A e\u0301!", [{ text: "A " }])).toBeNull();
    expect(validateTimedWordText("👨‍👩‍👧", [{ text: "👨" }, { text: "‍👩‍👧" }])).toBeNull();
  });

  it("reveals by measured advance and handles RTL fragments from the right", () => {
    const fragments = [
      { wordIndex: 0, x: 0, y: 0, width: 10, height: 20, rtl: false },
      { wordIndex: 0, x: 10, y: 0, width: 30, height: 20, rtl: false },
      { wordIndex: 1, x: 50, y: 0, width: 20, height: 20, rtl: true },
    ] as const;
    const runs = prepareWordHighlights(fragments);
    expect(runs.map(run => run.advance)).toEqual([40, 20]);
    expect(wordHighlightRects(runs, [0.5, 0.25])).toEqual([
      { x: 0, y: 0, width: 10, height: 20 },
      { x: 10, y: 0, width: 10, height: 20 },
      { x: 65, y: 0, width: 5, height: 20 },
    ]);
    expect(wordHighlightRects(runs, [0.25, 0])).toEqual([{ x: 0, y: 0, width: 10, height: 20 }]);
  });

  it("matches full clipping across wrapped and RTL words, non-contiguous fills and rewinds", () => {
    const runs = prepareWordHighlights([
      { wordIndex: 0, x: 0, y: 0, width: 13.75, height: 20, rtl: false },
      { wordIndex: 1, x: 13.75, y: 0, width: 26.25, height: 20, rtl: false },
      { wordIndex: 1, x: 31, y: 24, width: 9, height: 20, rtl: true },
      { wordIndex: 2, x: 0, y: 24, width: 31, height: 20, rtl: true },
      { wordIndex: 3, x: 0, y: 48, width: 12, height: 21, rtl: false },
    ]);
    const clip = createWordHighlightClip(runs);
    for (const progress of [
      [0, 0, 0, 0], [1, 0.3, 0, 0], [1, 0.9, 0, 0], [1, 1, 0.5, 0],
      [1, 1, 1, 0.62], [1, 1, 1, 1], [1, 0.2, 0.7, 1], [0, 0, 0, 0],
      [0.5, 0, 0, 0], [1, 1, 1, 1], [1, 1, 0, 0], [1, 1, 1, 0.99],
    ]) {
      expect(clip(progress)).toBe(wordHighlightClipPath(wordHighlightRects(runs, progress)));
    }
  });

  it("does not revisit completed graphemes for each word-fill frame", () => {
    let reads = 0;
    const runs = prepareWordHighlights([
      { wordIndex: 0, x: 0, y: 0, get width() { reads++; return 10; }, height: 20, rtl: false },
      { wordIndex: 1, x: 10, y: 0, width: 10, height: 20, rtl: false },
    ]);
    const clip = createWordHighlightClip(runs);
    clip([1, 0]);
    const initial = reads;
    for (let i = 1; i <= 144; i++) clip([1, i / 144]);
    expect(reads).toBe(initial);
  });

  it("converts transformed client rectangles back to local SVG coordinates", () => {
    expect(localWordHighlightFragment(
      2,
      { left: 124, top: 62, width: 36, height: 24 },
      { left: 100, top: 50, width: 240, height: 120 },
      200,
      100,
      true,
    )).toEqual({
      wordIndex: 2,
      x: 20,
      y: 10,
      width: 30,
      height: 20,
      rtl: true,
    });
  });

  it("merges contiguous same-line rectangles into minimal CSS clip-path subpaths", () => {
    expect(wordHighlightClipPath([])).toBe("");
    expect(wordHighlightClipPath([
      { x: 0, y: 0, width: 10, height: 20 },
      { x: 10, y: 0, width: 15, height: 20 },
      { x: 25, y: 0, width: 5.25, height: 20 },
    ])).toBe('path("M0 0H30.25V20H0Z")');
    expect(wordHighlightClipPath([
      { x: 40, y: 0, width: 10, height: 20 },
      { x: 30, y: 0, width: 10, height: 20 },
      { x: 0, y: 24, width: 12, height: 20 },
    ])).toBe('path("M30 0H50V20H30Z M0 24H12V44H0Z")');
  });
});
