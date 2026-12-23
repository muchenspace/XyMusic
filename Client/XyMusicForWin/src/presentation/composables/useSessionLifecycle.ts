import { computed, onMounted, onUnmounted, ref, shallowRef, watch } from "vue";
import type { PlaybackHandoffMode, PlaybackSnapshot } from "../../application/ports/PlaybackSnapshotRepository";
import type { ServerConfig } from "../../application/ports/SessionRepository";
import { useHomeStore } from "../stores/homeStore";
import { useLibraryStore } from "../stores/libraryStore";
import { useLyricsStore } from "../stores/lyricsStore";
import { useDesktopLyricsStore } from "../stores/desktopLyricsStore";
import { useDesktopWindowStore } from "../stores/desktopWindowStore";
import { useNavigationStore } from "../stores/navigationStore";
import { usePlayerStore } from "../stores/playerStore";
import { useSessionStore } from "../stores/sessionStore";
import { useToastStore } from "../stores/toastStore";
import { useApplicationServices } from "../services";
import { errorMessage } from "../utils/errorMessage";

export function useSessionLifecycle(resetDialogs: () => void, clearActionError: () => void) {
  const services = useApplicationServices();
  const home = useHomeStore();
  const library = useLibraryStore();
  const lyrics = useLyricsStore();
  const desktopLyrics = useDesktopLyricsStore();
  const desktopWindow = useDesktopWindowStore();
  const navigation = useNavigationStore();
  const player = usePlayerStore();
  const session = useSessionStore();
  const toast = useToastStore();
  const handoff = services.playbackHandoff;
  const handoffMode = ref<PlaybackHandoffMode>(handoff.preference);
  const handoffCandidate = shallowRef<PlaybackSnapshot | null>(null);
  const sessionOwner = computed(() => session.session
    ? services.session.sessionOwnerKey(session.serverConfig, session.session.user.id)
    : null);
  const entering = new WeakMap<Element, PlaybackSnapshot>();
  let attachedOwner: string | null = null;
  let foreground = false;

  function setHandoffMode(mode: PlaybackHandoffMode): void {
    try {
      handoff.setMode(mode);
      handoffMode.value = mode;
    } catch {
      toast.show("无法保存跨设备续播设置", "error", 4800);
    }
  }

  // Rely on native window focus combined with document visibility rather than
  // WebView2's document.hasFocus(), which can report false on cold startup.
  function isForeground(): boolean {
    return !document.hidden && desktopWindow.focused;
  }

  function syncForeground(): void {
    if (!isForeground()) {
      leaveForeground();
      return;
    }
    if (foreground || !attachedOwner || attachedOwner !== sessionOwner.value) return;
    foreground = true;
    void handoff.check();
    if (navigation.current.kind === "library" && navigation.current.view === "recent") void library.refreshRecent();
  }

  function leaveForeground(): void {
    if (!foreground) return;
    foreground = false;
    handoff.dismiss();
  }

  function beforeHandoffEnter(element: Element): void {
    const snapshot = handoffCandidate.value;
    if (snapshot) entering.set(element, snapshot);
  }

  function afterHandoffEnter(element: Element): void {
    const snapshot = entering.get(element);
    entering.delete(element);
    if (!snapshot || !element.isConnected || snapshot !== handoffCandidate.value
      || !foreground || attachedOwner !== sessionOwner.value) return;
    if (!isForeground()) {
      leaveForeground();
      return;
    }
    handoff.markPresented(snapshot);
  }

  watch(() => desktopWindow.focused, () => {
    syncForeground();
  });

  watch(
    [() => player.currentTrack?.id, () => player.lyricsOpen || desktopLyrics.visible],
    ([trackId, visible], [previousId]) => {
      if (trackId !== previousId) lyrics.reset();
      if (trackId && visible) void lyrics.ensureLoaded(trackId);
    },
  );

  watch(sessionOwner, async (ownerKey) => {
    attachedOwner = null;
    foreground = false;
    handoff.detach();
    services.playbackSession.clearGrants();
    if (!ownerKey) { resetApplicationState(false); return; }
    navigation.reset();
    player.restoreState(ownerKey);
    handoff.attach(ownerKey, (snapshot) => { handoffCandidate.value = snapshot; });
    attachedOwner = ownerKey;
    syncForeground();
    await home.load();
    syncHomePlaylists(ownerKey);
  });

  function syncHomePlaylists(ownerKey: string): void {
    if (sessionOwner.value !== ownerKey) return;
    if (library.activeView !== "playlists" && !library.playlists.length && !home.playlistsError) {
      library.setPlaylists(home.playlists);
    }
  }

  // Retry only reads interrupted by the network, never edits or playback commands.
  async function recoverConnection(): Promise<void> {
    const ownerKey = attachedOwner;
    if (!ownerKey || ownerKey !== sessionOwner.value) return;
    const searchActive = navigation.current.kind === "search";
    if (!searchActive && library.retryAvailable) void library.retry(true);
    if (player.currentTrack && (player.lyricsOpen || desktopLyrics.actuallyVisible)) {
      lyrics.recoverConnection(player.currentTrack.id);
    }
    if (await home.recoverConnection(searchActive)) syncHomePlaylists(ownerKey);
  }

  onMounted(() => {
    document.addEventListener("visibilitychange", syncForeground);
    window.addEventListener("online", recoverConnection);
    void session.restore();
  });
  onUnmounted(() => {
    document.removeEventListener("visibilitychange", syncForeground);
    window.removeEventListener("online", recoverConnection);
    handoff.detach();
  });

  async function logout(): Promise<void> {
    handoff.dismiss();
    player.clearPersistedState();
    try {
      const result = await session.logout();
      if (result?.warning) toast.show(result.warning, "warning", 6200);
    }
    catch (cause) { toast.show(errorMessage(cause, "退出登录失败"), "error", 4800); }
  }

  function logoutAll(): void {
    if (!window.confirm("确定退出所有设备？其他设备也需要重新登录。")) return;
    handoff.dismiss();
    player.clearPersistedState();
    void session.logoutAll()
      .then((result) => { if (result?.warning) toast.show(result.warning, "warning", 6200); })
      .catch((cause) => {
        toast.show(errorMessage(cause, "本机已退出，但其他设备可能仍保持登录"), "error", 5200);
      });
  }

  async function updateProfile(input: { displayName: string; bio: string | null }): Promise<void> {
    await session.updateProfile(input);
    if (!session.error) toast.show("个人资料已保存", "success");
  }

  async function uploadAvatar(file: File): Promise<void> {
    await session.uploadAvatar(file);
    if (!session.error) toast.show("头像已更新", "success");
  }

  async function switchServer(server: ServerConfig): Promise<void> {
    if (!window.confirm("切换服务器将退出当前账号，并清除旧服务器的播放队列、音乐库、搜索和歌词缓存。是否继续？")) return;
    try {
      handoff.dismiss();
      player.clearPersistedState();
      const result = await session.switchServer(server);
      resetApplicationState(true);
      if (result?.warning) toast.show(result.warning, "warning", 6200);
    } catch (cause) {
      toast.show(errorMessage(cause, "切换服务器失败"), "error", 5200);
    }
  }

  function resetApplicationState(clearPersistentLyrics: boolean): void {
    void services.desktopWindowController.resetMiniMode();
    player.reset();
    clearPersistentLyrics ? lyrics.clearServerCache() : lyrics.reset();
    clearPersistentLyrics ? services.artworkPalette?.clear() : services.artworkPalette?.cancel();
    home.reset();
    library.reset();
    navigation.reset();
    toast.clear();
    resetDialogs();
    clearActionError();
  }

  return {
    logout, logoutAll, updateProfile, uploadAvatar, switchServer,
    handoffMode, setHandoffMode, handoffCandidate, beforeHandoffEnter, afterHandoffEnter,
    acceptHandoff: () => handoff.accept(),
    dismissHandoff: () => handoff.ignore(),
  };
}
