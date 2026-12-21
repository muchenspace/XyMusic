import { bootstrapDesktopLyricsApp } from "./desktop-lyrics";
import { TauriDesktopLyricsWindowPlacement } from "./infrastructure/windows/TauriDesktopLyricsWindowPlacement";
import { TauriDesktopLyricsEventBridge } from "./infrastructure/desktop/TauriDesktopLyricsEventBridge";

export function bootstrapDesktopLyricsWindow(target: string) {
  return bootstrapDesktopLyricsApp(target, {
    bridge: new TauriDesktopLyricsEventBridge(),
    placement: new TauriDesktopLyricsWindowPlacement(),
  });
}
