<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { Compass, Heart, Home, LogOut, Plus, Radio, Settings } from "@lucide/vue";
import type { UserSession } from "../../application/ports/SessionRepository";
import type { Playlist } from "../../domain/music";
import type { LibraryView } from "../../application/navigation";
import ArtworkImage from "./ui/ArtworkImage.vue";

const props = withDefaults(defineProps<{ user: UserSession["user"]; active: LibraryView; playlists: Playlist[]; fullscreen?: boolean }>(), {
  fullscreen: false,
});
const emit = defineEmits<{ logout: []; navigate: [view: LibraryView]; playlist: [playlist: Playlist]; createPlaylist: [] }>();
const dockItems = [
  { view: "discover", title: "发现音乐", icon: Home },
  { view: "recent", title: "最近播放", icon: Radio },
  { view: "playlists", title: "歌单库", icon: Compass },
  { view: "favorites", title: "喜欢的音乐", icon: Heart },
] as const;
const initials = computed(() => (props.user.displayName || props.user.username).trim().slice(0, 1).toUpperCase());
const avatarFailed = ref(false);
watch(() => props.user.avatarUrl, () => { avatarFailed.value = false; });
</script>

<template>
  <aside class="sidebar" aria-label="应用侧栏">
    <div v-if="props.fullscreen" class="sidebar-user" aria-label="用户个人中心">
      <div class="user-avatar-wrap">
        <img v-if="user.avatarUrl && !avatarFailed" :src="user.avatarUrl" class="user-avatar" :alt="`${user.displayName}的头像`" @error="avatarFailed = true" />
        <div v-else class="user-avatar-fallback" aria-hidden="true">{{ initials }}</div>
      </div>
      <div class="user-info">
        <span class="user-name" :title="user.displayName">{{ user.displayName }}</span>
      </div>
    </div>
    <div v-else class="sidebar-user" aria-label="用户个人中心" data-tauri-drag-region>
      <div class="user-avatar-wrap">
        <img v-if="user.avatarUrl && !avatarFailed" :src="user.avatarUrl" class="user-avatar" :alt="`${user.displayName}的头像`" @error="avatarFailed = true" />
        <div v-else class="user-avatar-fallback" aria-hidden="true">{{ initials }}</div>
      </div>
      <div class="user-info">
        <span class="user-name" :title="user.displayName">{{ user.displayName }}</span>
      </div>
    </div>

    <nav class="nav-dock-grid" aria-label="核心导航">
      <button
        v-for="item in dockItems"
        :key="item.view"
        type="button"
        class="dock-item"
        :class="{ active: active === item.view }"
        :aria-current="active === item.view ? 'page' : undefined"
        :title="item.title"
        :aria-label="item.title"
        @click="emit('navigate', item.view)"
      >
        <component :is="item.icon" :size="20" aria-hidden="true" />
      </button>
    </nav>

    <!-- Playlist Section -->
    <section class="nav-section playlist-section" aria-labelledby="playlist-heading">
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
          <ArtworkImage class="playlist-cover" :src="playlist.coverUrl" :alt="`${playlist.title}歌单封面`" kind="playlist" />
          <span>{{ playlist.title }}</span>
        </button>
      </div>
    </section>

    <!-- Sidebar Footer -->
    <div class="sidebar-footer">
      <div class="footer-actions">
        <button
          type="button"
          class="footer-icon-btn"
          :class="{ active: active === 'settings' }"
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
