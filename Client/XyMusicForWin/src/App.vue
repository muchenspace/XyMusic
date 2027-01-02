<script setup lang="ts">
import { computed, defineAsyncComponent, ref, watch } from "vue";
import AppSidebar from "./presentation/components/AppSidebar.vue";
import TopBar from "./presentation/components/TopBar.vue";
import PlaybackLayer from "./presentation/components/PlaybackLayer.vue";
import PlaybackHandoffCapsule from "./presentation/components/PlaybackHandoffCapsule.vue";
import MiniPlayer from "./presentation/components/MiniPlayer.vue";
import LoginView from "./presentation/components/LoginView.vue";
import JournalDialog from "./presentation/components/JournalDialog.vue";
import AlbumBackdropLayers from "./presentation/components/ui/AlbumBackdropLayers.vue";
import ToastHost from "./presentation/components/ui/ToastHost.vue";
import DesktopShell from "./presentation/layouts/DesktopShell.vue";
import { useMusicActions } from "./presentation/composables/useMusicActions";
import { useNavigationActions, type ScrollContainer } from "./presentation/composables/useNavigationActions";
import { usePlaylistActions } from "./presentation/composables/usePlaylistActions";
import { usePlaybackBackdrop } from "./presentation/composables/usePlaybackBackdrop";
import { usePlaybackCoverage } from "./presentation/composables/usePlaybackCoverage";
import { usePlaybackShortcuts } from "./presentation/composables/usePlaybackShortcuts";
import { useDesktopLyricsBridge } from "./presentation/composables/useDesktopLyricsBridge";
import { useSessionLifecycle } from "./presentation/composables/useSessionLifecycle";
import { useHandoffTransition } from "./presentation/composables/useHandoffTransition";
import { useWindowFullscreen } from "./presentation/composables/useWindowFullscreen";
import { useHomeStore } from "./presentation/stores/homeStore";
import { useDesktopLyricsStore } from "./presentation/stores/desktopLyricsStore";
import { useDesktopWindowStore } from "./presentation/stores/desktopWindowStore";
import { useLibraryStore } from "./presentation/stores/libraryStore";
import { useJournalStore } from "./presentation/stores/journalStore";
import { useLyricsStore } from "./presentation/stores/lyricsStore";
import { useNavigationStore } from "./presentation/stores/navigationStore";
import { usePlayerStore } from "./presentation/stores/playerStore";
import { useSessionStore } from "./presentation/stores/sessionStore";
import { useThemeStore } from "./presentation/stores/themeStore";
import { useToastStore } from "./presentation/stores/toastStore";

const SettingsView = defineAsyncComponent(() => import("./presentation/components/SettingsView.vue"));
const MemoriesView = defineAsyncComponent(() => import("./presentation/views/MemoriesView.vue"));
const DiscoverView = defineAsyncComponent(() => import("./presentation/views/DiscoverView.vue"));
const SearchView = defineAsyncComponent(() => import("./presentation/views/SearchView.vue"));
const loadCollection = () => import("./presentation/views/CollectionView.vue");
const loadTracks = () => import("./presentation/views/TracksView.vue");
const loadPlaylists = () => import("./presentation/views/PlaylistsView.vue");
const CollectionView = defineAsyncComponent(loadCollection);
const TracksView = defineAsyncComponent(loadTracks);
const PlaylistsView = defineAsyncComponent(loadPlaylists);
const PlaylistDialog = defineAsyncComponent(() => import("./presentation/components/PlaylistDialog.vue"));
const AddToPlaylistDialog = defineAsyncComponent(() => import("./presentation/components/AddToPlaylistDialog.vue"));
const QueuePanel = defineAsyncComponent(() => import("./presentation/components/QueuePanel.vue"));

const home = useHomeStore();
const desktopLyrics = useDesktopLyricsStore();
const desktopWindow = useDesktopWindowStore();
const library = useLibraryStore();
const lyrics = useLyricsStore();
const navigation = useNavigationStore();
const player = usePlayerStore();
const session = useSessionStore();
const journal = useJournalStore();
const journalOwner = computed(() => JSON.stringify([session.serverConfig, session.session?.user.id]));
watch(journalOwner, () => { journal.draft = null; });
const theme = useThemeStore();
const playbackBackdrop = usePlaybackBackdrop({
  theme: () => theme.theme,
  mode: () => theme.playerBackdropMode,
});
const windowBackdrop = computed(() =>
  theme.windowBackdropEnabled && session.session && !session.restoring
    ? playbackBackdrop.player.value
    : undefined,
);
const toast = useToastStore();
const shell = ref<ScrollContainer | null>(null);

theme.initialize();
void desktopLyrics.initialize();
useDesktopLyricsBridge();
usePlaybackShortcuts();
const windowFullscreen = useWindowFullscreen();

const {
  currentEntry,
  detailOpen,
  currentLibraryView,
  activeTrackViewCopy,
  updateSearch,
  navigate,
  openAlbum,
  openArtist,
  openPlaylist,
  goBack,
  goForward,
  restoreScroll,
} = useNavigationActions(shell);

const {
  actionError,
  albumPlayLoadingId,
  playlistPlayLoadingId,
  play,
  playAt,
  playVisible,
  playDiscoveryTrack,
  playAlbum,
  playPlaylist,
  toggleFavorite,
  reportActionError,
  clearActionError,
} = useMusicActions();

const {
  playlistDialogOpen,
  editingPlaylist,
  dialogBusy,
  dialogError,
  addTrack,
  addDialogError,
  addPlaylists,
  addPlaylistsLoading,
  addPlaylistsRetryAvailable,
  addPlaylistsHasMore,
  newPlaylist,
  editPlaylist,
  savePlaylist,
  deletePlaylist,
  openAddToPlaylist,
  closeAddToPlaylist,
  loadMoreAddPlaylists,
  retryAddPlaylists,
  addToPlaylist,
  removeEntry,
  removeEntries,
  moveEntry,
  reorderEntries,
  resetDialogs,
} = usePlaylistActions(reportActionError);

const {
  logout, logoutAll, updateProfile, uploadAvatar, switchServer,
  handoffMode, setHandoffMode, handoffCandidate, beforeHandoffEnter, afterHandoffEnter, acceptHandoff, dismissHandoff,
} = useSessionLifecycle(resetDialogs, clearActionError);
const playbackLayer = ref<InstanceType<typeof PlaybackLayer>>();
const lyricsSurfaceOpaque = ref(false);
const backgroundInert = usePlaybackCoverage(
  () => player.lyricsOpen && Boolean(player.currentTrack) && !desktopWindow.miniMode,
  () => player.queueOpen,
);
watch(() => player.currentTrack, (track) => {
  if (!track) lyricsSurfaceOpaque.value = false;
});
const {
  snapshot: capsuleSnapshot, busy: handoffBusy, opening: handoffOpening, resume: resumeHandoff,
} = useHandoffTransition(handoffCandidate, acceptHandoff, () => playbackLayer.value?.handoffTarget());
const lyricsTextColor = computed(() => lyrics.colors[theme.theme].textColor);
const lyricsHighlightColor = computed(() => lyrics.colors[theme.theme].highlightColor);
// Reuse only the three top-level lists backed by the library and home stores.
// Detail, search and editing views still belong to a single history entry.
const libraryTab = computed(() => {
  const entry = currentEntry.value;
  if (entry.kind !== "library") return null;
  return entry.view === "discover" || entry.view === "recent" || entry.view === "favorites" ? entry.view : null;
});
const pageLoading = computed(() => currentEntry.value.kind !== "search" && library.loading);
// Load the requested view alongside its first API page, while the skeleton is visible.
watch(currentEntry, entry => {
  if (!pageLoading.value) return;
  const load = detailOpen.value ? loadCollection
    : entry.kind === "library" && entry.view === "playlists" ? loadPlaylists : loadTracks;
  void load().catch(() => {
    // The async component owns error reporting when mounted.
  });
});
const initialPageError = computed(() => {
  if (currentEntry.value.kind === "search") return home.searchError && !home.searchResults ? home.searchError : "";
  if (!library.error || !library.retryAvailable) return "";
  if (detailOpen.value) return library.tracks.length || library.selectedPlaylist ? "" : library.error;
  if (currentLibraryView.value === "playlists") return library.playlists.length ? "" : library.error;
  if (currentLibraryView.value === "recent" || currentLibraryView.value === "favorites") return library.tracks.length ? "" : library.error;
  return "";
});
const visibleTab = computed(() => pageLoading.value || initialPageError.value ? null : libraryTab.value);
const visiblePageError = computed(() => {
  if (currentEntry.value.kind === "search") return home.searchError;
  return library.error || actionError.value;
});
const pageRetryAvailable = computed(() => {
  if (currentEntry.value.kind === "search") return Boolean(home.searchError);
  return Boolean(library.error && library.retryAvailable);
});
const effectiveAlbumPlayLoadingId = computed(() => (
  albumPlayLoadingId.value || (player.loading ? (player.activeAlbumId ?? "") : "")
));
const effectivePlaylistPlayLoadingId = computed(() => (
  playlistPlayLoadingId.value || (player.loading ? (player.activePlaylistId ?? "") : "")
));
const detailPlayAllLoading = computed(() => {
  if (currentEntry.value.kind === "album") return effectiveAlbumPlayLoadingId.value === currentEntry.value.album.id;
  if (currentEntry.value.kind === "playlist") return effectivePlaylistPlayLoadingId.value === currentEntry.value.playlist.id;
  return false;
});
// Queue membership changes much less often than playback position or selection.
const playlistMatchesQueue = computed(() => {
  if (!library.selectedPlaylist) return false;
  const tracks = library.tracks;
  return player.queue.length === tracks.length && player.queue.every((track, index) => track.id === tracks[index]?.id);
});
const currentPlaylistEntryId = computed(() => playlistMatchesQueue.value
  ? library.selectedPlaylist?.entries[player.currentIndex]?.id
  : undefined);

// Keep each overlay mounted after its first use so its leave transition and
// focus restoration can finish without loading all three chunks on sign-in.
const queueMounted = computed<boolean>(mounted => mounted || player.queueOpen);
const editorMounted = computed<boolean>(mounted => mounted || playlistDialogOpen.value);
const pickerMounted = computed<boolean>(mounted => mounted || Boolean(addTrack.value));

function retryCurrentPage(): void {
  clearActionError();
  if (currentEntry.value.kind === "search") {
    home.retrySearch();
    return;
  }
  if (library.retryAvailable) void library.retry();
}

async function refreshRandomAlbums(): Promise<void> {
  const message = await home.loadRandomAlbums();
  if (message) toast.show(message, "error", 4800);
}

async function refreshRandomTracks(): Promise<void> {
  const message = await home.loadRandomTracks();
  if (message) toast.show(message, "error", 4800);
}

async function retryHomePlaylists(): Promise<void> {
  await home.loadPlaylists();
  if (library.activeView !== "playlists" && !library.playlists.length && !home.playlistsError) {
    library.setPlaylists(home.playlists);
  }
}

function playCurrentCollection(): void {
  const firstTrack = library.tracks[0];
  if (!firstTrack) return;
  if (currentEntry.value.kind === "album") {
    void playAlbum(currentEntry.value.album, { tracks: [...library.tracks], nextCursor: library.detailNextCursor });
    return;
  }
  if (currentEntry.value.kind === "playlist" && library.selectedPlaylist) {
    void playPlaylist(library.selectedPlaylist, { tracks: [...library.tracks], nextCursor: library.detailNextCursor });
    return;
  }
  play(firstTrack, library.tracks);
}

function playCurrentCollectionTrack(index: number): void {
  if (currentEntry.value.kind === "album") {
    playAt(library.tracks, index, { kind: "album", id: currentEntry.value.album.id });
    return;
  }
  if (currentEntry.value.kind === "playlist") {
    playAt(library.tracks, index, { kind: "playlist", id: currentEntry.value.playlist.id });
    return;
  }
  playAt(library.tracks, index);
}

</script>

<template>
  <MiniPlayer v-if="desktopWindow.miniMode && session.session" :fullscreen="windowFullscreen" :theme="theme.theme"
    :backdrop="playbackBackdrop.player.value" @favorite="toggleFavorite" />
  <div v-else class="window-shell" :class="{ 'has-album-backdrop': windowBackdrop, 'handoff-opening': handoffOpening, 'lyrics-opaque': lyricsSurfaceOpaque }" :style="lyricsSurfaceOpaque ? undefined : windowBackdrop?.style">
    <AlbumBackdropLayers v-if="!lyricsSurfaceOpaque" :backdrop-style="windowBackdrop?.style" :drift="windowBackdrop?.drift" :instant="handoffOpening" />
    <TopBar
      :inert="backgroundInert || undefined"
      :show-history="Boolean(session.session)"
      :can-go-back="navigation.canGoBack"
      :can-go-forward="navigation.canGoForward"
      :fullscreen="windowFullscreen"
      @back="goBack"
      @forward="goForward"
    />
    <div class="window-content">
      <div v-if="session.restoring" class="loading-shell fullscreen" aria-label="正在恢复登录状态"><span></span><span></span><span></span></div>
      <LoginView v-else-if="!session.session" />
      <DesktopShell v-else ref="shell" :has-player="Boolean(player.currentTrack)" :content-covered="backgroundInert">
        <template #sidebar>
          <AppSidebar
            :fullscreen="windowFullscreen"
            :inert="backgroundInert || undefined"
            :user="session.session.user"
            :active="currentEntry.kind === 'search' ? 'search' : navigation.activeView"
            :playlists="library.playlists"
            :search="home.search"
            :searching="home.searching"
            @update:search="updateSearch"
            @navigate="navigate"
            @playlist="openPlaylist"
            @create-playlist="newPlaylist"
            @logout="logout"
          />
        </template>

        <div :key="libraryTab ? journalOwner : `view-${currentEntry.id}`" :class="{ 'page-content': !pageLoading && !initialPageError }">
          <div v-if="pageLoading" key="loading" class="loading-shell" aria-label="正在加载内容"><span></span><span></span><span></span></div>
          <div v-else-if="initialPageError" key="page-error" class="page-error"><p role="alert">{{ initialPageError }}</p><button class="primary-button" type="button" @click="retryCurrentPage">重试</button></div>
          <div v-else-if="visiblePageError" class="inline-error inline-error--action"><p role="alert">{{ visiblePageError }}</p><button v-if="pageRetryAvailable" type="button" class="bare-button" @click="retryCurrentPage">重试</button></div>

          <KeepAlive v-if="libraryTab" :max="3">
            <DiscoverView
              v-if="visibleTab === 'discover'"
              :playlists="home.playlists"
              :playlists-loading="home.playlistsLoading"
              :playlists-error="home.playlistsError"
              :random-albums="home.randomAlbums"
              :random-tracks="home.randomTracks"
              :random-albums-loading="home.randomAlbumsLoading"
              :random-tracks-loading="home.randomTracksLoading"
              :random-albums-error="home.randomAlbumsError"
              :random-tracks-error="home.randomTracksError"
              :album-play-loading-id="effectiveAlbumPlayLoadingId"
              :playlist-play-loading-id="effectivePlaylistPlayLoadingId"
              :current-playlist-id="player.activePlaylistId"
              :current-album-id="player.activeAlbumId"
              :current-id="player.currentTrack?.id"
              :is-playing="player.isPlaying"
              @play-album="playAlbum"
              @open-album="openAlbum"
              @play-track="playDiscoveryTrack"
              @toggle="player.toggle"
              @favorite="toggleFavorite"
              @add="openAddToPlaylist"
              @play-playlist="playPlaylist"
              @open-playlist="openPlaylist"
              @retry-random-albums="home.loadRandomAlbums"
              @retry-random-tracks="home.loadRandomTracks"
              @retry-playlists="retryHomePlaylists"
              @refresh-random-albums="refreshRandomAlbums"
              @refresh-random-tracks="refreshRandomTracks"
            />
            <TracksView
              v-else-if="visibleTab"
              :key="visibleTab"
              :title="activeTrackViewCopy.title"
              :description="activeTrackViewCopy.description"
              :tracks="library.visibleTracks"
              :current-id="player.currentTrack?.id"
              :is-playing="player.isPlaying"
              :sort="currentLibraryView === 'favorites' ? library.favoriteSort : undefined"
              :error="library.error"
              :has-more="Boolean(library.nextCursor)"
              :loading-more="library.loadingMore"
              :page-key="library.nextCursor"
              @play="playVisible"
              @toggle="player.toggle"
              @favorite="toggleFavorite"
              @add="openAddToPlaylist"
              @change-sort="library.changeSort"
              @load-more="library.loadMore"
            />
          </KeepAlive>
          <template v-else-if="!pageLoading && !initialPageError">
            <SearchView
              v-if="currentEntry.kind === 'search'"
              :query="currentEntry.query"
              :results-query="home.searchResultsQuery"
              :results="home.searchResults"
               :searching="home.searching"
              :loading-more="home.searchLoadingScope"
              :album-play-loading-id="effectiveAlbumPlayLoadingId"
              :current-album-id="player.activeAlbumId"
              :current-id="player.currentTrack?.id"
              :is-playing="player.isPlaying"
              @play-track="playVisible"
              @toggle="player.toggle"
              @favorite="toggleFavorite"
              @add="openAddToPlaylist"
              @play-album="playAlbum"
              @open-album="openAlbum"
              @open-artist="openArtist"
              @load-more="home.loadMoreSearch"
            />

            <CollectionView
              v-else-if="detailOpen"
              :heading="library.heading"
              :tracks="library.tracks"
              :entries="library.selectedPlaylist?.entries"
              :playlist="library.selectedPlaylist"
              :album="currentEntry.kind === 'album' ? currentEntry.album : null"
              :artist="currentEntry.kind === 'artist' ? currentEntry.artist : null"
              :current-id="player.currentTrack?.id"
              :current-entry-id="currentPlaylistEntryId"
              :is-playing="player.isPlaying"
              :playlist-busy="library.playlistMutating"
              :play-all-loading="detailPlayAllLoading"
              :error="library.error"
              :reorder-disabled="Boolean(library.detailNextCursor)"
              :has-more="Boolean(library.detailNextCursor)"
              :loading-more="library.detailLoadingMore"
              :page-key="library.detailNextCursor"
              @back="goBack"
              @play-all="playCurrentCollection"
              @edit-playlist="editPlaylist"
              @play="(_track, index) => playCurrentCollectionTrack(index)"
              @toggle="player.toggle"
              @favorite="toggleFavorite"
              @add="openAddToPlaylist"
              @remove="removeEntry"
              @remove-selected="removeEntries"
              @move="moveEntry"
              @reorder="reorderEntries"
              @load-more="library.loadMoreCollection"
            />

            <MemoriesView
              v-else-if="currentLibraryView === 'journal' || currentLibraryView === 'memories'"
              :key="`${journalOwner}-${currentLibraryView}`"
              :view="currentLibraryView"
              @open-artist="openArtist"
              @open-album="openAlbum"
              @ready="restoreScroll(currentEntry)"
            />
            <SettingsView
              v-else-if="currentLibraryView === 'settings'"
              :user="session.session.user"
              :server-config="session.serverConfig"
              :crossfade-seconds="player.crossfadeSeconds"
              :notifications-enabled="player.notificationsEnabled"
              :handoff-mode="handoffMode"
              :theme="theme.theme"
              :theme-preference="theme.preference"
              :window-backdrop-enabled="theme.windowBackdropEnabled"
              :player-bar-backdrop-enabled="theme.playerBarBackdropEnabled"
              :player-backdrop-mode="theme.playerBackdropMode"
              :lyrics-font-scale="lyrics.fontScale"
              :lyrics-text-color="lyricsTextColor"
              :lyrics-highlight-color="lyricsHighlightColor"
              :desktop-lyrics-visible="desktopLyrics.visible"
              :desktop-lyrics-locked="desktopLyrics.locked"
              :desktop-lyrics-fullscreen-behavior="desktopLyrics.fullscreenBehavior"
              :desktop-lyrics-font-scale="desktopLyrics.fontScale"
              :desktop-lyrics-text-color="desktopLyrics.textColor"
              :desktop-lyrics-highlight-color="desktopLyrics.highlightColor"
              :lyrics-secondary-mode="lyrics.secondaryLyricsMode"
              :saving-profile="session.savingProfile"
              :uploading-avatar="session.uploadingAvatar"
              :switching-server="session.switchingServer"
              :error="session.error"
              @update:crossfade-seconds="player.crossfadeSeconds = $event"
              @update:notifications-enabled="player.notificationsEnabled = $event"
              @update:handoff-mode="setHandoffMode"
              @update:theme-preference="theme.setPreference"
              @update:window-backdrop-enabled="theme.setWindowBackdropEnabled"
              @update:player-bar-backdrop-enabled="theme.setPlayerBarBackdropEnabled"
              @update:player-backdrop-mode="theme.setPlayerBackdropMode"
              @update:lyrics-font-scale="lyrics.setFontScale"
              @update:lyrics-text-color="lyrics.setTextColor(theme.theme, $event)"
              @update:lyrics-highlight-color="lyrics.setHighlightColor(theme.theme, $event)"
              @flush-lyrics-preferences="lyrics.flushPreferences"
              @update:desktop-lyrics-visible="desktopLyrics.setVisible"
              @update:desktop-lyrics-locked="desktopLyrics.setLocked"
              @update:desktop-lyrics-fullscreen-behavior="desktopLyrics.setFullscreenBehavior"
              @update:desktop-lyrics-font-scale="desktopLyrics.setFontScale"
              @update:desktop-lyrics-text-color="desktopLyrics.setTextColor"
              @update:desktop-lyrics-highlight-color="desktopLyrics.setHighlightColor"
              @update:lyrics-secondary-mode="lyrics.setSecondaryLyricsMode"
              @update-profile="updateProfile"
              @upload-avatar="uploadAvatar"
              @switch-server="switchServer"
              @logout="logout"
              @logout-all="logoutAll"
            />

            <PlaylistsView
              v-else-if="currentLibraryView === 'playlists'"
              :playlists="library.playlists"
              :sort="library.playlistSort"
              :play-loading-id="effectivePlaylistPlayLoadingId"
              :current-playlist-id="player.activePlaylistId"
              :is-playing="player.isPlaying"
              :error="library.error"
              :has-more="Boolean(library.nextCursor)"
              :loading-more="library.loadingMore"
              :page-key="library.nextCursor"
              @open="openPlaylist"
              @play="playPlaylist"
              @toggle="player.toggle"
              @edit="editPlaylist"
              @delete="deletePlaylist"
              @create="newPlaylist"
              @change-sort="library.changeSort"
              @load-more="library.loadMore"
            />
          </template>
        </div>
        <template #player>
          <PlaybackLayer
            ref="playbackLayer"
            :handoff-opening="handoffOpening"
            :fullscreen="windowFullscreen"
            :backdrop="playbackBackdrop.player.value"
            :player-bar-backdrop-enabled="theme.playerBarBackdropEnabled"
            @favorite="toggleFavorite"
            @update:opaque="lyricsSurfaceOpaque = $event"
          />
        </template>
        <template #overlays>
          <JournalDialog :backdrop="playbackBackdrop.player.value" :window-backdrop="windowBackdrop" />
          <div v-if="queueMounted" class="queue-backdrop" :class="{ 'has-album-backdrop': playbackBackdrop.player.value }">
            <Transition name="queue" appear>
              <div v-if="player.queueOpen && playbackBackdrop.player.value" class="queue-colors" aria-hidden="true">
                <AlbumBackdropLayers :backdrop-style="playbackBackdrop.player.value.style" :drift="playbackBackdrop.player.value.drift" />
              </div>
            </Transition>
            <QueuePanel />
          </div>
          <PlaylistDialog v-if="editorMounted" :open="playlistDialogOpen" :playlist="editingPlaylist" :busy="dialogBusy" :error="dialogError" @close="playlistDialogOpen = false" @save="savePlaylist" />
          <AddToPlaylistDialog v-if="pickerMounted" :track="addTrack" :playlists="addPlaylists" :busy="dialogBusy" :loading="addPlaylistsLoading" :retry-available="addPlaylistsRetryAvailable" :has-more="addPlaylistsHasMore" :error="addDialogError" @close="closeAddToPlaylist" @load-more="loadMoreAddPlaylists" @retry="retryAddPlaylists" @select="addToPlaylist" />
        </template>
      </DesktopShell>
    </div>
  </div>
  <ToastHost :toasts="toast.messages" @dismiss="toast.dismiss" />
  <Transition
    v-if="session.session"
    name="handoff"
    :css="!handoffBusy"
    appear
    @before-enter="beforeHandoffEnter"
    @after-enter="afterHandoffEnter"
    @before-leave="$event.setAttribute('inert', '')"
  >
    <PlaybackHandoffCapsule
      v-if="capsuleSnapshot"
      :key="`${capsuleSnapshot.pauseId}:${capsuleSnapshot.revision}`"
      :snapshot="capsuleSnapshot"
      :busy="handoffBusy"
      :opening="handoffOpening"
      @accept="resumeHandoff"
      @dismiss="dismissHandoff"
    />
  </Transition>
</template>
