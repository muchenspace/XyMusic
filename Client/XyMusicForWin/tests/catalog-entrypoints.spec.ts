import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import AppSidebar from "../src/presentation/components/AppSidebar.vue";
import brandMark from "../src/assets/brand-mark-512.webp";
import SearchView from "../src/presentation/views/SearchView.vue";

describe("catalog entry points", () => {
  it("shows each navigation label next to its icon and keeps one playlist creation action", async () => {
    const wrapper = mount(AppSidebar, {
      props: {
        active: "discover",
        search: "",
        searching: false,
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

    expect(wrapper.get(".sidebar-brand img").attributes("src")).toBe(brandMark);
    expect(wrapper.find(".sidebar-brand svg").exists()).toBe(false);
    const dock = wrapper.findAll(".sidebar-nav button");
    expect(dock.map(button => button.attributes("aria-label"))).toEqual([
      "发现音乐", "最近播放", "歌单库", "喜欢的音乐", "音乐手账", "音乐回忆",
    ]);
    for (const button of dock) {
      expect(button.text()).toBe(button.attributes("aria-label"));
      expect(button.find("svg").exists()).toBe(true);
    }
    for (const button of dock) await button.trigger("click");
    expect(wrapper.emitted("navigate")).toEqual([["discover"], ["recent"], ["playlists"], ["favorites"], ["journal"], ["memories"]]);

    await wrapper.setProps({ active: "favorites" });
    expect(wrapper.get(".nav-item.active").attributes("aria-label")).toBe("喜欢的音乐");
    const selection = wrapper.get<HTMLElement>(".selection-glass");
    expect(selection.element.style.getPropertyValue("--active-index")).toBe("3");
    expect(wrapper.get('[aria-current="page"]').attributes("aria-label")).toBe("喜欢的音乐");
    await wrapper.setProps({ active: "search" });
    expect(selection.element.style.opacity).toBe("0");
    expect(selection.element.style.getPropertyValue("--active-index")).toBe("3");
    expect(wrapper.get(".playlist-heading").text()).toBe("歌单");
    expect(wrapper.findAll('button[aria-label="新建歌单"]')).toHaveLength(1);
    await wrapper.get('.nav-label-row button[aria-label="新建歌单"]').trigger("click");
    expect(wrapper.emitted("createPlaylist")).toHaveLength(1);
    wrapper.unmount();
  });

  it("focuses sidebar search with Ctrl+K, except while the shell is inert", async () => {
    const wrapper = mount(AppSidebar, {
      attachTo: document.body,
      props: {
        user: { id: "user-1", username: "listener", displayName: "Listener", bio: null, role: "USER", version: 1 },
        active: "search",
        search: "Artist",
        searching: false,
        playlists: [],
      },
    });
    try {
      const input = wrapper.get<HTMLInputElement>('input[type="search"]');
      const shortcut = () => window.dispatchEvent(new KeyboardEvent("keydown", { ctrlKey: true, key: "k" }));
      shortcut();
      expect(document.activeElement).toBe(input.element);
      expect(input.element.selectionEnd).toBe("Artist".length);
      expect(wrapper.find(".nav-item.active").exists()).toBe(false);
      await input.setValue("Album");
      expect(wrapper.emitted("update:search")).toEqual([["Album"]]);
      input.element.blur();
      wrapper.element.setAttribute("inert", "");
      shortcut();
      expect(document.activeElement).not.toBe(input.element);
      expect(wrapper.get(".sidebar-brand").attributes("data-tauri-drag-region")).toBe("");
      await wrapper.setProps({ fullscreen: true });
      expect(wrapper.find("[data-tauri-drag-region]").exists()).toBe(false);
    } finally {
      wrapper.unmount();
    }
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
