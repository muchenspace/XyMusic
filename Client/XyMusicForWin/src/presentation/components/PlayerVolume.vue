<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import { Volume1, Volume2, VolumeX } from "@lucide/vue";
import type { PlayerBackdrop } from "../composables/usePlaybackBackdrop";
import { usePlayerStore } from "../stores/playerStore";
import AlbumBackdropLayers from "./ui/AlbumBackdropLayers.vue";

defineProps<{ backdrop?: PlayerBackdrop }>();
const emit = defineEmits<{ "update:open": [open: boolean] }>();
const player = usePlayerStore();
const open = ref(false);
const button = ref<HTMLButtonElement>();
let volumeBeforeMute = player.volume || 72;
watch(() => player.volume, value => { if (value > 0) volumeBeforeMute = value; });
watch(open, (value) => emit("update:open", value));
onBeforeUnmount(() => {
  if (open.value) emit("update:open", false);
});

function toggleMute() {
  player.volume = player.volume > 0 ? 0 : volumeBeforeMute;
  player.flushPlayerPreferences();
}

function leave(event: PointerEvent) {
  const group = event.currentTarget as HTMLElement;
  if (!event.buttons && !group.querySelector(":focus-visible")) open.value = false;
}

function onFocusOut(event: FocusEvent) {
  if (!(event.currentTarget as HTMLElement).contains(event.relatedTarget as Node | null)) open.value = false;
}

function onEscape(event: KeyboardEvent) {
  if (!open.value) return;
  event.stopPropagation();
  event.preventDefault();
  button.value?.focus({ preventScroll: true });
  open.value = false;
}
</script>

<template>
  <div
    class="player-volume"
    @pointerenter="open = true"
    @pointerleave="leave"
    @focusin="open = true"
    @focusout="onFocusOut"
    @keydown.esc="onEscape"
  >
    <button
      ref="button"
      type="button"
      class="bar-button volume-button"
      :title="player.volume > 0 ? '静音' : '取消静音'"
      :aria-label="player.volume > 0 ? '静音' : '取消静音'"
      :aria-expanded="open"
      @click="toggleMute"
      @keydown.up.prevent="open = true"
    >
      <Volume2 v-if="player.volume > 45" :size="21" />
      <Volume1 v-else-if="player.volume > 0" :size="21" />
      <VolumeX v-else :size="21" />
    </button>
    <Transition name="popup">
      <div v-if="open" class="player-popup volume-popup">
        <AlbumBackdropLayers v-if="backdrop" :backdrop-style="backdrop.style" :drift="backdrop.drift" />
        <input
          :value="player.volume"
          class="volume-slider"
          type="range"
          min="0"
          max="100"
          aria-label="音量"
          :aria-valuetext="`${Math.round(player.volume)}%`"
          :style="{ '--range-progress': `${player.volume}%` }"
          @input="player.volume = Number(($event.target as HTMLInputElement).value)"
          @change="player.flushPlayerPreferences"
        />
        <span aria-hidden="true">{{ Math.round(player.volume) }}%</span>
      </div>
    </Transition>
  </div>
</template>
