<script setup lang="ts">
import AppButton from "@/components/AppButton.vue";
import BaseDialog from "@/components/BaseDialog.vue";
import type { ConfirmDialogOptions } from "@/shared/presentation/use-confirm-dialog";

defineProps<{
  open: boolean;
  options: ConfirmDialogOptions;
}>();

const emit = defineEmits<{
  "update:open": [value: boolean];
  confirm: [];
  cancel: [];
}>();
</script>

<template>
  <BaseDialog
    :model-value="open"
    :title="options.title"
    width="md"
    @update:model-value="(value) => { emit('update:open', value); if (!value) emit('cancel'); }"
  >
    <p class="text-sm leading-6 text-[var(--muted)]">{{ options.message }}</p>
    <template #footer>
      <AppButton @click="emit('cancel')">{{ options.cancelLabel ?? "取消" }}</AppButton>
      <AppButton :variant="options.variant ?? 'danger'" @click="emit('confirm')">
        {{ options.confirmLabel ?? "确认" }}
      </AppButton>
    </template>
  </BaseDialog>
</template>
