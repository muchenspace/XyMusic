<script setup lang="ts">
import { computed } from "vue";
import { LoaderCircle, Pause, Play } from "@lucide/vue";

const props = defineProps<{
  name: string;
  current?: boolean;
  isPlaying?: boolean;
  loading?: boolean;
  empty?: boolean;
}>();
const emit = defineEmits<{ play: []; toggle: [] }>();
const playing = computed(() => props.current && props.isPlaying);
const label = computed(() => (playing.value ? "暂停" : props.current ? "继续播放" : "播放") + props.name);
</script>

<template>
  <button
    type="button"
    :class="{ 'is-playing': playing }"
    :title="label"
    :aria-label="label"
    :aria-busy="loading"
    :aria-pressed="playing"
    :disabled="loading || (empty && !current)"
    @click="current ? emit('toggle') : emit('play')"
  >
    <LoaderCircle v-if="loading" class="spin" :size="17" aria-hidden="true" />
    <Pause v-else-if="playing" :size="17" fill="currentColor" aria-hidden="true" />
    <Play v-else :size="17" fill="currentColor" aria-hidden="true" />
  </button>
</template>
