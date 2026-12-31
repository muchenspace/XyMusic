<script setup lang="ts">
import { computed, nextTick, shallowRef, watch } from "vue";
import type { LyricWord } from "../domain/music";
import {
  createWordHighlightClip,
  localWordHighlightFragment,
  prepareWordHighlights,
  validateTimedWordText,
  type WordHighlightFragment,
} from "../shared/lyrics/wordByWordLyric";

const props = defineProps<{
  text: string;
  words: readonly LyricWord[];
  getProgresses: () => readonly number[];
  getHighlightOpacity?: () => number;
  containerClass: string;
  highlightColor: string;
}>();

const root = shallowRef<HTMLElement | null>(null);
const overlay = shallowRef<HTMLElement | null>(null);
const geometry = shallowRef<{
  width: number;
  height: number;
  clip: ReturnType<typeof createWordHighlightClip>;
} | null>(null);
const layout = computed(() => validateTimedWordText(props.text, props.words));
let measureQueued = false;
let measurementGeneration = 0;

let paintedClip = "";
watch([overlay, geometry, () => props.getProgresses()], ([element, measured, progresses], previous) => {
  if (!element || !measured) return;
  const clipPath = measured.clip(progresses);
  if (previous[0] === element && clipPath === paintedClip) return;
  paintedClip = clipPath;
  if (!clipPath) {
    element.style.visibility = "hidden";
    return;
  }
  element.style.clipPath = clipPath;
  if (element.style.visibility) element.style.visibility = "";
}, { flush: "post" });

watch([overlay, () => props.getHighlightOpacity?.()], ([element, opacity]) => {
  if (element) element.style.opacity = opacity === undefined || opacity === 1 ? "" : String(opacity);
}, { flush: "post" });

function queueMeasure(): void {
  if (measureQueued || !root.value) return;
  geometry.value = null;
  measureQueued = true;
  const generation = measurementGeneration;
  void nextTick(() => {
    if (generation !== measurementGeneration) return;
    measureQueued = false;
    measureTextFragments();
  });
}

function measureTextFragments(): void {
  const element = root.value;
  const validated = layout.value;
  if (!element || !validated) return;

  const rootRect = element.getBoundingClientRect();
  const layoutWidth = element.offsetWidth;
  const layoutHeight = element.offsetHeight;
  if (rootRect.width <= 0 || rootRect.height <= 0 || layoutWidth <= 0 || layoutHeight <= 0) return;
  const nodes: { node: Text; start: number; end: number; rtl: boolean }[] = [];
  const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT);
  let offset = 0;
  let node: Node | null;
  while ((node = walker.nextNode())) {
    const textNode = node as Text;
    // The clipped overlay contains a duplicate copy of the line. Exclude it from
    // source-range accounting or the next measurement would count the copy a
    // second time and invalidate every highlight fragment.
    if (textNode.parentElement?.closest(".word-by-word-lyric-overlay")) continue;
    const end = offset + textNode.data.length;
    nodes.push({
      node: textNode,
      start: offset,
      end,
      rtl: getComputedStyle(textNode.parentElement ?? element).direction === "rtl",
    });
    offset = end;
  }
  if (offset !== validated.text.length) return;

  const nextFragments: WordHighlightFragment[] = [];
  const range = document.createRange();
  if (typeof range.getClientRects !== "function") return;
  let nodeIndex = 0;
  for (const word of validated.words) {
    for (const grapheme of word.graphemes) {
      while (nodeIndex < nodes.length && nodes[nodeIndex]!.end <= grapheme.startOffset) nodeIndex++;
      const target = nodes[nodeIndex];
      if (!target || grapheme.startOffset < target.start || grapheme.endOffset > target.end) return;
      range.setStart(target.node, grapheme.startOffset - target.start);
      range.setEnd(target.node, grapheme.endOffset - target.start);
      const rects = range.getClientRects();
      for (let i = 0; i < rects.length; i++) {
        const rect = rects[i]!;
        if (rect.width > 0 && rect.height > 0) {
          nextFragments.push(localWordHighlightFragment(
            word.wordIndex,
            rect,
            rootRect,
            layoutWidth,
            layoutHeight,
            target.rtl,
          ));
        }
      }
    }
  }
  geometry.value = {
    width: layoutWidth,
    height: layoutHeight,
    clip: createWordHighlightClip(prepareWordHighlights(nextFragments)),
  };
}

// The caller mounts this component only while a line can show a highlight.
watch([root, layout], ([element, validated], _, cleanup) => {
  geometry.value = null;
  if (!element || !validated) return;
  // This watcher runs after the source text has been patched.
  measureTextFragments();
  const generation = ++measurementGeneration;
  const observer = new ResizeObserver(([entry]) => {
    if (generation !== measurementGeneration) return;
    const bounds = geometry.value;
    if (entry && bounds && Math.round(entry.contentRect.width) === bounds.width
      && Math.round(entry.contentRect.height) === bounds.height) return;
    queueMeasure();
  });
  observer.observe(element);
  document.fonts?.addEventListener("loadingdone", queueMeasure);
  cleanup(() => {
    measurementGeneration++;
    measureQueued = false;
    observer.disconnect();
    document.fonts?.removeEventListener("loadingdone", queueMeasure);
  });
}, { flush: "post" });
</script>

<template>
  <span
    ref="root"
    :class="[containerClass, 'word-by-word-lyric-text']"
    :style="{ '--word-reveal-highlight': highlightColor }"
  >
    <template v-if="layout">
      <slot>
        <span v-memo="[words]" class="word-by-word-source">
          <span v-for="(word, index) in words" :key="index" class="lyric-word" dir="auto">{{ word.text }}</span>
        </span>
      </slot>
    </template>
    <span v-else class="word-by-word-lyric-fallback">{{ text }}</span>
    <span
      v-if="layout && geometry"
      ref="overlay"
      class="word-by-word-lyric-overlay"
      aria-hidden="true"
      style="visibility: hidden"
    >
      <span v-memo="[words]" class="word-by-word-lyric-overlay-copy">
        <span
          v-for="(word, wordIndex) in words"
          :key="`${word.time}-${wordIndex}`"
          class="word-by-word-lyric-overlay-word"
          dir="auto"
        >{{ word.text }}</span>
      </span>
    </span>
  </span>
</template>
