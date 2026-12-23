<script setup lang="ts">
import { Heart, ListPlus, Pause, Play } from "@lucide/vue";
import type { Track } from "../../domain/music";
import ArtworkImage from "./ui/ArtworkImage.vue";
import EmptyState from "./ui/EmptyState.vue";
import TrackLabel from "./ui/TrackLabel.vue";

const props = defineProps<{
  tracks: Track[];
  currentId?: string;
  isPlaying: boolean;
}>();

const emit = defineEmits<{
  play: [track: Track];
  toggle: [];
  favorite: [track: Track];
  add: [track: Track];
}>();

function toggleTrack(track: Track): void {
  if (props.currentId === track.id) emit("toggle");
  else emit("play", track);
}

function formatTime(seconds: number): string {
  const safeSeconds = Number.isFinite(seconds) && seconds > 0 ? seconds : 0;
  return `${Math.floor(safeSeconds / 60)}:${String(Math.floor(safeSeconds % 60)).padStart(2, "0")}`;
}
</script>

<template>
  <section class="content-section random-tracks-section" aria-label="猜你喜欢">
    <div class="section-heading"><div><h2>猜你喜欢</h2></div><slot name="actions" /></div>
    <div class="random-track-grid">
      <article
        v-for="track in tracks"
        :key="track.id"
        v-memo="[track, track.title, track.artist, track.album, track.coverUrl, track.duration, track.liked, currentId === track.id, currentId === track.id && isPlaying]"
        class="random-track-card"
        :aria-current="currentId === track.id || undefined"
      >
        <button type="button" class="random-track-main" :aria-label="currentId === track.id && isPlaying ? `暂停《${track.title}》` : `播放《${track.title}》`" @click="toggleTrack(track)">
          <span class="random-track-cover">
            <ArtworkImage :src="track.coverUrl" :alt="`${track.title}封面`" kind="track" />
            <span class="random-track-play" aria-hidden="true">
              <Pause v-if="currentId === track.id && isPlaying" :size="18" fill="currentColor" />
              <Play v-else :size="18" fill="currentColor" />
            </span>
          </span>
          <TrackLabel class="random-track-copy" :track="track" :current="currentId === track.id" :playing="isPlaying" show-album />
        </button>
        <div class="random-track-actions">
          <span class="random-track-duration">{{ formatTime(track.duration) }}</span>
          <button type="button" :class="{ liked: track.liked }" :title="track.liked ? `取消收藏《${track.title}》` : `收藏《${track.title}》`" :aria-label="track.liked ? `取消收藏《${track.title}》` : `收藏《${track.title}》`" :aria-pressed="track.liked" @click="emit('favorite', track)"><Heart :size="17" :fill="track.liked ? 'currentColor' : 'none'" /></button>
          <button type="button" :title="`添加《${track.title}》到歌单`" :aria-label="`添加《${track.title}》到歌单`" @click="emit('add', track)"><ListPlus :size="17" /></button>
        </div>
      </article>
      <EmptyState v-if="!tracks.length" class="random-track-empty" title="暂无可播放歌曲" description="稍后刷新页面再试。" compact />
    </div>
  </section>
</template>
