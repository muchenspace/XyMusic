<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { Disc3, ListMusic, Mic2, Music2 } from "@lucide/vue";
import { ARTWORK_EDGES, artworkVariantUrl, type ArtworkEdge } from "../../../shared/artworkVariant";

const props = withDefaults(defineProps<{
  src?: string | null;
  alt?: string;
  kind?: "album" | "artist" | "track" | "brand" | "playlist";
  loading?: "eager" | "lazy";
  edge?: ArtworkEdge;
  sizes?: string;
}>(), {
  src: "",
  alt: "",
  kind: "album",
  loading: "lazy",
});

const imgEl = ref<HTMLImageElement | null>(null);
const failed = ref(false);
const loaded = ref(false);
const imageUrl = computed(() => {
  if (!props.src) return "";
  return artworkVariantUrl(props.src, props.edge ?? (props.kind === "track" ? 128 : 512));
});
const srcset = computed(() => {
  if (!props.sizes || !props.src || props.src === imageUrl.value) return undefined;
  const original = props.src;
  return ARTWORK_EDGES.map((edge) => `${artworkVariantUrl(original, edge)} ${edge}w`).join(", ");
});

const icon = computed(() => {
  if (props.kind === "artist") return Mic2;
  if (props.kind === "brand" || props.kind === "track") return Music2;
  if (props.kind === "playlist") return ListMusic;
  return Disc3;
});

watch([() => props.src, imageUrl], () => {
  failed.value = false;
  loaded.value = false;
});

watch([imgEl, imageUrl], () => {
  const img = imgEl.value;
  if (img && img.complete && img.naturalWidth > 0) loaded.value = true;
}, { flush: "post", immediate: true });

function fail(): void {
  loaded.value = false;
  failed.value = true;
}
</script>

<template>
  <span class="artwork-image" :class="`artwork-image--${kind}`">
    <img
      v-if="src && !failed"
      ref="imgEl"
      :key="imageUrl"
      :src="imageUrl"
      :srcset="srcset"
      :sizes="sizes"
      :alt="alt"
      :loading="loading"
      decoding="async"
      :class="{ 'is-loaded': loaded }"
      @load="loaded = true"
      @error="fail"
    />
    <span v-else class="artwork-image__fallback" :aria-label="alt || '暂无封面'" role="img">
      <component :is="icon" aria-hidden="true" />
    </span>
  </span>
</template>
