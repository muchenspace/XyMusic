<script setup lang="ts">
import type { Playlist } from "../../domain/music";
import CollectionCard from "./CollectionCard.vue";

defineProps<{ playlists: Playlist[]; playLoadingId?: string; currentPlaylistId?: string; isPlaying: boolean }>();
defineEmits<{ play: [playlist: Playlist]; open: [playlist: Playlist]; toggle: [] }>();
</script>

<template>
  <section v-if="playlists.length" class="content-section" aria-labelledby="playlists-row-heading">
    <div class="section-heading"><div><h2 id="playlists-row-heading">我的歌单</h2></div></div>
    <div class="album-grid">
      <CollectionCard
        v-for="playlist in playlists"
        :key="playlist.id"
        :item="playlist"
        :loading="playLoadingId === playlist.id"
        :current="currentPlaylistId === playlist.id"
        :is-playing="currentPlaylistId === playlist.id && isPlaying"
        @open="$emit('open', playlist)"
        @play="$emit('play', playlist)"
        @toggle="$emit('toggle')"
      />
    </div>
  </section>
</template>
