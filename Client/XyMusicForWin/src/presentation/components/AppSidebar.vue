<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from "vue";
import { BookOpen, ChartNoAxesColumn } from "@lucide/vue";
import { History, Heart, LayoutGrid, ListMusic, LoaderCircle, LogOut, Plus, Search, Settings } from "@lucide/vue";
import brandMark from "../../assets/brand-mark-512.webp";
import type { UserSession } from "../../application/ports/SessionRepository";
import type { Playlist } from "../../domain/music";
import type { LibraryView } from "../../application/navigation";
import ArtworkImage from "./ui/ArtworkImage.vue";
import GlassSelection from "./ui/GlassSelection.vue";

const props = defineProps<{
  user: UserSession["user"];
  active: LibraryView | "search";
  playlists: Playlist[];
  fullscreen?: boolean;
  search: string;
  searching: boolean;
}>();
const emit = defineEmits<{
  logout: [];
  navigate: [view: LibraryView];
  playlist: [playlist: Playlist];
  createPlaylist: [];
  "update:search": [value: string];
}>();
const navigationItems = [
  { view: "discover", title: "发现音乐", icon: LayoutGrid },
  { view: "recent", title: "最近播放", icon: History },
  { view: "playlists", title: "歌单库", icon: ListMusic },
  { view: "favorites", title: "喜欢的音乐", icon: Heart },
  { view: "journal", title: "音乐手账", icon: BookOpen },
  { view: "memories", title: "音乐回忆", icon: ChartNoAxesColumn },
] as const;
const initials = computed(() => (props.user.displayName || props.user.username).trim().slice(0, 1).toUpperCase());
const activeIndex = computed(() => navigationItems.findIndex(item => item.view === props.active));
const avatarFailed = ref(false);
watch(() => props.user.avatarUrl, () => { avatarFailed.value = false; });

const searchInput = ref<HTMLInputElement | null>(null);
function focusSearch(event: KeyboardEvent) {
  if (!(event.ctrlKey || event.metaKey) || event.key.toLowerCase() !== "k") return;
  const input = searchInput.value;
  if (!input || input.closest("[inert]") || document.querySelector('[aria-modal="true"]')) return;
  event.preventDefault();
  input.focus();
  input.select();
}
onMounted(() => window.addEventListener("keydown", focusSearch));
onUnmounted(() => window.removeEventListener("keydown", focusSearch));
</script>

<template>
  <aside class="sidebar" aria-label="应用侧栏">
    <div class="sidebar-brand" :data-tauri-drag-region="fullscreen ? undefined : ''">
      <img :src="brandMark" alt="" draggable="false" />
      <span>XY Music</span>
    </div>

    <label class="search-field" :class="{ active: active === 'search' }" title="搜索歌曲、专辑或歌手 (Ctrl+K)">
      <LoaderCircle v-if="searching" class="spin" :size="17" aria-hidden="true" />
      <Search v-else :size="17" aria-hidden="true" />
      <input
        ref="searchInput"
        :value="search"
        type="search"
        maxlength="200"
        autocomplete="off"
        aria-label="搜索音乐"
        placeholder="搜索"
        aria-keyshortcuts="Control+K Meta+K"
        @input="emit('update:search', ($event.target as HTMLInputElement).value)"
      />
      <kbd v-if="!search" aria-hidden="true">Ctrl K</kbd>
    </label>

    <nav class="sidebar-nav" aria-label="核心导航">
      <GlassSelection :index="activeIndex" />
      <button
        v-for="item in navigationItems"
        :key="item.view"
        type="button"
        class="nav-item"
        :class="{ active: active === item.view }"
        :aria-current="active === item.view ? 'page' : undefined"
        :title="item.title"
        :aria-label="item.title"
        @click="emit('navigate', item.view)"
      >
        <component :is="item.icon" :size="20" aria-hidden="true" />
        <span>{{ item.title }}</span>
      </button>
    </nav>

    <section class="playlist-section" aria-labelledby="playlist-heading">
      <div class="nav-label-row">
        <button id="playlist-heading" type="button" class="playlist-heading" @click="emit('navigate', 'playlists')">歌单</button>
        <button type="button" class="icon-button small" title="新建歌单" aria-label="新建歌单" @click="emit('createPlaylist')">
          <Plus :size="15" aria-hidden="true" />
        </button>
      </div>
      <div class="playlist-links">
        <button
          v-for="playlist in playlists.slice(0, 8)"
          :key="playlist.id"
          type="button"
          class="playlist-link"
          :title="playlist.title"
          @click="emit('playlist', playlist)"
        >
          <ArtworkImage class="playlist-cover" :src="playlist.coverUrl" :alt="`${playlist.title}歌单封面`" kind="playlist" :edge="128" />
          <span>{{ playlist.title }}</span>
        </button>
      </div>
    </section>

    <div class="sidebar-footer">
      <div class="user-avatar-wrap">
        <img v-if="user.avatarUrl && !avatarFailed" :src="user.avatarUrl" class="user-avatar" :alt="`${user.displayName}的头像`" @error="avatarFailed = true" />
        <span v-else class="user-avatar-fallback" aria-hidden="true">{{ initials }}</span>
      </div>
      <span class="user-name" :title="user.displayName || user.username">{{ user.displayName || user.username }}</span>
      <div class="footer-actions">
        <button
          type="button"
          class="footer-icon-btn"
          :class="{ active: active === 'settings' }"
          :aria-current="active === 'settings' ? 'page' : undefined"
          title="设置"
          aria-label="设置"
          @click="emit('navigate', 'settings')"
        >
          <Settings :size="17" aria-hidden="true" />
        </button>
        <button
          type="button"
          class="footer-icon-btn"
          title="退出登录"
          aria-label="退出登录"
          @click="emit('logout')"
        >
          <LogOut :size="17" aria-hidden="true" />
        </button>
      </div>
    </div>
  </aside>
</template>
