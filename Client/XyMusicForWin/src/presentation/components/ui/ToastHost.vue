<script setup lang="ts">
import { AlertCircle, CheckCircle2, Info, TriangleAlert, X } from "@lucide/vue";

import type { ToastMessage } from "../../stores/toastStore";

defineProps<{ toasts: readonly ToastMessage[] }>();
defineEmits<{ dismiss: [id: string] }>();

const icons = { info: Info, success: CheckCircle2, warning: TriangleAlert, error: AlertCircle } as const;
</script>

<template>
  <div class="toast-host" aria-live="polite" aria-relevant="additions text">
    <TransitionGroup name="toast">
      <article v-for="toast in toasts" :key="toast.id" class="toast" :class="`toast--${toast.tone}`" :role="toast.tone === 'error' ? 'alert' : 'status'">
        <component :is="icons[toast.tone]" :size="18" aria-hidden="true" />
        <p>{{ toast.message }}</p>
        <button type="button" aria-label="关闭通知" @click="$emit('dismiss', toast.id)"><X :size="16" /></button>
      </article>
    </TransitionGroup>
  </div>
</template>
