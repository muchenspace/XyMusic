import { mount } from "@vue/test-utils";
import { describe, expect, it } from "vitest";
import SettingsView from "../src/presentation/components/SettingsView.vue";

const props = {
  user: {
    id: "user-1",
    username: "listener",
    displayName: "Listener",
    bio: null,
    role: "USER" as const,
    version: 1,
  },
  serverConfig: { protocol: "https" as const, host: "music.example.com", port: "443" },
  crossfadeSeconds: 0,
  notificationsEnabled: false,
  handoffMode: "capsule" as const,
  theme: "dark" as const,
  themePreference: "system" as const,
  windowBackdropEnabled: false,
  lyricsFontScale: 1,
  lyricsTextColor: "#8e98a3",
  lyricsHighlightColor: "#d7e6f3",
  desktopLyricsVisible: false,
  desktopLyricsLocked: false,
  desktopLyricsFullscreenBehavior: "show" as const,
  desktopLyricsFontScale: 1,
  desktopLyricsTextColor: "#f4f5f7",
  desktopLyricsHighlightColor: "#cf9437",
  lyricsSecondaryMode: "translation" as const,
  savingProfile: false,
  uploadingAvatar: false,
  switchingServer: false,
  error: "",
};

describe("settings view", () => {
  it("switches between manual and silent cross-device playback", async () => {
    const wrapper = mount(SettingsView, { props });
    await wrapper.get("#settings-category-playback").trigger("click");
    const select = wrapper.get<HTMLSelectElement>("#playback-handoff-mode");
    expect(select.element.value).toBe("capsule");
    await select.setValue("silent");
    await wrapper.setProps({ handoffMode: "silent" });
    expect(wrapper.text()).toContain("保持暂停");
    await select.setValue("capsule");
    expect(wrapper.emitted("update:handoffMode")).toEqual([["silent"], ["capsule"]]);
    wrapper.unmount();
  });

  it("allows the main window backdrop to be toggled independently of the theme", async () => {
    const wrapper = mount(SettingsView, { props });
    await wrapper.get("#settings-category-system").trigger("click");
    const toggle = wrapper.get<HTMLInputElement>('input[role="switch"]');
    expect(toggle.element.labels?.[0]?.textContent).toContain("主窗口背景跟随专辑封面");
    expect(toggle.element.checked).toBe(false);

    await toggle.setValue(true);
    await wrapper.setProps({ windowBackdropEnabled: true, theme: "light" });
    expect(toggle.element.checked).toBe(true);
    await toggle.setValue(false);
    expect(wrapper.emitted("update:windowBackdropEnabled")).toEqual([[true], [false]]);
    expect(wrapper.emitted("update:themePreference")).toBeUndefined();
    wrapper.unmount();
  });

  it("switches second-level categories and emits playback lyrics font changes", async () => {
    const wrapper = mount(SettingsView, { props });

    expect(wrapper.get("#settings-category-account").attributes("aria-current")).toBe("page");
    expect(wrapper.text()).toContain("个人资料");
    expect(wrapper.text()).not.toContain("播放页歌词");

    await wrapper.get("#settings-category-lyrics").trigger("click");

    expect(wrapper.get("#settings-category-lyrics").attributes("aria-current")).toBe("page");
    expect(wrapper.text()).toContain("播放页歌词");
    expect(wrapper.text()).toContain("桌面歌词");
    expect(wrapper.text()).not.toContain("个人资料");

    await wrapper.get("#playback-lyrics-font-scale").setValue("1.15");
    expect(wrapper.emitted("update:lyricsFontScale")).toEqual([[1.15]]);
    expect(wrapper.emitted("flushLyricsPreferences")).toEqual([[]]);

    expect(wrapper.find("#playback-word-lyrics").exists()).toBe(false);

    await wrapper.get("#playback-lyrics-text-color").setValue("#123456");
    expect(wrapper.emitted("update:lyricsTextColor")).toEqual([["#123456"]]);

    await wrapper.get("#playback-lyrics-highlight-color").setValue("#abcdef");
    expect(wrapper.emitted("update:lyricsHighlightColor")).toEqual([["#abcdef"]]);

    const secondarySelect = wrapper.findAll("select").find((select) => select.text().includes("优先音译"));
    expect(secondarySelect).toBeDefined();
    await secondarySelect!.setValue("romanization");
    expect(wrapper.emitted("update:lyricsSecondaryMode")).toEqual([["romanization"]]);

    expect(wrapper.find("#desktop-word-lyrics").exists()).toBe(false);
  });

  it("accepts image extensions as well as MIME types for Windows file pickers", () => {
    const wrapper = mount(SettingsView, { props });
    const accept = wrapper.get('input[type="file"]').attributes("accept");
    expect(accept).toContain(".jpg");
    expect(accept).toContain(".jpeg");
    expect(accept).toContain(".png");
    expect(accept).toContain(".webp");
  });
});
