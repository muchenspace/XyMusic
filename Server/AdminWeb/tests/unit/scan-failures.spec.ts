import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { nextTick } from "vue";
import SourcesPage from "@/pages/sources/SourcesPage.vue";
import ScanFailuresDialog from "@/pages/sources/ScanFailuresDialog.vue";
import { sourceQueryKeys } from "@/features/sources/presentation/query-keys";
import type { LibrarySource, ScanFileFailure, SourceScan, SourceScanPage } from "@/features/sources/domain/models";
import { DEFAULT_PAGE_SIZE } from "@/shared/presentation/pagination";

const mock = vi.hoisted(() => ({
  sourceAdmin: { list: vi.fn(), listScans: vi.fn(), listScanFailures: vi.fn(), listFailedFiles: vi.fn(), watchScan: vi.fn() },
  cache: { scans: { upsertScan: vi.fn(), refresh: vi.fn(), refreshCatalog: vi.fn() } },
  health: { execute: vi.fn() },
  notify: vi.fn(),
}));
vi.mock("@/presentation/admin-services", () => ({ useAdminServices: () => mock }));
vi.mock("@/stores/ui", () => ({ useUiStore: () => ({ notify: mock.notify }) }));

const createdAt = "2027-01-01T00:00:00Z";
const source: LibrarySource = {
  id: "source-1", name: "本地音乐", path: "music", mode: "READ_ONLY", status: "READY", enabled: true,
  scanOnStartup: false, scanIntervalMinutes: null, includePatterns: [], excludePatterns: [],
  fileCount: 7, failedFileCount: 1, trackCount: 6, version: 1, createdAt, updatedAt: createdAt,
};
const failedItem: ScanFileFailure = { path: "歌手/专辑/出错.flac", stage: "PROBE", code: "INVALID_AUDIO_DATA", message: "无法识别音频格式。" };
function run(overrides: Partial<SourceScan> = {}): SourceScan {
  return {
    id: "scan-1", rootId: source.id, status: "COMPLETED", discoveredFiles: 7, processedFiles: 7, failedFiles: 1,
    cancelRequested: false, createdAt, updatedAt: createdAt, ...overrides,
  };
}
function page<T>(items: T[]) {
  return { items, total: items.length, page: 1, pageSize: DEFAULT_PAGE_SIZE, totalPages: Math.ceil(items.length / DEFAULT_PAGE_SIZE) };
}

let wrapper: VueWrapper;
let client: QueryClient;
const scanKey = sourceQueryKeys.scans(source.id, { page: 1, pageSize: DEFAULT_PAGE_SIZE, cursor: "" });
const dialog = {
  props: ["modelValue", "title", "description"],
  template: "<section v-if='modelValue' role='dialog'><h2>{{ title }}</h2>{{ description }}<slot /><slot name='footer' /><button type='button' aria-label='关闭' @click='$emit(\"update:modelValue\",false)' /></section>",
};

beforeEach(() => {
  client = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 60_000 } } });
  mock.health.execute.mockResolvedValue({ status: "ready", worker: { available: true } });
  mock.sourceAdmin.list.mockResolvedValue(page([source]));
  mock.sourceAdmin.listScanFailures.mockResolvedValue(page([failedItem]));
  mock.sourceAdmin.listFailedFiles.mockResolvedValue(page([{ id: "current-1", path: "现在/失败.mp3", status: "FAILED", lastError: "没有读取权限。" }]));
  mock.sourceAdmin.watchScan.mockReturnValue({ close: vi.fn() });
  mock.cache.scans.upsertScan.mockImplementation((_id: string, scan: SourceScan) => client.setQueryData<SourceScanPage>(scanKey, page([scan])));
});

afterEach(() => {
  wrapper?.unmount();
  client.clear();
  vi.resetAllMocks();
});

async function open(scans: SourceScan[]) {
  mock.sourceAdmin.listScans.mockResolvedValue(page(scans));
  wrapper = mount(SourcesPage, {
    global: { plugins: [[VueQueryPlugin, { queryClient: client }]], stubs: { BaseDialog: dialog } },
  });
  await vi.waitFor(() => expect(wrapper.findAll("tbody tr").length).toBe(scans.length));
  await flushPromises();
}

describe("source scan diagnostics", () => {
  it("renders file paths as selectable plain text in the actual dialog and closes it", async () => {
    const path = "专辑/<track>&歌名.flac";
    mock.sourceAdmin.listScanFailures.mockResolvedValue(page([{ ...failedItem, path }]));
    wrapper = mount(ScanFailuresDialog, {
      attachTo: document.body,
      props: { sourceId: source.id, sourceName: source.name, scan: run() },
      global: { plugins: [[VueQueryPlugin, { queryClient: client }]] },
    });
    await vi.waitFor(() => expect(document.querySelector('[role="dialog"] li')?.textContent).toContain(path));
    const panel = document.querySelector('[role="dialog"]');
    expect(panel?.querySelector("track")).toBeNull();
    expect(panel?.textContent).toContain("音频解析");
    panel?.querySelector<HTMLButtonElement>('[aria-label="关闭"]')?.click();
    await nextTick();
    expect(wrapper.emitted("close")).toHaveLength(1);
  });

  it("shows a file and its reason inline, reuses the first page, then pages by the selected scan", async () => {
    const next = { ...failedItem, path: "另一个目录/出错.flac", stage: "READ", message: "没有读取权限。" };
    mock.sourceAdmin.listScanFailures
      .mockResolvedValueOnce({ ...page([failedItem]), total: 51, totalPages: 2, nextCursor: "after-50" })
      .mockResolvedValueOnce({ ...page([next]), page: 2, total: 51, totalPages: 2 });
    await open([run({ processedFiles: 60, discoveredFiles: 60, failedFiles: 51 })]);
    expect(wrapper.text()).toContain("部分文件扫描失败");
    expect(wrapper.text()).toContain(failedItem.path);
    expect(wrapper.text()).toContain(failedItem.message);
    expect(mock.notify).not.toHaveBeenCalled();
    await wrapper.get("tbody button").trigger("click");
    expect(wrapper.get('[role="dialog"]').text()).toContain("音频解析");
    expect(wrapper.get('[role="dialog"]').text()).toContain(failedItem.code);
    expect(mock.sourceAdmin.listScanFailures).toHaveBeenCalledTimes(1);
    await wrapper.get('[role="dialog"] [aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(wrapper.get('[role="dialog"]').text()).toContain(next.path));
    expect(mock.sourceAdmin.listScanFailures).toHaveBeenLastCalledWith(source.id, "scan-1",
      { page: 2, pageSize: DEFAULT_PAGE_SIZE, cursor: "after-50" }, expect.anything());
    expect(wrapper.get('[role="dialog"]').text()).not.toContain(failedItem.path);
    expect(mock.sourceAdmin.listFailedFiles).not.toHaveBeenCalled();
  });

  it("separates historical failures, missing details and the current file list", async () => {
    mock.sourceAdmin.listScanFailures.mockResolvedValue(page([]));
    await open([run({ failedFiles: 0 }), run({ id: "old" })]);
    expect(mock.sourceAdmin.listScanFailures).not.toHaveBeenCalled();
    await wrapper.get("tbody button").trigger("click");
    await vi.waitFor(() => expect(wrapper.get('[role="dialog"]').text()).toContain("未保存逐文件明细"));
    expect(mock.sourceAdmin.listScanFailures).toHaveBeenCalledWith(source.id, "old", expect.anything(), expect.anything());
    expect(mock.sourceAdmin.listFailedFiles).not.toHaveBeenCalled();
    await wrapper.get('[role="dialog"] button').trigger("click");
    await vi.waitFor(() => expect(wrapper.get('[role="dialog"]').text()).toContain("现在/失败.mp3"));
    expect(wrapper.get('[role="dialog"]').text()).toContain("没有读取权限");
    expect(wrapper.get('[role="dialog"]').text()).not.toContain("扫描 ID");
    await wrapper.get('[role="dialog"] [aria-label="关闭"]').trigger("click");
    expect(wrapper.find('[role="dialog"]').exists()).toBe(false);
    await wrapper.get("article button[aria-label^='查看']").trigger("click");
    expect(wrapper.get('[role="dialog"]').text()).toContain("当前失败文件");
  });

  it("shows task-wide errors without asking for a fictional failed file", async () => {
    const task = run({ status: "FAILED", failedFiles: 0, lastError: "目录未挂载", lastErrorCode: "LIBRARY_SCAN_ROOT_MISSING" });
    await open([task]);
    expect(wrapper.get("tbody").text()).toContain("目录未挂载");
    await wrapper.get("tbody button").trigger("click");
    expect(wrapper.get('[role="dialog"]').text()).toContain("LIBRARY_SCAN_ROOT_MISSING");
    expect(wrapper.get('[role="dialog"]').text()).toContain("扫描 ID scan-1");
    expect(mock.sourceAdmin.listScanFailures).not.toHaveBeenCalled();
    expect(mock.sourceAdmin.listFailedFiles).not.toHaveBeenCalled();
  });

  it("opens the right source's failed move even when its catalog file stayed available", async () => {
    const scan = run({ rootId: "source-2", id: "move" });
    mock.sourceAdmin.list.mockResolvedValue(page([source, {
      ...source, id: scan.rootId, name: "次要音源", latestRun: scan, failedFileCount: 0,
    }]));
    mock.sourceAdmin.listScanFailures.mockResolvedValue(page([{
      path: "新目录/歌曲.flac", stage: "RELOCATION", code: "SOURCE_PATH_FROZEN", message: "正在写回标签。",
    }]));
    await open([run({ failedFiles: 0 })]);
    expect(mock.sourceAdmin.listScanFailures).not.toHaveBeenCalled();
    const button = wrapper.findAll("article button").find((element) => element.text().includes("最近一次扫描"));
    expect(button).toBeDefined();
    await button?.trigger("click");
    await vi.waitFor(() => expect(wrapper.get('[role="dialog"]').text()).toContain("新目录/歌曲.flac"));
    expect(wrapper.get('[role="dialog"]').text()).toContain("路径核对");
    expect(mock.sourceAdmin.listScanFailures).toHaveBeenCalledWith(scan.rootId, scan.id, expect.anything(), expect.anything());
    expect(mock.sourceAdmin.listFailedFiles).not.toHaveBeenCalled();
  });

  it("retries a failed query without implying that a scan has no diagnostics", async () => {
    mock.sourceAdmin.listScanFailures.mockRejectedValueOnce(new Error("unavailable"));
    await open([run({ failedFiles: 0 }), run({ id: "prior" })]);
    await wrapper.get("tbody button").trigger("click");
    await vi.waitFor(() => expect(wrapper.get('[role="dialog"]').text()).toContain("无法加载失败文件"));
    await wrapper.get('[role="alert"] button').trigger("click");
    await vi.waitFor(() => expect(wrapper.get('[role="dialog"]').text()).toContain(failedItem.path));
  });

  it("updates the open failure view on completion, including the final error and later files", async () => {
    const startedAt = "2027-01-01T00:01:00Z";
    const completedAt = "2027-01-01T00:03:00Z";
    await open([run({ status: "RUNNING", startedAt, processedFiles: 2, failedFiles: 1 })]);
    expect(mock.sourceAdmin.listScanFailures).not.toHaveBeenCalled();
    await wrapper.get("tbody button").trigger("click");
    await vi.waitFor(() => expect(wrapper.get('[role="dialog"]').text()).toContain(failedItem.path));
    const lateFile = { ...failedItem, path: "较晚发现的文件.wav" };
    mock.sourceAdmin.listScanFailures.mockResolvedValue(page([failedItem, lateFile]));
    const failed = run({ status: "FAILED", startedAt, completedAt, updatedAt: completedAt, failedFiles: 2,
      lastError: "清理缺失文件记录失败", lastErrorCode: "LIBRARY_SCAN_CLEANUP_FAILED" });
    client.setQueryData<SourceScanPage>(scanKey, page([failed]));
    await vi.waitFor(() => expect(wrapper.get('[role="dialog"]').text()).toContain(lateFile.path));
    expect(wrapper.get('[role="dialog"]').text()).toContain("清理缺失文件记录失败");
    expect(mock.sourceAdmin.listScanFailures).toHaveBeenCalledTimes(2);
    expect(mock.notify).toHaveBeenCalledExactlyOnceWith("error", "扫描失败", "清理缺失文件记录失败");
  });

  it("never shows a different source's path while a new failure page is pending", async () => {
    mock.sourceAdmin.list.mockResolvedValue(page([source, { ...source, id: "source-2", name: "第二个音源" }]));
    mock.sourceAdmin.listScans.mockImplementation(async (sourceId: string) => page([run({ rootId: sourceId, id: sourceId + "-run" })]));
    let finish: ((value: ReturnType<typeof page<ScanFileFailure>>) => void) | undefined;
    mock.sourceAdmin.listScanFailures.mockResolvedValueOnce(page([failedItem])).mockImplementationOnce(
      () => new Promise<ReturnType<typeof page<ScanFileFailure>>>((resolve) => { finish = resolve; }),
    );
    wrapper = mount(SourcesPage, {
      global: { plugins: [[VueQueryPlugin, { queryClient: client }]], stubs: { BaseDialog: dialog } },
    });
    await vi.waitFor(() => expect(wrapper.text()).toContain(failedItem.path));
    await wrapper.get("select.min-w-48").setValue("source-2");
    await vi.waitFor(() => expect(finish).toBeTypeOf("function"));
    expect(wrapper.text()).not.toContain(failedItem.path);
    finish?.(page([{ ...failedItem, path: "第二个音源/坏文件.wav" }]));
    await vi.waitFor(() => expect(wrapper.text()).toContain("第二个音源/坏文件.wav"));
  });

  it.each([
    ["COMPLETED", 0, "success", "扫描完成"],
    ["COMPLETED", 1, "warning", "部分文件扫描失败"],
    ["FAILED", 7, "error", "全部文件扫描失败"],
    ["FAILED", 0, "error", "扫描失败"],
    ["CANCELLED", 0, null, null],
  ] as const)("notifies once on %s with %i failed files", async (status, failedFiles, kind, title) => {
    await open([run({ status: "RUNNING", processedFiles: 1, failedFiles: 0 })]);
    expect(mock.sourceAdmin.watchScan).toHaveBeenCalledTimes(1);
    const terminal = run({ status, failedFiles,
      lastErrorCode: failedFiles === 7 ? "LIBRARY_SCAN_ALL_FILES_FAILED" : null,
      lastError: status === "FAILED" && failedFiles === 0 ? "目录不可读" : null,
    });
    const progress = mock.sourceAdmin.watchScan.mock.calls[0]?.[2];
    progress(terminal);
    await nextTick();
    await flushPromises();
    expect(mock.notify).toHaveBeenCalledTimes(kind ? 1 : 0);
    if (kind) expect(mock.notify).toHaveBeenCalledWith(kind, title, terminal.lastError ?? expect.any(String));
    if (!failedFiles) expect(mock.sourceAdmin.listScanFailures).not.toHaveBeenCalled();
  });
});
