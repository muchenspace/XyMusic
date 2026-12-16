<script setup lang="ts">
import { computed, ref } from "vue";
import { Minus, Plus } from "lucide-vue-next";
import { formatOffsetSeconds, parseOffsetSeconds } from "@/features/music/presentation/lyrics-offset";

defineProps<{ disabled: boolean }>();
const offsetTenths = defineModel<number>({ required: true });
const draft = ref<string | null>(null);
const display = computed(() => draft.value ?? formatOffsetSeconds(offsetTenths.value));

function edit(event: Event) {
  const input = event.target as HTMLInputElement;
  const text = input.value;
  if (/^[+-]?\.?$/.test(text) || parseOffsetSeconds(text) !== null) {
    draft.value = text;
  } else {
    input.value = display.value;
  }
}

function commit(delta = 0) {
  const start = draft.value === null ? offsetTenths.value : parseOffsetSeconds(draft.value);
  const next = (start ?? offsetTenths.value) + delta;
  if (Number.isSafeInteger(next)) offsetTenths.value = next;
  draft.value = null;
}
</script>

<template>
  <div>
    <label class="ui-label" for="lyrics-offset">时间轴偏移（秒）</label>
    <div class="flex min-h-9 items-center gap-2">
      <button type="button" class="step pressable" :disabled="disabled" aria-label="减少 0.1 秒" @click="commit(-1)">
        <Minus :size="16" aria-hidden="true" />
      </button>
      <div class="flex min-w-0 items-center justify-center rounded-md px-1 py-1 text-sm font-bold tabular-nums focus-within:ring-2 focus-within:ring-[var(--primary)]" :class="{ 'opacity-50': disabled }">
        <input
          id="lyrics-offset"
          type="text"
          inputmode="decimal"
          autocomplete="off"
          class="min-w-0 bg-transparent text-right outline-none"
          :style="{ width: `${Math.max(3, display.length)}ch` }"
          :disabled="disabled"
          :value="display"
          aria-label="歌词时间轴偏移（秒）"
          @focus="($event.target as HTMLInputElement).select()"
          @input="edit"
          @blur="commit()"
          @keydown.enter.prevent="commit()"
          @keydown.up.prevent="commit(1)"
          @keydown.down.prevent="commit(-1)"
        />
        <span aria-hidden="true">s</span>
      </div>
      <button type="button" class="step pressable" :disabled="disabled" aria-label="增加 0.1 秒" @click="commit(1)">
        <Plus :size="16" aria-hidden="true" />
      </button>
    </div>
  </div>
</template>

<style scoped>
.step {
  display: grid;
  place-items: center;
  flex: 0 0 28px;
  height: 28px;
  border: 1px solid var(--border);
  border-radius: 9px;
  color: var(--muted);
}
.step:hover:enabled {
  color: var(--text);
  border-color: var(--border-strong);
  background: var(--surface-muted);
}
</style>
