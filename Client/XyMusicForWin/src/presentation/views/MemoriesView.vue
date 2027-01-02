<script setup lang="ts">
import { computed, watch } from "vue";
import { ChevronLeft, ChevronRight, Clock3, Headphones, Library, NotebookPen, Pencil, Play, RefreshCw, Trash2 } from "@lucide/vue";
import type { Album, Artist } from "../../domain/music";
import MemoryRankings from "../components/MemoryRankings.vue";
import { useMemories } from "../composables/useMemories";
import { useJournalStore } from "../stores/journalStore";
import { usePlayerStore } from "../stores/playerStore";
import { calendarMonth, durationLabel, localDate, timestamp } from "../utils/memories";
import AppDialog from "../components/ui/AppDialog.vue";
import ArtworkImage from "../components/ui/ArtworkImage.vue";
import PageHeader from "../components/ui/PageHeader.vue";

const props = defineProps<{ view: "journal" | "memories" }>();
const emit = defineEmits<{
  openArtist: [artist: Artist];
  openAlbum: [album: Album];
  ready: [];
}>();
const journal = useJournalStore();
const player = usePlayerStore();
const {
  isJournal, notes, report, date, period, ranking, today, monthKey, loadedDate, search, cursor, busy, failure, removing, deleting,
  deleteError, load, searchNotes, remove, replay,
} = useMemories(props.view);
// The report determines the page height. Restore history only after its first render.
watch(report, () => emit("ready"), { once: true, flush: "post" });
const localTime = new Intl.DateTimeFormat(undefined, {
  year: "numeric", month: "numeric", day: "numeric", hour: "numeric", minute: "2-digit", second: "2-digit",
});
function formatTime(value: string) {
  const millis = Date.parse(value);
  return Number.isFinite(millis) ? localTime.format(millis) : "";
}
const timelines = computed(() => loadedDate.value === date.value && report.value ? [
  { title: `${date.value} 的播放记录`, items: report.value.timeline, daily: true },
  { title: "往年这一天", items: report.value.onThisDay, daily: false },
] : []);
const summary = computed(() => report.value?.[period.value]);
const days = computed(() => new Map(report.value?.days.map(d => [d.date, d])));
const selected = computed(() => days.value.get(date.value));
const month = computed(() => calendarMonth(monthKey.value).map(day => {
  const data = days.value.get(day.date);
  const duration = data?.listenedMs ?? 0;
  return {
    ...day,
    title: `${day.date} · ${durationLabel(duration)}`,
    style: { gridColumn: day.column, "--intensity": data ? `${Math.min(72, 18 + duration / 60000)}%` : "0%" },
  };
}));
const periodLabels = computed(() => ({
  month: `${Number(date.value.slice(5, 7))} 月`, year: `${date.value.slice(0, 4)} 年`, allTime: "全部时间",
}));
const calendarWeeks = computed(() => Math.ceil(((month.value[0].column ?? 1) - 1 + month.value.length) / 7));
function shiftMonth(step: number) {
  const [year, m] = date.value.split("-").map(Number);
  date.value = localDate(new Date(year, m - 1 + step, 1));
}
function selectDate(event: Event) {
  const input = event.target as HTMLInputElement;
  if (input.value && input.validity.valid) date.value = input.value;
  else input.value = date.value;
}
</script>

<template>
  <div class="memories" :aria-busy="busy">
    <PageHeader :title="isJournal ? '音乐手账' : '音乐回忆'"
      :description="isJournal ? '仅自己可见 · 点歌名回到记录的那一刻' : '每次实听满 1 秒计入回忆，同一首歌合并显示。累计次数包含已有历史。'">
      <template #actions>
        <button class="icon-button" aria-label="刷新" title="刷新" :disabled="busy" @click="load()"><RefreshCw :size="17" /></button>
        <button v-if="isJournal && player.currentTrack" class="primary-button" @click="journal.write(player.currentTrack, player.currentTime)">
          <NotebookPen :size="17" /> 记下此刻
        </button>
      </template>
    </PageHeader>
    <form v-if="isJournal" class="tools" @submit.prevent="searchNotes">
      <input v-model="search" type="search" placeholder="搜索歌名或手账正文" aria-label="搜索手账" maxlength="100" @search="searchNotes" />
      <button class="secondary-button" type="submit">搜索</button>
    </form>
    <div v-else class="tools dates">
      <button class="icon-button" aria-label="上个月" :disabled="date.slice(0,7) <= '1970-01'" @click="shiftMonth(-1)"><ChevronLeft :size="18" /></button>
      <input type="date" aria-label="查看日期" :value="date" min="1970-01-01" :max="today"
        @change="selectDate" />
      <button class="icon-button" aria-label="下个月" :disabled="monthKey >= today.slice(0,7)" @click="shiftMonth(1)"><ChevronRight :size="18" /></button>
      <button class="secondary-button" @click="date = localDate(new Date())">今天</button>
      <div class="periods" role="group" aria-label="统计范围">
        <button v-for="(label, key) in periodLabels" :key="key" :aria-pressed="period === key" @click="period = key">{{ label }}</button>
      </div>
    </div>
    <p v-if="failure" role="alert">{{ failure }} <button class="secondary-button" @click="load()">重试</button></p>
    <p v-if="busy && !report && !notes.length" role="status">正在读取…</p>
    <template v-if="isJournal">
      <p v-if="!busy && !failure && !notes.length" class="blank">{{ search ? '没有找到匹配的手账' : '播放一首歌，点「记下此刻」写下第一篇手账。' }}</p>
      <article v-for="note in notes" :key="note.id" v-memo="[note]" class="sheet">
        <div class="line">
          <button class="song" :disabled="!note.track" @click="replay(note.track, note.positionMs)">
            <ArtworkImage kind="track" :src="note.track?.coverUrl" />
            <span class="meta"><b>{{ note.track?.title ?? note.trackTitle }}</b>
              <small>{{ note.track?.artist ?? '歌曲已不可用' }} · {{ formatTime(note.createdAt) }}</small>
            </span>
            <span v-if="note.track" class="moment"><Play :size="14" />{{ note.positionMs === null ? '播放' : timestamp(note.positionMs) }}</span>
          </button>
          <button class="icon-button" aria-label="编辑手账" @click="journal.edit(note)"><Pencil :size="16" /></button>
          <button class="icon-button" aria-label="删除手账" @click="deleteError = ''; removing = note"><Trash2 :size="16" /></button>
        </div>
        <p class="prose">{{ note.body }}</p>
      </article>
      <button v-if="cursor" class="secondary-button" :disabled="busy" @click="load(true)">查看更多</button>
      <Teleport to="body">
        <AppDialog v-if="removing" open class="journal-dialog" title="删除这篇手账？" :description="removing.trackTitle" :dismissible="!deleting" @close="removing = undefined">
          <template #background><span class="journal-surface" aria-hidden="true"></span></template>
          <p>{{ deleteError || '删除后无法恢复，歌曲会保留。' }}</p>
          <template #actions>
            <button class="secondary-button" :disabled="deleting" @click="removing = undefined">取消</button>
            <button class="primary-button" :disabled="deleting" @click="remove">删除</button>
          </template>
        </AppDialog>
      </Teleport>
    </template>
    <template v-else-if="report && summary">
      <div class="numbers sheet" :aria-label="`${periodLabels[period]}听歌统计`">
        <div><Clock3 /><small>听歌时长</small><strong>{{ durationLabel(summary.listenedMs) }}</strong></div>
        <div><Headphones /><small>播放次数</small><strong>{{ summary.plays.toLocaleString() }}</strong></div>
        <div><Library /><small>听过的歌曲</small><strong>{{ summary.trackCount.toLocaleString() }}</strong></div>
      </div>
      <MemoryRankings v-model:ranking="ranking" :summary="summary" @play="replay" @write="journal.write($event)"
        @open-artist="emit('openArtist', $event)" @open-album="emit('openAlbum', $event)" />
      <div class="history" :style="{ '--calendar-weeks': calendarWeeks }">
        <section class="sheet calendar-panel">
          <h2>{{ date.slice(0,4) }} 年 {{ periodLabels.month }} · 听歌日历</h2>
          <div class="calendar">
            <small v-for="d in '一二三四五六日'" :key="d">{{ d }}</small>
            <button v-for="d in month" :key="d.date" :aria-pressed="d.date === date" :disabled="d.date > today"
              :title="d.title" :aria-label="d.title" :style="d.style" @click="date = d.date">{{ d.day }}</button>
          </div>
          <p class="selected-day">{{ date }} · {{ selected?.plays ?? 0 }} 次 · {{ durationLabel(selected?.listenedMs ?? 0) }}</p>
        </section>
        <p v-if="busy && !timelines.length" role="status">正在读取当天记录…</p>
        <section v-for="group in timelines" :key="group.title" v-memo="[group.items]" class="sheet timeline"
          :class="{ daily: group.daily }" :aria-label="group.title">
          <h2>{{ group.title }}<small v-if="group.daily && group.items.length">{{ group.items.length }} 首 · 按播放次数</small></h2>
          <p v-if="!group.items.length" class="empty-day">{{ group.daily ? '这一天还没有可回放的记录' : '往年这一天没有播放记录' }}</p>
          <div v-else class="entries">
            <div v-for="entry in group.items" :key="entry.track.id" class="line">
              <button class="song" @click="replay(entry.track)">
                <ArtworkImage kind="track" :src="entry.track.coverUrl" />
                <span class="meta"><b>{{ entry.track.title }}</b>
                  <small>{{ entry.track.artist }} · 最近播放 {{ entry.at && formatTime(entry.at) }}</small>
                </span>
                <small class="moment">{{ entry.plays.toLocaleString() }} 次 · 共 {{ durationLabel(entry.listenedMs, true) }}</small>
              </button>
              <button class="icon-button" :aria-label="`为《${entry.track.title}》写手账`" title="写音乐手账"
                @click="journal.write(entry.track)"><NotebookPen :size="17" /></button>
            </div>
          </div>
        </section>
      </div>
    </template>
  </div>
</template>

<style scoped>
.memories { container: memories / inline-size; max-width: 1200px; margin: auto; padding-bottom: 36px; }
.tools, .line, .song, .moment, .periods { display: flex; align-items: center; gap: 10px; min-width: 0; }
.tools { flex-wrap: wrap; margin: 0 0 20px; }
.tools input, .periods { padding: 9px 12px; border: 1px solid var(--glass-edge); border-radius: 10px; color: var(--text); background: var(--glass-field); }
.tools input[type=search] { width: min(430px,75%); }
.dates input[type=date] { width: auto; min-width: 152px; font-variant-numeric: tabular-nums; }
.periods button, .calendar button, .song { border: 0; background: transparent; cursor: pointer; color: var(--text); }
.periods { margin-left: auto; gap: 2px; padding: 3px; }
.periods button { padding: 7px 12px; border-radius: 8px; color: var(--text-secondary); }
.periods button[aria-pressed=true] { background: var(--glass-selection); color: var(--text); box-shadow: 0 1px 3px var(--glass-shade); }
.sheet { background: var(--glass-group); border: 1px solid var(--glass-edge); border-radius: 16px; padding: 18px 20px; margin-bottom: 16px; min-width: 0; }
article.sheet { content-visibility: auto; contain-intrinsic-block-size: auto 130px; }
.timeline .line { content-visibility: auto; contain-intrinsic-block-size: auto 50px; }
.sheet h2 { margin: 0 0 16px; font-size: 16px; }
.numbers, .history, .calendar { display: grid; gap: 16px; }
.numbers { grid-template-columns: 1.25fr 1fr 1fr; padding-block: 20px; }
.numbers > div { display: grid; grid-template-columns: auto 1fr; column-gap: 14px; align-items: center; padding-inline: 3%; }
.numbers > div + div { border-left: 1px solid var(--glass-edge); padding-left: 12%; }
.numbers svg {
  grid-row: span 2; width: 42px; height: 42px; padding: 10px;
  background: var(--success-soft); color: var(--success); border-radius: var(--radius-md);
}
.numbers strong { margin-top: 3px; font-size: clamp(19px,2.15vw,28px); font-variant-numeric: tabular-nums; }
.history { grid-template-columns: minmax(315px,.76fr) minmax(0,1.24fr); margin-top: 16px; }
.history .sheet { margin-bottom: 0; }
.timeline:not(.daily) { grid-column: 1 / -1; }
.daily { display: flex; flex-direction: column; }
.empty-day { margin-block: auto; text-align: center; }
@container memories (width > 820px) {
  /* Let the calendar set the row height even on days with up to 100 tracks. */
  .daily { contain: size; }
  .daily .entries {
    display: flex; flex-direction: column; flex: 1; min-height: 0; overflow-y: auto;
    scrollbar-gutter: stable; margin: -4px -8px; padding: 4px 8px;
  }
  .daily .line { flex: 0 0 calc(100% / var(--calendar-weeks)); }
}
.timeline h2 { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; }
.timeline h2 small { font-weight: 400; }
.calendar { grid-template-columns: repeat(7, minmax(0, 1fr)); gap: 6px; text-align: center; }
.selected-day { margin: 14px 0 0; }
.calendar button { min-height: 36px; border-radius: 8px; background: color-mix(in srgb, var(--success) var(--intensity), var(--glass-control)); font-variant-numeric: tabular-nums; }
.calendar button[aria-pressed=true] { outline: 2px solid var(--text); outline-offset: 1px; }
.calendar button:hover, .song:enabled:hover { background: var(--surface-hover); }
.song { text-align: left; flex: 1; width: 100%; padding: 6px 4px; border-radius: 9px; }
.meta { min-width: 0; flex: 1; }
.meta > * { display: block; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.song .artwork-image { width: 38px; height: 38px; flex-shrink: 0; border-radius: 7px; }
.moment { gap: 4px; font-variant-numeric: tabular-nums; }
.memories b { font-weight: 550; }
.memories small, .memories p { color: var(--text-secondary); font-size: 13px; }
.memories .prose { white-space: pre-wrap; user-select: text; overflow-wrap: anywhere; color: var(--text); font-size: 15px; line-height: 1.75; margin: 12px 4px 4px; }
.blank { padding: 48px 0; text-align: center; }
@container memories (max-width: 900px) {
  .periods button { padding-inline: 8px; }
  .sheet { padding-inline: 14px; }
  .calendar { gap: 4px; }
  .numbers > div { column-gap: 8px; padding-inline: 0; }
  .numbers > div + div { padding-left: 6%; }
}
@container memories (max-width: 820px) {
  .history { grid-template-columns: 1fr; }
}
@container memories (max-width: 640px) {
  .numbers { gap: 6px; }
  .numbers > div { display: block; }
  .numbers strong { display: block; }
  .numbers svg { display: none; }
  .periods { margin-left: 0; }
  .timeline .song { display: grid; grid-template-columns: auto minmax(0,1fr); gap: 2px 10px; }
  .timeline .artwork-image { grid-row: span 2; }
  .timeline .moment { grid-column: 2; }
}
</style>
