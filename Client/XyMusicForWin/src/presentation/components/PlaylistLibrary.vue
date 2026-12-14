<script setup lang="ts">
import { Pencil, Trash2 } from "@lucide/vue";
import type { Playlist } from "../../domain/music";
import CollectionPlayButton from "./CollectionPlayButton.vue";
import ArtworkImage from "./ui/ArtworkImage.vue";
import EmptyState from "./ui/EmptyState.vue";

defineProps<{ playlists: Playlist[]; playLoadingId?: string; currentPlaylistId?: string; isPlaying: boolean }>();
defineEmits<{ open: [playlist: Playlist]; play: [playlist: Playlist]; toggle: []; edit: [playlist: Playlist]; delete: [playlist: Playlist] }>();

const visibilityLabels = { PRIVATE: "私密", UNLISTED: "不公开列出", PUBLIC: "公开" } as const;
</script>

<template>
  <section class="content-section" aria-label="我的歌单">
    <div v-if="playlists.length" class="playlist-library-grid">
      <article v-for="playlist in playlists" :key="playlist.id" class="playlist-library-card">
        <button type="button" class="playlist-art" :aria-label="`打开歌单《${playlist.title}》`" @click="$emit('open', playlist)">
          <ArtworkImage :src="playlist.coverUrl" :alt="`${playlist.title}歌单封面`" kind="playlist" />
        </button>
        <div class="playlist-library-copy">
          <button type="button" class="playlist-title" @click="$emit('open', playlist)">{{ playlist.title }}</button>
          <p>{{ playlist.trackCount }} 首 · {{ visibilityLabels[playlist.visibility] }}</p>
        </div>
        <div class="playlist-card-actions">
          <CollectionPlayButton
            :name="`歌单《${playlist.title}》`"
            :loading="playLoadingId === playlist.id"
            :empty="!playlist.trackCount"
            :current="currentPlaylistId === playlist.id"
            :is-playing="isPlaying"
            @play="$emit('play', playlist)"
            @toggle="$emit('toggle')"
          />
          <button type="button" :title="`编辑《${playlist.title}》`" :aria-label="`编辑《${playlist.title}》`" @click="$emit('edit', playlist)"><Pencil :size="16" /></button>
          <button type="button" class="danger-action" :title="`删除《${playlist.title}》`" :aria-label="`删除《${playlist.title}》`" @click="$emit('delete', playlist)"><Trash2 :size="16" /></button>
        </div>
      </article>
    </div>
    <EmptyState v-else title="还没有歌单" description="创建歌单，把喜欢的音乐整理在一起。" />
  </section>
</template>
