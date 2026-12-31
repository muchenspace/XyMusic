<script setup lang="ts">
import { onActivated, ref } from "vue";
import { RefreshCw } from "@lucide/vue";
import type { Album, Playlist, Track } from "../../domain/music";
import AlbumRow from "../components/AlbumRow.vue";
import PlaylistRow from "../components/PlaylistRow.vue";
import RandomTrackGrid from "../components/RandomTrackGrid.vue";
import EmptyState from "../components/ui/EmptyState.vue";
import LoadingSkeleton from "../components/ui/LoadingSkeleton.vue";

function greetingAt(hour: number): string {
  return hour >= 5 && hour < 12 ? "早上好" : hour >= 12 && hour < 18 ? "下午好" : "晚上好";
}

const greeting = ref(greetingAt(new Date().getHours()));
onActivated(() => { greeting.value = greetingAt(new Date().getHours()); });

defineProps<{
  playlists: Playlist[];
  playlistsLoading?: boolean;
  playlistsError?: string;
  randomAlbums: Album[];
  randomTracks: Track[];
  randomAlbumsLoading: boolean;
  randomTracksLoading: boolean;
  randomAlbumsError: string;
  randomTracksError: string;
  albumPlayLoadingId?: string;
  playlistPlayLoadingId?: string;
  currentAlbumId?: string;
  currentPlaylistId?: string;
  currentId?: string;
  isPlaying: boolean;
}>();

defineEmits<{
  playAlbum: [album: Album];
  openAlbum: [album: Album];
  playTrack: [track: Track];
  toggle: [];
  favorite: [track: Track];
  add: [track: Track];
  playPlaylist: [playlist: Playlist];
  openPlaylist: [playlist: Playlist];
  retryRandomAlbums: [];
  retryRandomTracks: [];
  retryPlaylists: [];
  refreshRandomAlbums: [];
  refreshRandomTracks: [];
}>();
</script>

<template>
  <h1 class="home-greeting">{{ greeting }}</h1>
  <section v-if="randomAlbumsError && !randomAlbums.length" class="content-section" aria-labelledby="random-albums-heading">
    <div class="section-heading"><div><h2 id="random-albums-heading">今日精选</h2></div></div>
    <EmptyState title="今日精选加载失败" :description="randomAlbumsError" compact>
      <template #actions><button type="button" class="secondary-button" @click="$emit('retryRandomAlbums')">重试</button></template>
    </EmptyState>
  </section>
  <AlbumRow
    v-else-if="randomAlbums.length"
    :albums="randomAlbums"
    title="今日精选"
    :play-loading-id="albumPlayLoadingId"
    :current-album-id="currentAlbumId"
    :is-playing="isPlaying"
    @play="$emit('playAlbum', $event)"
    @toggle="$emit('toggle')"
    @open="$emit('openAlbum', $event)"
  >
    <template #actions>
      <button
        type="button"
        class="secondary-button section-action-button"
        :disabled="randomAlbumsLoading"
        :aria-busy="randomAlbumsLoading"
        aria-label="换一批今日精选"
        @click="$emit('refreshRandomAlbums')"
      >
        <RefreshCw :size="15" :class="{ spin: randomAlbumsLoading }" aria-hidden="true" />
        <span>换一批</span>
      </button>
    </template>
  </AlbumRow>
  <section v-else class="content-section" aria-labelledby="random-albums-heading">
    <div class="section-heading"><div><h2 id="random-albums-heading">今日精选</h2></div></div>
    <LoadingSkeleton v-if="randomAlbumsLoading" :count="3" label="正在加载今日精选" compact />
    <EmptyState v-else title="暂无精选专辑" description="资料库中暂时没有可显示的专辑。" compact />
  </section>

  <section v-if="randomTracksError && !randomTracks.length" class="content-section random-tracks-section" aria-labelledby="random-tracks-heading">
    <div class="section-heading"><div><h2 id="random-tracks-heading">猜你喜欢</h2></div></div>
    <EmptyState title="猜你喜欢加载失败" :description="randomTracksError" compact>
      <template #actions><button type="button" class="secondary-button" @click="$emit('retryRandomTracks')">重试</button></template>
    </EmptyState>
  </section>
  <RandomTrackGrid v-else-if="randomTracks.length" :tracks="randomTracks" :current-id="currentId" :is-playing="isPlaying" @play="$emit('playTrack', $event)" @toggle="$emit('toggle')" @favorite="$emit('favorite', $event)" @add="$emit('add', $event)">
    <template #actions>
      <button
        type="button"
        class="secondary-button section-action-button"
        :disabled="randomTracksLoading"
        :aria-busy="randomTracksLoading"
        aria-label="换一批猜你喜欢"
        @click="$emit('refreshRandomTracks')"
      >
        <RefreshCw :size="15" :class="{ spin: randomTracksLoading }" aria-hidden="true" />
        <span>换一批</span>
      </button>
    </template>
  </RandomTrackGrid>
  <section v-else class="content-section random-tracks-section" aria-labelledby="random-tracks-heading">
    <div class="section-heading"><div><h2 id="random-tracks-heading">猜你喜欢</h2></div></div>
    <LoadingSkeleton v-if="randomTracksLoading" :count="2" label="正在加载猜你喜欢" compact />
    <EmptyState v-else title="暂无可播放歌曲" description="资料库中暂时没有可播放歌曲。" compact />
  </section>

  <PlaylistRow
    v-if="playlists.length"
    :playlists="playlists"
    :play-loading-id="playlistPlayLoadingId"
    :current-playlist-id="currentPlaylistId"
    :is-playing="isPlaying"
    @play="$emit('playPlaylist', $event)"
    @open="$emit('openPlaylist', $event)"
    @toggle="$emit('toggle')"
  />
  <section v-else-if="playlistsLoading || playlistsError" class="content-section" aria-label="我的歌单">
    <div class="section-heading"><h2>我的歌单</h2></div>
    <LoadingSkeleton v-if="playlistsLoading" :count="3" label="正在加载歌单" compact />
    <EmptyState v-else title="歌单加载失败" :description="playlistsError" compact>
      <template #actions><button type="button" class="secondary-button" @click="$emit('retryPlaylists')">重试</button></template>
    </EmptyState>
  </section>
</template>
