<script setup lang="ts">
import { LockKeyhole } from "lucide-vue-next";

defineOptions({ inheritAttrs: false });

defineProps<{
  label: string;
  error?: string;
  hint?: string;
  locked?: boolean;
  wrapLabel?: boolean;
}>();
</script>

<template>
  <component :is="wrapLabel ? 'label' : 'div'" v-bind="$attrs" :class="wrapLabel ? 'block' : undefined">
    <span v-if="wrapLabel" class="mb-1.5 flex items-center gap-2">
      <span class="text-[13px] font-semibold">{{ label }}</span>
      <span
        v-if="locked"
        class="inline-flex items-center gap-1 rounded-md bg-amber-500/10 px-1.5 py-0.5 text-[10px] font-bold text-amber-700 dark:text-amber-300"
      >
        <LockKeyhole :size="10" />环境变量锁定
      </span>
    </span>
    <label v-else class="ui-label flex items-center gap-2">
      <span>{{ label }}</span>
      <span
        v-if="locked"
        class="inline-flex items-center gap-1 rounded-md bg-amber-500/10 px-1.5 py-0.5 text-[10px] font-bold text-amber-700 dark:text-amber-300"
      >
        <LockKeyhole :size="10" />环境变量锁定
      </span>
    </label>
    <slot />
    <p v-if="error" class="ui-error">{{ error }}</p>
    <span v-else-if="hint && wrapLabel" class="ui-hint block">{{ hint }}</span>
    <p v-else-if="hint" class="ui-hint">{{ hint }}</p>
  </component>
</template>
