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
