import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vitest";

const sourceRoot = resolve(process.cwd(), "src");

describe("admin layout fill behavior", () => {
  it("lets the main content fill the full viewport width and vertical workspace", () => {
    const layout = readFileSync(resolve(sourceRoot, "layouts/AdminLayout.vue"), "utf8");
    const workspace = readFileSync(resolve(sourceRoot, "components/CollectionWorkspace.vue"), "utf8");
    const styles = readFileSync(resolve(sourceRoot, "styles/main.css"), "utf8");

    expect(layout).toContain("h-dvh min-h-0 flex-col overflow-hidden");
    expect(layout).toContain("min-h-0 w-full flex-1 flex-col overflow-y-auto px-4 pt-5 sm:px-6 lg:px-8");
    expect(layout).toContain("route.meta.fillViewport ? 'flex min-h-0 flex-1 flex-col' : 'shrink-0'");
    expect(layout).not.toContain("min-h-[calc(100vh-6rem)]");
    expect(layout).not.toContain('max-w-[1800px]');
    expect(layout).not.toContain('class="mx-auto max-w-[1800px]');
    expect(workspace).toContain("ui-card workspace-card flex min-h-0 flex-1 flex-col overflow-hidden");
    expect(styles).toContain("main .ui-card:not(.workspace-card)");
  });

  it("uses full-height CollectionWorkspace and fill virtual scrollers on list pages", () => {
    for (const pagePath of [
      "pages/music/TracksPage.vue",
      "pages/music/AlbumsPage.vue",
      "pages/music/ArtistsPage.vue",
      "pages/users/UsersPage.vue",
    ]) {
      const page = readFileSync(resolve(sourceRoot, pagePath), "utf8");
      expect(page).toContain("<CollectionWorkspace");
      expect(page).toContain("</CollectionWorkspace>");
      expect(page).toContain("\n        fill\n");
      expect(page).not.toContain("sticky top-[84px]");
    }
  });

  it("allows settings navigation and dashboard columns to stretch", () => {
    const settings = readFileSync(resolve(sourceRoot, "pages/settings/SettingsPage.vue"), "utf8");
    const dashboard = readFileSync(resolve(sourceRoot, "pages/dashboard/DashboardPage.vue"), "utf8");

    expect(settings).toContain('<nav class="ui-card p-2">');
    expect(settings).not.toContain('<nav class="ui-card h-max p-2">');
    expect(dashboard).toContain('<div class="grid gap-6">');
    expect(dashboard).not.toContain('<div class="grid content-start gap-6">');
  });
});
