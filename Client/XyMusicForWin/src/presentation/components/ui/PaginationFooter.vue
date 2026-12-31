<script setup lang="ts">
import { ref, watch } from "vue";
import { useViewEffect } from "../../composables/useViewEffect";

const props = defineProps<{ hasMore: boolean; loading: boolean; error?: string; pageKey?: string | null }>();
const emit = defineEmits<{ loadMore: [] }>();
const sentinel = ref<HTMLElement | null>(null);

useViewEffect(() => watch(
  [sentinel, () => props.hasMore, () => props.pageKey, () => props.error],
  ([element, hasMore, , error], _, cleanup) => {
    if (!element || !hasMore || error) return;
    let active = true;
    const observer = new IntersectionObserver(([entry]) => {
      if (active && entry?.isIntersecting && props.hasMore && !props.loading && !props.error) emit("loadMore");
    }, { rootMargin: "240px" });
    observer.observe(element);
    cleanup(() => {
      active = false;
      observer.disconnect();
    });
  },
  { immediate: true, flush: "post" },
));
</script>

<template>
  <div ref="sentinel" class="pagination-footer">
    <button v-if="hasMore" type="button" class="secondary-button" :disabled="loading" @click="emit('loadMore')">{{ loading ? "正在加载…" : error ? "重试加载" : "加载更多" }}</button>
    <span v-else>已经到底了</span>
  </div>
</template>
