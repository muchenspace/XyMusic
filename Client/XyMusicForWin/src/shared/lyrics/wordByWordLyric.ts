import type { LyricWord } from "../../domain/music";
import { lyricGraphemeRanges, type LyricGraphemeRange } from "../../domain/lyricsTimeline";

export interface TimedWordTextRange {
  wordIndex: number;
  startOffset: number;
  endOffset: number;
  graphemes: readonly LyricGraphemeRange[];
}

export interface ValidatedTimedWordText {
  text: string;
  words: readonly TimedWordTextRange[];
}

export interface WordHighlightFragment {
  wordIndex: number;
  x: number;
  y: number;
  width: number;
  height: number;
  rtl: boolean;
}

export interface WordHighlightRect {
  x: number;
  y: number;
  width: number;
  height: number;
}

export interface LyricClientRect {
  left: number;
  top: number;
  width: number;
  height: number;
}

/**
 * Creates UTF-16 ranges for a line only when the timestamps describe its
 * visible text exactly. DOM Range also uses UTF-16 offsets, so the result can
 * be passed to layout measurement without splitting combining characters.
 */
export function validateTimedWordText(
  text: string,
  words: readonly Pick<LyricWord, "text">[] | undefined,
): ValidatedTimedWordText | null {
  if (!words?.length || words.some((word) => typeof word.text !== "string")) return null;
  if (words.map((word) => word.text).join("") !== text) return null;

  // A timed-word boundary is only safe when it lands on an extended grapheme
  // boundary in the complete line. This rejects an otherwise matching split
  // such as `e` + combining acute, which would make the overlay drift from the
  // glyph layout.
  const graphemes = lyricGraphemeRanges(text);
  let cursor = 0;
  let offset = 0;
  const ranges: TimedWordTextRange[] = [];
  for (const [wordIndex, word] of words.entries()) {
    const startOffset = offset;
    offset += word.text.length;
    const first = cursor;
    while (cursor < graphemes.length && graphemes[cursor]!.endOffset <= offset) cursor++;
    if (offset !== 0 && graphemes[cursor - 1]?.endOffset !== offset) return null;
    ranges.push({
      wordIndex,
      startOffset,
      endOffset: offset,
      graphemes: graphemes.slice(first, cursor),
    });
  }
  return { text, words: ranges };
}

export interface WordHighlightRun {
  readonly wordIndex: number;
  readonly fragments: WordHighlightFragment[];
  advance: number;
}

/** The DOM measurement visits fragments in word order. Group them once per layout. */
export function prepareWordHighlights(fragments: readonly WordHighlightFragment[]): WordHighlightRun[] {
  const runs: WordHighlightRun[] = [];
  let run: WordHighlightRun | undefined;
  for (const fragment of fragments) {
    if (run?.wordIndex !== fragment.wordIndex) {
      run = { wordIndex: fragment.wordIndex, fragments: [], advance: 0 };
      runs.push(run);
    }
    run.fragments.push(fragment);
    run.advance += fragment.width;
  }
  return runs;
}

type AppendRect = (rects: WordHighlightRect[], x: number, y: number, width: number, height: number) => void;

function appendRun(
  rects: WordHighlightRect[],
  run: WordHighlightRun,
  progress: number,
  append: AppendRect,
): void {
  let remaining = run.advance * progress;
  for (const fragment of run.fragments) {
    if (remaining <= 0 || fragment.width <= 0 || fragment.height <= 0) break;
    const width = Math.min(fragment.width, remaining);
    const x = fragment.rtl ? fragment.x + fragment.width - width : fragment.x;
    append(rects, x, fragment.y, width, fragment.height);
    remaining -= fragment.width;
  }
}

export function wordHighlightRects(
  runs: readonly WordHighlightRun[],
  progresses: readonly number[],
): readonly WordHighlightRect[] {
  const rects: WordHighlightRect[] = [];
  for (const run of runs) appendRun(rects, run, clampedProgress(progresses[run.wordIndex]), appendRect);
  return rects;
}

function appendRect(rects: WordHighlightRect[], x: number, y: number, width: number, height: number): void {
  rects.push({ x, y, width, height });
}

const MERGE_TOLERANCE_PX = 0.5;

function appendMerged(rects: WordHighlightRect[], x: number, y: number, width: number, height: number): void {
  if (width <= 0 || height <= 0) return;
  const previous = rects[rects.length - 1];
  if (previous
    && Math.abs(previous.y - y) <= MERGE_TOLERANCE_PX
    && Math.abs(previous.height - height) <= MERGE_TOLERANCE_PX
    && x <= previous.x + previous.width + MERGE_TOLERANCE_PX
    && x + width + MERGE_TOLERANCE_PX >= previous.x) {
    const left = Math.min(previous.x, x);
    const top = Math.min(previous.y, y);
    previous.width = Math.max(previous.x + previous.width, x + width) - left;
    previous.height = Math.max(previous.y + previous.height, y + height) - top;
    previous.x = left;
    previous.y = top;
    return;
  }
  appendRect(rects, x, y, width, height);
}

function segment(rect: WordHighlightRect): string {
  const x = formatClipCoord(rect.x);
  const y = formatClipCoord(rect.y);
  const right = formatClipCoord(rect.x + rect.width);
  const bottom = formatClipCoord(rect.y + rect.height);
  return `M${x} ${y}H${right}V${bottom}H${x}Z`;
}

function clipPath(fixed: string, tail: readonly WordHighlightRect[]): string {
  let path = fixed;
  for (const rect of tail) path += (path ? " " : "") + segment(rect);
  return path ? `path("${path}")` : "";
}

export function wordHighlightClipPath(rects: readonly WordHighlightRect[]): string {
  const merged: WordHighlightRect[] = [];
  for (const rect of rects) appendMerged(merged, rect.x, rect.y, rect.width, rect.height);
  return clipPath("", merged);
}

/**
 * The completed prefix only grows during normal playback. Keep its last rectangle
 * open so a partially sung word can still merge with it in either text direction.
 * Each measurement owns one cache, including when a line is wrapped differently.
 */
export function createWordHighlightClip(runs: readonly WordHighlightRun[]): (progresses: readonly number[]) => string {
  const prefix: WordHighlightRect[] = [];
  const tail: WordHighlightRect[] = [];
  let completed = 0;
  let fixed = "";
  let settled = "";

  return (progresses) => {
    let count = 0;
    while (count < runs.length && clampedProgress(progresses[runs[count]!.wordIndex]) === 1) count++;
    if (count !== completed) {
      if (count < completed) {
        prefix.length = 0;
        completed = 0;
        fixed = "";
      }
      const firstOpen = Math.max(0, prefix.length - 1);
      while (completed < count) appendRun(prefix, runs[completed++]!, 1, appendMerged);
      for (let i = firstOpen; i < prefix.length - 1; i++) fixed += (fixed ? " " : "") + segment(prefix[i]!);
      const last = prefix[prefix.length - 1];
      settled = last ? clipPath(fixed, [last]) : "";
    }

    tail.length = 0;
    for (let i = count; i < runs.length; i++) {
      const run = runs[i]!;
      const fraction = clampedProgress(progresses[run.wordIndex]);
      if (!fraction) continue;
      if (!tail.length && prefix.length) tail.push({ ...prefix[prefix.length - 1]! });
      appendRun(tail, run, fraction, appendMerged);
    }
    return tail.length ? clipPath(fixed, tail) : settled;
  };
}

function formatClipCoord(value: number): string {
  return String(Number(value.toFixed(2)));
}

/** Restores DOM Range screen coordinates to the lyric element's pre-transform layout space. */
export function localWordHighlightFragment(
  wordIndex: number,
  fragmentRect: LyricClientRect,
  rootRect: LyricClientRect,
  layoutWidth: number,
  layoutHeight: number,
  rtl: boolean,
): WordHighlightFragment {
  const scaleX = layoutScale(rootRect.width, layoutWidth);
  const scaleY = layoutScale(rootRect.height, layoutHeight);
  return {
    wordIndex,
    x: (fragmentRect.left - rootRect.left) / scaleX,
    y: (fragmentRect.top - rootRect.top) / scaleY,
    width: fragmentRect.width / scaleX,
    height: fragmentRect.height / scaleY,
    rtl,
  };
}

function clampedProgress(value: number | undefined): number {
  return Number.isFinite(value) ? Math.max(0, Math.min(1, value!)) : 0;
}

function layoutScale(renderedSize: number, layoutSize: number): number {
  const scale = renderedSize / layoutSize;
  return Number.isFinite(scale) && scale > 0 ? scale : 1;
}
