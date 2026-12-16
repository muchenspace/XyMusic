<script setup lang="ts">
import { computed, ref } from "vue";
import { Monitor, Play, Smartphone, X } from "@lucide/vue";
import type { PlaybackSnapshot } from "../../application/ports/PlaybackSnapshotRepository";
import type { HandoffSource } from "../composables/useHandoffTransition";
import ArtworkImage from "./ui/ArtworkImage.vue";

const props = defineProps<{ snapshot: PlaybackSnapshot; busy: boolean; opening: boolean }>();
const emit = defineEmits<{ accept: [source: HandoffSource]; dismiss: [] }>();
const capsule = ref<HTMLElement>();
const artwork = ref<HTMLElement>();
const surface = ref<HTMLElement>();
function resume() {
  if (!props.busy && capsule.value && artwork.value && surface.value) {
    emit("accept", { capsule: capsule.value, artwork: artwork.value, surface: surface.value });
  }
}
const device = computed(() => ({ ANDROID: "手机端", WINDOWS: "电脑端", WEB: "网页端" })[props.snapshot.sourcePlatform]);
const track = computed(() => props.snapshot.tracks[props.snapshot.currentIndex]);
const position = computed(() => {
  const seconds = Math.floor(props.snapshot.positionMs / 1_000);
  const hours = Math.floor(seconds / 3600);
  const minutes = String(Math.floor(seconds / 60) % 60).padStart(2, "0");
  return `${hours ? `${hours}:` : ""}${minutes}:${String(seconds % 60).padStart(2, "0")}`;
});
</script>

<template>
  <aside
    v-if="track"
    ref="capsule"
    class="handoff-capsule"
    :class="{ transferring: busy, expanding: opening }"
    :inert="busy || undefined"
    aria-label="跨设备续播"
    aria-live="polite"
  >
    <!-- Keep the reveal in window coordinates while the pressed capsule scales. -->
    <Teleport to="body">
      <div ref="surface" class="handoff-surface" aria-hidden="true"></div>
    </Teleport>
    <button
      class="handoff-resume"
      type="button"
      :aria-label="`继续播放《${track.title}》，${device}，${position}`"
      title="继续播放"
      @click="resume"
    >
      <span class="handoff-art-slot">
        <span ref="artwork" class="handoff-art">
          <ArtworkImage :src="track.coverUrl" kind="track" loading="eager" aria-hidden="true" />
        </span>
      </span>
      <span class="handoff-copy">
        <strong :title="track.title">{{ track.title }}</strong>
        <small>
          <component :is="snapshot.sourcePlatform === 'ANDROID' ? Smartphone : Monitor" :size="13" aria-hidden="true" />
          {{ device }}<span aria-hidden="true">·</span>{{ position }}
        </small>
      </span>
      <span class="handoff-play" aria-hidden="true"><Play :size="17" fill="currentColor" :stroke-width="1.5" /></span>
    </button>
    <button class="handoff-close" type="button" aria-label="忽略本次续播" title="忽略本次续播" @click="$emit('dismiss')">
      <X :size="16" :stroke-width="1.8" aria-hidden="true" />
    </button>
  </aside>
</template>

<style scoped>
.handoff-surface {
  position: fixed;
  inset: 0;
  z-index: 319;
  pointer-events: none;
  clip-path: inset(50%);
  background: linear-gradient(145deg, var(--glass-control), transparent 62%), var(--surface-solid);
}
.handoff-capsule {
  --handoff-arrive: cubic-bezier(.2, .88, .28, 1.09);
  --handoff-retreat: cubic-bezier(.4, 0, .65, 1);
  position: fixed;
  z-index: 320;
  top: calc(var(--titlebar-height) + 12px);
  inset-inline: 0;
  margin-inline: auto;
  display: flex;
  align-items: center;
  gap: 4px;
  width: min(360px, calc(100vw - 24px));
  padding: 6px 10px 6px 6px;
  border-radius: var(--radius-full);
  color: var(--text);
  transform-origin: center top;
}
/* Expand the glass independently so the lettering and cover keep their proportions. */
.handoff-capsule::before {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  border-radius: inherit;
  border: 1px solid var(--glass-edge);
  background: linear-gradient(145deg, var(--glass-control), transparent 62%), var(--glass-panel);
  box-shadow: inset 0 1px 0 var(--glass-highlight), var(--player-shadow);
  backdrop-filter: blur(28px) saturate(145%);
}
button {
  position: relative;
  display: grid;
  align-items: center;
  border: 0;
  border-radius: var(--radius-full);
  color: inherit;
  background: transparent;
  cursor: pointer;
  outline-offset: 0;
}
.handoff-resume {
  flex: 1;
  grid-template-columns: auto minmax(0, 1fr) auto;
  gap: 12px;
  min-width: 0;
  padding: 4px;
  text-align: left;
}
.handoff-art-slot { position: relative; width: 42px; height: 42px; }
.handoff-art {
  position: absolute;
  inset: 0 auto auto 0;
  width: 100%;
  height: 100%;
  transform-origin: top left;
  border-radius: 14px;
  box-shadow: 0 0 0 1px var(--glass-edge), var(--shadow-sm);
}
.handoff-art .artwork-image { border-radius: inherit; }
.handoff-copy { display: grid; grid-template-columns: minmax(0, 1fr); min-width: 0; gap: 3px; }
.handoff-copy strong {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 15px;
  font-weight: 650;
}
.handoff-copy small {
  display: flex;
  align-items: center;
  gap: 5px;
  color: var(--text-secondary);
  font-size: 12px;
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.handoff-play, .handoff-close {
  display: grid;
  place-items: center;
  border-radius: 50%;
  transition: scale var(--motion-base) var(--handoff-arrive), background-color var(--motion-fast), color var(--motion-fast);
}
.handoff-play {
  width: 36px;
  height: 36px;
  padding-left: 2px;
  background: var(--accent);
  color: var(--accent-contrast);
  box-shadow: inset 0 1px 0 rgb(255 255 255 / 24%), var(--shadow-sm);
}
.handoff-close { width: 32px; height: 32px; color: var(--text-muted); }
.handoff-close:hover { background: var(--surface-hover); color: var(--text); }
.handoff-resume:hover .handoff-play { background-color: var(--accent-hover); }
.handoff-leave-active, .transferring { pointer-events: none; }
.handoff-capsule.transferring, .transferring .handoff-art-slot { transition: none; transform: none; scale: none; }
.transferring.handoff-leave-active { visibility: hidden; transition: none; }
.transferring .handoff-resume { overflow: visible; }
.transferring .handoff-art-slot { z-index: 1; }
.expanding::before, .expanding :is(.handoff-copy, .handoff-play, .handoff-close) {
  opacity: 0;
  transition: opacity 115ms var(--ease-standard);
}

@media (prefers-reduced-motion: no-preference) {
  .handoff-capsule {
    transition: scale var(--motion-base) var(--ease-glide);
  }
  .handoff-capsule:hover:not(.handoff-leave-active, .transferring) { scale: 1.012; }
  .handoff-capsule:has(.handoff-resume:active):not(.transferring) {
    scale: .975;
    transition-duration: 65ms;
  }
  .handoff-capsule:not(.expanding)::before { transition: border-color var(--motion-base); }
  .handoff-capsule:hover::before { border-color: var(--glass-highlight); }
  .handoff-resume:hover .handoff-play { scale: 1.05; }
  .handoff-resume:active .handoff-play, .handoff-close:active { scale: .9; transition-duration: 85ms; }

  .handoff-enter-active {
    transition: transform 450ms var(--handoff-arrive), opacity 190ms var(--ease-standard);
  }
  .handoff-enter-from { transform: translateY(-16px) scale(.92); opacity: 0; }
  .handoff-enter-active::before { transition: transform 450ms var(--handoff-arrive); }
  .handoff-enter-from::before { transform: scaleX(.68); }
  .handoff-enter-active :is(.handoff-art-slot, .handoff-copy, .handoff-play, .handoff-close) {
    transition: opacity 190ms var(--ease-standard), transform 260ms var(--ease-glide);
    transition-delay: var(--reveal-delay);
  }
  .handoff-art-slot { --reveal-delay: 65ms; }
  .handoff-copy { --reveal-delay: 100ms; }
  .handoff-play, .handoff-close { --reveal-delay: 145ms; }
  .handoff-enter-from .handoff-art-slot { transform: translateX(24px) scale(.84); opacity: 0; }
  .handoff-enter-from .handoff-copy { transform: translateY(5px); opacity: 0; }
  .handoff-enter-from :is(.handoff-play, .handoff-close) { transform: translateX(-12px) scale(.86); opacity: 0; }

  .handoff-leave-active {
    transition: transform 280ms var(--handoff-retreat), opacity 205ms 75ms ease-in;
  }
  .handoff-leave-to { transform: translateY(-12px) scale(.94); opacity: 0; }
  .handoff-leave-active::before { transition: transform 280ms var(--handoff-retreat); }
  .handoff-leave-to::before { transform: scaleX(.76); }
  .handoff-leave-active button { transition: opacity 140ms ease-in, transform 200ms ease-in; }
  .handoff-leave-to button { transform: scale(.95); opacity: 0; }
  .handoff-leave-to .handoff-close { transform: translateX(-18px); }
}
@media (prefers-reduced-transparency: reduce), (forced-colors: active) {
  .handoff-capsule::before { background: var(--surface-solid); backdrop-filter: none; }
}
@media (forced-colors: active) {
  .handoff-capsule::before, .handoff-play { background: Canvas; border: 1px solid ButtonText; }
}
</style>
