<script setup lang="ts">
defineOptions({ inheritAttrs: false });

const model = defineModel<boolean>({ default: false });

withDefaults(defineProps<{
  label: string;
  detail: string;
  disabled?: boolean;
  tone?: "plain" | "muted";
}>(), {
  disabled: false,
  tone: "plain",
});
</script>

<template>
  <label
    v-bind="$attrs"
    class="flex items-center justify-between gap-4 border border-[var(--border)]"
    :class="tone === 'muted' ? 'rounded-md bg-[var(--surface-muted)] p-3' : 'rounded-[8px] p-4'"
    :aria-disabled="disabled"
  >
    <span>
      <span class="block" :class="tone === 'muted' ? 'font-medium' : 'font-semibold'">{{ label }}</span>
      <span class="mt-1 block text-xs text-[var(--muted)]">{{ detail }}</span>
    </span>
    <button
      type="button"
      class="switch"
      role="switch"
      :disabled="disabled"
      :aria-label="label"
      :aria-checked="model"
      @click="model = !model"
    />
  </label>
</template>
