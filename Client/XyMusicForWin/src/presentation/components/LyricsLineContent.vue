<script setup lang="ts">
import { computed, inject, type Ref } from "vue";
import type { LyricLine, LyricTiming } from "../../domain/music";
import { resolveLyricWordProgress } from "../../domain/lyricsTimeline";
import { resolveSecondaryLyricText, type ActiveSecondaryTrack } from "../../domain/secondaryLyrics";
import { smoothLyricEmphasis } from "./lyricsTransition";
import { lyricsPlaybackPositionKey } from "./lyricsPlaybackPosition";
import WordByWordLyricText from "../../shared/lyrics/WordByWordLyricText.vue";

const props = defineProps<{
  line: LyricLine;
  offset: number;
  activeSecondaryTrack: ActiveSecondaryTrack;
  timing: LyricTiming;
  lineEmphasisState: Readonly<Ref<number>>;
  nextLineTime?: number | null;
}>();

const playbackPosition = inject(lyricsPlaybackPositionKey);
if (!playbackPosition) throw new Error("LyricsLineContent requires a playback position provider.");

// Only the entering and outgoing lines subscribe to the playback clock.
const highlighting = computed(() => props.lineEmphasisState.value > 0.001);
const wordProgresses = computed(() => {
  const words = props.line.words;
  if (!words) return [];
  const time = playbackPosition.value + props.offset;
  return words.map((word, index) => resolveLyricWordProgress(word, time, words[index + 1]?.time, props.nextLineTime));
});

const secondaryText = computed(() => resolveSecondaryLyricText(props.line, props.activeSecondaryTrack));

</script>

<template>
  <strong
    v-if="timing === 'WORD' && line.words?.length"
    :style="highlighting ? { '--lyric-line-emphasis': smoothLyricEmphasis(lineEmphasisState.value) } : undefined"
  >
    <WordByWordLyricText
      v-if="highlighting"
      :text="line.text"
      :words="line.words"
      :progresses="wordProgresses"
      container-class="lyric-line-words"
      highlight-color="color-mix(in srgb, var(--playback-lyric-highlight) calc(var(--lyric-line-emphasis, 0) * 100%), transparent)"
    />
    <span v-else class="lyric-line-words">
      <span v-for="(word, index) in line.words" :key="index" class="lyric-word" dir="auto">{{ word.text }}</span>
    </span>
  </strong>
  <strong v-else class="lyric-line-text">{{ line.text }}</strong>
  <span
    v-if="secondaryText"
    class="lyric-translation"
  >{{ secondaryText }}</span>
</template>
