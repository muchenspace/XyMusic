<script lang="ts">
import { ref } from "vue";

// The rendering context outlives the player when entering and leaving mini mode.
const effectsPrepared = ref(false);
</script>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, watch } from "vue";
import type { PlaybackBackdropColors, PlaybackThemeScheme } from "../../domain/artworkPalette";
import type { Track } from "../../domain/music";
import type { HandoffTarget } from "../composables/useHandoffTransition";
import { usePlayerStore } from "../stores/playerStore";
import LyricsView from "./LyricsView.vue";
import PlaybackEffectsWarmup from "./PlaybackEffectsWarmup.vue";
import PlayerBar from "./PlayerBar.vue";
import ArtworkImage from "./ui/ArtworkImage.vue";

const props = defineProps<{
  fullscreen: boolean;
  theme: PlaybackThemeScheme;
  colors: PlaybackBackdropColors | null;
  handoffOpening: boolean;
}>();
const emit = defineEmits<{ favorite: [track: Track]; "update:opaque": [opaque: boolean] }>();

const player = usePlayerStore();
const layer = ref<HTMLElement | null>(null);
const backdrop = ref<HTMLElement | null>(null);
const origin = ref<HTMLElement | null>(null);
const destination = ref<HTMLElement | null>(null);
const coverTransform = ref("");
const glassDeferred = ref(false);
const dockRevealed = ref(window.matchMedia("(prefers-reduced-motion: reduce)").matches);
let handoffCover: DOMRectReadOnly | undefined;
let returnFocus: HTMLElement | null = null;
let glassDeferFrameA: number | null = null;
let glassDeferFrameB: number | null = null;

function updateOpaque(opaque: boolean): void {
  // Opening before the idle callback already paints the real effects.
  if (opaque && props.colors) effectsPrepared.value = true;
  emit("update:opaque", opaque);
}

function cancelGlassDefer(): void {
  if (glassDeferFrameA !== null) window.cancelAnimationFrame(glassDeferFrameA);
  if (glassDeferFrameB !== null) window.cancelAnimationFrame(glassDeferFrameB);
  glassDeferFrameA = null;
  glassDeferFrameB = null;
}

// Stagger player-bar SVG lens activation past the handoff completion and lyric
// mounting frames so first-time displacement map generation never collides with them.
watch(() => props.handoffOpening, (opening, wasOpening) => {
  cancelGlassDefer();
  if (opening) {
    glassDeferred.value = true;
    return;
  }
  if (wasOpening && player.lyricsOpen && typeof window.requestAnimationFrame === "function") {
    glassDeferFrameA = window.requestAnimationFrame(() => {
      glassDeferFrameA = null;
      glassDeferFrameB = window.requestAnimationFrame(() => {
        glassDeferFrameB = null;
        glassDeferred.value = false;
      });
    });
    return;
  }
  glassDeferred.value = false;
}, { immediate: true });

onBeforeUnmount(() => {
  cancelGlassDefer();
  emit("update:opaque", false);
});

function handoffTarget(): HandoffTarget | undefined {
  if (backdrop.value && handoffCover) return { backdrop: backdrop.value, cover: handoffCover };
}
defineExpose({ handoffTarget });

// Measure the two layout boxes, never the moving image. Reversing mid-flight
// lets the compositor continue from the currently displayed transform.
watch([layer, origin, destination, () => player.lyricsOpen, () => props.handoffOpening], ([container, from, to, open, opening], _, cleanup) => {
  handoffCover = undefined;
  if (!open || !container || !from || !to) {
    coverTransform.value = "";
    return;
  }
  const placeCover = () => {
    const start = from.getBoundingClientRect();
    const end = to.getBoundingClientRect();
    if (opening) handoffCover = end;
    coverTransform.value = start.width && end.width
      ? `translate(${end.left - start.left}px, ${end.top - start.top}px) scale(${end.width / start.width})`
      : "";
  };
  // The capsule needs its target by nextTick. Normal opens use the observer's
  // initial delivery after layout, avoiding a separate synchronous layout read.
  if (opening) {
    placeCover();
    return;
  }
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
    :class="{ expanded: player.lyricsOpen, 'handoff-opening': handoffOpening, 'handoff-glass-deferred': glassDeferred }"
    :role="player.lyricsOpen ? 'dialog' : undefined"
    :aria-modal="player.lyricsOpen || undefined"
    :aria-label="player.lyricsOpen ? '歌词全屏视图' : undefined"
    :tabindex="player.lyricsOpen ? -1 : undefined"
    @keydown.tab="trapFocus"
  >
    <span v-if="handoffOpening" ref="backdrop" class="handoff-backdrop" aria-hidden="true"></span>
    <LyricsView :fullscreen="fullscreen" :theme="theme" :handoff-opening="handoffOpening" @update:opaque="updateOpaque">
      <div ref="destination" class="lyrics-cover-space" aria-hidden="true"></div>
    </LyricsView>
    <PlaybackEffectsWarmup
      v-if="!effectsPrepared && dockRevealed && !player.lyricsOpen && !handoffOpening"
      @prepared="effectsPrepared = true"
    />
    <div
      class="player-dock"
      @animationend.self="dockRevealed = true"
      @animationcancel.self="dockRevealed = true"
    >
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
              <ArtworkImage
                :src="player.currentTrack.coverUrl"
                :alt="`${player.currentTrack.title}封面`"
                :sizes="player.lyricsOpen ? 'clamp(240px, min(31.25vw, calc(100vh - 300px)), 400px)' : '52px'"
                kind="track"
                loading="eager"
              />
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
  background: var(--glass-panel);
  will-change: transform, opacity;
  contain: strict;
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
  animation: handoff-fade 160ms var(--ease-glide) 270ms backwards;
}
.handoff-glass-deferred :deep(.player-bar) {
  background: var(--player-glass);
}
/* Keep the lens out of layout until after both the expansion and lyric mount frames finish. */
.handoff-glass-deferred :deep(.player-glass) { display: none; }
.handoff-opening .player-art { animation: handoff-fade 65ms linear 335ms backwards; }
@keyframes handoff-fade {
  from { opacity: 0; }
  to { opacity: 1; }
}
</style>
