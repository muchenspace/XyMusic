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
  playerBarBackdropEnabled: false,
  playerBackdropMode: "dynamic" as const,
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
  it("chooses all player backgrounds without changing the main window switch", async () => {
    const wrapper = mount(SettingsView, { props, global: { stubs: { teleport: true } } });
    await wrapper.get("#settings-category-system").trigger("click");
    const row = wrapper.findAll(".field-group").find(field => field.text().includes("播放页背景"))!;
    const select = row.get('[role="combobox"]');
    for (const [index, mode] of (["theme", "static", "dynamic"] as const).entries()) {
      await select.trigger("click");
      const choices = row.findAll('[role="option"]');
      expect(choices.map(choice => choice.text())).toEqual([
        expect.stringContaining("不渐变"), expect.stringContaining("静态渐变"), expect.stringContaining("动态渐变"),
      ]);
      expect(choices[0]!.text()).toContain("播放栏");
      expect(choices[2]!.text()).toContain("暂停时也会流动");
      await choices[index]!.trigger("click");
      await wrapper.setProps({ playerBackdropMode: mode });
    }
    expect(wrapper.emitted("update:playerBackdropMode")).toEqual([["theme"], ["static"], ["dynamic"]]);
    expect(wrapper.emitted("update:windowBackdropEnabled")).toBeUndefined();
    expect(wrapper.emitted("update:playerBarBackdropEnabled")).toBeUndefined();
    wrapper.unmount();
  });

  it("switches between manual and silent cross-device playback", async () => {
    const wrapper = mount(SettingsView, { props });
    await wrapper.get("#settings-category-playback").trigger("click");
    const group = wrapper.get('#playback-handoff-mode[role="radiogroup"]');
    const capsule = group.get<HTMLInputElement>('input[type="radio"][value="capsule"]');
    const silent = group.get<HTMLInputElement>('input[type="radio"][value="silent"]');
    const description = () => wrapper.get('#playback-handoff-description [aria-hidden="false"]').text();
    expect(capsule.element.checked).toBe(true);
    expect(silent.element.checked).toBe(false);
    expect(description()).toContain("点击后");
    await silent.setValue(true);
    await wrapper.setProps({ handoffMode: "silent" });
    expect(silent.element.checked).toBe(true);
    expect(capsule.element.checked).toBe(false);
    expect(description()).toContain("保持暂停");
    await capsule.setValue(true);
    await wrapper.setProps({ handoffMode: "capsule" });
    expect(capsule.element.checked).toBe(true);
    expect(description()).toContain("点击后");
    expect(wrapper.emitted("update:handoffMode")).toEqual([["silent"], ["capsule"]]);
    wrapper.unmount();
  });

  it("allows the main window backdrop to be toggled independently of the theme", async () => {
    const wrapper = mount(SettingsView, { props });
    await wrapper.get("#settings-category-system").trigger("click");
    const toggle = wrapper.get<HTMLInputElement>('#window-backdrop[role="switch"]');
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

  it("persists the bar switch without changing the window or overriding the selected mode", async () => {
    const wrapper = mount(SettingsView, { props });
    await wrapper.get("#settings-category-system").trigger("click");
    const toggle = wrapper.get<HTMLInputElement>('#player-bar-backdrop[role="switch"]');
    expect(toggle.element.labels?.[0]?.textContent).toContain("主界面播放栏渐变");
    expect(toggle.element.checked).toBe(false);
    await toggle.setValue(true);
    await wrapper.setProps({ playerBarBackdropEnabled: true, playerBackdropMode: "theme" });
    expect(toggle.element.checked).toBe(true);
    await toggle.setValue(false);
    expect(wrapper.emitted("update:playerBarBackdropEnabled")).toEqual([[true], [false]]);
    expect(wrapper.emitted("update:windowBackdropEnabled")).toBeUndefined();
    expect(wrapper.emitted("update:playerBackdropMode")).toBeUndefined();
    wrapper.unmount();
  });

  it("keeps numeric and boolean values when selecting playback options by keyboard or pointer", async () => {
    const wrapper = mount(SettingsView, { props, global: { stubs: { teleport: true } } });
    await wrapper.get("#settings-category-playback").trigger("click");
    const field = (name: string) => wrapper.findAll(".field-group").find(row => row.text().includes(name))!;
    const fade = field("切歌淡入淡出").get('[role="combobox"]');
    await fade.trigger("click");
    expect(wrapper.get('[role="option"][aria-selected="true"]').text()).toContain("关闭");
    await fade.trigger("keydown", { key: "End" });
    await fade.trigger("keydown", { key: "Escape" });
    expect(fade.attributes("aria-expanded")).toBe("false");
    expect(wrapper.emitted("update:crossfadeSeconds")).toBeUndefined();
    await fade.trigger("click");
    await fade.trigger("keydown", { key: "ArrowDown" });
    await fade.trigger("keydown", { key: "Enter" });
    expect(wrapper.emitted("update:crossfadeSeconds")).toEqual([[1]]);

    const notifications = field("播放通知").get('[role="combobox"]');
    await notifications.trigger("click");
    await wrapper.findAll('[role="option"]').find(option => option.text().includes("开启"))!.trigger("click");
    expect(wrapper.emitted("update:notificationsEnabled")).toEqual([[true]]);
    expect(notifications.attributes("aria-expanded")).toBe("false");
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

    const modes = wrapper.get('#secondary-lyrics-mode[role="radiogroup"]');
    const description = () => wrapper.get('#secondary-lyrics-description [aria-hidden="false"]').text();
    expect(modes.get<HTMLInputElement>('input[value="translation"]').element.checked).toBe(true);
    expect(description()).toContain("自动显示音译");
    await modes.get('input[value="romanization"]').setValue(true);
    await wrapper.setProps({ lyricsSecondaryMode: "romanization" });
    expect(description()).toContain("自动显示翻译");
    await modes.get('input[value="off"]').setValue(true);
    await wrapper.setProps({ lyricsSecondaryMode: "off" });
    expect(description()).toContain("只显示原文");
    expect(wrapper.emitted("update:lyricsSecondaryMode")).toEqual([["romanization"], ["off"]]);

    expect(wrapper.find("#desktop-word-lyrics").exists()).toBe(false);
    wrapper.unmount();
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
