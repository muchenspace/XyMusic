package com.xymusic.app.feature.library.presentation

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.feature.library.domain.JournalEntry
import com.xymusic.app.feature.library.domain.ListeningDay
import com.xymusic.app.feature.library.domain.ListeningRank
import com.xymusic.app.feature.library.domain.ListeningReport
import com.xymusic.app.feature.library.domain.ListeningSummary
import com.xymusic.app.feature.library.domain.MemoryTrack
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.XyMusicTheme
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class, qualifiers = "w390dp-h820dp-port")
class MemoriesComposeTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun editingKeepsTheWindowStableAndDoesNotWriteOnDismiss() {
        val draft = JournalDraft("song", "夜行", 65_000)
        val results = mutableListOf<Boolean>()
        rule.setContent {
            XyMusicTheme {
                JournalEditorDialog(draft, null, { results.add(it) }) { _, _, _ -> error("Unexpected save") }
            }
        }
        val window = rule.onNode(isDialog())
        val height = window.fetchSemanticsNode().size.height
        rule.onNodeWithText("保存").assertIsNotEnabled()
        val field = rule.onNode(hasSetTextAction())
        val top = field.fetchSemanticsNode().boundsInRoot.top
        field.performTextInput("晚风")
        rule.onNodeWithText("仅自己可见 · 2 / 2000").assertIsDisplayed()
        field.performTextInput("风".repeat(2_000))
        rule.onNodeWithText("仅自己可见 · 2 / 2000").assertIsDisplayed()
        rule.onNodeWithText("保存").assertIsEnabled()
        assertThat(field.fetchSemanticsNode().boundsInRoot.top).isEqualTo(top)
        // Compose probes edge-to-edge dialogs with one extra pixel before switching to MATCH_PARENT.
        assertThat(window.fetchSemanticsNode().size.height).isWithin(1).of(height)
        rule.onNodeWithText("夜行").performTouchInput { click() }
        assertThat(results).isEmpty()
        window.performTouchInput { click(Offset(center.x, 8f)) }
        assertThat(results).containsExactly(false)
    }

    @Test
    @Config(qualifiers = "w820dp-h320dp-land")
    fun longEditorStillScrollsToActionsAndKeepsDraftIdentity() {
        val draft = JournalDraft("song", "夜行", 65_000, "往事", 2, "original")
        var body = ""
        rule.setContent {
            XyMusicTheme {
                JournalEditorDialog(draft, {}, {}) { entry, input, anchor ->
                    assertThat(entry.id).isEqualTo("original")
                    assertThat(anchor).isTrue()
                    body = input
                    null
                }
            }
        }
        val extra = "晚风\n".repeat(30)
        rule.onNode(hasSetTextAction()).performTextInput(extra)
        rule.onNodeWithText("保存").performScrollTo().assertIsDisplayed().performClick()
        rule.runOnIdle { assertThat(body).isEqualTo("往事$extra") }
    }

    @Test
    fun leapDayIsSelectableAndShowsRealDuration() {
        var date: LocalDate? = null
        val leap = LocalDate.of(2024, 2, 29)
        rule.setContent {
            XyMusicTheme {
                MonthGrid(leap, listOf(ListeningDay(leap.toString(), 2, 130_000))) { date = it }
            }
        }
        rule.onNodeWithText("29").assertIsSelected()
        rule.onNodeWithText("2024-02-29 · 2 次 · 2 分钟").assertIsDisplayed()
        rule.onNodeWithText("28").performClick()
        assertThat(date).isEqualTo(leap.minusDays(1))
    }

    @Test
    fun groupedSongShowsLatestPlayCountAndTotalAndCanBeReplayed() {
        val track = Track("song", "冬日", emptyList(), null, null, 240_000, null, 1, 0)
        val at = "2026-12-28T10:58:24Z"
        val song = MemoryTrack(track, 3, 520_000, at)
        val summary = ListeningSummary(3, 1, 520_000, emptyList(), emptyList(), emptyList())
        val report = ListeningReport(
            summary,
            summary,
            summary,
            emptyList(),
            listOf(song),
            listOf(song.copy(plays = 1, listenedMs = 1000, at = "2025-12-28T10:58:24Z")),
        )
        var played: Track? = null
        rule.setContent {
            XyMusicTheme {
                ListeningCalendar(
                    state = MemoriesState(date = LocalDate.of(2026, 12, 28), report = report),
                    onDate = {},
                    onPlay = { selected, _ -> played = selected },
                    onWrite = {},
                    onArtistClick = { error("Unexpected artist selection") },
                    onAlbumClick = { error("Unexpected album selection") },
                )
            }
        }
        val list = rule.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("1 次 · 共 1 秒"))
        rule.onNodeWithText("1 次 · 共 1 秒").assertIsDisplayed()
        list.performScrollToNode(hasText("3 次 · 共 8 分 40 秒"))
        rule.onNodeWithText("最近播放 ${localMemoryTime(at)}").assertIsDisplayed()
        rule.onNodeWithText("3 次 · 共 8 分 40 秒").assertIsDisplayed().performClick()
        assertThat(played).isEqualTo(track)
    }

    @Test
    fun rankingsOpenTheChosenIdentityAndKeepTheActivePeriodAndBoard() {
        val artists = listOf(
            ListeningRank("one", "同名", null, 7),
            ListeningRank("two", "同名", null, 5),
        )
        val album = ListeningRank("album", "冬日", null, 4)
        val month = ListeningSummary(12, 2, 12_000, emptyList(), artists, listOf(album))
        val year = month.copy(albums = listOf(album.copy(plays = 28)))
        val report = ListeningReport(year, year, month, emptyList(), emptyList(), emptyList())
        val visits = mutableListOf<String>()
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            XyMusicTheme {
                ListeningCalendar(
                    state = MemoriesState(date = LocalDate.of(2024, 2, 29), report = report),
                    onDate = { error("Unexpected date change") },
                    onPlay = { _, _ -> error("Rank opened playback") },
                    onWrite = { error("Rank opened journal") },
                    onArtistClick = { visits.add("artist:$it") },
                    onAlbumClick = { visits.add("album:$it") },
                )
            }
        }
        rule.onNodeWithText("常听歌曲").assertIsSelected()
        rule.onNodeWithText("常听歌手").performClick()
        rule.onNodeWithText("5 次").assertIsDisplayed().performClick()
        rule.onNodeWithText("7 次").performClick()
        rule.onNodeWithText("常听专辑").performClick()
        rule.onNodeWithText("4 次").assertIsDisplayed()
        rule.onNodeWithText("2024 年").performClick()
        rule.onNodeWithText("28 次").assertIsDisplayed()
        rule.onNodeWithText("冬日").performClick()
        restoration.emulateSavedInstanceStateRestore()
        rule.onNodeWithText("常听专辑").assertIsSelected()
        rule.onNodeWithText("28 次").assertIsDisplayed()
        assertThat(visits).containsExactly("artist:two", "artist:one", "album:album").inOrder()
    }

    @Test
    @Config(qualifiers = "w320dp-h568dp-port")
    fun compactScreenKeepsTheScrolledRankVisibleAfterReturning() {
        val albums = List(10) { index ->
            ListeningRank("album-$index", "专辑 $index · 一段很长的专辑名和副标题", null, 10L - index)
        }
        val summary = ListeningSummary(55, 10, 180_000, emptyList(), emptyList(), albums)
        val report = ListeningReport(summary, summary, summary, emptyList(), emptyList(), emptyList())
        var opened = ""
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            XyMusicTheme {
                ListeningCalendar(
                    state = MemoriesState(date = LocalDate.of(2024, 2, 29), report = report),
                    onDate = { error("Unexpected date change") },
                    onPlay = { _, _ -> error("Unexpected playback") },
                    onWrite = { error("Unexpected journal") },
                    onArtistClick = { error("Unexpected artist") },
                    onAlbumClick = { opened = it },
                )
            }
        }
        rule.onNodeWithText("常听专辑").performClick()
        val title = albums.last().name
        rule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(title))
        val row = rule.onNodeWithText(title)
        row.assertIsDisplayed().performClick()
        assertThat(opened).isEqualTo("album-9")
        val top = row.fetchSemanticsNode().boundsInRoot.top
        restoration.emulateSavedInstanceStateRestore()
        row.assertIsDisplayed()
        assertThat(row.fetchSemanticsNode().boundsInRoot.top).isEqualTo(top)
    }

    @Test
    fun noteActionsAreIndependentOfTimestampPlayback() {
        var plays = 0
        var edits = 0
        var deletes = 0
        val song = Track("track", "夜行", emptyList(), null, null, 120_000, null, 1, 0)
        val note = JournalEntry("id", song.id, song.title, "晚风", 65_000, 1, "2026-12-01T00:00:00Z", song)
        rule.setContent {
            XyMusicTheme { JournalCard(note, { plays++ }, { edits++ }, { deletes++ }) }
        }
        rule.onNodeWithText("夜行").performClick()
        rule.onNodeWithContentDescription("编辑手账").performClick()
        rule.onNodeWithContentDescription("删除").performClick()
        assertThat(listOf(plays, edits, deletes)).containsExactly(1, 1, 1)
    }
}
