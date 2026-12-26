<script setup lang="ts">
import { ChevronDown, Heart, LoaderCircle, Minus, Pause, Play, SkipBack, SkipForward, X } from "@lucide/vue";
import { computed } from "vue";
import type { PlaybackThemeScheme } from "../../domain/artworkPalette";
import type { Track } from "../../domain/music";
import type { PlayerBackdrop } from "../composables/usePlaybackBackdrop";
import { usePlaybackBackdropStore } from "../stores/playbackBackdropStore";
import AlbumBackdropLayers from "./ui/AlbumBackdropLayers.vue";
import { usePlayerStore } from "../stores/playerStore";
import { useDesktopWindowStore } from "../stores/desktopWindowStore";
import ArtworkImage from "./ui/ArtworkImage.vue";
import PlaybackProgress from "./PlaybackProgress.vue";

const player = usePlayerStore();
const props = withDefaults(defineProps<{ fullscreen?: boolean; theme?: PlaybackThemeScheme; backdrop?: PlayerBackdrop; fullBackdrop?: boolean }>(), {
  fullscreen: false,
  theme: "dark",
  fullBackdrop: false,
});
defineEmits<{ favorite: [track: Track] }>();
const windowControls = useDesktopWindowStore();
const background = usePlaybackBackdropStore();
const tint = computed(() => props.backdrop ? background.resolveSurfaceTint(props.theme) : null);

function minimize(): void { void windowControls.minimize().catch(() => undefined); }
function close(): void { void windowControls.close().catch(() => undefined); }
</script>

<template>
  <section
    v-if="player.currentTrack"
    class="mini-player"
    :class="{ 'has-album-tint': tint }"
    :style="tint ? { '--player-surface-tint': tint } : undefined"
    aria-label="迷你播放器"
  >
    <header class="mini-titlebar">
      <span v-if="fullscreen">XY Music</span>
      <span v-else data-tauri-drag-region>XY Music</span>
      <div v-if="!fullscreen" class="mini-window-controls">
        <button type="button" title="退出迷你模式" aria-label="退出迷你模式" @click="windowControls.setMiniMode(false)"><ChevronDown :size="16" /></button>
        <button type="button" title="最小化" aria-label="最小化" @click="minimize"><Minus :size="16" /></button>
        <button type="button" class="close" title="关闭" aria-label="关闭" @click="close"><X :size="17" /></button>
      </div>
    </header>
    <div class="mini-player-content" :class="{ 'is-full-backdrop': fullBackdrop }">
      <div class="player-glass" aria-hidden="true">
        <AlbumBackdropLayers v-if="backdrop" :backdrop-style="backdrop.style" :drift="backdrop.drift" />
      </div>
      <ArtworkImage :src="player.currentTrack.coverUrl" :alt="`${player.currentTrack.title}封面`" kind="track" loading="eager" />
      <div class="mini-track-copy">
        <strong>{{ player.currentTrack.title }}</strong>
        <span>{{ player.currentTrack.artist }}</span>
        <PlaybackProgress />
      </div>
      <div class="mini-transport">
        <button type="button" :class="{ liked: player.currentTrack.liked }" :title="player.currentTrack.liked ? '取消收藏当前歌曲' : '收藏当前歌曲'" :aria-label="player.currentTrack.liked ? '取消收藏当前歌曲' : '收藏当前歌曲'" :aria-pressed="player.currentTrack.liked" @click="$emit('favorite', player.currentTrack)"><Heart :size="17" :fill="player.currentTrack.liked ? 'currentColor' : 'none'" /></button>
        <button type="button" title="上一首" aria-label="上一首" :disabled="player.loading" @click="player.previous"><SkipBack :size="18" fill="currentColor" /></button>
        <button type="button" class="mini-play-button" :title="player.isPlaying ? '暂停' : '播放'" :aria-label="player.isPlaying ? '暂停' : '播放'" :disabled="player.loading" @click="player.toggle">
          <LoaderCircle v-if="player.loading" class="spin" :size="18" />
          <Pause v-else-if="player.isPlaying" :size="19" fill="currentColor" />
          <Play v-else :size="19" fill="currentColor" />
        </button>
        <button type="button" title="下一首" aria-label="下一首" :disabled="player.loading" @click="player.next"><SkipForward :size="18" fill="currentColor" /></button>
      </div>
    </div>
  </section>
</template>
