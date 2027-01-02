<script setup lang="ts">
import { computed } from "vue";
import { ChevronRight, Disc3, Mic2, Music2, NotebookPen } from "@lucide/vue";
import type { ListeningSummary } from "../../domain/memories";
import type { Album, Artist, Track } from "../../domain/music";
import type { MemorySelection } from "../stores/navigationStore";
import ArtworkImage from "./ui/ArtworkImage.vue";

const props = defineProps<{ summary: ListeningSummary }>();
const ranking = defineModel<MemorySelection["ranking"]>("ranking", { required: true });
const emit = defineEmits<{
  play: [track: Track];
  write: [track: Track];
  openArtist: [artist: Artist];
  openAlbum: [album: Album];
}>();

const boards = [
  { key: "tracks", label: "常听歌曲", icon: Music2 },
  { key: "artists", label: "常听歌手", icon: Mic2 },
  { key: "albums", label: "常听专辑", icon: Disc3 },
] as const;

const rows = computed(() => ({
  tracks: props.summary.tracks.map(({ track, plays }) => ({
    kind: "track" as const, item: track, plays, title: track.title, subtitle: track.artist, image: track.coverUrl,
  })),
  artists: props.summary.artists.map(({ item, plays }) => ({
    kind: "artist" as const, item, plays, title: item.name, subtitle: "", image: item.artwork?.url,
  })),
  albums: props.summary.albums.map(({ item, plays }) => ({
    kind: "album" as const, item, plays, title: item.title, subtitle: item.artist, image: item.coverUrl,
  })),
}));

type RankRow = (typeof rows.value)[MemorySelection["ranking"]][number];

function select(row: RankRow) {
  switch (row.kind) {
    case "track": return emit("play", row.item);
    case "artist": return emit("openArtist", row.item);
    case "album": return emit("openAlbum", row.item);
  }
}
</script>

<template>
  <div class="ranking-switch" role="group" aria-label="常听榜单">
    <button v-for="board in boards" :key="board.key" type="button"
      :aria-pressed="ranking === board.key" @click="ranking = board.key">
      <component :is="board.icon" :size="16" />{{ board.label }}
    </button>
  </div>
  <div class="boards">
    <section v-for="board in boards" :key="board.key" class="board" :aria-label="board.label"
      :class="{ 'is-selected': ranking === board.key }">
      <h2><component :is="board.icon" :size="17" />{{ board.label }}</h2>
      <p v-if="!rows[board.key].length" class="empty">这段时间暂无{{ board.label }}</p>
      <ol v-else>
        <li v-for="(row, index) in rows[board.key]" :key="row.item.id">
          <button type="button" class="rank" :title="row.title" @click="select(row)">
            <span class="place">{{ index + 1 }}</span>
            <ArtworkImage :kind="row.kind" :src="row.image" :edge="128" />
            <span class="copy">
              <b>{{ row.title }}</b>
              <small v-if="row.subtitle">{{ row.subtitle }}</small>
            </span>
            <span class="plays">{{ row.plays.toLocaleString() }} 次</span>
            <ChevronRight v-if="row.kind !== 'track'" class="arrow" :size="15" />
          </button>
          <button v-if="row.kind === 'track'" type="button" class="icon-button write"
            :aria-label="`为《${row.title}》写手账`" title="写音乐手账" @click="emit('write', row.item)">
            <NotebookPen :size="16" />
          </button>
        </li>
      </ol>
    </section>
  </div>
</template>

<style scoped>
.boards { display: grid; grid-template-columns: 1.12fr .88fr 1fr; gap: 14px; }
.board {
  min-width: 0; padding: 16px 10px 10px; border-radius: var(--radius-lg);
  background: var(--glass-group); border: 1px solid var(--glass-edge);
}
h2, li, .rank, .ranking-switch button { display: flex; align-items: center; }
h2 { gap: 8px; margin: 0 8px 10px; font-size: 16px; font-weight: 650; }
h2 svg { color: var(--text-secondary); }
ol { list-style: none; margin: 0; padding: 0; }
li { border-radius: var(--radius-sm); }
li:has(.rank:hover), li:has(.rank:focus-visible) { background: var(--surface-hover); }
.rank, .ranking-switch button {
  min-width: 0; border: 0; background: transparent; color: var(--text); cursor: pointer; border-radius: var(--radius-sm);
}
.rank { flex: 1; gap: 9px; text-align: left; padding: 6px; min-height: 52px; }
.place, .plays { flex: none; color: var(--text-secondary); font-size: 13px; font-variant-numeric: tabular-nums; }
.place { width: 18px; text-align: center; color: var(--text-muted); }
li:nth-child(-n+3) .place { color: var(--success); font-weight: 650; }
.rank .artwork-image { width: 40px; height: 40px; flex: none; }
.rank .artwork-image:not(.artwork-image--artist) { border-radius: 8px; }
.copy { min-width: 0; flex: 1; }
.copy > * { display: block; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.copy b { font-size: 14px; font-weight: 550; }
.copy small { color: var(--text-secondary); font-size: 12px; margin-top: 2px; }
.arrow { flex: none; color: var(--text-muted); }
.write { flex: none; width: 30px; height: 32px; }
.empty { margin: 24px 6px; color: var(--text-muted); text-align: center; font-size: 13px; }
.ranking-switch { display: none; }
@container memories (max-width: 930px) {
  .boards { grid-template-columns: 1fr; }
  .board { padding-top: 10px; }
  .board:not(.is-selected), h2 { display: none; }
  .ranking-switch {
    display: flex; padding: 3px; gap: 3px; margin-bottom: 8px;
    border-radius: var(--radius-md); background: var(--glass-field);
  }
  .ranking-switch button { flex: 1; gap: 6px; justify-content: center; padding: 9px 4px; color: var(--text-secondary); }
  .ranking-switch button[aria-pressed=true] { color: var(--text); background: var(--glass-selection); }
}
@container memories (660px <= width <= 930px) {
  ol { columns: 2; column-gap: 20px; }
  li { break-inside: avoid; }
}
@container memories (max-width: 390px) {
  .ranking-switch svg { display: none; }
}
</style>
