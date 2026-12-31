<script setup lang="ts">
import { computed, inject, type Ref } from "vue";
import type { LyricLine, LyricTiming } from "../../domain/music";
import { createLyricWordProgressSampler } from "../../domain/lyricsTimeline";
import { resolveSecondaryLyricText, type ActiveSecondaryTrack } from "../../domain/secondaryLyrics";
import { smoothLyricEmphasis } from "./lyricsTransition";
import { lyricsPlaybackPositionKey } from "./lyricsPlaybackPosition";
import WordByWordLyricText from "../../ui/WordByWordLyricText.vue";

const props = defineProps<{
  line: LyricLine;
  activeSecondaryTrack: ActiveSecondaryTrack;
  timing: LyricTiming;
  lineEmphasisState: Readonly<Ref<number>>;
  nextLineTime?: number | null;
}>();

const playbackPosition = inject(lyricsPlaybackPositionKey);
if (!playbackPosition) throw new Error("LyricsLineContent requires a playback position provider.");

// Only the entering and outgoing lines subscribe to the playback clock.
const highlighting = computed(() => props.lineEmphasisState.value > 0.001);
const sampleWords = computed(() => createLyricWordProgressSampler(props.line.words ?? [], props.nextLineTime));
const wordProgresses = computed(() => sampleWords.value(playbackPosition.value));
const getWordProgresses = () => wordProgresses.value;
const getHighlightOpacity = () => smoothLyricEmphasis(props.lineEmphasisState.value);

const secondaryText = computed(() => resolveSecondaryLyricText(props.line, props.activeSecondaryTrack));

</script>

<template>
  <strong
    v-if="timing === 'WORD' && line.words?.length && highlighting"
  >
    <WordByWordLyricText
      :text="line.text"
      :words="line.words"
      :get-progresses="getWordProgresses"
      container-class="lyric-line-words"
      :get-highlight-opacity="getHighlightOpacity"
      highlight-color="var(--playback-lyric-highlight)"
    />
  </strong>
  <strong v-else-if="timing === 'WORD' && line.words?.length" class="lyric-line-words" dir="auto">{{ line.text }}</strong>
  <strong v-else class="lyric-line-text">{{ line.text }}</strong>
  <span
    v-if="secondaryText"
    class="lyric-translation"
  >{{ secondaryText }}</span>
</template>
