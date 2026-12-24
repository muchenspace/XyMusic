import { onScopeDispose, ref, type Ref } from "vue";
import { defineStore } from "pinia";
import type { Album, Playlist, SearchResults, SearchScope, Track } from "../../domain/music";
import type { FeedRequestOutcome, SearchProjection } from "../../application/services/HomeFeedService";
import { isConnectionFailure } from "../../application/errors/RequestFailure";
import { useApplicationServices } from "../services";
import { errorMessage } from "../utils/errorMessage";

export const useHomeStore = defineStore("home", () => {
  const { homeFeed } = useApplicationServices();
  const playlists = ref<Playlist[]>([]);
  const randomAlbums = ref<Album[]>([]);
  const randomTracks = ref<Track[]>([]);
  const search = ref("");
  const searchResults = ref<SearchResults | null>(null);
  const searchResultsQuery = ref("");
  const playlistsLoading = ref(false);
  const randomAlbumsLoading = ref(false);
  const randomTracksLoading = ref(false);
  const searching = ref(false);
  const searchLoadingScope = ref<SearchScope | null>(null);
  const playlistsError = ref("");
  const randomAlbumsError = ref("");
  const randomTracksError = ref("");
  const searchError = ref("");
  const favoriteOverrides = new Map<string, boolean>();
  const interrupted = new Set<Ref<string>>();
  let playlistsRevision = 0;

  function showFailure(target: Ref<string>, cause: unknown, fallback: string): void {
    if (isConnectionFailure(cause)) interrupted.add(target);
    else interrupted.delete(target);
    target.value = errorMessage(cause, fallback);
  }

  const projection: SearchProjection = {
    query: () => search.value.trim(),
    results: () => searchResults.value,
    resultsQuery: () => searchResultsQuery.value,
    applyResults: (results, query) => {
      searchResults.value = results;
      searchResultsQuery.value = query;
    },
    clearResults: () => {
      searchResults.value = null;
      searchResultsQuery.value = "";
    },
    setSearching: (value) => { searching.value = value; },
    setLoadingScope: (scope) => { searchLoadingScope.value = scope; },
    isSearching: () => searching.value,
    loadingScope: () => searchLoadingScope.value,
    showError: (cause, fallback) => showFailure(searchError, cause, fallback),
    clearError: () => { searchError.value = ""; },
    applyFavoriteOverrides: (tracks) => applyFavoriteOverrides(tracks),
  };

  async function load() {
    void loadRandomAlbums();
    void loadRandomTracks();
    await loadPlaylists();
  }

  async function loadPlaylists(): Promise<void> {
    const revision = ++playlistsRevision;
    playlistsLoading.value = true;
    playlistsError.value = "";
    const outcome = await homeFeed.loadPlaylists();
    if (outcome.kind === "stale" || revision !== playlistsRevision) return;
    if (outcome.kind === "success") playlists.value = outcome.value;
    else showFailure(playlistsError, outcome.cause, "歌单加载失败");
    playlistsLoading.value = false;
  }

  async function loadRandomSection<T>(
    target: Ref<T[]>,
    loadingRef: Ref<boolean>,
    errorRef: Ref<string>,
    fallbackError: string,
    fetchItems: () => Promise<FeedRequestOutcome<T[]>>,
    afterLoad?: (items: T[]) => void,
  ): Promise<string> {
    const hadItems = target.value.length > 0;
    loadingRef.value = true;
    errorRef.value = "";
    const outcome = await fetchItems();
    if (outcome.kind === "stale") return "";
    if (outcome.kind === "error") {
      if (!hadItems) showFailure(errorRef, outcome.cause, fallbackError);
      loadingRef.value = false;
      return hadItems ? errorMessage(outcome.cause, fallbackError) : "";
    }
    afterLoad?.(outcome.value);
    target.value = outcome.value;
    loadingRef.value = false;
    return "";
  }

  function loadRandomAlbums(): Promise<string> {
    return loadRandomSection(
      randomAlbums,
      randomAlbumsLoading,
      randomAlbumsError,
      "随机专辑加载失败",
      () => homeFeed.loadRandomAlbums(),
    );
  }

  function loadRandomTracks(): Promise<string> {
    return loadRandomSection(
      randomTracks,
      randomTracksLoading,
      randomTracksError,
      "随机歌曲加载失败",
      () => homeFeed.loadRandomTracks(),
      applyFavoriteOverrides,
    );
  }

  function updateSearch(value: string) {
    search.value = value;
    searchError.value = "";
    homeFeed.updateSearch(value, projection);
  }

  function retrySearch(): void {
    homeFeed.retrySearch(projection);
  }

  async function recoverConnection(searchActive: boolean): Promise<boolean> {
    if (randomAlbumsError.value && interrupted.has(randomAlbumsError)) void loadRandomAlbums();
    if (randomTracksError.value && interrupted.has(randomTracksError)) void loadRandomTracks();
    if (searchActive && searchError.value && interrupted.has(searchError)) retrySearch();
    if (!playlistsError.value || !interrupted.has(playlistsError)) return false;
    await loadPlaylists();
    return !playlistsLoading.value && !playlistsError.value;
  }

  async function loadMoreSearch(scope: SearchScope): Promise<void> {
    await homeFeed.loadMoreSearch(scope, projection);
  }

  function setFavorite(trackId: string, favorite: boolean) {
    favoriteOverrides.set(trackId, favorite);
    const update = (tracks: Track[]) => {
      const track = tracks.find((item) => item.id === trackId);
      if (track) track.liked = favorite;
    };
    update(randomTracks.value);
    if (searchResults.value) update(searchResults.value.tracks);
    homeFeed.updateCachedFavorites(trackId, favorite);
  }

  function setPlaylists(value: Playlist[]) {
    playlistsRevision += 1;
    playlistsError.value = "";
    playlistsLoading.value = false;
    playlists.value = [...value];
  }

  function reset() {
    playlistsRevision += 1;
    cancelPendingRequests();
    playlists.value = [];
    randomAlbums.value = [];
    randomTracks.value = [];
    search.value = "";
    searchResults.value = null;
    searchResultsQuery.value = "";
    playlistsLoading.value = false;
    randomAlbumsLoading.value = false;
    randomTracksLoading.value = false;
    searching.value = false;
    searchLoadingScope.value = null;
    playlistsError.value = "";
    randomAlbumsError.value = "";
    randomTracksError.value = "";
    searchError.value = "";
    homeFeed.clearSearchCache();
    favoriteOverrides.clear();
    interrupted.clear();
  }

  function cancelPendingRequests(): void {
    homeFeed.cancelPending();
  }

  onScopeDispose(cancelPendingRequests);

  function applyFavoriteOverrides(tracks: Track[]): void {
    for (const track of tracks) {
      const favorite = favoriteOverrides.get(track.id);
      if (favorite !== undefined) track.liked = favorite;
    }
  }

  return {
    playlists, playlistsLoading, playlistsError, randomAlbums, randomTracks, search, searchResults, searchResultsQuery,
    randomAlbumsLoading, randomTracksLoading, searching, searchLoadingScope, randomAlbumsError, randomTracksError, searchError,
    load, loadPlaylists, loadRandomAlbums, loadRandomTracks, updateSearch, retrySearch, recoverConnection, loadMoreSearch, setFavorite, setPlaylists, reset,
  };
});
