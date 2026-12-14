<script setup lang="ts">
import { computed } from "vue";
import type { Album, Playlist } from "../../domain/music";
import CollectionPlayButton from "./CollectionPlayButton.vue";
import ArtworkImage from "./ui/ArtworkImage.vue";

const props = defineProps<{
  item: Album | Playlist;
  loading?: boolean;
  current?: boolean;
  isPlaying?: boolean;
}>();
const emit = defineEmits<{ open: []; play: []; toggle: [] }>();

const album = computed(() => "artist" in props.item ? props.item : undefined);
const playing = computed(() => props.current && props.isPlaying);
const kind = computed(() => album.value ? "album" : "playlist");
const name = computed(() => `${album.value ? "专辑" : "歌单"}《${props.item.title}》`);
const trackCount = computed(() => `${props.item.trackCount} 首歌曲`);
</script>

<template>
  <article
    class="collection-card"
    :class="{ current, playing }"
    :style="{ '--cover-accent': item.accent }"
  >
    <button type="button" class="cover-copy" :aria-label="`打开${name}`" :title="item.title" @click="emit('open')">
      <strong>{{ item.title }}</strong>
      <small>{{ album?.artist || trackCount }}</small>
    </button>
    <div class="cover-frame">
      <button type="button" class="cover-open" :aria-label="`打开${name}`" @click="emit('open')">
        <ArtworkImage :src="item.coverUrl" :alt="`${item.title}封面`" :kind="kind" />
      </button>
      <CollectionPlayButton
        class="cover-play"
        :name="name"
        :loading="loading"
        :current="current"
        :is-playing="isPlaying"
        :empty="!album && !item.trackCount"
        @play="emit('play')"
        @toggle="emit('toggle')"
      />
    </div>
  </article>
</template>
