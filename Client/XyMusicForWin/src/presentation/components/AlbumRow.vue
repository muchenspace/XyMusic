<script setup lang="ts">
import type { Album } from "../../domain/music";
import CollectionCard from "./CollectionCard.vue";

withDefaults(defineProps<{
  albums: Album[];
  title?: string;
  playLoadingId?: string;
  currentAlbumId?: string;
  isPlaying?: boolean;
}>(), {
  title: "最近专辑",
  isPlaying: false,
});

defineEmits<{ play: [album: Album]; toggle: []; open: [album: Album] }>();
</script>

<template>
  <section v-if="albums.length" class="content-section" :aria-label="title">
    <div class="section-heading">
      <h2>{{ title }}</h2>
      <slot name="actions" />
    </div>
    <div class="album-grid">
      <CollectionCard
        v-for="album in albums"
        :key="album.id"
        class="album-card"
        :item="album"
        :loading="playLoadingId === album.id"
        :current="currentAlbumId === album.id"
        :is-playing="currentAlbumId === album.id && isPlaying"
        @open="$emit('open', album)"
        @play="$emit('play', album)"
        @toggle="$emit('toggle')"
      />
    </div>
  </section>
</template>
