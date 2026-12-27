import type { SecondaryLyricsMode } from "../../domain/secondaryLyrics";

export type ThemePreference = "dark" | "light" | "system";
export type PlayerBackdropMode = "theme" | "static" | "dynamic";
export const DEFAULT_PLAYER_BACKDROP_MODE: PlayerBackdropMode = "dynamic";
export type DesktopLyricsFullscreenBehavior = "show" | "hide";
export type LyricsColorScheme = "dark" | "light";

export const DEFAULT_DESKTOP_LYRICS_TEXT_COLOR = "#f4f5f7";
export const DEFAULT_DESKTOP_LYRICS_HIGHLIGHT_COLOR = "#cf9437";
export const DEFAULT_PLAYBACK_LYRICS_COLORS = {
  dark: { textColor: "#8e98a3", highlightColor: "#d7e6f3" },
  light: { textColor: "#626a74", highlightColor: "#1b4269" },
} as const satisfies Record<LyricsColorScheme, LyricsColors>;

export interface LyricsColors {
  textColor: string;
  highlightColor: string;
}

export interface LyricsPreferencesSnapshot {
  fontScale: number;
  secondaryLyricsMode: SecondaryLyricsMode;
  colors: Record<LyricsColorScheme, LyricsColors>;
}

export interface DesktopLyricsPreferencesSnapshot {
  visible: boolean;
  locked: boolean;
  fullscreenBehavior: DesktopLyricsFullscreenBehavior;
  fontScale: number;
  textColor: string;
  highlightColor: string;
}

export interface UserInterfacePreferences {
  readTheme(): ThemePreference;
  writeTheme(value: ThemePreference): void;
  readWindowBackdropEnabled(): boolean;
  writeWindowBackdropEnabled(enabled: boolean): void;
  readPlayerBarBackdropEnabled(): boolean;
  writePlayerBarBackdropEnabled(enabled: boolean): void;
  readPlayerBackdropMode(): PlayerBackdropMode;
  writePlayerBackdropMode(mode: PlayerBackdropMode): void;
  readLyrics(): LyricsPreferencesSnapshot;
  writeLyricsFontScale(value: number): void;
  writeLyricsSecondaryMode(mode: SecondaryLyricsMode): void;
  writeLyricsTextColor(scheme: LyricsColorScheme, value: string): void;
  writeLyricsHighlightColor(scheme: LyricsColorScheme, value: string): void;
  readDesktopLyrics(): DesktopLyricsPreferencesSnapshot;
  writeDesktopLyricsVisible(visible: boolean): void;
  writeDesktopLyricsLocked(locked: boolean): void;
  writeDesktopLyricsFullscreenBehavior(value: DesktopLyricsFullscreenBehavior): void;
  writeDesktopLyricsFontScale(value: number): void;
  writeDesktopLyricsTextColor(value: string): void;
  writeDesktopLyricsHighlightColor(value: string): void;
}
