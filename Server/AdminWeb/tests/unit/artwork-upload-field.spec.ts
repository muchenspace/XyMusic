import { flushPromises, mount } from "@vue/test-utils";
import { describe, expect, it, vi } from "vitest";
import ArtworkUploadField from "@/components/ArtworkUploadField.vue";
import type { ArtworkUploadPhase } from "@/features/music/application/artwork-upload-use-case";

interface Call {
  signal: AbortSignal;
  onProgress(value: number): void;
  onPhase(value: ArtworkUploadPhase): void;
  resolve(result: { assetId: string }): void;
  reject(error: Error): void;
}

const calls = vi.hoisted(() => [] as Call[]);
vi.mock("@/presentation/admin-services", () => ({
  useAdminServices: () => ({
    artworkUpload: {
      execute: (_purpose: string, _id: string, _file: File, options: Omit<Call, "resolve" | "reject">) =>
        new Promise<{ assetId: string }>((resolve, reject) => { calls.push({ ...options, resolve, reject }); }),
    },
  }),
}));

describe("artwork upload ownership", () => {
  it.each(["resolve", "reject"])("ignores late %s, progress and cleanup of another target", async (outcome) => {
    calls.length = 0;
    const onCompleted = vi.fn();
    const wrapper = mount(ArtworkUploadField, { props: { onCompleted, targetId: "one", purpose: "ALBUM_ARTWORK", alt: "cover" } });
    const input = wrapper.get("input");
    Object.defineProperty(input.element, "files", { value: [new File(["x"], "cover.jpg")] });
    await input.trigger("change");
    const first = calls[0]!;
    await wrapper.setProps({ targetId: "two" });
    expect(first.signal.aborted).toBe(true);
    await input.trigger("change");
    const second = calls[1]!;
    second.onPhase("uploading");
    second.onProgress(32);
    first.onProgress(99);
    first.onPhase("completing");
    if (outcome === "resolve") first.resolve({ assetId: "obsolete" });
    else first.reject(new Error("obsolete"));
    await flushPromises();
    expect(wrapper.emitted("completed")).toBeUndefined();
    expect(wrapper.text()).not.toContain("obsolete");
    expect(wrapper.text()).toContain("32%");
    await wrapper.setProps({ purpose: "ARTIST_ARTWORK" });
    expect(second.signal.aborted).toBe(true);
    second.resolve({ assetId: "cancelled" });
    await input.trigger("change");
    calls[2]!.resolve({ assetId: "current" });
    await flushPromises();
    expect(wrapper.emitted("completed")).toEqual([[{ assetId: "current" }]]);
    await input.trigger("change");
    wrapper.unmount();
    expect(calls[3]!.signal.aborted).toBe(true);
    calls[3]!.resolve({ assetId: "unmounted" });
    await flushPromises();
    expect(onCompleted).toHaveBeenCalledTimes(1);
  });
});
