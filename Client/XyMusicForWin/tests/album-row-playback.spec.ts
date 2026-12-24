import { createCancellation } from "../src/infrastructure/scheduling/BrowserCancellation";
import { mount } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import { createApp, defineComponent, h } from "vue";
import { describe, expect, it, vi } from "vitest";
import type { ApplicationServices } from "../src/application/services";
import { QueueLoadingUseCases } from "../src/application/use-cases/QueueLoadingUseCases";
import type { Album, Track } from "../src/domain/music";
import { LocalPlaybackStateRepository } from "../src/infrastructure/playback/LocalPlaybackStateRepository";
import AlbumRow from "../src/presentation/components/AlbumRow.vue";
import { applicationServicesKey } from "../src/presentation/services";
import { usePlayerStore } from "../src/presentation/stores/playerStore";
import { FakePlaybackSession } from "./support/FakePlaybackSession";

function createAlbum(id: string, title = `Album ${id}`): Album {
  return {
    id,
    title,
    artist: "孙露",
    artistIds: ["artist-1"],
    coverUrl: `https://music.test/${id}.jpg`,
    trackCount: 8,
    accent: "#123456",
  };
}

function createTrack(id: string, albumId: string): Track {
  return {
    id,
    title: `Track ${id}`,
    artist: "孙露",
    artistIds: ["artist-1"],
    album: "试音孙露",
    albumId,
    coverUrl: `https://music.test/${albumId}.jpg`,
    duration: 210,
    liked: false,
    publishedAt: "2026-01-01T00:00:00.000Z",
  };
}

describe("album card cover positioning and playback state", () => {
  it("renders the play button inside the cover and switches between play, playing, paused, and loading states", async () => {
    const first = createAlbum("album-1", "试音孙露");
    const second = createAlbum("album-2", "午夜电台");

    const wrapper = mount(AlbumRow, {
      props: {
        albums: [first, second],
        currentAlbumId: undefined,
        isPlaying: false,
        playLoadingId: "",
      },
      global: {
        stubs: { ArtworkImage: { template: "<span class='artwork-image' />" } },
      },
    });

    try {
      const cards = wrapper.findAll(".album-card");
      expect(cards).toHaveLength(2);
      const firstCard = cards[0]!;
      const firstCoverWrap = firstCard.get(".cover-frame");
      const firstPlayButton = firstCoverWrap.get("button.cover-play");

      expect(firstPlayButton.attributes("aria-label")).toBe("播放专辑《试音孙露》");
      expect(firstPlayButton.attributes("aria-pressed")).toBe("false");
      expect(firstCard.classes()).not.toContain("playing");

      // Opening album works from both cover and title copy buttons.
      await firstCoverWrap.get("button.cover-open").trigger("click");
      await firstCard.get("button.cover-copy").trigger("click");
      expect(wrapper.emitted("open")).toEqual([[first], [first]]);

      // Clicking play on an inactive album emits `play`.
      await firstPlayButton.trigger("click");
      expect(wrapper.emitted("play")).toEqual([[first]]);

      // Loading state marks button busy and disabled.
      await wrapper.setProps({ playLoadingId: first.id });
      expect(firstPlayButton.attributes("aria-busy")).toBe("true");
      expect(firstPlayButton.attributes("disabled")).toBeDefined();

      // Playing state switches icon/label to pause, marks card playing, and emits `toggle` on click.
      await wrapper.setProps({ playLoadingId: "", currentAlbumId: first.id, isPlaying: true });
      expect(firstCard.classes()).toContain("current");
      expect(firstCard.classes()).toContain("playing");
      expect(firstPlayButton.classes()).toContain("is-playing");
      expect(firstPlayButton.attributes("aria-label")).toBe("暂停专辑《试音孙露》");
      expect(firstPlayButton.attributes("aria-pressed")).toBe("true");
      await firstPlayButton.trigger("click");
      expect(wrapper.emitted("toggle")).toEqual([[]]);
      expect(wrapper.emitted("play")).toHaveLength(1);

      // Paused state on the current album keeps `.current`, exits `.playing`, and emits `toggle` to resume.
      await wrapper.setProps({ isPlaying: false });
      expect(firstCard.classes()).toContain("current");
      expect(firstCard.classes()).not.toContain("playing");
      expect(firstPlayButton.classes()).not.toContain("is-playing");
      expect(firstPlayButton.attributes("aria-label")).toBe("继续播放专辑《试音孙露》");
      expect(firstPlayButton.attributes("aria-pressed")).toBe("false");
      await firstPlayButton.trigger("click");
      expect(wrapper.emitted("toggle")).toEqual([[], []]);

      // Clicking the second album emits `play` for the second album.
      await cards[1]!.get(".cover-frame button.cover-play").trigger("click");
      expect(wrapper.emitted("play")?.[1]).toEqual([second]);
    } finally {
      wrapper.unmount();
    }
  });

  it("tracks album and playlist playback sources through QueueLoadingUseCases and playerStore.activeAlbumId", async () => {
    const albumTrack = createTrack("track-1", "album-1");
    const playlistTrack = createTrack("track-2", "album-1");
    const session = new FakePlaybackSession();
    const queueLoading = new QueueLoadingUseCases(
      createCancellation,
      session,
      {
        albumTracksPage: vi.fn(async () => ({ items: [albumTrack], nextCursor: null })),
      } as never,
      {
        getPage: vi.fn(async () => ({
          entries: [{ id: "entry-1", position: 0, track: playlistTrack }],
          nextCursor: null,
        })),
      } as never,
    );

    let player!: ReturnType<typeof usePlayerStore>;
    const app = createApp(defineComponent({
      setup() {
        player = usePlayerStore();
        return () => h("div");
      },
    }));
    const pinia = createPinia();
    setActivePinia(pinia);
    app.use(pinia);
    app.provide(applicationServicesKey, { playbackSession: session } as unknown as ApplicationServices);
    app.mount(document.createElement("div"));

    try {
      expect(player.activeAlbumId).toBeUndefined();

      await queueLoading.playAlbum("album-1");
      expect(session.state().source).toEqual({ kind: "album", id: "album-1" });
      expect(player.activeAlbumId).toBe("album-1");
      expect(player.activePlaylistId).toBeUndefined();

      // Switching to a playlist that contains a track from album-1 must not falsely mark album-1 active.
      await queueLoading.playPlaylist("playlist-9");
      expect(session.state().source).toEqual({ kind: "playlist", id: "playlist-9" });
      expect(player.activeAlbumId).toBeUndefined();
      expect(player.activePlaylistId).toBe("playlist-9");

      // Playing a standalone track clears source; clearing queue also clears activeAlbumId.
      await player.play(albumTrack, [albumTrack]);
      expect(session.state().source).toBeNull();
      expect(player.activeAlbumId).toBeUndefined();
      expect(player.activePlaylistId).toBeUndefined();
    } finally {
      app.unmount();
    }
  });

  it("requires an explicit source or null in the current playback snapshot", () => {
    const backing = new Map<string, string>();
    const storage = {
      getItem: (key: string) => backing.get(key) ?? null,
      setItem: (key: string, value: string) => { backing.set(key, value); },
      removeItem: (key: string) => { backing.delete(key); },
    };
    const repository = new LocalPlaybackStateRepository(storage);
    const savedTrack = createTrack("track-1", "album-42");

    repository.write({
      ownerKey: "owner-1",
      queue: [savedTrack],
      currentIndex: 0,
      position: 32,
      shuffled: false,
      repeatMode: "all",
      source: { kind: "album", id: "album-42" },
      savedAt: "2026-12-08T15:00:00.000Z",
    });

    expect(repository.read("owner-1")?.source).toEqual({ kind: "album", id: "album-42" });

    const raw = JSON.parse(backing.get("xymusic.desktop.playback-state.snapshot.v2")!);
    delete raw.src;
    backing.set("xymusic.desktop.playback-state.snapshot.v2", JSON.stringify(raw));

    expect(repository.read("owner-1")).toBeNull();
    raw.src = null;
    backing.set("xymusic.desktop.playback-state.snapshot.v2", JSON.stringify(raw));
    expect(repository.read("owner-1")?.source).toBeNull();
    raw.v = 3;
    backing.set("xymusic.desktop.playback-state.snapshot.v2", JSON.stringify(raw));
    expect(repository.read("owner-1")).toBeNull();
  });
});
