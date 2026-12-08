<script setup lang="ts">
import { LoaderCircle, Pause, Play } from "@lucide/vue";
import type { Album } from "../../domain/music";
import ArtworkImage from "./ui/ArtworkImage.vue";

const props = withDefaults(defineProps<{
  albums: Album[];
  title?: string;
  description?: string;
  playLoadingId?: string;
  currentAlbumId?: string;
  isPlaying?: boolean;
}>(), {
  title: "最近专辑",
  description: "音乐库中最近收录的专辑",
  isPlaying: false,
});

const emit = defineEmits<{ play: [album: Album]; toggle: []; open: [album: Album] }>();

function isCurrentAlbum(album: Album): boolean {
  return props.currentAlbumId === album.id;
}

function isPlayingAlbum(album: Album): boolean {
  return isCurrentAlbum(album) && props.isPlaying;
}

function isLoadingAlbum(album: Album): boolean {
  return props.playLoadingId === album.id;
}

function playButtonLabel(album: Album): string {
  if (isPlayingAlbum(album)) return `暂停专辑《${album.title}》`;
  if (isCurrentAlbum(album)) return `继续播放专辑《${album.title}》`;
  return `播放专辑《${album.title}》`;
}

function handlePlayAction(album: Album): void {
  if (isLoadingAlbum(album)) return;
  if (isCurrentAlbum(album)) emit("toggle");
  else emit("play", album);
}
</script>

<template>
  <section v-if="albums.length" class="content-section" :aria-label="title">
    <div class="section-heading">
      <div><h2>{{ title }}</h2><p v-if="description">{{ description }}</p></div>
      <slot name="actions" />
    </div>
    <div class="album-grid">
      <article
        v-for="album in albums"
        :key="album.id"
        class="album-card"
        :class="{ current: isCurrentAlbum(album), playing: isPlayingAlbum(album) }"
      >
        <div class="album-cover-wrap">
          <button type="button" class="album-cover-open" :aria-label="`打开专辑《${album.title}》`" @click="$emit('open', album)">
            <ArtworkImage :src="album.coverUrl" :alt="`${album.title}专辑封面`" />
          </button>
          <button
            type="button"
            class="cover-play"
            :class="{ 'is-playing': isPlayingAlbum(album) }"
            :title="playButtonLabel(album)"
            :aria-label="playButtonLabel(album)"
            :aria-busy="isLoadingAlbum(album)"
            :aria-pressed="isPlayingAlbum(album)"
            :disabled="isLoadingAlbum(album)"
            @click="handlePlayAction(album)"
          >
            <LoaderCircle v-if="isLoadingAlbum(album)" class="spin" :size="18" aria-hidden="true" />
            <Pause v-else-if="isPlayingAlbum(album)" :size="18" fill="currentColor" aria-hidden="true" />
            <Play v-else :size="18" fill="currentColor" aria-hidden="true" />
          </button>
        </div>
        <button type="button" class="album-card-copy" :aria-label="`打开专辑《${album.title}》`" @click="$emit('open', album)">
          <strong>{{ album.title }}</strong>
          <small>{{ album.artist }}</small>
        </button>
      </article>
    </div>
  </section>
</template>
