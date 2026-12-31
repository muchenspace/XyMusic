import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { nextTick } from "vue";
import TracksPage from "@/pages/music/TracksPage.vue";
import TagScrapeDialog from "@/components/TagScrapeDialog.vue";
import { invalidateAdminMusicQueries, queryClient, trackCachePort, vueQueryPluginOptions } from "@/app/query-client";
import { VueQueryPlugin } from "@tanstack/vue-query";
import { SaveTrackMetadataUseCase } from "@/features/music/application/track-metadata-save";
import type { MusicAdminGateway, UpdateTrackMetadataCommand } from "@/features/music/application/music-admin-gateway";
import type { TrackMetadataRecord, TrackSummary, TrackTagValues } from "@/features/music/domain/models";
import { musicQueryKeys } from "@/features/music/presentation/query-keys";
import { HttpResponseError } from "@/api/response-errors";

const mocks = vi.hoisted(() => ({
  gateway: {
    listTracks: vi.fn(),
    getTrackMetadata: vi.fn(),
    updateTrackMetadata: vi.fn(),
    writeTrackMetadata: vi.fn(),
  },
  save: vi.fn(),
  notify: vi.fn(),
}));

vi.mock("vue-router", () => ({ useRoute: () => ({ query: {} }), onBeforeRouteLeave: vi.fn() }));
vi.mock("@/presentation/admin-services", () => ({
  useAdminServices: () => ({ cache: { tracks: trackCachePort, refreshMusic: invalidateAdminMusicQueries }, musicAdmin: mocks.gateway, trackMetadataSave: { execute: mocks.save } }),
}));
vi.mock("@/stores/ui", () => ({ useUiStore: () => ({ notify: mocks.notify }) }));

const track: TrackSummary = {
  id: "track-1", title: "曲目", artistCredits: [], artists: ["歌手"],
  album: null, artwork: null, durationMs: 1000, trackNumber: 1, discNumber: 1,
  status: "READY", audioStatus: "READY", metadataStatus: "NORMAL", metadataVersion: 1,
  source: null, activeWritebackJobId: null, publishedAt: null,
  createdAt: "2026-01-01T00:00:00Z", updatedAt: "2026-01-01T00:00:00Z", version: 1,
};

const effective: TrackTagValues = {
  title: track.title, credits: [{ name: "歌手", role: "PRIMARY" }], albumArtists: ["歌手"],
  album: "旧专辑", releaseDate: null, trackNumber: 1, trackTotal: 12, discNumber: 1,
  discTotal: 2, genres: [], bpm: 120, isrc: null, copyright: null, comment: null,
  lyrics: null, hasArtwork: false,
};

function record(version = 1, values: Partial<TrackTagValues> = {}): TrackMetadataRecord {
  const tags = { ...effective, ...values };
  return {
    trackId: track.id, raw: tags, effective: tags, overrides: {}, overriddenFields: [],
    source: null, version, lastScannedAt: null, updatedBy: null,
    createdAt: track.createdAt, updatedAt: track.updatedAt,
  };
}

const dialogStub = {
  props: ["modelValue", "title", "description", "confirmClose", "preventClose"],
  template: "<section v-if='modelValue' :data-dialog='title'><slot /><slot name='footer' /></section>",
};
const tableStub = {
  props: ["items"],
  template: "<table><tbody><template v-for='(item, index) in items' :key='item.id'><slot :item='item' :index='index' /></template></tbody></table>",
};

let wrapper: VueWrapper | undefined;
let server: TrackMetadataRecord;

beforeEach(() => {
  server = record();
  mocks.gateway.listTracks.mockResolvedValue({ items: [track], page: 1, pageSize: 100, total: 1, totalPages: 1 });
  mocks.gateway.getTrackMetadata.mockImplementation(async () => server);
  mocks.gateway.updateTrackMetadata.mockImplementation(async (trackId: string, command: UpdateTrackMetadataCommand) => {
    expect(trackId).toBe(track.id);
    if (command.expectedVersion !== server.version) {
      throw new HttpResponseError({ title: "Stale version", status: 409, code: "VERSION_CONFLICT" });
    }
    server = record(server.version + 1, { ...server.effective, ...command.patch });
    return server;
  });
  const save = new SaveTrackMetadataUseCase(mocks.gateway as unknown as MusicAdminGateway, trackCachePort);
  mocks.save.mockImplementation(save.execute.bind(save));
});

afterEach(() => {
  wrapper?.unmount();
  wrapper = undefined;
  queryClient.clear();
  vi.resetAllMocks();
});

async function openEditor(): Promise<void> {
  wrapper = mount(TracksPage, {
    global: {
      plugins: [[VueQueryPlugin, vueQueryPluginOptions]],
      stubs: { BaseDialog: dialogStub, VirtualTable: tableStub, RouterLink: true, BatchTagScrapeDialog: true, TrackStatusDisc: true },
    },
  });
  await vi.waitFor(() => expect(wrapper!.find('button[aria-label="编辑曲目：曲目"]').exists()).toBe(true));
  await wrapper.get('button[aria-label="编辑曲目：曲目"]').trigger("click");
  await vi.waitFor(() => expect(field("标题").element.value).toBe(server.effective.title));
}

function editor() {
  return wrapper!.get('[data-dialog="编辑音乐 Tag"]');
}

function field(label: string) {
  const element = editor().findAll("label").find((candidate) => candidate.text() === label)?.element.parentElement?.querySelector("input,textarea,select");
  expect(element).toBeTruthy();
  return editor().findAll<HTMLInputElement>("input,textarea,select").find((candidate) => candidate.element === element)!;
}

function saveButton() {
  return editor().findAll<HTMLButtonElement>("button").find((candidate) => candidate.text() === "保存覆盖值")!;
}

async function saveMetadata(): Promise<void> {
  await saveButton().trigger("click");
  await vi.waitFor(() => expect(saveButton().element.disabled).toBe(false));
}

describe("TracksPage Tag editor", () => {
  it("edits the global offset in tenths of a second and saves it independently of LRC timestamps", async () => {
    const lyrics = {
      content: "[00:01.234]<00:01.234>词<00:01.567>", format: "LRC", language: "und",
      timing: "WORD", offsetTenths: 5008,
    } as const;
    server = record(1, { lyrics });
    await openEditor();
    await editor().findAll("button").find((item) => item.text() === "歌词")!.trigger("click");
    const input = field("时间轴偏移（秒）");
    expect(input.element.value).toBe("500.8");
    await editor().get('[aria-label="增加 0.1 秒"]').trigger("click");
    expect(input.element.value).toBe("500.9");
    await input.setValue("-9999.9");
    await input.trigger("keydown", { key: "Enter" });
    await editor().get('[aria-label="减少 0.1 秒"]').trigger("click");
    expect(input.element.value).toBe("-10000.0");
    await input.setValue("0.05");
    await input.trigger("blur");
    expect(input.element.value).toBe("-10000.0");
    expect(field("歌词内容").element.value).toBe(lyrics.content);
    await saveMetadata();
    expect(server.effective.lyrics).toEqual({ ...lyrics, offsetTenths: -100000 });
    expect(input.element.value).toBe("-10000.0");
  });

  it("imports pasted LRC offsets, keeps tenth steps exact and disables the control for plain text", async () => {
    await openEditor();
    await editor().findAll("button").find((item) => item.text() === "歌词")!.trigger("click");
    const input = field("时间轴偏移（秒）");
    const plus = editor().get<HTMLButtonElement>('[aria-label="增加 0.1 秒"]');
    expect(input.element.disabled).toBe(true);
    expect(plus.element.disabled).toBe(true);
    await field("歌词格式").setValue("LRC");
    await field("歌词内容").setValue("[ti:Song][offset:-150]\n[00:01.123]Line");
    expect(input.element.value).toBe("-0.2");
    expect(field("歌词内容").element.value).toBe("[ti:Song]\n[00:01.123]Line");
    await plus.trigger("click");
    await plus.trigger("click");
    expect(input.element.value).toBe("0.0");
    await input.setValue("-.7");
    await input.trigger("keydown", { key: "ArrowUp" });
    expect(input.element.value).toBe("-0.6");
    await input.setValue("+312.7");
    await input.trigger("blur");
    expect(input.element.value).toBe("312.7");
    await saveMetadata();
    expect(server.effective.lyrics).toMatchObject({ offsetTenths: 3127, content: "[ti:Song]\n[00:01.123]Line" });
  });

  it("keeps the populated version and only submits edited fields after an active remote refresh", async () => {
    await openEditor();
    await field("标题").setValue("本地标题");
    server = record(2, { album: "远端专辑" });
    await invalidateAdminMusicQueries();
    await vi.waitFor(() => expect(mocks.notify).toHaveBeenCalledWith(
      "warning", "曲目远端数据已变化", expect.any(String),
    ));
    expect(field("标题").element.value).toBe("本地标题");
    expect(field("专辑").element.value).toBe("旧专辑");

    await saveMetadata();

    expect(mocks.gateway.updateTrackMetadata).toHaveBeenCalledExactlyOnceWith(track.id, {
      expectedVersion: 1, patch: { title: "本地标题" },
    });
    expect(server.effective.album).toBe("远端专辑");
    expect(field("标题").element.value).toBe("本地标题");
    expect(editor().text()).toContain("数据已被其他操作更新");
  });

  it("populates a refreshed full snapshot before the first edit and advances its baseline after a save", async () => {
    await openEditor();
    server = record(2, { album: "远端专辑", genres: ["Rhythm, Blues"] });
    await invalidateAdminMusicQueries();
    await vi.waitFor(() => expect(field("专辑").element.value).toBe("远端专辑"));
    await field("标题").setValue("新标题");
    await saveMetadata();
    await field("标题").setValue("再次修改");
    await saveMetadata();

    expect(mocks.gateway.updateTrackMetadata.mock.calls).toEqual([
      [track.id, { expectedVersion: 2, patch: { title: "新标题" } }],
      [track.id, { expectedVersion: 3, patch: { title: "再次修改" } }],
    ]);
    expect(server.effective.genres).toEqual(["Rhythm, Blues"]);
  });

  it("does not populate old Tag values under the version reported by an applied scrape", async () => {
    await openEditor();
    expect(wrapper!.findComponent(TagScrapeDialog).exists()).toBe(false);
    await editor().findAll("button").find((button) => button.text() === "在线刮削")!.trigger("click");
    await vi.waitFor(() => expect(wrapper!.getComponent(TagScrapeDialog).props("expectedVersion")).toBe(1));
    server = record(2, { album: "刮削专辑" });
    let finishRefresh!: (value: TrackMetadataRecord) => void;
    const pendingRefresh = new Promise<TrackMetadataRecord>((resolve) => { finishRefresh = resolve; });
    mocks.gateway.getTrackMetadata.mockImplementation(() => pendingRefresh);
    try {
      wrapper!.getComponent(TagScrapeDialog).vm.$emit("applied", {
        metadata: { trackId: track.id, version: 2 },
        appliedFields: ["album"], coverApplied: false, warnings: [],
      });
      await nextTick();
      expect(queryClient.getQueryData(musicQueryKeys.trackMetadata(track.id))).toMatchObject({ version: 1 });
      expect(wrapper!.getComponent(TagScrapeDialog).props("expectedVersion")).toBeUndefined();
      expect(field("专辑").element.value).toBe("旧专辑");
      await field("标题").setValue("刷新期间编辑");
      await saveMetadata();
      expect(mocks.gateway.updateTrackMetadata).toHaveBeenCalledExactlyOnceWith(track.id, {
        expectedVersion: 1, patch: { title: "刷新期间编辑" },
      });
      expect(server.effective.album).toBe("刮削专辑");
    } finally {
      finishRefresh(server);
      await flushPromises();
    }
    expect(field("标题").element.value).toBe("刷新期间编辑");
    expect(wrapper!.getComponent(TagScrapeDialog).props("expectedVersion")).toBe(2);
  });

  it("submits number inputs as numbers, preserves validation, and sends null for cleared fields", async () => {
    await openEditor();
    await field("音轨号").setValue("13");
    await saveMetadata();
    expect(editor().text()).toContain("音轨号不能大于总音轨");
    expect(mocks.gateway.updateTrackMetadata).not.toHaveBeenCalled();

    await field("音轨号").setValue("2");
    await field("总音轨").setValue("14");
    await field("碟号").setValue("2");
    await field("总碟数").setValue("3");
    await field("BPM").setValue("123.5");
    await saveMetadata();
    expect(mocks.gateway.updateTrackMetadata).toHaveBeenNthCalledWith(1, track.id, {
      expectedVersion: 1, patch: { trackNumber: 2, trackTotal: 14, discNumber: 2, discTotal: 3, bpm: 123.5 },
    });

    await field("总音轨").setValue("");
    await field("BPM").setValue("");
    await saveMetadata();
    expect(mocks.gateway.updateTrackMetadata).toHaveBeenNthCalledWith(2, track.id, {
      expectedVersion: 2, patch: { trackTotal: null, bpm: null },
    });
  });

  it("keeps the editor disabled during save and applies a newer snapshot received before it finishes", async () => {
    await openEditor();
    let finishSave!: (value: TrackMetadataRecord) => void;
    const pendingSave = new Promise<TrackMetadataRecord>((resolve) => { finishSave = resolve; });
    mocks.gateway.updateTrackMetadata.mockReturnValueOnce(pendingSave);
    await field("标题").setValue("已保存标题");
    await saveButton().trigger("click");
    expect(editor().get("fieldset").element.disabled).toBe(true);
    server = record(3, { title: "后来提交的标题" });
    await invalidateAdminMusicQueries();
    await vi.waitFor(() => expect(queryClient.getQueryData(musicQueryKeys.trackMetadata(track.id))).toMatchObject({ version: 3 }));
    expect(field("标题").element.value).toBe("已保存标题");
    finishSave(record(2, { title: "已保存标题" }));
    await vi.waitFor(() => expect(field("标题").element.value).toBe("后来提交的标题"));
    expect(queryClient.getQueryData(musicQueryKeys.trackMetadata(track.id))).toMatchObject({ version: 3 });
  });

  it("does not populate a stale cached snapshot when list metadataVersion is newer", async () => {
    const staleCached = record(1, { title: "过期缓存标题" });
    trackCachePort.setMetadataRecord(staleCached);
    const newerTrack = { ...track, metadataVersion: 2 };
    let resolveFetch!: (value: TrackMetadataRecord) => void;
    const pendingFetch = new Promise<TrackMetadataRecord>((resolve) => { resolveFetch = resolve; });
    mocks.gateway.listTracks.mockResolvedValueOnce({ items: [newerTrack], page: 1, pageSize: 100, total: 1, totalPages: 1 });
    mocks.gateway.getTrackMetadata.mockReturnValueOnce(pendingFetch);

    wrapper = mount(TracksPage, {
      global: {
        plugins: [[VueQueryPlugin, vueQueryPluginOptions]],
        stubs: { BaseDialog: dialogStub, VirtualTable: tableStub, RouterLink: true, TagScrapeDialog: true, BatchTagScrapeDialog: true, TrackStatusDisc: true },
      },
    });
    await vi.waitFor(() => expect(wrapper!.find('button[aria-label="编辑曲目：曲目"]').exists()).toBe(true));
    await wrapper.get('button[aria-label="编辑曲目：曲目"]').trigger("click");
    await nextTick();

    expect(editor().find("input").exists()).toBe(false);
    expect(saveButton().element.disabled).toBe(true);

    resolveFetch(record(2, { title: "最新远端标题" }));
    await vi.waitFor(() => expect(field("标题").element.value).toBe("最新远端标题"));
    expect(saveButton().element.disabled).toBe(false);
  });

  it("populates the waiting newer snapshot as soon as manual edits are reverted", async () => {
    await openEditor();
    await field("标题").setValue("临时修改");
    server = record(2, { album: "远端新专辑" });
    await invalidateAdminMusicQueries();
    await vi.waitFor(() => expect(mocks.notify).toHaveBeenCalledWith(
      "warning", "曲目远端数据已变化", expect.any(String),
    ));
    expect(field("专辑").element.value).toBe("旧专辑");

    await field("标题").setValue(track.title);
    await vi.waitFor(() => expect(field("专辑").element.value).toBe("远端新专辑"));
  });
});
