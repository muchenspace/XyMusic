import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import DiscoverView from "../src/presentation/views/DiscoverView.vue";

describe("library view availability", () => {
  it("keeps discovery interactive while playlists load or need a retry", async () => {
    const wrapper = mount(DiscoverView, {
      props: {
        playlists: [], playlistsLoading: true, randomTracks: [], isPlaying: false,
        randomAlbums: [{
          id: "album", title: "精选专辑", artist: "歌手", artistIds: ["artist"], coverUrl: "",
          trackCount: 1, accent: "#123456",
        }],
        randomAlbumsLoading: false, randomTracksLoading: false, randomAlbumsError: "", randomTracksError: "",
      },
    });
    const album = wrapper.get(".album-card");
    await album.get(".cover-play").trigger("click");
    expect(wrapper.emitted("playAlbum")).toHaveLength(1);
    await wrapper.setProps({ playlistsLoading: false, playlistsError: "连接失败" });
    expect(wrapper.get(".album-card").element).toBe(album.element);
    await wrapper.get('section[aria-label="我的歌单"] button').trigger("click");
    expect(wrapper.emitted("retryPlaylists")).toHaveLength(1);
    expect(wrapper.emitted("retryRandomAlbums")).toBeUndefined();
    wrapper.unmount();
  });
});
