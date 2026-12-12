import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import AppSidebar from "../src/presentation/components/AppSidebar.vue";
import SearchView from "../src/presentation/views/SearchView.vue";

describe("catalog entry points", () => {
  it("keeps four icon-only destinations and one playlist creation action in the sidebar", async () => {
    const wrapper = mount(AppSidebar, {
      props: {
        active: "discover",
        playlists: [],
        user: {
          id: "user-1",
          username: "listener",
          displayName: "Listener",
          bio: null,
          role: "USER",
          version: 1,
        },
      },
    });

    const dock = wrapper.findAll(".nav-dock-grid button");
    expect(dock.map(button => button.attributes("aria-label"))).toEqual([
      "发现音乐", "最近播放", "歌单库", "喜欢的音乐",
    ]);
    expect(wrapper.get(".nav-dock-grid").text()).toBe("");
    expect(wrapper.find(".nav-secondary").exists()).toBe(false);
    for (const button of dock) await button.trigger("click");
    expect(wrapper.emitted("navigate")).toEqual([["discover"], ["recent"], ["playlists"], ["favorites"]]);

    await wrapper.setProps({ active: "favorites" });
    expect(wrapper.get(".dock-item.active").attributes("aria-label")).toBe("喜欢的音乐");
    expect(wrapper.get('[aria-current="page"]').attributes("aria-label")).toBe("喜欢的音乐");
    expect(wrapper.get(".playlist-heading").text()).toBe("歌单");
    expect(wrapper.findAll('button[aria-label="新建歌单"]')).toHaveLength(1);
    await wrapper.get('.nav-label-row button[aria-label="新建歌单"]').trigger("click");
    expect(wrapper.emitted("createPlaylist")).toHaveLength(1);
    wrapper.unmount();
  });

  it("keeps album and artist results reachable through search", async () => {
    const album = {
      id: "album-1",
      title: "Album",
      artist: "Artist",
      artistIds: ["artist-1"],
      coverUrl: "",
      trackCount: 1,
      accent: "#123456",
    };
    const artist = { id: "artist-1", name: "Artist" };
    const wrapper = mount(SearchView, {
      props: {
        query: "artist",
        resultsQuery: "artist",
        results: { tracks: [], albums: [album], artists: [artist] },
        searching: false,
        loadingMore: null,
        isPlaying: false,
      },
      global: {
        stubs: {
          TrackTable: true,
          AlbumRow: {
            props: ["albums"],
            emits: ["open", "play"],
            template: '<button class="search-album" @click="$emit(\'open\', albums[0])">album</button>',
          },
          ArtistGrid: {
            props: ["artists"],
            emits: ["open"],
            template: '<button class="search-artist" @click="$emit(\'open\', artists[0])">artist</button>',
          },
        },
      },
    });

    await wrapper.get(".search-album").trigger("click");
    await wrapper.get(".search-artist").trigger("click");

    expect(wrapper.emitted("openAlbum")?.[0]).toEqual([album]);
    expect(wrapper.emitted("openArtist")?.[0]).toEqual([artist]);
  });
});
