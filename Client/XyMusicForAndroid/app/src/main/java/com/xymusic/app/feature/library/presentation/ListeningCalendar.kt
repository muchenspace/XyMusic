package com.xymusic.app.feature.library.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.feature.library.domain.ListeningDay
import com.xymusic.app.feature.library.domain.ListeningSummary
import com.xymusic.app.feature.library.domain.MemoryTrack
import java.time.LocalDate

private enum class MemoryPeriod { Month, Year, AllTime }

@Composable
internal fun ListeningCalendar(
    state: MemoriesState,
    onDate: (LocalDate) -> Unit,
    onPlay: (Track, Long?) -> Unit,
    onWrite: (JournalDraft) -> Unit,
    onArtistClick: (String) -> Unit,
    onAlbumClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var period by rememberSaveable { mutableStateOf(MemoryPeriod.Month) }
    var ranking by rememberSaveable { mutableStateOf(MemoryRanking.Tracks) }
    val date = state.date
    val report = state.report
    val summary = when (period) {
        MemoryPeriod.Month -> report?.month
        MemoryPeriod.Year -> report?.year
        MemoryPeriod.AllTime -> report?.allTime
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "totals", contentType = "totals") {
            MonthNavigation(date, onDate)
            PeriodPicker(date, period) { period = it }
            if (summary != null) ListeningTotals(summary)
            Text(
                stringResource(R.string.memory_explain),
                Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (report != null && summary != null) {
            memoryRankings(summary, ranking, { ranking = it }, onArtistClick, onAlbumClick) { place, entry ->
                MemoryRow(entry, onPlay, onWrite, place)
            }
            item(key = "calendar", contentType = "calendar") {
                SectionTitle(stringResource(R.string.memory_calendar_title))
                MonthGrid(date, report.days, onDate)
            }
            val showEmpty = !state.loading && state.error == null
            memoryHistory(report.timeline, date, showEmpty, onPlay, onWrite)
            memoryHistory(report.onThisDay, null, showEmpty, onPlay, onWrite)
        }
    }
}

@Composable
private fun PeriodPicker(date: LocalDate, period: MemoryPeriod, onPeriod: (MemoryPeriod) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        MemoryPeriod.entries.forEach { choice ->
            val label = when (choice) {
                MemoryPeriod.Month -> stringResource(R.string.memory_month, date.monthValue)
                MemoryPeriod.Year -> stringResource(R.string.memory_year, date.year)
                MemoryPeriod.AllTime -> stringResource(R.string.memory_all)
            }
            FilterChip(
                selected = period == choice,
                onClick = { onPeriod(choice) },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            )
        }
    }
}

private fun LazyListScope.memoryHistory(
    songs: List<MemoryTrack>,
    selectedDate: LocalDate?,
    showEmpty: Boolean,
    onPlay: (Track, Long?) -> Unit,
    onWrite: (JournalDraft) -> Unit,
) {
    val key = if (selectedDate == null) "past" else "timeline"
    item(key = "$key-title", contentType = "section-title") {
        if (selectedDate == null) {
            SectionTitle(stringResource(R.string.memory_past))
        } else {
            SectionTitle(
                stringResource(R.string.memory_timeline, selectedDate.toString()),
                if (songs.isNotEmpty()) stringResource(R.string.memory_sorted) else null,
            )
        }
    }
    if (songs.isEmpty() && showEmpty) {
        item(key = "$key-empty", contentType = "empty") {
            Text(stringResource(if (selectedDate == null) R.string.memory_no_past else R.string.memory_no_day))
        }
    }
    items(
        songs,
        key = { "$key:${it.track.id}" },
        contentType = { "track" },
    ) { MemoryRow(it, onPlay, onWrite) }
}

@Composable
private fun SectionTitle(title: String, detail: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (detail != null) {
            Text(
                detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MonthNavigation(date: LocalDate, onDate: (LocalDate) -> Unit) {
    val today = LocalDate.now()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onDate(date.minusMonths(1)) }, enabled = date.year > 1970 || date.monthValue > 1) {
            Icon(Icons.AutoMirrored.Default.KeyboardArrowLeft, stringResource(R.string.memory_prev_month))
        }
        Text(
            stringResource(R.string.memory_calendar, date.year, date.monthValue),
            Modifier.weight(1f),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium,
        )
        IconButton(
            onClick = { onDate(minOf(date.plusMonths(1), today)) },
            enabled = date.withDayOfMonth(1) < today.withDayOfMonth(1),
        ) { Icon(Icons.AutoMirrored.Default.KeyboardArrowRight, stringResource(R.string.memory_next_month)) }
        TextButton(onClick = { onDate(today) }) { Text(stringResource(R.string.memory_today)) }
    }
}

@Composable
internal fun MonthGrid(date: LocalDate, days: List<ListeningDay>, onDate: (LocalDate) -> Unit) {
    val byDate = remember(days) { days.associateBy { it.date } }
    val dates = remember(date.year, date.month) { List(date.lengthOfMonth()) { date.withDayOfMonth(it + 1) } }
    val today = LocalDate.now()
    val offset = dates.first().dayOfWeek.value - 1
    val selectedDay = byDate[date.toString()]
    Column(Modifier.fillMaxWidth().glassSurface(GlassKind.Group).padding(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            stringResource(R.string.memory_weekdays).forEach {
                Text(it.toString(), Modifier.weight(1f), textAlign = TextAlign.Center)
            }
        }
        repeat((dates.size + offset + 6) / 7) { row ->
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { column ->
                    val day = dates.getOrNull(row * 7 + column - offset)
                    if (day != null) {
                        val info = byDate[day.toString()]
                        CalendarCell(day, info, day == date, day <= today, onDate, Modifier.weight(1f))
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
        Text(
            dayLabel(date, selectedDay),
            Modifier.padding(8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CalendarCell(
    date: LocalDate,
    day: ListeningDay?,
    active: Boolean,
    enabled: Boolean,
    onDate: (LocalDate) -> Unit,
    modifier: Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val opacity = if (day == null) 0.035f else 0.13f + (day.listenedMs / 10_800_000f).coerceIn(0f, 0.36f)
    val label = dayLabel(date, day)
    Box(
        modifier
            .height(44.dp)
            .clickable(enabled = enabled) { onDate(date) }
            .semantics {
                selected = active
                contentDescription = label
            }
            .padding(3.dp)
            .clip(shape)
            .background(scheme.primary.copy(alpha = opacity))
            .then(if (active) Modifier.border(1.5.dp, scheme.primary, shape) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(date.dayOfMonth.toString(), color = scheme.onSurface.copy(alpha = if (enabled) 1f else 0.35f))
    }
}

@Composable
private fun dayLabel(date: LocalDate, day: ListeningDay?) =
    stringResource(R.string.memory_day_summary, date.toString(), day?.plays ?: 0L, durationLabel(day?.listenedMs ?: 0L))

@Composable
private fun durationLabel(ms: Long, includeSeconds: Boolean = false): String = when {
    ms in 1L..999L -> stringResource(R.string.memory_subsecond)
    ms < 60_000 -> stringResource(R.string.memory_seconds, ms / 1_000)
    includeSeconds && ms / 1_000 % 60 != 0L -> {
        val seconds = ms / 1_000 % 60
        val minutes = ms / 60_000 % 60
        if (ms < 3_600_000) {
            stringResource(R.string.memory_minutes_seconds, minutes, seconds)
        } else {
            stringResource(R.string.memory_hours_seconds, ms / 3_600_000, minutes, seconds)
        }
    }
    ms < 3_600_000 -> stringResource(R.string.memory_minutes, ms / 60_000)
    else -> stringResource(R.string.memory_hours, ms / 3_600_000, ms / 60_000 % 60)
}

@Composable
private fun ListeningTotals(summary: ListeningSummary) {
    Row(
        Modifier.fillMaxWidth().glassSurface(GlassKind.Group).padding(14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val metrics = listOf(
            R.string.memory_duration to durationLabel(summary.listenedMs),
            R.string.memory_plays to summary.plays.toString(),
            R.string.memory_count to summary.trackCount.toString(),
        )
        metrics.forEach { (label, value) ->
            Column {
                Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                Text(value, style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
private fun MemoryRow(
    row: MemoryTrack,
    onPlay: (Track, Long?) -> Unit,
    onWrite: (JournalDraft) -> Unit,
    place: Int? = null,
) {
    val track = row.track
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clickable { onPlay(track, null) }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (place != null) RankNumber(place)
            MediaArtwork(track.artwork?.url, track.artwork?.cacheKey, null, Modifier.size(44.dp))
            Column(Modifier.weight(1f)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val at = row.at
                if (at == null) {
                    val artists = remember(track.artists) { track.artists.joinToString(" / ") { it.name } }
                    Text(
                        artists,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        stringResource(R.string.memory_latest, remember(at) { localMemoryTime(at) }),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        stringResource(
                            R.string.memory_song_total,
                            row.plays,
                            durationLabel(row.listenedMs, includeSeconds = true),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            if (place != null) {
                Text(
                    stringResource(R.string.memory_times, row.plays),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        IconButton(onClick = { onWrite(JournalDraft(track.id, track.title, null)) }) {
            Icon(Icons.AutoMirrored.Outlined.NoteAdd, stringResource(R.string.journal_write))
        }
    }
}
