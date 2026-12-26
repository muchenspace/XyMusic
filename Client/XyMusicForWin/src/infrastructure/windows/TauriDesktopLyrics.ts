import { invoke, isTauri } from "@tauri-apps/api/core";
import { emitTo, listen } from "@tauri-apps/api/event";
import {
  DESKTOP_LYRICS_PROTOCOL_VERSION,
  type DesktopLyrics,
  type DesktopLyricsAction,
  type DesktopLyricsClock,
  type DesktopLyricsSnapshot,
  type DesktopLyricsStyle,
  type DesktopLyricsWindowState,
} from "../../application/ports/DesktopLyrics";
import { isHexColor } from "../../shared/color";
import { DESKTOP_LYRICS_EVENTS } from "../desktop/desktopLyricsEvents";
import type { DesktopLyricsFullscreenBehavior } from "../../application/ports/UserInterfacePreferences";

export class TauriDesktopLyrics implements DesktopLyrics {
  async getWindowState(): Promise<DesktopLyricsWindowState> {
    return isTauri()
      ? normalizeWindowState(await invoke<NativeDesktopLyricsWindowState>("get_desktop_lyrics_window_state"))
      : fallbackWindowState();
  }

  async setVisible(visible: boolean): Promise<DesktopLyricsWindowState> {
    return isTauri()
      ? normalizeWindowState(await invoke<NativeDesktopLyricsWindowState>("set_desktop_lyrics_visible", { visible }))
      : { ...fallbackWindowState(), requestedVisible: visible, visible };
  }

  async toggleVisible(): Promise<DesktopLyricsWindowState> {
    return isTauri()
      ? normalizeWindowState(await invoke<NativeDesktopLyricsWindowState>("toggle_desktop_lyrics_visible"))
      : fallbackWindowState();
  }

  async setLocked(locked: boolean): Promise<DesktopLyricsWindowState> {
    return isTauri()
      ? normalizeWindowState(await invoke<NativeDesktopLyricsWindowState>("set_desktop_lyrics_locked", { locked }))
      : { ...fallbackWindowState(), locked };
  }

  async setFullscreenBehavior(value: DesktopLyricsFullscreenBehavior): Promise<DesktopLyricsWindowState> {
    return isTauri()
      ? normalizeWindowState(await invoke<NativeDesktopLyricsWindowState>("set_desktop_lyrics_fullscreen_behavior", { behavior: value }))
      : { ...fallbackWindowState(), fullscreenBehavior: value };
  }

  async sendSnapshot(snapshot: DesktopLyricsSnapshot): Promise<void> {
    if (isTauri()) await emitTo(DESKTOP_LYRICS_WINDOW_LABEL, DESKTOP_LYRICS_EVENTS.state, snapshot);
  }

  async sendStyle(style: DesktopLyricsStyle): Promise<void> {
    if (isTauri()) await emitTo(DESKTOP_LYRICS_WINDOW_LABEL, DESKTOP_LYRICS_EVENTS.style, style);
  }

  async sendClock(clock: DesktopLyricsClock): Promise<void> {
    if (isTauri()) await emitTo(DESKTOP_LYRICS_WINDOW_LABEL, DESKTOP_LYRICS_EVENTS.clock, clock);
  }

  async onAction(listener: (action: DesktopLyricsAction) => void): Promise<() => void> {
    if (!isTauri()) return () => undefined;
    return listen<unknown>(DESKTOP_LYRICS_EVENTS.action, (event) => {
      if (isDesktopLyricsAction(event.payload)) listener(event.payload);
    });
  }

  async onWindowState(listener: (state: DesktopLyricsWindowState) => void): Promise<() => void> {
    if (!isTauri()) return () => undefined;
    return listen<NativeDesktopLyricsWindowState>(WINDOW_STATE_EVENT, (event) => listener(normalizeWindowState(event.payload)));
  }
}

function fallbackWindowState(): DesktopLyricsWindowState {
  return {
    revision: 0,
    requestedVisible: false,
    visible: false,
    locked: false,
    hiddenForFullscreen: false,
    fullscreenBehavior: "show",
  };
}

interface NativeDesktopLyricsWindowState {
  revision: number;
  requestedVisible: boolean;
  visible: boolean;
  locked: boolean;
  hiddenByFullscreen: boolean;
  fullscreenBehavior: DesktopLyricsFullscreenBehavior;
}

function normalizeWindowState(state: NativeDesktopLyricsWindowState): DesktopLyricsWindowState {
  return {
    revision: Number.isFinite(state.revision) ? Math.max(0, state.revision) : 0,
    requestedVisible: Boolean(state.requestedVisible),
    visible: Boolean(state.visible),
    locked: Boolean(state.locked),
    hiddenForFullscreen: Boolean(state.hiddenByFullscreen),
    fullscreenBehavior: state.fullscreenBehavior === "hide" ? "hide" : "show",
  };
}

function isDesktopLyricsAction(value: unknown): value is DesktopLyricsAction {
  if (!value || typeof value !== "object") return false;
  const payload = value as Record<string, unknown>;
  if (payload.version !== DESKTOP_LYRICS_PROTOCOL_VERSION || typeof payload.issuedAtMs !== "number" || !Number.isFinite(payload.issuedAtMs)) return false;
  if (payload.action === "lock") return payload.locked === true;
  if (payload.action === "set-font-scale") {
    return typeof payload.value === "number" && Number.isFinite(payload.value) && payload.value >= 0.75 && payload.value <= 1.5;
  }
  if (payload.action === "set-text-color" || payload.action === "set-highlight-color") {
    return isHexColor(payload.value);
  }
  return payload.action === "ready"
    || payload.action === "previous"
    || payload.action === "toggle-playback"
    || payload.action === "next"
    || payload.action === "close";
}

const DESKTOP_LYRICS_WINDOW_LABEL = "desktop-lyrics";
const WINDOW_STATE_EVENT = "desktop://lyrics-window-state";
