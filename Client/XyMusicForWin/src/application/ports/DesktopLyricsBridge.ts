import {
  DESKTOP_LYRICS_PROTOCOL_VERSION,
  type DesktopLyricsAction,
  type DesktopLyricsClock,
  type DesktopLyricsSnapshot,
  type DesktopLyricsStyle,
  type DesktopLyricsTrack as ApplicationDesktopLyricsTrack,
} from "./DesktopLyrics";

export { DESKTOP_LYRICS_PROTOCOL_VERSION };

export type DesktopLyricsTrack = ApplicationDesktopLyricsTrack;
export type DesktopLyricsClockPayload = DesktopLyricsClock;
export type DesktopLyricsStatePayload = DesktopLyricsSnapshot;
export type DesktopLyricsStylePayload = DesktopLyricsStyle;
export type DesktopLyricsActionPayload = DesktopLyricsAction;

export type DesktopLyricsUnlisten = () => void;

/**
 * Application-facing event boundary between the main window and the
 * independently-mounted desktop lyrics presentation.
 */
export interface DesktopLyricsBridge {
  onState(listener: (state: DesktopLyricsStatePayload) => void): Promise<DesktopLyricsUnlisten>;
  onStyle(listener: (style: DesktopLyricsStylePayload) => void): Promise<DesktopLyricsUnlisten>;
  onClock(listener: (clock: DesktopLyricsClockPayload) => void): Promise<DesktopLyricsUnlisten>;
  emitAction(action: DesktopLyricsActionPayload): Promise<void>;
}

export function clockFromState(state: DesktopLyricsStatePayload): DesktopLyricsClockPayload {
  return {
    version: DESKTOP_LYRICS_PROTOCOL_VERSION,
    transportEpoch: state.transportEpoch,
    revision: state.revision,
    trackId: state.track?.id ?? state.lyrics?.trackId ?? null,
    isPlaying: state.isPlaying,
    positionSeconds: state.positionSeconds,
    anchoredAtMs: state.anchoredAtMs,
    positionDiscontinuityVersion: state.positionDiscontinuityVersion,
  };
}

export function createDesktopLyricsAction(
  action: "ready" | "previous" | "toggle-playback" | "next" | "close",
  issuedAtMs: number,
): DesktopLyricsActionPayload {
  return { version: DESKTOP_LYRICS_PROTOCOL_VERSION, action, issuedAtMs };
}

export function createDesktopLyricsLockAction(issuedAtMs: number): DesktopLyricsActionPayload {
  return {
    version: DESKTOP_LYRICS_PROTOCOL_VERSION,
    action: "lock",
    locked: true,
    issuedAtMs,
  };
}

export function createDesktopLyricsFontScaleAction(value: number, issuedAtMs: number): DesktopLyricsActionPayload {
  return {
    version: DESKTOP_LYRICS_PROTOCOL_VERSION,
    action: "set-font-scale",
    value,
    issuedAtMs,
  };
}

export function createDesktopLyricsColorAction(
  action: "set-text-color" | "set-highlight-color",
  value: string,
  issuedAtMs: number,
): DesktopLyricsActionPayload {
  return {
    version: DESKTOP_LYRICS_PROTOCOL_VERSION,
    action,
    value,
    issuedAtMs,
  };
}
