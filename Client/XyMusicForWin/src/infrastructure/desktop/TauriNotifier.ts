import { isTauri } from "@tauri-apps/api/core";
import { isPermissionGranted, requestPermission, sendNotification } from "@tauri-apps/plugin-notification";
import type { Notifier } from "../../application/ports/Notifier";

export class TauriNotifier implements Notifier {
  async notify(title: string, body: string): Promise<void> {
    if (!isTauri()) return;
    let granted = await isPermissionGranted();
    if (!granted) granted = await requestPermission() === "granted";
    if (granted) sendNotification({ title, body });
  }
}
