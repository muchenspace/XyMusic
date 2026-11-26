import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { createApp, defineComponent, h } from "vue";
import { describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import { HomeFeedService } from "../src/application/services/HomeFeedService";
import type { Album, HomeFeed, Track } from "../src/domain/music";
import { applicationServicesKey } from "../src/presentation/services";
import { useHomeStore } from "../src/presentation/stores/homeStore";
import DiscoverView from "../src/presentation/views/DiscoverView.vue";

function makeAlbum(id: string): Album {
  return {
    id,
    title: `Album ${id}`,
    artist: "Artist",
    artistIds: ["artist-1"],
    coverUrl: "",
    trackCount: 3,
    accent: "#123456",
  };
}

function makeTrack(id: string): Track {
  return {
    id,
    title: `Track ${id}`,
    artist: "Artist",
    artistIds: ["artist-1"],
    album: "Album",
    coverUrl: "",
    duration: 180,
    liked: false,
    publishedAt: "2026-01-01T00:00:00.000Z",
  };
}

const emptyFeed: HomeFeed = { playlists: [], tracks: [] };

describe("discover random refresh", () => {
  it("renders refresh buttons for random sections and emits refresh events", async () => {
    const wrapper = mount(DiscoverView, {
      props: {
        feed: emptyFeed,
        randomAlbums: [makeAlbum("album-1")],
        randomTracks: [makeTrack("track-1")],
        randomAlbumsLoading: false,
        randomTracksLoading: false,
        randomAlbumsError: "",
        randomTracksError: "",
        isPlaying: false,
      },
    });

    const albumsRefresh = wrapper.get('button[aria-label="换一批今日精选"]');
    const tracksRefresh = wrapper.get('button[aria-label="换一批猜你喜欢"]');

    expect(albumsRefresh.text()).toContain("换一批");
    expect(tracksRefresh.text()).toContain("换一批");

    await albumsRefresh.trigger("click");
    await tracksRefresh.trigger("click");

    expect(wrapper.emitted("refreshRandomAlbums")).toEqual([[]]);
    expect(wrapper.emitted("refreshRandomTracks")).toEqual([[]]);
    wrapper.unmount();
  });

  it("keeps current items visible and disables refresh buttons while loading", () => {
    const wrapper = mount(DiscoverView, {
      props: {
        feed: emptyFeed,
        randomAlbums: [makeAlbum("album-1")],
        randomTracks: [makeTrack("track-1")],
        randomAlbumsLoading: true,
        randomTracksLoading: true,
        randomAlbumsError: "",
        randomTracksError: "",
        isPlaying: false,
      },
    });

    const albumsRefresh = wrapper.get('button[aria-label="换一批今日精选"]');
    const tracksRefresh = wrapper.get('button[aria-label="换一批猜你喜欢"]');

    expect(albumsRefresh.attributes("disabled")).toBeDefined();
    expect(albumsRefresh.attributes("aria-busy")).toBe("true");
    expect(tracksRefresh.attributes("disabled")).toBeDefined();
    expect(tracksRefresh.attributes("aria-busy")).toBe("true");
    expect(wrapper.text()).toContain("Album album-1");
    expect(wrapper.text()).toContain("Track track-1");
    wrapper.unmount();
  });

  it("preserves existing random items and returns error message when refresh fails", async () => {
    const firstAlbum = makeAlbum("album-1");
    const firstTrack = makeTrack("track-1");
    const nextTrack = makeTrack("track-2");
    const randomAlbums = vi.fn()
      .mockResolvedValueOnce([firstAlbum])
      .mockRejectedValueOnce(new Error("网络超时"));
    const randomTracks = vi.fn()
      .mockResolvedValueOnce([firstTrack])
      .mockRejectedValueOnce(new Error("服务暂时不可用"))
      .mockResolvedValueOnce([nextTrack]);

    const scheduler = {
      delay: () => () => {},
    };
    const catalog = { randomAlbums, randomTracks } as never;
    const services = {
      homeFeed: new HomeFeedService(catalog, scheduler),
    } as unknown as ApplicationServices;

    let store!: ReturnType<typeof useHomeStore>;
    const Root = defineComponent({
      setup() {
        store = useHomeStore();
        return () => h("div");
      },
    });
    const app = createApp(Root);
    app.use(createPinia());
    app.provide(applicationServicesKey, services);
    app.mount(document.createElement("div"));

    expect(await store.loadRandomAlbums()).toBe("");
    expect(await store.loadRandomTracks()).toBe("");
    expect(store.randomAlbums).toEqual([firstAlbum]);
    expect(store.randomTracks).toEqual([firstTrack]);

    expect(await store.loadRandomAlbums()).toBe("网络超时");
    expect(await store.loadRandomTracks()).toBe("服务暂时不可用");
    expect(store.randomAlbums).toEqual([firstAlbum]);
    expect(store.randomTracks).toEqual([firstTrack]);
    expect(store.randomAlbumsError).toBe("");
    expect(store.randomTracksError).toBe("");

    expect(await store.loadRandomTracks()).toBe("");
    expect(store.randomTracks).toEqual([nextTrack]);

    app.unmount();
  });
});
