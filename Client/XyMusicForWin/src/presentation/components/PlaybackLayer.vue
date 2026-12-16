<script setup lang="ts">
import { inject, nextTick, ref, watch } from "vue";
import type { PlaybackBackdropColors, PlaybackThemeScheme } from "../../domain/artworkPalette";
import type { Track } from "../../domain/music";
import { handoffLayoutTrack, type HandoffTarget } from "../composables/useHandoffTransition";
import { usePlayerStore } from "../stores/playerStore";
import LyricsView from "./LyricsView.vue";
import PlayerBar from "./PlayerBar.vue";
import ArtworkImage from "./ui/ArtworkImage.vue";

const props = defineProps<{
  fullscreen: boolean;
  theme: PlaybackThemeScheme;
  colors: PlaybackBackdropColors | null;
  handoffOpening: boolean;
}>();
defineEmits<{ favorite: [track: Track] }>();

const player = usePlayerStore();
const layoutTrack = inject(handoffLayoutTrack, null);
const layer = ref<HTMLElement | null>(null);
const backdrop = ref<HTMLElement | null>(null);
const origin = ref<HTMLElement | null>(null);
const destination = ref<HTMLElement | null>(null);
const coverTransform = ref("");
let handoffCover: DOMRectReadOnly | undefined;
let returnFocus: HTMLElement | null = null;

// The hidden album column uses the real CSS grid and the offered metadata.
// ResizeObserver runs after layout, before a click needs the destination.
watch([destination, () => layoutTrack?.value], ([to, track], _, cleanup) => {
  handoffCover = undefined;
  if (!to || !track) return;
  const measure = () => { handoffCover = to.getBoundingClientRect(); };
  const observer = new ResizeObserver(measure);
  observer.observe(to);
  if (layer.value) observer.observe(layer.value);
  cleanup(() => observer.disconnect());
}, { flush: "post" });

function handoffTarget(): HandoffTarget | undefined {
  if (backdrop.value && handoffCover) return { backdrop: backdrop.value, cover: handoffCover };
}
defineExpose({ handoffTarget });

// Measure the two layout boxes, never the moving image. Reversing mid-flight
// lets the compositor continue from the currently displayed transform.
watch([layer, origin, destination, () => player.lyricsOpen, () => props.handoffOpening], ([container, from, to, open, opening], _, cleanup) => {
  if (!open || !container || !from || !to) {
    coverTransform.value = "";
    return;
  }
  const placeCover = () => {
    const start = from.getBoundingClientRect();
    const end = opening && handoffCover ? handoffCover : to.getBoundingClientRect();
    if (opening) handoffCover = end;
    coverTransform.value = start.width && end.width
      ? `translate(${end.left - start.left}px, ${end.top - start.top}px) scale(${end.width / start.width})`
      : "";
  };
  placeCover();
  // Both covers use the same measurement until the handoff ends or the window resizes.
  if (opening) return;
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
    v-if="player.currentTrack || layoutTrack"
    ref="layer"
    class="playback-layer"
    :class="{ expanded: player.lyricsOpen, 'handoff-opening': handoffOpening }"
    :role="player.lyricsOpen ? 'dialog' : undefined"
    :aria-modal="player.lyricsOpen || undefined"
    :aria-label="player.lyricsOpen ? '歌词全屏视图' : undefined"
    :tabindex="player.lyricsOpen ? -1 : undefined"
    @keydown.tab="trapFocus"
  >
    <span v-if="handoffOpening" ref="backdrop" class="handoff-backdrop" aria-hidden="true"></span>
    <LyricsView :fullscreen="fullscreen" :theme="theme" :handoff-opening="handoffOpening" :layout-track="layoutTrack ?? undefined">
      <div ref="destination" class="lyrics-cover-space" aria-hidden="true"></div>
    </LyricsView>
    <div v-if="player.currentTrack" class="player-dock">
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

<style scoped>
/* Only this sheet expands. Content stays at its final size and fades over it. */
.handoff-backdrop {
  position: absolute;
  inset: 0;
  transform-origin: center;
  border-radius: 8% / 12%;
  background: linear-gradient(145deg, var(--glass-control), transparent 62%), var(--surface-solid);
  animation: handoff-fade 80ms ease-out backwards;
}
.handoff-opening :deep(.lyrics-surface) { animation: handoff-fade 210ms var(--ease-glide) 230ms backwards; }
/* The capsule supplies the moving cover. Put the normal bar and its real
   artwork at their final coordinates before measuring the destination. */
.handoff-opening .player-dock { animation-duration: 0s; }
.handoff-opening :deep(:is(.player-bar, .player-art-origin, .player-art, .now-playing, .player-art .artwork-image, .player-art img)) {
  transition: none;
}
.handoff-opening :deep(.player-bar) {
  background: var(--player-glass);
  animation: handoff-fade 160ms var(--ease-glide) 270ms backwards;
}
/* Keep the lens out of layout so its first size observation and displacement
   map generation also wait until the sheet has finished expanding. */
.handoff-opening :deep(.player-glass) { display: none; }
.handoff-opening .player-art { animation: handoff-fade 65ms linear 335ms backwards; }
@keyframes handoff-fade {
  from { opacity: 0; }
  to { opacity: 1; }
}
</style>
