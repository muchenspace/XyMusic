<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { Camera, Headphones, Languages, LogOut, MonitorCog, Palette, Save, Server, ShieldCheck, UserRound } from "@lucide/vue";
import type { ServerConfig, ServerProtocol, UserProfile } from "../../application/ports/SessionRepository";
import type { DesktopLyricsFullscreenBehavior } from "../../application/ports/UserInterfacePreferences";
import type { PlaybackHandoffMode } from "../../application/ports/PlaybackSnapshotRepository";
import type { PlayerBackdropMode } from "../../application/ports/UserInterfacePreferences";
import type { SecondaryLyricsMode } from "../../domain/secondaryLyrics";
import type { ThemePreference } from "../stores/themeStore";
import PageHeader from "./ui/PageHeader.vue";
import GlassSelect from "./ui/GlassSelect.vue";
import GlassSelection from "./ui/GlassSelection.vue";

const props = defineProps<{
  user: UserProfile;
  serverConfig: ServerConfig;
  crossfadeSeconds: number;
  notificationsEnabled: boolean;
  handoffMode: PlaybackHandoffMode;
  theme: "dark" | "light";
  themePreference: ThemePreference;
  windowBackdropEnabled: boolean;
  playerBarBackdropEnabled: boolean;
  playerBackdropMode: PlayerBackdropMode;
  lyricsFontScale: number;
  lyricsTextColor: string;
  lyricsHighlightColor: string;
  desktopLyricsVisible: boolean;
  desktopLyricsLocked: boolean;
  desktopLyricsFullscreenBehavior: DesktopLyricsFullscreenBehavior;
  desktopLyricsFontScale: number;
  desktopLyricsTextColor: string;
  desktopLyricsHighlightColor: string;
  lyricsSecondaryMode: SecondaryLyricsMode;
  savingProfile: boolean;
  uploadingAvatar: boolean;
  switchingServer: boolean;
  error: string;
}>();
const emit = defineEmits<{
  "update:crossfadeSeconds": [value: number];
  "update:notificationsEnabled": [value: boolean];
  "update:handoffMode": [value: PlaybackHandoffMode];
  "update:themePreference": [value: ThemePreference];
  "update:windowBackdropEnabled": [value: boolean];
  "update:playerBarBackdropEnabled": [value: boolean];
  "update:playerBackdropMode": [value: PlayerBackdropMode];
  "update:lyricsFontScale": [value: number];
  "update:lyricsTextColor": [value: string];
  "update:lyricsHighlightColor": [value: string];
  flushLyricsPreferences: [];
  "update:desktopLyricsVisible": [value: boolean];
  "update:desktopLyricsLocked": [value: boolean];
  "update:desktopLyricsFullscreenBehavior": [value: DesktopLyricsFullscreenBehavior];
  "update:desktopLyricsFontScale": [value: number];
  "update:desktopLyricsTextColor": [value: string];
  "update:desktopLyricsHighlightColor": [value: string];
  "update:lyricsSecondaryMode": [value: SecondaryLyricsMode];
  updateProfile: [value: { displayName: string; bio: string | null }];
  uploadAvatar: [file: File];
  switchServer: [value: ServerConfig];
  logout: [];
  logoutAll: [];
}>();

type SettingsCategory = "account" | "playback" | "lyrics" | "system";
const handoffChoices = [
  { mode: "capsule", label: "胶囊提示", description: "启动或回到前台时，若本机空闲且另一台设备已手动暂停，显示提示。点击后接续播放。" },
  { mode: "silent", label: "静默替换播放栏", description: "启动或回到前台时，若本机空闲且另一台设备已手动暂停，自动恢复队列和进度，保持暂停。" },
] as const;
const secondaryLyricsChoices = [
  { mode: "translation", label: "优先翻译", description: "没有翻译时，自动显示音译。" },
  { mode: "romanization", label: "优先音译", description: "没有音译时，自动显示翻译。" },
  { mode: "off", label: "仅原文", description: "只显示原文，隐藏翻译和音译。" },
] as const;
const crossfadeOptions = [
  { value: 0, label: "关闭", hint: "预加载快速切换" },
  { value: 1, label: "1 秒" },
  { value: 2, label: "2 秒" },
  { value: 3, label: "3 秒" },
  { value: 5, label: "5 秒" },
] as const;
const notificationOptions = [
  { value: false, label: "关闭", hint: "不请求系统通知权限" },
  { value: true, label: "开启", hint: "切歌时显示系统通知" },
] as const;
const desktopVisibilityOptions = [
  { value: false, label: "关闭" },
  { value: true, label: "开启", hint: "主窗口隐藏后继续显示" },
] as const;
const desktopLockOptions = [
  { value: false, label: "解锁", hint: "可拖动和操作" },
  { value: true, label: "锁定", hint: "鼠标完全穿透" },
] as const;
const fullscreenOptions = [
  { value: "show", label: "继续显示" },
  { value: "hide", label: "自动隐藏", hint: "退出全屏后恢复" },
] as const;
const playerBackdropOptions = [
  { value: "theme", label: "不渐变", hint: "播放栏、播放页和弹窗都用主题色" },
  { value: "static", label: "静态渐变", hint: "封面取色，切歌时随机变换方向" },
  { value: "dynamic", label: "动态渐变", hint: "封面色彩交融，暂停时也会流动" },
] as const;
const themeOptions = computed(() => [
  { value: "system", label: "跟随系统", hint: props.theme === "dark" ? "当前深色" : "当前浅色" },
  { value: "light", label: "浅色" },
  { value: "dark", label: "深色" },
] as const);
const protocolOptions = [
  { value: "http", label: "HTTP" },
  { value: "https", label: "HTTPS" },
] as const;
const settingsCategories = [
  { id: "account", label: "账户", description: "个人资料、账号信息与登录状态", icon: UserRound },
  { id: "playback", label: "播放", description: "跨设备续播、切歌效果与播放通知", icon: Headphones },
  { id: "lyrics", label: "歌词", description: "播放页歌词与桌面歌词显示", icon: Languages },
  { id: "system", label: "外观与系统", description: "界面主题与服务器连接", icon: MonitorCog },
] as const;
const activeCategory = ref<SettingsCategory>("account");
const activeCategoryCopy = computed(() => settingsCategories.find((item) => item.id === activeCategory.value) ?? settingsCategories[0]);
const avatarInput = ref<HTMLInputElement | null>(null);
const avatarFailed = ref(false);
const displayName = ref(props.user.displayName);
const bio = ref(props.user.bio ?? "");
const serverProtocol = ref<ServerProtocol>(props.serverConfig.protocol);
const serverHost = ref(props.serverConfig.host);
const serverPort = ref(props.serverConfig.port);
const initials = computed(() => (props.user.displayName || props.user.username).trim().slice(0, 1).toUpperCase());
const serverComplete = computed(() => Boolean(serverHost.value.trim()) && validPort(serverPort.value));
const serverChanged = computed(() => serverProtocol.value !== props.serverConfig.protocol
  || serverHost.value.trim().toLowerCase() !== props.serverConfig.host.toLowerCase()
  || normalizedPort(serverPort.value) !== normalizedPort(props.serverConfig.port));

watch(() => props.user, (user) => {
  displayName.value = user.displayName;
  bio.value = user.bio ?? "";
});
watch(() => props.user.avatarUrl, () => { avatarFailed.value = false; });
watch(() => props.serverConfig, (server) => {
  serverProtocol.value = server.protocol;
  serverHost.value = server.host;
  serverPort.value = server.port;
}, { deep: true });

function selectAvatar() { avatarInput.value?.click(); }
function uploadSelectedAvatar(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  if (file) emit("uploadAvatar", file);
  input.value = "";
}
function saveProfile() {
  const name = displayName.value.trim();
  if (name) emit("updateProfile", { displayName: name, bio: bio.value.trim() || null });
}
function requestServerSwitch() {
  if (!serverComplete.value || !serverChanged.value || props.switchingServer) return;
  emit("switchServer", { protocol: serverProtocol.value, host: serverHost.value, port: normalizedPort(serverPort.value) });
}
function validPort(value: string): boolean {
  const parsed = Number(value.trim());
  return /^\d+$/.test(value.trim()) && Number.isInteger(parsed) && parsed >= 1 && parsed <= 65_535;
}
function normalizedPort(value: string): string { return validPort(value) ? String(Number(value.trim())) : value.trim(); }
</script>

<template>
  <section class="settings-view" aria-label="设置">
    <PageHeader title="设置" />
    <p v-if="error" class="inline-error" role="alert">{{ error }}</p>

    <div class="settings-layout">
      <nav class="settings-nav" aria-label="设置分类">
        <GlassSelection :index="settingsCategories.indexOf(activeCategoryCopy)" />
        <button
          v-for="item in settingsCategories"
          :id="`settings-category-${item.id}`"
          :key="item.id"
          type="button"
          class="settings-nav-item"
          :class="{ active: activeCategory === item.id }"
          :aria-current="activeCategory === item.id ? 'page' : undefined"
          aria-controls="settings-category-panel"
          @click="activeCategory = item.id"
        >
          <component :is="item.icon" :size="18" aria-hidden="true" />
          <span>{{ item.label }}</span>
        </button>
      </nav>

      <section
        id="settings-category-panel"
        :key="activeCategory"
        class="settings-panel"
        role="region"
        :aria-labelledby="`settings-category-${activeCategory}`"
      >
        <header class="settings-category-heading">
          <h3>{{ activeCategoryCopy.label }}</h3>
          <p>{{ activeCategoryCopy.description }}</p>
        </header>

        <div class="settings-grid">
          <template v-if="activeCategory === 'account'">
            <form class="settings-card settings-card--profile" @submit.prevent="saveProfile">
              <div class="settings-card-heading"><span class="settings-icon"><UserRound :size="19" /></span><div><h3>个人资料</h3><p>管理头像与公开显示信息</p></div></div>
              <div class="avatar-setting">
                <img v-if="user.avatarUrl && !avatarFailed" :src="user.avatarUrl" :alt="`${user.displayName}的当前头像`" @error="avatarFailed = true" />
                <span v-else aria-hidden="true">{{ initials }}</span>
                <div><strong>{{ user.displayName }}</strong><small>支持 JPG、PNG、WebP，最大 5MB</small><button type="button" class="secondary-button" :disabled="uploadingAvatar" @click="selectAvatar"><Camera :size="16" />{{ uploadingAvatar ? "正在上传…" : "更换头像" }}</button></div>
                <input ref="avatarInput" class="visually-hidden" type="file" accept=".jpg,.jpeg,.png,.webp,image/jpeg,image/png,image/webp" aria-label="选择新头像" @change="uploadSelectedAvatar" />
              </div>
              <label class="field-group"><span>昵称</span><input v-model="displayName" maxlength="64" required /></label>
              <label class="field-group"><span>个人简介</span><textarea v-model="bio" maxlength="500" rows="4" placeholder="介绍一下自己"></textarea></label>
              <div class="settings-actions"><button class="primary-button" type="submit" :disabled="savingProfile || !displayName.trim()"><Save :size="16" />{{ savingProfile ? "正在保存…" : "保存资料" }}</button></div>
            </form>

            <section class="settings-card">
              <div class="settings-card-heading"><span class="settings-icon"><ShieldCheck :size="19" /></span><div><h3>账号信息</h3><p>当前登录账号</p></div></div>
              <dl class="account-details">
                <div><dt>用户名</dt><dd>@{{ user.username }}</dd></div>
                <div><dt>角色</dt><dd>{{ user.role === "ADMIN" ? "管理员" : "用户" }}</dd></div>
              </dl>
            </section>

            <section class="settings-card danger-zone">
              <div class="settings-card-heading"><span class="settings-icon"><LogOut :size="19" /></span><div><h3>登录状态</h3><p>管理当前设备和其他已登录设备</p></div></div>
              <div class="setting-row"><div><strong>退出当前设备</strong><small>清除本机登录状态与播放队列</small></div><button type="button" class="secondary-button" @click="emit('logout')">退出</button></div>
              <div class="setting-row danger"><div><strong>退出所有设备</strong><small>账号需要在全部设备上重新登录</small></div><button type="button" class="danger-button" @click="emit('logoutAll')">全部退出</button></div>
            </section>
          </template>

          <template v-else-if="activeCategory === 'playback'">
            <section class="settings-card">
              <div class="settings-card-heading"><span class="settings-icon"><Headphones :size="19" /></span><div><h3>播放偏好</h3><p>设置跨设备续播、切歌效果与系统通知</p></div></div>
              <div class="field-group segmented-setting">
                <span id="playback-handoff-label">跨设备续播方式</span>
                <div
                  id="playback-handoff-mode"
                  class="setting-modes"
                  :style="{ '--count': handoffChoices.length, '--index': handoffChoices.findIndex(choice => choice.mode === handoffMode) }"
                  role="radiogroup"
                  aria-labelledby="playback-handoff-label"
                  aria-describedby="playback-handoff-description"
                >
                  <label v-for="choice in handoffChoices" :key="choice.mode">
                    <input
                      class="visually-hidden"
                      type="radio"
                      name="playback-handoff-mode"
                      :value="choice.mode"
                      :checked="choice.mode === handoffMode"
                      @change="emit('update:handoffMode', choice.mode)"
                    />
                    <span>{{ choice.label }}</span>
                  </label>
                </div>
                <small id="playback-handoff-description" class="mode-description" aria-live="polite">
                  <span
                    v-for="choice in handoffChoices"
                    :key="choice.mode"
                    :aria-hidden="choice.mode !== handoffMode"
                  >{{ choice.description }}</span>
                </small>
              </div>
              <GlassSelect
                label="切歌淡入淡出"
                :model-value="crossfadeSeconds"
                :options="crossfadeOptions"
                @update:model-value="emit('update:crossfadeSeconds', $event)"
              />
              <GlassSelect
                label="播放通知"
                :model-value="notificationsEnabled"
                :options="notificationOptions"
                @update:model-value="emit('update:notificationsEnabled', $event)"
              />
            </section>
          </template>

          <template v-else-if="activeCategory === 'lyrics'">
            <section class="settings-card">
              <div class="settings-card-heading"><span class="settings-icon"><Languages :size="19" /></span><div><h3>播放页歌词</h3><p>支持 Ctrl + 鼠标滚轮调节字号，深浅主题分别保存颜色</p></div></div>
              <label class="field-group lyrics-font-setting">
                <span>字号 <output for="playback-lyrics-font-scale">{{ Math.round(lyricsFontScale * 100) }}%</output></span>
                <input
                  id="playback-lyrics-font-scale"
                  :value="lyricsFontScale"
                  type="range"
                  min="0.85"
                  max="1.25"
                  step="0.05"
                  aria-label="播放页歌词字号"
                  :aria-valuetext="`${Math.round(lyricsFontScale * 100)}%`"
                  :style="{ '--range-progress': `${(lyricsFontScale - 0.85) / 0.4 * 100}%` }"
                  @input="emit('update:lyricsFontScale', Number(($event.target as HTMLInputElement).value))"
                  @change="emit('flushLyricsPreferences')"
                />
              </label>
              <div class="lyrics-color-settings">
                <label class="field-group">
                  <span>普通文字（{{ theme === "dark" ? "深色主题" : "浅色主题" }}）</span>
                  <input
                    id="playback-lyrics-text-color"
                    :value="lyricsTextColor"
                    type="color"
                    :aria-label="`播放页歌词普通文字颜色，当前${theme === 'dark' ? '深色' : '浅色'}主题`"
                    @input="emit('update:lyricsTextColor', ($event.target as HTMLInputElement).value)"
                    @change="emit('flushLyricsPreferences')"
                  />
                </label>
                <label class="field-group">
                  <span>高亮文字（{{ theme === "dark" ? "深色主题" : "浅色主题" }}）</span>
                  <input
                    id="playback-lyrics-highlight-color"
                    :value="lyricsHighlightColor"
                    type="color"
                    :aria-label="`播放页歌词高亮文字颜色，当前${theme === 'dark' ? '深色' : '浅色'}主题`"
                    @input="emit('update:lyricsHighlightColor', ($event.target as HTMLInputElement).value)"
                    @change="emit('flushLyricsPreferences')"
                  />
                </label>
              </div>
              <div class="field-group segmented-setting">
                <span id="secondary-lyrics-label">歌词翻译与音译</span>
                <div
                  id="secondary-lyrics-mode"
                  class="setting-modes"
                  :style="{ '--count': secondaryLyricsChoices.length, '--index': secondaryLyricsChoices.findIndex(choice => choice.mode === lyricsSecondaryMode) }"
                  role="radiogroup"
                  aria-labelledby="secondary-lyrics-label"
                  aria-describedby="secondary-lyrics-description"
                >
                  <label v-for="choice in secondaryLyricsChoices" :key="choice.mode">
                    <input
                      class="visually-hidden"
                      type="radio"
                      name="secondary-lyrics-mode"
                      :value="choice.mode"
                      :checked="choice.mode === lyricsSecondaryMode"
                      @change="emit('update:lyricsSecondaryMode', choice.mode)"
                    />
                    <span>{{ choice.label }}</span>
                  </label>
                </div>
                <small id="secondary-lyrics-description" class="mode-description" aria-live="polite">
                  <span
                    v-for="choice in secondaryLyricsChoices"
                    :key="choice.mode"
                    :aria-hidden="choice.mode !== lyricsSecondaryMode"
                  >{{ choice.description }}</span>
                </small>
              </div>
            </section>

            <section class="settings-card">
              <div class="settings-card-heading"><span class="settings-icon"><MonitorCog :size="19" /></span><div><h3>桌面歌词</h3><p>控制独立悬浮歌词窗口、交互方式和显示效果</p></div></div>
              <GlassSelect
                label="显示桌面歌词"
                :model-value="desktopLyricsVisible"
                :options="desktopVisibilityOptions"
                @update:model-value="emit('update:desktopLyricsVisible', $event)"
              />
              <GlassSelect
                label="鼠标交互"
                :model-value="desktopLyricsLocked"
                :options="desktopLockOptions"
                @update:model-value="emit('update:desktopLyricsLocked', $event)"
              />
              <GlassSelect
                label="其他应用全屏时"
                :model-value="desktopLyricsFullscreenBehavior"
                :options="fullscreenOptions"
                @update:model-value="emit('update:desktopLyricsFullscreenBehavior', $event)"
              />
              <label class="field-group lyrics-font-setting">
                <span>字号 <output for="desktop-lyrics-font-scale">{{ Math.round(desktopLyricsFontScale * 100) }}%</output></span>
                <input
                  id="desktop-lyrics-font-scale"
                  :value="desktopLyricsFontScale"
                  type="range"
                  min="0.75"
                  max="1.5"
                  step="0.05"
                  aria-label="桌面歌词字号"
                  :aria-valuetext="`${Math.round(desktopLyricsFontScale * 100)}%`"
                  :style="{ '--range-progress': `${(desktopLyricsFontScale - 0.75) / 0.75 * 100}%` }"
                  @input="emit('update:desktopLyricsFontScale', Number(($event.target as HTMLInputElement).value))"
                />
              </label>
              <div class="lyrics-color-settings">
                <label class="field-group"><span>普通文字</span><input :value="desktopLyricsTextColor" type="color" @input="emit('update:desktopLyricsTextColor', ($event.target as HTMLInputElement).value)" /></label>
                <label class="field-group"><span>高亮文字</span><input :value="desktopLyricsHighlightColor" type="color" @input="emit('update:desktopLyricsHighlightColor', ($event.target as HTMLInputElement).value)" /></label>
              </div>
            </section>
          </template>

          <template v-else>
            <section class="settings-card">
              <div class="settings-card-heading"><span class="settings-icon"><Palette :size="19" /></span><div><h3>界面外观</h3><p>设置界面主题、播放页、主窗口和播放栏背景</p></div></div>
              <GlassSelect
                label="界面主题"
                :model-value="themePreference"
                :options="themeOptions"
                @update:model-value="emit('update:themePreference', $event)"
              />
              <GlassSelect
                label="播放页背景"
                :model-value="playerBackdropMode"
                :options="playerBackdropOptions"
                @update:model-value="emit('update:playerBackdropMode', $event)"
              />
              <label class="field-group settings-switch">
                <span>主窗口背景跟随专辑封面</span>
                <input
                  type="checkbox"
                  role="switch"
                  id="window-backdrop"
                  :checked="windowBackdropEnabled"
                  @change="emit('update:windowBackdropEnabled', ($event.target as HTMLInputElement).checked)"
                />
              </label>
              <label class="field-group settings-switch">
                <span>主界面播放栏渐变</span>
                <input
                  id="player-bar-backdrop"
                  type="checkbox"
                  role="switch"
                  aria-describedby="player-bar-backdrop-summary"
                  :checked="playerBarBackdropEnabled"
                  @change="emit('update:playerBarBackdropEnabled', ($event.target as HTMLInputElement).checked)"
                />
              </label>
              <p id="player-bar-backdrop-summary">开启后跟随播放页背景模式，关闭时使用主题色</p>
            </section>

            <form class="settings-card" @submit.prevent="requestServerSwitch">
              <div class="settings-card-heading"><span class="settings-icon"><Server :size="19" /></span><div><h3>服务器连接</h3><p>切换服务器会退出登录并清除旧服务器缓存</p></div></div>
              <div class="server-config-fields">
                <GlassSelect v-model="serverProtocol" class="server-protocol" label="协议" :options="protocolOptions" />
                <label class="field-group server-host"><span>服务器 IP / 域名</span><span class="input-shell"><Server :size="16" aria-hidden="true" /><input v-model.trim="serverHost" required autocomplete="off" /></span></label>
                <label class="field-group server-port"><span>端口</span><input v-model.trim="serverPort" inputmode="numeric" required autocomplete="off" /></label>
              </div>
              <div class="settings-actions"><button class="secondary-button" type="submit" :disabled="switchingServer || !serverComplete || !serverChanged">{{ switchingServer ? "正在切换…" : "切换服务器" }}</button></div>
            </form>
          </template>
        </div>
      </section>
    </div>
  </section>
</template>

<style scoped>
#player-bar-backdrop-summary { margin: -8px 0 0; color: var(--text-muted); font-size: 12px; }
.settings-card > .segmented-setting { row-gap: 8px; }
.setting-modes {
  position: relative;
  display: grid;
  grid-template-columns: repeat(var(--count), minmax(0, 1fr));
  padding: 4px;
  border-radius: var(--radius-md);
  background: var(--glass-field);
}
.setting-modes::before {
  content: "";
  position: absolute;
  inset: 4px auto 4px 4px;
  width: calc((100% - 8px) / var(--count));
  border-radius: var(--radius-sm);
  background: var(--glass-selection);
  transform: translateX(calc(100% * var(--index)));
  transition: transform var(--motion-page) var(--ease-glide);
}
.setting-modes label {
  position: relative;
  display: grid;
  cursor: pointer;
}
.setting-modes label > span {
  display: grid;
  place-items: center;
  min-height: 34px;
  padding: 4px;
  border-radius: var(--radius-sm);
  color: var(--text-secondary);
  font-size: 13px;
  font-weight: 500;
  text-align: center;
  transition: color var(--motion-fast), scale var(--motion-base) var(--ease-glide);
}
.setting-modes label:hover > span { color: var(--text); }
.setting-modes input:checked + span { color: var(--text); font-weight: 650; }
.setting-modes input:focus-visible + span { outline: 2px solid var(--focus); outline-offset: 1px; }
.setting-modes label:active > span { scale: .97; }
.mode-description {
  display: grid;
  grid-column: -2 / -1;
  color: var(--text-muted);
  font-size: 12px;
  line-height: 1.5;
}
/* Overlap the descriptions so a longer explanation cannot shift the next setting. */
.mode-description span {
  grid-area: 1 / 1;
  transition: opacity var(--motion-fast) var(--ease-standard) 85ms;
}
.mode-description [aria-hidden="true"] {
  opacity: 0;
  pointer-events: none;
  transition: opacity 95ms ease-out;
}
@media (prefers-reduced-motion: reduce) {
  .mode-description span { transition-delay: 0ms; }
}
@media (forced-colors: active) {
  .setting-modes { border: 1px solid ButtonText; }
  .setting-modes input:checked + span { border: 2px solid Highlight; }
}
</style>
