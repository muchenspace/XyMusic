import { randomUuid } from "@/utils/browser-crypto";
import { availableLocalStorage, writeLocalStorageItem } from "@/utils/storage";

export const ADMIN_AUTH_SYNC_STORAGE_KEY = "xymusic-admin-auth-sync";

export function observeAdminAuthChange(onChange: () => void): () => void {
  const listener = (event: StorageEvent) => {
    const storage = availableLocalStorage();
    if (event.key === ADMIN_AUTH_SYNC_STORAGE_KEY && storage && event.storageArea === storage) onChange();
  };
  window.addEventListener("storage", listener);
  return () => window.removeEventListener("storage", listener);
}

/** Notifies other tabs that this tab changed the admin authentication state. */
export function publishAdminAuthChange(): void {
  // Other tabs will still reconcile on their next authenticated request if storage is unavailable.
  writeLocalStorageItem(ADMIN_AUTH_SYNC_STORAGE_KEY, `${Date.now()}:${randomUuid()}`);
}
