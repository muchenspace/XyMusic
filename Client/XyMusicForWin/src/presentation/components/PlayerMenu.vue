<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, useId, watch } from "vue";
import type { PlayerBackdrop } from "../composables/usePlaybackBackdrop";
import AlbumBackdropLayers from "./ui/AlbumBackdropLayers.vue";

defineProps<{ label: string; active?: boolean; backdrop?: PlayerBackdrop }>();
const emit = defineEmits<{ "update:open": [open: boolean] }>();
const menuId = useId();
const open = ref(false);
const trigger = ref<HTMLButtonElement>();
const menu = ref<HTMLElement>();
watch(open, (value) => emit("update:open", value));
onBeforeUnmount(() => {
  if (open.value) emit("update:open", false);
});

function close() {
  open.value = false;
  trigger.value?.focus({ preventScroll: true });
}

async function show() {
  open.value = true;
  await nextTick();
  const current = menu.value?.querySelector<HTMLButtonElement>('button[aria-checked="true"]');
  (current ?? menu.value?.querySelector("button"))?.focus({ preventScroll: true });
}

function onFocusOut(event: FocusEvent) {
  if (!(event.currentTarget as HTMLElement).contains(event.relatedTarget as Node | null)) open.value = false;
}

function moveFocus(event: KeyboardEvent) {
  if (!["ArrowDown", "ArrowUp", "Home", "End"].includes(event.key)) return;
  const items = Array.from(menu.value!.querySelectorAll<HTMLButtonElement>("button:not(:disabled)"));
  const index = items.indexOf(document.activeElement as HTMLButtonElement);
  const next = event.key === "Home" ? 0 : event.key === "End" ? items.length - 1
    : (index + (event.key === "ArrowDown" ? 1 : -1) + items.length) % items.length;
  event.preventDefault();
  items[next]?.focus();
}
</script>

<template>
  <div class="player-menu" @focusout="onFocusOut">
    <button
      ref="trigger"
      type="button"
      class="bar-button"
      :class="{ enabled: active || open }"
      :title="label"
      :aria-label="label"
      aria-haspopup="menu"
      :aria-expanded="open"
      :aria-controls="open ? menuId : undefined"
      @click="open ? close() : show()"
      @keydown.down.prevent="show"
      @keydown.up.prevent="show"
    >
      <slot name="icon" />
    </button>
    <Transition name="popup">
      <div
        v-if="open"
        :id="menuId"
        ref="menu"
        class="player-popup"
        role="menu"
        :aria-label="label"
        @keydown="moveFocus"
        @keydown.esc.stop.prevent="close"
        @click="close"
      >
        <AlbumBackdropLayers v-if="backdrop" :backdrop-style="backdrop.style" :drift="backdrop.drift" />
        <slot />
      </div>
    </Transition>
  </div>
</template>
