import type { CancellationSignal } from "../../application/ports/Cancellation";
import type { LyricLine, LyricTiming, LyricWord, Lyrics } from "../../domain/music";
import { resolveLyricWordEnd } from "../../domain/lyricsTimeline";

export interface LyricResource {
  language: string;
  format: "LRC" | "PLAIN" | string;
  timing: LyricTiming;
  offsetTenths: number;
  content: string;
  translation?: string | null;
  romanization?: string | null;
}

export type LyricsDecoder = (trackId: string, resource: LyricResource, signal?: CancellationSignal) => Promise<Lyrics | null>;

interface ParsedResource {
  language: string;
  lines: LyricLine[];
  synchronized: boolean;
  timing: LyricTiming;
}

interface TimedTranslationEntry {
  time: number;
  text: string;
}

const LINE_TIMESTAMP = /\[(\d{1,3}):([0-5]\d)(?:[.:](\d{1,3}))?\]/g;
const CONTRACT_LINE_TIMESTAMP_PREFIX = /^[\t\v\f\r ]*(?:\[\d{1,3}:[0-5]\d(?:[.:]\d{1,3})?\][\t\v\f\r ]*)+/;
const DISPLAY_LINE_TIMESTAMP_PREFIX = /^[\s\u0085\uFEFF]*(?:\[\d{1,3}:[0-5]\d(?:[.:]\d{1,3})?\][\s\u0085\uFEFF]*)+/;
const WORD_TIMESTAMP = /<(\d{1,3}):([0-5]\d)(?:[.:](\d{1,3}))?>/g;
const METADATA_ONLY_LINE = /^[\t\v\f\r ]*(?:\[[A-Za-z][A-Za-z0-9_-]*:[^\[\]\r\n]*\][\t\v\f\r ]*)+$/;
const LRC_LINE_TAG = /\[[^\]\r\n]*\]/g;
const GO_TRIM_SPACE_START = /^[\u0009-\u000D\u0020\u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]+/;
const GO_TRIM_SPACE_END = /[\u0009-\u000D\u0020\u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]+$/;
const TRANSLATION_PLACEHOLDER = /^\/+$/;
const TRANSLATION_EXACT_TOLERANCE_SECONDS = 0.025;
const TRANSLATION_NEAREST_TOLERANCE_SECONDS = 0.35;

export function buildLyrics(trackId: string, resource: LyricResource | null): Lyrics | null {
  if (!resource) return null;
  const content = normalizeContent(resource.content);
  const parsed = parseResource(resource, content);
  if (!goTrimSpace(content)) return null;
  return {
    trackId,
    lines: parsed.lines,
    source: parsed.language || "und",
    synchronized: parsed.synchronized,
    timing: parsed.timing,
  };
}

function parsePlainLyrics(content: string): LyricLine[] {
  return content.split("\n")
    .map(goTrimSpace)
    .filter(Boolean)
    .map((text) => ({ time: null, text }));
}

function parseResource(resource: LyricResource, content: string): ParsedResource {
  const format = resource.format;
  const declaredTiming = parseTiming(resource.timing);
  if (!Number.isSafeInteger(resource.offsetTenths) || (format === "PLAIN" && resource.offsetTenths !== 0)) {
    throw new Error("Lyrics offset is invalid");
  }
  if (format !== "LRC" && format !== "PLAIN") throw new Error("Lyrics format is invalid");
  if (format === "PLAIN") {
    if (declaredTiming !== "LINE") throw new Error("Plain lyrics must use LINE timing");
    const baseLines = parsePlainLyrics(content);
    const withTranslation = attachPlainSecondaryTrack(baseLines, resource.translation, "translation");
    const lines = attachPlainSecondaryTrack(withTranslation, resource.romanization, "romanization");
    return {
      language: resource.language,
      synchronized: false,
      timing: declaredTiming,
      lines,
    };
  }

  const baseLines = parseTimedLrc(content, declaredTiming);
  const withTranslation = attachTimedSecondaryTrack(baseLines, resource.translation, "translation");
  const aligned = attachTimedSecondaryTrack(withTranslation, resource.romanization, "romanization");
  finalizeTimeline(aligned, resource.offsetTenths);
  return {
    language: resource.language,
    synchronized: true,
    timing: declaredTiming,
    lines: aligned,
  };
}

function parseTiming(value: unknown): LyricTiming {
  if (value !== "LINE" && value !== "WORD") throw new Error("Lyrics timing is invalid");
  return value;
}

function parseTimedLrc(content: string, timing: LyricTiming): LyricLine[] {
  const rows = content.split("\n");
  const lines: LyricLine[] = [];
  const wordTimed = scanWordTiming(rows, timing === "WORD" ? lines : undefined);
  if (wordTimed !== (timing === "WORD")) throw new Error("Lyrics timing does not match lyrics content");
  if (timing === "LINE") {
    for (const row of rows) {
      const prefix = row.match(DISPLAY_LINE_TIMESTAMP_PREFIX)?.[0];
      if (!prefix) continue;
      const text = stripEnhancedTimestamps(row.slice(prefix.length).replace(LRC_LINE_TAG, ""));
      if (goTrimSpace(text)) appendTimedLine(lines, prefix, text);
    }
  } else if (!lines.length) {
    throw new Error("Word-timed lyrics must contain word timestamps for every line");
  }
  lines.sort((left, right) => (left.time ?? 0) - (right.time ?? 0));
  return lines;
}

// The server classifies the raw document. Only a declared WORD resource needs
// the parsed intervals. LINE classification stops at the first ordinary line.
function scanWordTiming(rows: readonly string[], output?: LyricLine[]): boolean {
  let hasWords = false;
  for (const row of rows) {
    const prefix = row.match(CONTRACT_LINE_TIMESTAMP_PREFIX)?.[0];
    if (!prefix) {
      if (!goTrimSpace(row) || METADATA_ONLY_LINE.test(row)) continue;
      return false;
    }
    const body = row.slice(prefix.length).replace(GO_TRIM_SPACE_START, "");
    if (!body) continue;
    const parsed = parseWordBody(body);
    if (!parsed) return false;
    hasWords = true;
    if (!output) continue;
    // Inline tags participate in contract validation but not in display text.
    const visible = body.includes("[") ? parseWordBody(body.replace(LRC_LINE_TAG, "")) : parsed;
    if (visible) appendTimedLine(output, prefix, visible.text, visible.words);
  }
  return hasWords;
}

function parseWordBody(body: string): { text: string; words: LyricWord[] } | null {
  if (!body.startsWith("<")) return null;
  WORD_TIMESTAMP.lastIndex = 0;
  const first = WORD_TIMESTAMP.exec(body);
  if (!first || first.index !== 0) return null;
  let time = secondsOf(first);
  let start = WORD_TIMESTAMP.lastIndex;
  let text = "";
  const words: LyricWord[] = [];
  for (let next = WORD_TIMESTAMP.exec(body); next; next = WORD_TIMESTAMP.exec(body)) {
    const endTime = secondsOf(next);
    if (endTime < time) return null;
    if (next.index > start) {
      const part = body.slice(start, next.index);
      text += part;
      words.push({ time, endTime, text: part });
    }
    time = endTime;
    start = WORD_TIMESTAMP.lastIndex;
  }
  if (start < body.length) {
    const part = body.slice(start);
    text += part;
    words.push({ time, text: part });
  }
  return text.includes("<") || !goTrimSpace(text) ? null : { text, words };
}

function appendTimedLine(lines: LyricLine[], prefix: string, text: string, words?: LyricWord[]): void {
  LINE_TIMESTAMP.lastIndex = 0;
  const first = LINE_TIMESTAMP.exec(prefix);
  if (!first) throw new Error("Missing lyric timestamp");
  const base = secondsOf(first);
  lines.push(words ? { time: base, text, words } : { time: base, text });
  // Only repeated timestamps need another independently shifted word list.
  for (let next = LINE_TIMESTAMP.exec(prefix); next; next = LINE_TIMESTAMP.exec(prefix)) {
    const time = secondsOf(next);
    const line: LyricLine = { time, text };
    if (words) {
      const delta = time - base;
      line.words = words.map(word => {
        const copy: LyricWord = { time: Math.max(0, word.time + delta), text: word.text };
        if (word.endTime !== undefined) copy.endTime = Math.max(0, word.endTime + delta);
        return copy;
      });
    }
    lines.push(line);
  }
}

type SecondaryTrackField = "translation" | "romanization";

function attachPlainSecondaryTrack(
  lines: LyricLine[],
  rawSecondary: string | null | undefined,
  field: SecondaryTrackField,
): LyricLine[] {
  if (!rawSecondary || !lines.length) return lines;
  const normalized = normalizeContent(rawSecondary);
  const secondaryLines = normalized.split("\n")
    .map(goTrimSpace)
    .filter((text) => text.length > 0 && !TRANSLATION_PLACEHOLDER.test(text));
  if (secondaryLines.length !== lines.length) return lines;
  return lines.map((line, index) => ({ ...line, [field]: secondaryLines[index] }));
}

function attachTimedSecondaryTrack(
  lines: LyricLine[],
  rawSecondary: string | null | undefined,
  field: SecondaryTrackField,
): LyricLine[] {
  if (!rawSecondary || !lines.length) return lines;
  const normalized = normalizeContent(rawSecondary);
  if (!goTrimSpace(normalized)) return lines;
  const entries = parseTimedTranslationEntries(normalized);
  if (!entries.length) return lines;

  const matched: Array<string | undefined> = new Array(lines.length).fill(undefined);
  const usedEntry: boolean[] = new Array(entries.length).fill(false);

  // Pass 1: exact / rounding matches (<= 25ms) preserve exact alignment and duplicate timestamps.
  for (let entryIndex = 0; entryIndex < entries.length; entryIndex += 1) {
    const entry = entries[entryIndex]!;
    let bestLineIndex = -1;
    let bestDelta = Number.POSITIVE_INFINITY;
    for (let lineIndex = 0; lineIndex < lines.length; lineIndex += 1) {
      if (matched[lineIndex] !== undefined) continue;
      const lineTime = lines[lineIndex]!.time;
      if (lineTime === null) continue;
      const delta = Math.abs(lineTime - entry.time);
      if (delta <= TRANSLATION_EXACT_TOLERANCE_SECONDS && delta < bestDelta - 1e-6) {
        bestDelta = delta;
        bestLineIndex = lineIndex;
      }
    }
    if (bestLineIndex >= 0) {
      matched[bestLineIndex] = entry.text;
      usedEntry[entryIndex] = true;
    }
  }

  // Pass 2: bounded nearest match (<= 350ms) absorbs minor cross-track drift without crossing neighbors.
  for (let entryIndex = 0; entryIndex < entries.length; entryIndex += 1) {
    if (usedEntry[entryIndex]) continue;
    const entry = entries[entryIndex]!;
    let bestLineIndex = -1;
    let bestDelta = Number.POSITIVE_INFINITY;
    for (let lineIndex = 0; lineIndex < lines.length; lineIndex += 1) {
      if (matched[lineIndex] !== undefined) continue;
      const lineTime = lines[lineIndex]!.time;
      if (lineTime === null) continue;
      const delta = Math.abs(lineTime - entry.time);
      if (delta <= TRANSLATION_NEAREST_TOLERANCE_SECONDS && delta < bestDelta - 1e-6) {
        bestDelta = delta;
        bestLineIndex = lineIndex;
      }
    }
    if (bestLineIndex < 0) continue;
    let closerNeighborExists = false;
    for (let otherIndex = 0; otherIndex < lines.length; otherIndex += 1) {
      if (otherIndex === bestLineIndex) continue;
      const otherTime = lines[otherIndex]!.time;
      if (otherTime === null) continue;
      if (Math.abs(otherTime - entry.time) < bestDelta - 0.001) {
        closerNeighborExists = true;
        break;
      }
    }
    if (closerNeighborExists) continue;
    matched[bestLineIndex] = entry.text;
    usedEntry[entryIndex] = true;
  }

  return lines.map((line, index) => (
    matched[index] !== undefined ? { ...line, [field]: matched[index] } : line
  ));
}

function parseTimedTranslationEntries(content: string): TimedTranslationEntry[] {
  const entries: TimedTranslationEntry[] = [];
  for (const rawLine of content.split("\n")) {
    const prefix = rawLine.match(DISPLAY_LINE_TIMESTAMP_PREFIX)?.[0];
    if (prefix === undefined) continue;
    const timestamps = [...prefix.matchAll(LINE_TIMESTAMP)];
    if (!timestamps.length) continue;
    const text = stripEnhancedTimestamps(rawLine.slice(prefix.length).replace(LRC_LINE_TAG, ""));
    if (!goTrimSpace(text) || TRANSLATION_PLACEHOLDER.test(text)) continue;
    for (const timestamp of timestamps) {
      entries.push({
        time: secondsOf(timestamp),
        text,
      });
    }
  }
  entries.sort((left, right) => left.time - right.time);
  return entries;
}

// This timeline is still private to the parser. Work backwards so every inferred
// word end is bounded by the already shifted start of the following line.
function finalizeTimeline(lines: LyricLine[], offsetTenths: number): void {
  const offset = offsetTenths / 10;
  for (let i = lines.length - 1; i >= 0; i--) {
    const line = lines[i]!;
    if (offset && line.time !== null) line.time = Math.max(0, line.time + offset);
    if (!line.words?.length) continue;
    if (offset) {
      for (const word of line.words) {
        word.time = Math.max(0, word.time + offset);
        if (word.endTime !== undefined) word.endTime = Math.max(0, word.endTime + offset);
      }
    }
    const last = line.words[line.words.length - 1]!;
    last.endTime ??= resolveLyricWordEnd(last, undefined, lines[i + 1]?.time);
  }
}

function stripEnhancedTimestamps(content: string): string {
  return content.replace(WORD_TIMESTAMP, "").trim();
}

function secondsOf(match: RegExpMatchArray): number {
  const fraction = match[3];
  const milliseconds = fraction ? Number(fraction.padEnd(3, "0")) : 0;
  return Number(match[1]) * 60 + Number(match[2]) + milliseconds / 1000;
}

function goTrimSpace(value: string): string {
  return value.replace(GO_TRIM_SPACE_START, "").replace(GO_TRIM_SPACE_END, "");
}

function normalizeContent(value: string): string {
  const normalizedLineEndings = value.replace(/\r\n/g, "\n").replace(/\r/g, "\n");
  return normalizedLineEndings.startsWith("\uFEFF")
    ? normalizedLineEndings.slice(1)
    : normalizedLineEndings;
}
