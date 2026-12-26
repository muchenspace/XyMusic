<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { NotebookPen } from "@lucide/vue";
import { useJournalStore } from "../stores/journalStore";
import { Check, Ellipsis, Heart, ListMusic, LoaderCircle, Monitor, PanelTopOpen, Pause, Play, Repeat1, Repeat2, Shuffle, SkipBack, SkipForward } from "@lucide/vue";
import { PLAY_MODE_ORDER, type PlayMode } from "../../application/playbackMode";
import type { Track } from "../../domain/music";
import type { PlayerBackdrop } from "../composables/usePlaybackBackdrop";
import { usePlayerStore } from "../stores/playerStore";
import { useDesktopLyricsStore } from "../stores/desktopLyricsStore";
import { useDesktopWindowStore } from "../stores/desktopWindowStore";
import PlaybackProgress from "./PlaybackProgress.vue";
import AlbumBackdropLayers from "./ui/AlbumBackdropLayers.vue";
import PlayerMenu from "./PlayerMenu.vue";
import PlayerVolume from "./PlayerVolume.vue";

withDefaults(defineProps<{ backdrop?: PlayerBackdrop; fullBackdrop?: boolean }>(), {
  fullBackdrop: false,
});
const emit = defineEmits<{ favorite: [track: Track]; "update:popup-open": [open: boolean] }>();
const player = usePlayerStore();
const journal = useJournalStore();
const desktopLyrics = useDesktopLyricsStore();
const windowControls = useDesktopWindowStore();
const modeMenuOpen = ref(false);
const extrasMenuOpen = ref(false);
const volumeOpen = ref(false);
const hasMenuOpen = computed(() => modeMenuOpen.value || extrasMenuOpen.value);
const hasPopupOpen = computed(() => hasMenuOpen.value || volumeOpen.value);
watch(hasPopupOpen, (open) => emit("update:popup-open", open));
const modes = {
  "repeat-all": { label: "列表循环", icon: Repeat2 },
  "repeat-one": { label: "单曲循环", icon: Repeat1 },
  shuffle: { label: "随机播放", icon: Shuffle },
} satisfies Record<PlayMode, { label: string; icon: typeof Repeat2 }>;
const mode = computed(() => modes[player.playMode]);

async function enterMiniMode(): Promise<void> {
  await windowControls.setMiniMode(true, () => Boolean(player.currentTrack));
  if (windowControls.miniMode) player.closeOverlays();
}
</script>

<template>
  <footer v-if="player.currentTrack" class="player-bar" :class="{ 'is-full-backdrop': fullBackdrop, 'has-menu-open': hasMenuOpen }" aria-label="音乐播放器">
    <div class="player-glass" aria-hidden="true">
      <AlbumBackdropLayers v-if="backdrop" :backdrop-style="backdrop.style" :drift="backdrop.drift" />
    </div>

    <div class="player-track">
      <slot name="artwork" />
      <button
        class="now-playing"
        type="button"
        :title="player.error || `${player.currentTrack.title} · ${player.currentTrack.artist}`"
        :aria-label="`${player.lyricsOpen ? '收起播放页' : '打开歌词页'}：${player.currentTrack.title}`"
        aria-live="polite"
        @click="player.toggleLyrics"
      >
        <strong>{{ player.currentTrack.title }}</strong>
        <span v-if="!player.error">{{ player.currentTrack.artist }}</span>
        <small v-else class="player-error" role="alert">{{ player.error }}</small>
      </button>
      <button
        type="button"
        class="bar-button favorite-button"
        :class="{ liked: player.currentTrack.liked }"
        :title="player.currentTrack.liked ? '取消收藏当前歌曲' : '收藏当前歌曲'"
        :aria-label="player.currentTrack.liked ? '取消收藏当前歌曲' : '收藏当前歌曲'"
        :aria-pressed="player.currentTrack.liked"
        @click="$emit('favorite', player.currentTrack)"
      >
        <Heart :size="19" :fill="player.currentTrack.liked ? 'currentColor' : 'none'" />
      </button>
    </div>

    <div class="player-transport">
      <div class="transport-buttons">
        <button type="button" class="bar-button" title="上一首" aria-label="上一首" :disabled="player.loading" @click="player.previous">
          <SkipBack :size="21" fill="currentColor" />
        </button>
        <button
          type="button"
          class="bar-button play-button"
          :title="player.isPlaying ? '暂停' : '播放'"
          :aria-label="player.isPlaying ? '暂停' : '播放'"
          :disabled="player.loading"
          @click="player.toggle"
        >
          <LoaderCircle v-if="player.loading" class="spin" :size="24" />
          <Pause v-else-if="player.isPlaying" :size="25" fill="currentColor" />
          <Play v-else :size="25" fill="currentColor" />
        </button>
        <button type="button" class="bar-button" title="下一首" aria-label="下一首" :disabled="player.loading" @click="player.next">
          <SkipForward :size="21" fill="currentColor" />
        </button>
      </div>
      <PlaybackProgress show-times :fallback-duration="player.currentTrack.duration" />
    </div>

    <div class="player-extras">
      <PlayerMenu class="mode-menu" :backdrop="backdrop" :label="`播放模式，当前${mode.label}`" :active="player.playMode !== 'repeat-all'" @update:open="modeMenuOpen = $event">
        <template #icon><component :is="mode.icon" :size="19" /></template>
        <button
          v-for="key in PLAY_MODE_ORDER"
          :key="key"
          type="button"
          role="menuitemradio"
          tabindex="-1"
          :aria-checked="player.playMode === key"
          @click="player.setPlayMode(key)"
        >
          <component :is="modes[key].icon" :size="17" />
          {{ modes[key].label }}
          <Check v-if="player.playMode === key" :size="16" aria-hidden="true" />
        </button>
      </PlayerMenu>
      <button type="button" class="bar-button" title="播放队列" aria-label="播放队列" :class="{ enabled: player.queueOpen }" :aria-pressed="player.queueOpen" @click="player.toggleQueue">
        <ListMusic :size="21" />
      </button>
      <PlayerVolume :backdrop="backdrop" @update:open="volumeOpen = $event" />
      <PlayerMenu class="extras-menu" :backdrop="backdrop" label="更多播放选项" @update:open="extrasMenuOpen = $event">
        <template #icon><Ellipsis :size="22" /></template>
        <button type="button" role="menuitem" tabindex="-1" @click="journal.write(player.currentTrack, player.currentTime, 'player')">
          <NotebookPen :size="17" />写音乐手账
        </button>
        <button type="button" role="menuitemcheckbox" tabindex="-1" :aria-checked="desktopLyrics.visible" @click="desktopLyrics.toggleVisible">
          <Monitor :size="17" />桌面歌词
          <Check v-if="desktopLyrics.visible" :size="16" aria-hidden="true" />
        </button>
        <button v-if="!windowControls.fullscreen" type="button" role="menuitem" tabindex="-1" aria-label="迷你播放器" @click="enterMiniMode">
          <PanelTopOpen :size="17" />迷你播放器
        </button>
      </PlayerMenu>
    </div>
  </footer>
</template>
