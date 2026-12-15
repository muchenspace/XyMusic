import { mount, shallowMount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import type { Playlist } from "../src/domain/music";
import PlaylistDialog from "../src/presentation/components/PlaylistDialog.vue";
import PlaylistLibrary from "../src/presentation/components/PlaylistLibrary.vue";
import CollectionView from "../src/presentation/views/CollectionView.vue";

const playlist: Playlist = {
  id: "playlist-1",
  title: "夜间歌单",
  description: "晚间散步",
  coverUrl: "",
  trackCount: 12,
  accent: "#123456",
  version: 1,
};

describe("personal playlist metadata", () => {
  it("creates and edits playlists using only the name and description", async () => {
    const dialog = mount(PlaylistDialog, {
      props: { open: true, busy: false, error: "" },
      global: { stubs: { GlassSurface: true } },
    });
    try {
      expect(dialog.findAll("form label span").map(label => label.text())).toEqual(["名称", "描述"]);
      await dialog.get("input").setValue("  清晨  ");
      await dialog.get("form").trigger("submit");

      await dialog.setProps({ playlist });
      expect(dialog.get("input").element.value).toBe(playlist.title);
      expect(dialog.get("textarea").element.value).toBe(playlist.description);
      await dialog.get("textarea").setValue("  夜跑  ");
      await dialog.get("form").trigger("submit");

      expect(dialog.emitted("save")).toEqual([
        [{ name: "清晨", description: "" }],
        [{ name: playlist.title, description: "夜跑" }],
      ]);
    } finally {
      dialog.unmount();
    }
  });

  it("shows the song count on both the library card and the detail page", () => {
    const library = shallowMount(PlaylistLibrary, { props: { playlists: [playlist], isPlaying: false } });
    const detail = shallowMount(CollectionView, {
      props: { playlist, heading: playlist.title, tracks: [], hasMore: false, loadingMore: false },
    });
    expect(library.get(".playlist-library-copy p").text()).toBe("12 首歌曲");
    expect(detail.get(".collection-meta").text()).toBe("12 首歌曲");
    library.unmount();
    detail.unmount();
  });
});
