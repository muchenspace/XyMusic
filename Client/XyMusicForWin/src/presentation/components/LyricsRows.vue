<script setup lang="ts">
import type { Ref } from "vue";
import type { LyricLine, Lyrics } from "../../domain/music";
import type { ActiveSecondaryTrack } from "../../domain/secondaryLyrics";
import { formatDurationSeconds } from "../../shared/formatTime";
import type { useLyricRows } from "../composables/useLyricRows";
import LyricsLineContent from "./LyricsLineContent.vue";

// The memoized nodes belong to this mounted scroll window, never to the persistent playback shell.
defineProps<{
  lyrics: Lyrics;
  secondary: ActiveSecondaryTrack;
  lyricRows: ReturnType<typeof useLyricRows>;
  lineTimelineRevision: number;
  setLineElement: (index: number, element: unknown) => void;
  emphasisStateForLine: (index: number) => Readonly<Ref<number>>;
}>();
const emit = defineEmits<{ seek: [line: LyricLine, index: number, event: MouseEvent] }>();
</script>

<template>
  <div v-if="lyricRows.before.value" aria-hidden="true" :style="{ height: `${lyricRows.before.value}px` }"></div>
  <button
    v-for="{ line, index } in lyricRows.rows.value"
    :key="`${lyrics.trackId}-${line.time ?? 'plain'}-${index}`"
    v-memo="[line, lyrics.lines[index + 1]?.time, lyrics.timing, secondary, lineTimelineRevision]"
    :ref="(element) => setLineElement(index, element)"
    type="button"
    class="lyric-line"
    :data-line-index="index"
    :disabled="line.time === null"
    :aria-label="line.time === null ? line.text : `${line.text}，跳转到${formatDurationSeconds(line.time)}`"
    @focus="lyricRows.onFocus(index)"
    @click="emit('seek', line, index, $event)"
  >
    <LyricsLineContent
      :line-emphasis-state="emphasisStateForLine(index)"
      :line="line"
      :next-line-time="lyrics.lines[index + 1]?.time"
      :active-secondary-track="secondary"
      :timing="lyrics.timing"
    />
  </button>
  <div v-if="lyricRows.after.value" aria-hidden="true" :style="{ height: `${lyricRows.after.value}px` }"></div>
</template>
