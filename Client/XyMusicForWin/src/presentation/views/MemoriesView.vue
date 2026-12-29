<script setup lang="ts">
import { computed, ref } from "vue";
import { ChevronLeft, ChevronRight, NotebookPen, Pencil, Play, RefreshCw, Trash2 } from "@lucide/vue";
import { useMemories } from "../composables/useMemories";
import { useJournalStore } from "../stores/journalStore";
import { usePlayerStore } from "../stores/playerStore";
import { calendarMonth, durationLabel, localDate, timestamp } from "../utils/memories";
import AppDialog from "../components/ui/AppDialog.vue";
import ArtworkImage from "../components/ui/ArtworkImage.vue";
import PageHeader from "../components/ui/PageHeader.vue";

const props = defineProps<{ view: "journal" | "memories" }>();
const journal = useJournalStore();
const player = usePlayerStore();
const {
  isJournal, notes, report, date, today, monthKey, loadedDate, search, cursor, busy, failure, removing, deleting,
  deleteError, load, searchNotes, remove, replay,
} = useMemories(props.view);
const localTime = new Intl.DateTimeFormat(undefined, {
  year: "numeric", month: "numeric", day: "numeric", hour: "numeric", minute: "2-digit", second: "2-digit",
});
function formatTime(value: string) {
  const millis = Date.parse(value);
  return Number.isFinite(millis) ? localTime.format(millis) : "";
}
const timelines = computed(() => loadedDate.value === date.value && report.value ? [
  { title: "往年这一天", items: report.value.onThisDay },
  { title: `${date.value} 的播放记录`, items: report.value.timeline },
] : []);
const period = ref<"month" | "year" | "allTime">("month");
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
      <div class="periods">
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
      <div class="numbers sheet">
        <div><small>听歌时长</small><strong>{{ durationLabel(summary.listenedMs) }}</strong></div>
        <div><small>播放次数</small><strong>{{ summary.plays.toLocaleString() }}</strong></div>
        <div><small>听过的歌曲</small><strong>{{ summary.trackCount.toLocaleString() }}</strong></div>
      </div>
      <div class="split">
        <section class="sheet">
          <h2>{{ date.slice(0,4) }} 年 {{ periodLabels.month }} · 听歌日历</h2>
          <div class="calendar">
            <small v-for="d in '一二三四五六日'" :key="d">{{ d }}</small>
            <button v-for="d in month" :key="d.date" :aria-pressed="d.date === date" :disabled="d.date > today"
              :title="d.title" :style="d.style"
              @click="date = d.date">{{ d.day }}</button>
          </div>
          <p>{{ date }} · {{ selected?.plays ?? 0 }} 次 · {{ durationLabel(selected?.listenedMs ?? 0) }}</p>
        </section>
        <section class="sheet">
          <h2>{{ periodLabels[period] }} · 常听歌曲</h2>
          <p v-if="!summary.tracks.length">这段时间还没有播放记录</p>
          <div v-for="(entry, i) in summary.tracks" :key="entry.track.id" class="line">
            <button class="song" @click="replay(entry.track)">
              <small>{{ i + 1 }}</small><ArtworkImage kind="track" :src="entry.track.coverUrl" />
              <span class="meta"><b>{{ entry.track.title }}</b><small>{{ entry.track.artist }}</small></span>
              <small>{{ entry.plays }} 次</small>
            </button>
            <button class="icon-button" aria-label="为这首歌写手账" title="写音乐手账" @click="journal.write(entry.track)"><NotebookPen :size="17" /></button>
          </div>
        </section>
      </div>
      <div class="split">
        <section v-for="group in [{ label: '歌手', items: summary.artists }, { label: '专辑', items: summary.albums }]" :key="group.label" class="sheet">
          <h2>{{ periodLabels[period] }} · 常听{{ group.label }}</h2>
          <p v-if="!group.items.length">暂无数据</p>
          <div v-for="(item, i) in group.items" :key="i" class="line rank"><small>{{ i + 1 }}</small><b>{{ item.name }}</b><small>{{ item.plays }} 次</small></div>
        </section>
      </div>
      <section v-for="group in timelines" :key="group.title" v-memo="[group.items]" class="sheet timeline">
        <h2>{{ group.title }}</h2>
        <p v-if="!group.items.length">这一天还没有可回放的记录</p>
        <div v-for="entry in group.items" :key="entry.track.id" class="line">
          <button class="song" @click="replay(entry.track)">
            <ArtworkImage kind="track" :src="entry.track.coverUrl" />
            <span class="meta"><b>{{ entry.track.title }}</b><small>{{ entry.track.artist }} · 最近播放 {{ entry.at && formatTime(entry.at) }}</small></span>
            <small class="moment">{{ entry.plays.toLocaleString() }} 次 · 共 {{ durationLabel(entry.listenedMs, true) }}</small>
          </button>
          <button class="icon-button" aria-label="为这首歌写手账" @click="journal.write(entry.track)"><NotebookPen :size="17" /></button>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.memories { max-width: 1150px; margin: auto; padding-bottom: 36px; }
.tools, .line, .song, .moment, .periods { display: flex; align-items: center; gap: 10px; min-width: 0; }
.tools { flex-wrap: wrap; margin: 0 0 20px; }
.tools input, .periods { padding: 9px 12px; border: 1px solid var(--glass-edge); border-radius: 10px; color: var(--text); background: var(--glass-field); }
.tools input[type=search] { width: min(430px,75%); }
.dates input[type=date] { width: auto; min-width: 152px; font-variant-numeric: tabular-nums; }
.periods button, .calendar button, .song { border: 0; background: transparent; cursor: pointer; color: var(--text); }
.periods { margin-left: auto; gap: 2px; padding: 3px; }
.periods button { padding: 7px 12px; border-radius: 8px; color: var(--text-secondary); }
.periods button[aria-pressed=true] { background: var(--surface-solid); color: var(--text); box-shadow: 0 1px 3px var(--glass-shade); }
.sheet { background: var(--glass-group); border: 1px solid var(--glass-edge); border-radius: 16px; padding: 18px 20px; margin-bottom: 16px; min-width: 0; }
article.sheet { content-visibility: auto; contain-intrinsic-block-size: auto 130px; }
.timeline .line { content-visibility: auto; contain-intrinsic-block-size: auto 50px; }
.sheet h2 { margin: 0 0 16px; font-size: 16px; }
.numbers, .split, .calendar { display: grid; gap: 16px; }
.numbers { grid-template-columns: 1.35fr 1fr 1fr; padding-block: 24px; }
.numbers strong { display: block; margin-top: 7px; font-size: clamp(19px,2.15vw,30px); font-variant-numeric: tabular-nums; }
.split { grid-template-columns: repeat(2,minmax(0,1fr)); align-items: start; }
.calendar { grid-template-columns: repeat(7,1fr); gap: 6px; text-align: center; }
.calendar button { min-height: 36px; border-radius: 8px; background: color-mix(in srgb, var(--success) var(--intensity), var(--glass-control)); font-variant-numeric: tabular-nums; }
.calendar button[aria-pressed=true] { outline: 2px solid var(--text); outline-offset: 1px; }
.calendar button:hover, .song:enabled:hover { background: var(--surface-hover); }
.song { text-align: left; flex: 1; width: 100%; padding: 6px 4px; border-radius: 9px; }
.meta, .rank b { min-width: 0; flex: 1; }
.meta > *, .rank b { display: block; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.song .artwork-image { width: 38px; height: 38px; flex-shrink: 0; border-radius: 7px; }
.moment { gap: 4px; font-variant-numeric: tabular-nums; }
.rank { padding-block: 7px; }
.memories b { font-weight: 550; }
.memories small, .memories p { color: var(--text-secondary); font-size: 13px; }
.memories .prose { white-space: pre-wrap; user-select: text; overflow-wrap: anywhere; color: var(--text); font-size: 15px; line-height: 1.75; margin: 12px 4px 4px; }
.blank { padding: 48px 0; text-align: center; }
@media(max-width: 1040px) { .periods button { padding-inline: 8px; } .sheet { padding-inline: 14px; } .calendar { gap: 4px; } }
@media(max-width: 900px) { .split { grid-template-columns: 1fr; gap: 0; } .periods { margin-left: 0; } }
</style>
