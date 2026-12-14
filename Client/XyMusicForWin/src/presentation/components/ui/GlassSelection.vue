<script setup lang="ts">
import { computed } from "vue";

const props = defineProps<{ index: number }>();
// Fade in place when focus moves from the rail to search or settings.
const position = computed<number>(previous => props.index < 0 ? previous ?? 0 : props.index);
</script>

<template>
  <span
    class="selection-glass"
    aria-hidden="true"
    :style="{ '--active-index': position, opacity: index < 0 ? 0 : 1 }"
  />
</template>
