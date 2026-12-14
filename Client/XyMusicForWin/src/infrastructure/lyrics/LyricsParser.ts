import type { LyricLine, LyricTiming, LyricWord, Lyrics } from "../../domain/music";
import { resolveLyricWordEnd } from "../../domain/lyricsTimeline";

export interface LyricResource {
  language: string;
  format: "LRC" | "PLAIN" | string;
  timing: LyricTiming;
  content: string;
  translation?: string | null;
  romanization?: string | null;
}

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
const RESIDUAL_WORD_MARKER = /<[^>]*(?:>|$)/;
const WORD_TIMESTAMP_START = /^[\t\v\f\r ]*<\d{1,3}:[0-5]\d(?:[.:]\d{1,3})?>/;
const METADATA_ONLY_LINE = /^[\t\v\f\r ]*(?:\[[A-Za-z][A-Za-z0-9_-]*:[^\[\]\r\n]*\][\t\v\f\r ]*)+$/;
const LRC_LINE_TAG = /\[[^\]\r\n]*\]/g;
const LRC_OFFSET_TAG = /\[offset:([+-]?\d+)\]/i;
const GO_TRIM_SPACE_START = /^[\u0009-\u000D\u0020\u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]+/;
const GO_TRIM_SPACE_END = /[\u0009-\u000D\u0020\u0085\u00A0\u1680\u2000-\u200A\u2028\u2029\u202F\u205F\u3000]+$/;
const SIGNED_LONG_MIN = -9_223_372_036_854_775_808n;
const SIGNED_LONG_MAX = 9_223_372_036_854_775_807n;
const SIGNED_LONG_MAX_SECONDS = Number(SIGNED_LONG_MAX) / 1_000;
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

  validateLrcAgainstDeclaredTiming(content, declaredTiming);
  const primaryOffsetSeconds = lrcOffsetSeconds(content);
  const baseLines = parseTimedLrc(content, declaredTiming, primaryOffsetSeconds);
  const withTranslation = attachTimedSecondaryTrack(baseLines, primaryOffsetSeconds, resource.translation, "translation");
  const lines = attachTimedSecondaryTrack(withTranslation, primaryOffsetSeconds, resource.romanization, "romanization");
  return {
    language: resource.language,
    synchronized: true,
    timing: declaredTiming,
    lines,
  };
}

function validateLrcAgainstDeclaredTiming(
  content: string,
  declaredTiming: LyricTiming,
): void {
  const contentTiming: LyricTiming = isCompleteWordTimedLrc(content) ? "WORD" : "LINE";
  if (declaredTiming !== contentTiming) throw new Error("Lyrics timing does not match lyrics content");
}

function isCompleteWordTimedLrc(content: string): boolean {
  let hasTimedLyricLine = false;
  for (const rawLine of content.split("\n")) {
    if (!goTrimSpace(rawLine)) continue;
    const prefix = rawLine.match(CONTRACT_LINE_TIMESTAMP_PREFIX)?.[0];
    if (prefix === undefined) {
      if (METADATA_ONLY_LINE.test(rawLine)) continue;
      return false;
    }
    const rawBody = goTrimSpace(rawLine.slice(prefix.length));
    if (!rawBody) continue;
    hasTimedLyricLine = true;
    const remaining = rawBody.replace(WORD_TIMESTAMP, "");
    if (!WORD_TIMESTAMP_START.test(rawBody)
        || RESIDUAL_WORD_MARKER.test(remaining)
        || !goTrimSpace(remaining)
        || !wordTimestampsAreNondecreasing(rawBody)) {
      return false;
    }
  }
  return hasTimedLyricLine;
}

function parseTiming(value: unknown): LyricTiming {
  if (value !== "LINE" && value !== "WORD") throw new Error("Lyrics timing is invalid");
  return value;
}

function parseTimedLrc(content: string, timing: LyricTiming, offsetSeconds: number): LyricLine[] {
  const lines: LyricLine[] = [];
  for (const rawLine of content.split("\n")) {
    const prefix = rawLine.match(DISPLAY_LINE_TIMESTAMP_PREFIX)?.[0];
    if (prefix === undefined) continue;
    const timestamps = [...prefix.matchAll(LINE_TIMESTAMP)];
    if (!timestamps.length) continue;
    const lineContent = rawLine.slice(prefix.length).replace(LRC_LINE_TAG, "");
    const parsedBody: { text: string; words?: LyricWord[] } = timing === "WORD"
      ? parseWordBody(lineContent)
      : { text: stripEnhancedTimestamps(lineContent) };
    if (!goTrimSpace(parsedBody.text)) continue;
    const baseLineTime = secondsOf(timestamps[0]!);
    for (const timestamp of timestamps) {
      const lineTime = secondsOf(timestamp);
      const lineShift = lineTime - baseLineTime;
      const words = parsedBody.words?.map((word) => ({
        ...word,
        time: applyLrcTiming(word.time, lineShift, offsetSeconds),
        ...(word.endTime === undefined
          ? {}
          : { endTime: applyLrcTiming(word.endTime, lineShift, offsetSeconds) }),
      }));
      lines.push({
        time: applyLrcOffset(lineTime, offsetSeconds),
        text: parsedBody.text,
        ...(words?.length ? { words } : {}),
      });
    }
  }
  lines.sort((left, right) => (left.time ?? 0) - (right.time ?? 0));
  if (timing === "WORD" && (!lines.length || lines.some((line) => !line.words?.length))) {
    throw new Error("Word-timed lyrics must contain word timestamps for every line");
  }
  return inferFinalWordEnds(lines);
}

function parseWordBody(body: string): { text: string; words?: LyricWord[] } {
  const markers = [...body.matchAll(WORD_TIMESTAMP)];
  if (!markers.length) return { text: stripEnhancedTimestamps(body) };
  if (goTrimSpace(body.slice(0, markers[0]!.index ?? 0))) {
    return { text: stripEnhancedTimestamps(body) };
  }

  const words: LyricWord[] = [];
  for (let index = 0; index < markers.length; index += 1) {
    const marker = markers[index]!;
    const start = (marker.index ?? 0) + marker[0].length;
    const end = markers[index + 1]?.index ?? body.length;
    const text = body.slice(start, end);
    if (!text) continue;
    const endMarker = markers[index + 1];
    const endTime = endMarker
      ? secondsOf(endMarker)
      : undefined;
    words.push({
      time: secondsOf(marker),
      ...(endTime === undefined ? {} : { endTime }),
      text,
    });
  }
  const text = words.map((word) => word.text).join("");
  return words.length && goTrimSpace(text)
    ? { text, words }
    : { text: stripEnhancedTimestamps(body) };
}

function inferFinalWordEnds(lines: LyricLine[]): LyricLine[] {
  return lines.map((line, index) => {
    const words = line.words;
    const lastWord = words?.[words.length - 1];
    if (!words?.length || !lastWord || lastWord.endTime !== undefined) return line;
    const endTime = resolveLyricWordEnd(lastWord, undefined, lines[index + 1]?.time);
    return {
      ...line,
      words: [...words.slice(0, -1), { ...lastWord, endTime }],
    };
  });
}

function wordTimestampsAreNondecreasing(body: string): boolean {
  let previous = -1;
  for (const marker of body.matchAll(WORD_TIMESTAMP)) {
    const current = millisecondsOf(marker);
    if (current < previous) return false;
    previous = current;
  }
  return true;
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
  primaryOffsetSeconds: number,
  rawSecondary: string | null | undefined,
  field: SecondaryTrackField,
): LyricLine[] {
  if (!rawSecondary || !lines.length) return lines;
  const normalized = normalizeContent(rawSecondary);
  if (!goTrimSpace(normalized)) return lines;
  const offsetSeconds = hasLrcOffsetTag(normalized) ? lrcOffsetSeconds(normalized) : primaryOffsetSeconds;
  const entries = parseTimedTranslationEntries(normalized, offsetSeconds);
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

function parseTimedTranslationEntries(content: string, offsetSeconds: number): TimedTranslationEntry[] {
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
        time: applyLrcOffset(secondsOf(timestamp), offsetSeconds),
        text,
      });
    }
  }
  entries.sort((left, right) => left.time - right.time);
  return entries;
}

function hasLrcOffsetTag(content: string): boolean {
  for (const line of content.split("\n")) {
    if (METADATA_ONLY_LINE.test(line) && LRC_OFFSET_TAG.test(line)) return true;
  }
  return false;
}

function lrcOffsetSeconds(content: string): number {
  for (const line of content.split("\n")) {
    if (!METADATA_ONLY_LINE.test(line)) continue;
    const match = line.match(LRC_OFFSET_TAG);
    if (!match?.[1]) continue;
    try {
      const milliseconds = BigInt(match[1]);
      if (milliseconds < SIGNED_LONG_MIN || milliseconds > SIGNED_LONG_MAX) return 0;
      return Number(milliseconds) / 1_000;
    } catch {
      return 0;
    }
  }
  return 0;
}

function applyLrcOffset(timeSeconds: number, offsetSeconds: number): number {
  if (offsetSeconds > 0) return Math.min(SIGNED_LONG_MAX_SECONDS, timeSeconds + offsetSeconds);
  if (offsetSeconds < 0) return Math.max(0, timeSeconds + offsetSeconds);
  return timeSeconds;
}

function applyLrcTiming(timeSeconds: number, lineShiftSeconds: number, offsetSeconds: number): number {
  return applyLrcOffset(Math.max(0, timeSeconds + lineShiftSeconds), offsetSeconds);
}

function stripEnhancedTimestamps(content: string): string {
  return content.replace(WORD_TIMESTAMP, "").trim();
}

function secondsOf(match: RegExpMatchArray): number {
  const fraction = match[3] ? Number(`0.${match[3].padEnd(3, "0").slice(0, 3)}`) : 0;
  return Number(match[1]) * 60 + Number(match[2]) + fraction;
}

function millisecondsOf(match: RegExpMatchArray): number {
  const fraction = match[3] ? Number(match[3].padEnd(3, "0")) : 0;
  return Number(match[1]) * 60_000 + Number(match[2]) * 1_000 + fraction;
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
