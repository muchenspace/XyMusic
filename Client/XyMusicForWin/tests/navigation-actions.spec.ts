import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { mount } from "@vue/test-utils";
import { defineComponent, h, nextTick, ref } from "vue";
import { createPinia, disposePinia } from "pinia";
import { describe, expect, it, vi } from "vitest";
import type { CatalogUseCases } from "../src/application/use-cases/CatalogUseCases";
import { PlaylistUseCases } from "../src/application/use-cases/PlaylistUseCases";
import { LibraryBrowserService } from "../src/application/services/LibraryBrowserService";
import type { Album, Track } from "../src/domain/music";
import { useNavigationActions, type ScrollContainer } from "../src/presentation/composables/useNavigationActions";
import { applicationServicesKey } from "../src/presentation/services";
import { useNavigationStore } from "../src/presentation/stores/navigationStore";

function setupNavigation(catalog: Pick<CatalogUseCases, "artistTracksPage" | "albumTracksPage">) {
  const scrollElement = document.createElement("div");
  const shell = ref<ScrollContainer | null>({ scrollElement: () => scrollElement });
  const pinia = createPinia();
  const playlists = new PlaylistUseCases(createCancellation, {
    list: vi.fn(), get: vi.fn(), getPage: vi.fn(), create: vi.fn(), update: vi.fn(), delete: vi.fn(),
    addTrack: vi.fn(), removeTrack: vi.fn(), reorder: vi.fn(),
  });
  const wrapper = mount(defineComponent({
    setup: () => ({ actions: useNavigationActions(shell) }),
    render: () => h("div"),
  }), {
    global: {
      plugins: [pinia],
      provide: {
        [applicationServicesKey]: {
          catalog, playlists, homeFeed: { cancelPending: vi.fn() },
          libraryBrowser: new LibraryBrowserService(createCancellation, playlists),
        },
      },
    },
  });
  return {
    scrollElement, actions: wrapper.vm.actions, navigation: useNavigationStore(pinia),
    dispose() { wrapper.unmount(); disposePinia(pinia); },
  };
}

describe("navigation actions", () => {
  it("returns to the right memories entry and restores its scroll only while it is current", async () => {
    const artistTracksPage = vi.fn().mockResolvedValue({ items: [], nextCursor: null });
    const albumTracksPage = vi.fn().mockResolvedValue({ items: [], nextCursor: null });
    const { scrollElement, navigation, actions, dispose } = setupNavigation({ artistTracksPage, albumTracksPage });
    const memories = navigation.push({
      kind: "library", view: "memories", memories: { date: "2024-02-29", period: "year", ranking: "artists" },
    });
    try {
      scrollElement.scrollTop = 430;
      await actions.openArtist({ id: "artist-2", name: "同名" });
      expect(artistTracksPage.mock.calls[0][0]).toBe("artist-2");
      expect(navigation.current).toMatchObject({ kind: "artist", sourceView: "memories" });
      await actions.goBack();
      expect(navigation.current).toMatchObject({ id: memories.id, memories: { date: "2024-02-29", period: "year" } });
      // A returning report is rendered asynchronously, after the initial layout.
      scrollElement.scrollTop = 0;
      await actions.restoreScroll(navigation.current);
      expect(scrollElement.scrollTop).toBe(430);
      await actions.openAlbum(album("album-2"));
      expect(albumTracksPage.mock.calls[0][0]).toBe("album-2");
      expect(navigation.current).toMatchObject({ kind: "album", sourceView: "memories" });
      await actions.restoreScroll(memories);
      expect(scrollElement.scrollTop).toBe(0);
    } finally {
      dispose();
    }
  });

  it("does not restore a stale detail page scroll position after a newer navigation", async () => {
    const requests: Array<ReturnType<typeof deferred<{ items: Track[]; nextCursor: string | null }>>> = [];
    const albumTracksPage = vi.fn(() => {
      const request = deferred<{ items: Track[]; nextCursor: string | null }>();
      requests.push(request);
      return request.promise;
    });
    const { scrollElement, actions, dispose } = setupNavigation({ albumTracksPage, artistTracksPage: vi.fn() });

    const first = actions.openAlbum(album("album-one"));
    expect(requests).toHaveLength(1);
    scrollElement.scrollTop = 75;

    const second = actions.openAlbum(album("album-two"));
    expect(requests).toHaveLength(2);
    requests[1]!.resolve({ items: [], nextCursor: null });
    await second;
    expect(scrollElement.scrollTop).toBe(0);

    requests[0]!.resolve({ items: [], nextCursor: null });
    await first;
    await nextTick();
    expect(scrollElement.scrollTop).toBe(0);

    dispose();
  });
});

function album(id: string): Album {
  return {
    id,
    title: id,
    artist: "Artist",
    artistIds: ["artist-1"],
    coverUrl: "",
    trackCount: 1,
    accent: "#000000",
  };
}

function deferred<T>() {
  let resolve!: (value: T | PromiseLike<T>) => void;
  const promise = new Promise<T>((resolvePromise) => { resolve = resolvePromise; });
  return { promise, resolve };
}
