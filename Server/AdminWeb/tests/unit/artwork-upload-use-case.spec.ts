import { describe, expect, it, vi } from "vitest";
import { ArtworkUploadUseCase, UploadCancelled, type ArtworkSource } from "@/features/music/application/artwork-upload-use-case";
import type { ChecksumPort } from "@/features/music/application/checksum-port";
import type { MediaUploadGateway } from "@/features/music/application/media-upload-gateway";

describe("ArtworkUploadUseCase", () => {
  it("rejects an oversized avatar before reserving an upload", async () => {
    const reserve = vi.fn();
    const gateway = {
      reserve,
      upload: vi.fn(),
      complete: vi.fn(),
    } as MediaUploadGateway<ArtworkSource>;
    const checksumPort = { checksum: vi.fn() } as ChecksumPort<ArtworkSource>;
    const file = {
      name: "avatar.png",
      type: "image/png",
      size: 5 * 1024 * 1024 + 1,
    } satisfies ArtworkSource;

    await expect(new ArtworkUploadUseCase(gateway, checksumPort).execute("USER_AVATAR", "user-1", file))
      .rejects.toThrow("头像文件不能超过 5 MiB");
    expect(reserve).not.toHaveBeenCalled();
  });
});

it("cancels after a checksum without reserving storage or depending on a browser file", async () => {
  const controller = new AbortController();
  const gateway = { reserve: vi.fn(), upload: vi.fn(), complete: vi.fn() };
  const checksum = async () => { controller.abort(); return "checksum"; };
  const upload = new ArtworkUploadUseCase<ArtworkSource>(gateway, { checksum });
  await expect(upload.execute("USER_AVATAR", "user-1", { name: "avatar.png", type: "image/png", size: 4 }, {
    signal: controller.signal,
  })).rejects.toBeInstanceOf(UploadCancelled);
  expect(gateway.reserve).not.toHaveBeenCalled();
});

describe("upload lifetime", () => {
  const file = { name: "cover.png", type: "image/png", size: 256 };
  it.each(["start", "reserve", "upload", "complete"])("stops when cancelled at %s", async (step) => {
    const controller = new AbortController();
    const cancelAt = (at: string) => { if (at === step) controller.abort(); };
    const checksum = vi.fn(async () => "checksum");
    const gateway = {
      reserve: vi.fn().mockImplementation(async () => { cancelAt("reserve"); return { id: "upload" }; }),
      upload: vi.fn(async () => { cancelAt("upload"); }),
      complete: vi.fn().mockImplementation(async () => { cancelAt("complete"); return { assetId: "old" }; }),
    };
    cancelAt("start");
    const upload = new ArtworkUploadUseCase<ArtworkSource>(gateway, { checksum });
    await expect(upload.execute("ALBUM_ARTWORK", "album", file, { signal: controller.signal }))
      .rejects.toBeInstanceOf(UploadCancelled);
    if (step === "start") expect(checksum).not.toHaveBeenCalled();
    else expect(gateway.reserve).toHaveBeenCalledWith(expect.objectContaining({ targetId: "album" }), controller.signal);
    if (step === "reserve") expect(gateway.upload).not.toHaveBeenCalled();
    if (step === "complete") expect(gateway.complete).toHaveBeenCalledWith("upload", controller.signal);
    else expect(gateway.complete).not.toHaveBeenCalled();
  });
});
