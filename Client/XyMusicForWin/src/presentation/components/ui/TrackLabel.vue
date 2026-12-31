<script setup lang="ts">
import type { Track } from "../../../domain/music";
import { trackSubtitle } from "../../utils/trackSubtitle";

defineProps<{
  track: Track;
  current: boolean;
  playing?: boolean;
  showAlbum?: boolean;
}>();
</script>

<template>
  <span class="track-copy">
    <strong class="track-main-title" :class="{ current }">
      <span v-if="current" class="track-indicator" :class="{ playing }" role="img" :aria-label="playing ? '正在播放' : '当前歌曲'">
        <i v-for="bar in 4" :key="bar" />
      </span>
      <span>{{ track.title }}</span>
    </strong>
    <small>{{ trackSubtitle(track, showAlbum) }}</small>
  </span>
</template>

<style scoped>
.track-copy {
  display: block;
  min-width: 0;
  white-space: nowrap;
}
.track-main-title {
  display: flex;
  align-items: center;
  gap: 5px;
  margin-bottom: 2px;
  color: var(--text);
  font-size: 15px;
  font-weight: 500;
  line-height: 21px;
}
.track-main-title > :last-child, .track-copy small { overflow: hidden; text-overflow: ellipsis; }
.track-main-title.current { font-weight: 700; }
.track-copy small { display: block; color: var(--text-muted); font-size: 13px; font-weight: 400; line-height: 18px; }
.track-indicator {
  display: flex;
  flex: 0 0 14px;
  height: 14px;
  justify-content: space-between;
  align-items: center;
}
.track-indicator i { width: 2px; height: 8px; border-radius: 1px; background: currentColor; }
.track-indicator i:nth-child(2) { height: 12px; animation-delay: -520ms; }
.track-indicator i:nth-child(3) { height: 5px; animation-delay: -180ms; }
.track-indicator i:nth-child(4) { height: 9px; animation-delay: -350ms; }
@media (prefers-reduced-motion: no-preference) {
  .track-indicator.playing i {
    height: 12px;
    animation-name: equalizer;
    animation-duration: 750ms;
    animation-iteration-count: infinite;
    animation-timing-function: ease-in-out;
  }
  :global(.main-view[inert] .track-indicator.playing i) { animation-play-state: paused; }
  .track-indicator.playing i:nth-child(even) { animation-duration: 500ms; }
}
@keyframes equalizer {
  0%, 100% { transform: scaleY(.32); }
  50% { transform: scaleY(1); }
}
</style>
