<script setup lang="ts">
defineProps<{
  busy?: boolean;
  refreshing?: boolean;
}>();
</script>

<template>
  <div class="page-enter flex min-h-0 flex-1 flex-col gap-6">
    <div v-if="$slots.header" class="shrink-0">
      <slot name="header" />
    </div>
    <div v-if="$slots.toolbar" class="flex shrink-0 flex-col gap-6">
      <slot name="toolbar" />
    </div>
    <section
      class="ui-card workspace-card flex min-h-0 flex-1 flex-col overflow-hidden"
      :class="{ 'data-refreshing': refreshing }"
      :aria-busy="busy"
    >
      <div v-if="$slots.filters" class="shrink-0">
        <slot name="filters" />
      </div>
      <div class="flex min-h-0 flex-1 flex-col">
        <slot />
      </div>
      <div v-if="$slots.footer" class="shrink-0">
        <slot name="footer" />
      </div>
    </section>
    <slot name="dialogs" />
  </div>
</template>
