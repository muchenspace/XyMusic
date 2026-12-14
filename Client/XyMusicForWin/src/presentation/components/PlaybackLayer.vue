<script setup lang="ts">
import { nextTick, ref, watch } from "vue";
import type { PlaybackBackdropColors, PlaybackThemeScheme } from "../../domain/artworkPalette";
import type { Track } from "../../domain/music";
import { usePlayerStore } from "../stores/playerStore";
import LyricsView from "./LyricsView.vue";
import PlayerBar from "./PlayerBar.vue";
import ArtworkImage from "./ui/ArtworkImage.vue";

defineProps<{
  fullscreen: boolean;
  theme: PlaybackThemeScheme;
  colors: PlaybackBackdropColors | null;
}>();
defineEmits<{ favorite: [track: Track] }>();

const player = usePlayerStore();
const layer = ref<HTMLElement | null>(null);
const origin = ref<HTMLElement | null>(null);
const destination = ref<HTMLElement | null>(null);
const coverTransform = ref("");
let returnFocus: HTMLElement | null = null;

// Measure the two layout boxes, never the moving image. Reversing mid-flight
// lets the compositor continue from the currently displayed transform.
watch([layer, origin, destination, () => player.lyricsOpen], ([container, from, to, open], _, cleanup) => {
  if (!open || !container || !from || !to) {
    coverTransform.value = "";
    return;
  }
  const placeCover = () => {
    const start = from.getBoundingClientRect();
    const end = to.getBoundingClientRect();
    coverTransform.value = start.width && end.width
      ? `translate(${end.left - start.left}px, ${end.top - start.top}px) scale(${end.width / start.width})`
      : "";
  };
  placeCover();
  const observer = new ResizeObserver(placeCover);
  observer.observe(container);
  observer.observe(from);
  observer.observe(to);
  cleanup(() => observer.disconnect());
}, { flush: "post" });

watch(() => player.lyricsOpen, async (open) => {
  if (open) {
    returnFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    await nextTick();
    if (player.lyricsOpen) layer.value?.focus({ preventScroll: true });
  } else {
    const previous = returnFocus;
    returnFocus = null;
    await nextTick();
    if (!player.lyricsOpen && !player.queueOpen && previous?.isConnected) previous.focus({ preventScroll: true });
  }
});

function trapFocus(event: KeyboardEvent) {
  if (!player.lyricsOpen || !layer.value) return;
  const items = layer.value.querySelectorAll<HTMLElement>(
    'button:not(:disabled, [tabindex="-1"]), input:not(:disabled), [tabindex="0"]',
  );
  const first = items[0];
  const last = items[items.length - 1];
  if (document.activeElement === layer.value || document.activeElement === (event.shiftKey ? first : last)) {
    event.preventDefault();
    (event.shiftKey ? last : first)?.focus({ preventScroll: true });
  }
}
</script>

<template>
  <div
    v-if="player.currentTrack"
    ref="layer"
    class="playback-layer"
    :class="{ expanded: player.lyricsOpen }"
    :role="player.lyricsOpen ? 'dialog' : undefined"
    :aria-modal="player.lyricsOpen || undefined"
    :aria-label="player.lyricsOpen ? '歌词全屏视图' : undefined"
    :tabindex="player.lyricsOpen ? -1 : undefined"
    @keydown.tab="trapFocus"
  >
    <LyricsView :fullscreen="fullscreen" :theme="theme">
      <div ref="destination" class="lyrics-cover-space" aria-hidden="true"></div>
    </LyricsView>
    <div class="player-dock">
      <PlayerBar :colors="colors" @favorite="$emit('favorite', $event)">
        <template #artwork>
          <div ref="origin" class="player-art-origin">
            <button
              type="button"
              class="player-art"
              :style="{ transform: coverTransform }"
              :title="player.lyricsOpen ? '收起播放页' : '打开歌词页'"
              :aria-label="player.lyricsOpen ? '点击封面收起播放页' : '打开歌词页'"
              @click="player.toggleLyrics"
            >
              <ArtworkImage :src="player.currentTrack.coverUrl" :alt="`${player.currentTrack.title}封面`" kind="track" loading="eager" />
            </button>
          </div>
        </template>
      </PlayerBar>
    </div>
  </div>
</template>
