<script setup lang="ts">
import { RouterView } from "vue-router";
import { onBeforeUnmount } from "vue";
import ToastHost from "@/components/ToastHost.vue";
import { useAdminServices } from "@/presentation/admin-services";
import { useUiStore } from "@/stores/ui";

const ui = useUiStore();
let lastQueryError = "";
let lastQueryErrorAt = 0;
const stopQueryErrors = useAdminServices().cache.onBackgroundError((message) => {
  if (!message) return;
  const now = Date.now();
  if (message === lastQueryError && now - lastQueryErrorAt < 5_000) return;
  lastQueryError = message;
  lastQueryErrorAt = now;
  ui.notify("error", "数据加载失败", message);
});
onBeforeUnmount(stopQueryErrors);
</script>

<template>
  <RouterView />
  <ToastHost />
</template>
