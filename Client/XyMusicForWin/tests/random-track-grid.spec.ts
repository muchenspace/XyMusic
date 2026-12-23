import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import type { Track } from "../src/domain/music";
import RandomTrackGrid from "../src/presentation/components/RandomTrackGrid.vue";

describe("random track grid", () => {
  it("shows the artist and only distinct album names in the subtitle", () => {
    const tracks = [
      track("Title", false),
      track("Album", false),
      { ...track("Single", false), album: " Artist " },
      { ...track("Untitled", false), artist: " ", album: "未知专辑" },
    ];
    const wrapper = mount(RandomTrackGrid, { props: { tracks, isPlaying: false } });
    expect(wrapper.findAll(".track-copy small").map(label => label.text()))
      .toEqual(["Artist · Album", "Artist", "Artist", "未知歌手"]);
    wrapper.unmount();
  });

  it("keeps the current song marked on pause and moves the animation when the song changes", async () => {
    const tracks = [track("one", false), track("two", false)];
    const wrapper = mount(RandomTrackGrid, { props: { tracks, currentId: "one", isPlaying: true } });
    expect(wrapper.get('[aria-current="true"] .track-indicator.playing').attributes("aria-label")).toBe("正在播放");
    await wrapper.get(".random-track-main").trigger("click");
    expect(wrapper.emitted("toggle")).toHaveLength(1);
    await wrapper.setProps({ isPlaying: false });
    expect(wrapper.find(".track-indicator.playing").exists()).toBe(false);
    expect(wrapper.get(".track-indicator").attributes("aria-label")).toBe("当前歌曲");
    await wrapper.setProps({ currentId: "two", isPlaying: true });
    expect(wrapper.findAll(".track-indicator")).toHaveLength(1);
    expect(wrapper.get('[aria-current="true"] .track-main-title').text()).toBe("two");
    expect(wrapper.find(".track-indicator.playing").exists()).toBe(true);
    wrapper.unmount();
  });

  it("updates the favorite icon when a track is mutated in place", async () => {
    const tracks = [track("track-1", false)];
    const wrapper = mount(RandomTrackGrid, { props: { tracks, isPlaying: false } });

    expect(wrapper.get('button[aria-pressed="false"]').exists()).toBe(true);

    tracks[0]!.liked = true;
    await wrapper.setProps({ tracks: [...tracks] });

    expect(wrapper.get('button[aria-pressed="true"]').exists()).toBe(true);
    expect(wrapper.get('button[title="取消收藏《track-1》"]').exists()).toBe(true);

    wrapper.unmount();
  });
});

function track(id: string, liked: boolean): Track {
  return {
    id,
    title: id,
    artist: "Artist",
    artistIds: ["artist-1"],
    album: "Album",
    coverUrl: "",
    duration: 180,
    liked,
    publishedAt: "2026-01-01T00:00:00.000Z",
  };
}
