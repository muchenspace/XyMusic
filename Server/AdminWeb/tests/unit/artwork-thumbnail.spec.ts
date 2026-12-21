import { describe, expect, it } from "vitest";
import { artworkThumbnailUrl } from "@/shared/presentation/artwork-thumbnail";

describe("artworkThumbnailUrl", () => {
  const assetPath = "/api/v1/assets/56a64041-b8f3-4754-b33d-5b5c19809e25/version";

  it("requests a sized local asset with the existing content version", () => {
    expect(artworkThumbnailUrl(assetPath, 128)).toBe(`${assetPath}?size=128`);
    expect(artworkThumbnailUrl(`https://music.example${assetPath}`, 256)).toBe(`https://music.example${assetPath}?size=256`);
  });

  it("preserves other artwork URLs and already qualified requests", () => {
    for (const url of ["https://images.example/cover.jpg", `${assetPath}?token=signed`, `${assetPath}#fragment`]) {
      expect(artworkThumbnailUrl(url, 128)).toBe(url);
    }
  });
});
