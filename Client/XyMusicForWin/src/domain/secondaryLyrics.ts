import type { LyricLine, Lyrics } from "./music";

export type SecondaryLyricsMode = "translation" | "romanization" | "off";
export type ActiveSecondaryTrack = "none" | "translation" | "romanization";

export function isSecondaryLyricsMode(value: unknown): value is SecondaryLyricsMode {
  return value === "translation" || value === "romanization" || value === "off";
}

export function hasLyricTranslation(lyrics: Lyrics | null | undefined): boolean {
  return Boolean(lyrics?.lines.some((line) => Boolean(line.translation?.trim())));
}

export function hasLyricRomanization(lyrics: Lyrics | null | undefined): boolean {
  return Boolean(lyrics?.lines.some((line) => Boolean(line.romanization?.trim())));
}

export function resolveActiveSecondaryTrack(
  mode: SecondaryLyricsMode,
  hasTranslation: boolean,
  hasRomanization: boolean,
): ActiveSecondaryTrack {
  if (mode === "off") return "none";
  if (mode === "translation") {
    if (hasTranslation) return "translation";
    if (hasRomanization) return "romanization";
    return "none";
  }
  if (hasRomanization) return "romanization";
  if (hasTranslation) return "translation";
  return "none";
}

export function resolveLyricsActiveSecondaryTrack(
  mode: SecondaryLyricsMode,
  lyrics: Lyrics | null | undefined,
): ActiveSecondaryTrack {
  return resolveActiveSecondaryTrack(
    mode,
    hasLyricTranslation(lyrics),
    hasLyricRomanization(lyrics),
  );
}

export function cycleSecondaryLyricsMode(
  mode: SecondaryLyricsMode,
  hasTranslation: boolean,
  hasRomanization: boolean,
): SecondaryLyricsMode {
  const active = resolveActiveSecondaryTrack(mode, hasTranslation, hasRomanization);
  if (hasTranslation && hasRomanization) {
    if (active === "translation") return "romanization";
    if (active === "romanization") return "off";
    return "translation";
  }
  if (hasTranslation) {
    return active === "translation" ? "off" : "translation";
  }
  if (hasRomanization) {
    return active === "romanization" ? "off" : "romanization";
  }
  if (mode === "translation") return "romanization";
  if (mode === "romanization") return "off";
  return "translation";
}

export function resolveSecondaryLyricText(
  line: LyricLine | null | undefined,
  activeTrack: ActiveSecondaryTrack,
): string | undefined {
  if (!line || activeTrack === "none") return undefined;
  const text = activeTrack === "translation" ? line.translation : line.romanization;
  return text?.trim() ? text : undefined;
}
