import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import { createApp, defineComponent, h } from "vue";
import { describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import { HomeFeedService } from "../src/application/services/HomeFeedService";
import type { Album, Track } from "../src/domain/music";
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

describe("discovery recommendations", () => {
  const baseProps = {
    playlists: [],
    randomAlbums: [],
    randomTracks: [],
    randomAlbumsLoading: false,
    randomTracksLoading: false,
    randomAlbumsError: "",
    randomTracksError: "",
    isPlaying: false,
  };

  it("starts with today's albums and keeps track and playlist controls in order", async () => {
    const album = makeAlbum("album-1");
    const playlist = {
      id: "favorites", title: "夜间歌单", description: "夜间精选", coverUrl: "", trackCount: 4,
      version: 1, accent: "#123456",
    };
    const empty = { ...playlist, id: "empty", title: "空歌单", trackCount: 0 };
    const wrapper = mount(DiscoverView, {
      props: {
        ...baseProps,
        playlists: [empty, playlist],
        randomAlbums: [album],
        randomTracks: [makeTrack("track-1")],
      },
    });
    expect(wrapper.get("h1").text()).toMatch(/^(早上好|下午好|晚上好)$/);
    expect(wrapper.findAll("h2").map(heading => heading.text())).toEqual(["今日精选", "猜你喜欢", "我的歌单"]);
    expect(wrapper.findAll("section")).toHaveLength(3);
    const albumCard = wrapper.get(".album-card");
    const playlistCards = wrapper.findAll('section[aria-labelledby="playlists-row-heading"] .collection-card');
    expect(playlistCards.map(card => card.get("strong").text())).toEqual([empty.title, playlist.title]);
    const playlistCard = playlistCards[1]!;
    expect(playlistCard.find(".artwork-image__fallback").exists()).toBe(true);
    for (const card of [albumCard, playlistCard]) {
      await card.get(".cover-open").trigger("click");
      await card.get(".cover-play").trigger("click");
    }
    expect(wrapper.emitted("openAlbum")).toEqual([[album]]);
    expect(wrapper.emitted("playAlbum")).toEqual([[album]]);
    expect(wrapper.emitted("openPlaylist")).toEqual([[playlist]]);
    expect(wrapper.emitted("playPlaylist")).toEqual([[playlist]]);
    expect(wrapper.get('button[aria-label="播放歌单《空歌单》"]').attributes("disabled")).toBeDefined();
    await wrapper.setProps({ playlistPlayLoadingId: playlist.id, currentAlbumId: album.id, isPlaying: true });
    expect(playlistCard.get(".cover-play").attributes("aria-busy")).toBe("true");
    await albumCard.get(".cover-play").trigger("click");
    expect(wrapper.emitted("toggle")).toEqual([[]]);
    await wrapper.setProps({ playlistPlayLoadingId: "", currentAlbumId: undefined, currentPlaylistId: playlist.id });
    await playlistCard.get('button[aria-label="暂停歌单《夜间歌单》"]').trigger("click");
    await wrapper.setProps({ isPlaying: false });
    await playlistCard.get('button[aria-label="继续播放歌单《夜间歌单》"]').trigger("click");
    expect(wrapper.emitted("toggle")).toHaveLength(3);
    expect(wrapper.emitted("playPlaylist")).toHaveLength(1);
    wrapper.unmount();
  });

  it("keeps today's albums first while loading, empty, or waiting for a retry", async () => {
    const wrapper = mount(DiscoverView, {
      props: { ...baseProps, randomAlbumsLoading: true },
    });
    const headings = () => wrapper.findAll("h2").map(heading => heading.text());
    expect(headings()).toEqual(["今日精选", "猜你喜欢"]);
    expect(wrapper.get("section").find(".loading-skeleton").exists()).toBe(true);
    await wrapper.setProps({ randomAlbumsLoading: false });
    expect(headings()).toEqual(["今日精选", "猜你喜欢"]);
    expect(wrapper.get("section").text()).toContain("暂无精选专辑");
    await wrapper.setProps({ randomAlbumsError: "加载失败" });
    expect(headings()).toEqual(["今日精选", "猜你喜欢"]);
    await wrapper.get("section button").trigger("click");
    expect(wrapper.emitted("retryRandomAlbums")).toEqual([[]]);
    wrapper.unmount();
  });
});

describe("discover random refresh", () => {
  it("renders refresh buttons for random sections and emits refresh events", async () => {
    const wrapper = mount(DiscoverView, {
      props: {
        playlists: [],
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
        playlists: [],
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
      homeFeed: new HomeFeedService(createCancellation, catalog, scheduler),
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
