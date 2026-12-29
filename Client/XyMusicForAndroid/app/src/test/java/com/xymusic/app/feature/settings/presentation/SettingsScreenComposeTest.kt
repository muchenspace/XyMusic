package com.xymusic.app.feature.settings.presentation

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.R
import com.xymusic.app.domain.server.ServerEndpoint
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.domain.settings.AppSettingsUseCases
import com.xymusic.app.domain.settings.MobileDataPolicy
import com.xymusic.app.domain.settings.PlaybackHandoffMode
import com.xymusic.app.domain.settings.PlayerBackdropMode
import com.xymusic.app.domain.settings.SecondaryLyricsMode
import com.xymusic.app.feature.auth.domain.AuthRepository
import com.xymusic.app.feature.auth.domain.AuthResult
import com.xymusic.app.feature.auth.domain.AuthUseCases
import com.xymusic.app.feature.auth.domain.model.LoginCommand
import com.xymusic.app.feature.auth.domain.model.RegisterCommand
import com.xymusic.app.feature.settings.domain.AvatarImageNormalizer
import com.xymusic.app.feature.settings.domain.AvatarImageSource
import com.xymusic.app.feature.settings.domain.ProfileRepository
import com.xymusic.app.feature.settings.domain.ProfileUseCases
import com.xymusic.app.feature.settings.domain.SettingsResult
import com.xymusic.app.feature.settings.domain.model.AvatarUploadCommand
import com.xymusic.app.feature.settings.domain.model.UpdateProfileCommand
import com.xymusic.app.feature.settings.domain.model.UserProfile
import com.xymusic.app.feature.settings.domain.model.UserRole
import com.xymusic.app.feature.settings.domain.model.UserStatus
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.XyMusicTheme
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class)
class SettingsScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun rootAndDetailBackActionsAreExposed() {
        var backCount = 0
        composeRule.setSettingsContent(onBack = { backCount += 1 })

        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.Root).assertIsDisplayed()
        SettingsPage.entries.forEach { page ->
            composeRule.onNodeWithText(context.getString(page.titleRes)).assertIsDisplayed()
        }
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_back)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_back)).performClick()

        assertThat(backCount).isEqualTo(1)
        composeRule.onNodeWithTag(SettingsTestTags.Root).assertIsDisplayed()
    }

    @Test
    fun narrowPageSelectionReplacesRootImmediately() {
        composeRule.setSettingsContent()

        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsTestTags.Root).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_wifi_only)).assertIsDisplayed()
    }

    @Test
    fun wifiOnlyRowPersistsTheSelectedPolicy() {
        val settingsRepository = InMemoryAppSettingsRepository()
        composeRule.setSettingsContent(settingsRepository = settingsRepository)

        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        composeRule
            .onNodeWithText(context.getString(R.string.settings_wifi_only))
            .performClick()
        composeRule.waitForIdle()

        assertThat(settingsRepository.current.mobileDataPolicy).isEqualTo(MobileDataPolicy.WIFI_ONLY)
    }

    @Test
    fun handoffChoiceShowsCurrentModeAndSavesBothOptions() {
        val settings = InMemoryAppSettingsRepository()
        composeRule.setSettingsContent(settingsRepository = settings)
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        val title = context.getString(R.string.settings_playback_handoff)
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(title))
        val capsule = context.getString(R.string.settings_handoff_capsule)
        val silent = context.getString(R.string.settings_handoff_silent)
        val capsuleOption = hasText(capsule) and hasText(context.getString(R.string.settings_handoff_capsule_summary))
        val silentOption = hasText(silent) and hasText(context.getString(R.string.settings_handoff_silent_summary))
        val condition = context.getString(R.string.settings_handoff_condition)

        composeRule.onNodeWithText(capsule).assertIsDisplayed()
        composeRule.onNodeWithText(title).performClick()
        composeRule.onNodeWithText(condition).assertIsDisplayed()
        composeRule.onNode(capsuleOption).assertIsSelected()
        composeRule.onNode(silentOption).assertIsNotSelected()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_close)).performClick()
        composeRule.onNodeWithText(condition).assertDoesNotExist()
        assertThat(settings.current.playbackHandoffMode).isEqualTo(PlaybackHandoffMode.CAPSULE)

        composeRule.onNodeWithText(title).performClick()
        composeRule.onNode(silentOption).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText(condition).assertDoesNotExist()
        assertThat(settings.current.playbackHandoffMode).isEqualTo(PlaybackHandoffMode.SILENT)
        composeRule.onNodeWithText(silent).assertIsDisplayed()

        composeRule.onNodeWithText(title).performClick()
        composeRule.onNode(silentOption).assertIsSelected()
        composeRule.onNode(capsuleOption).assertIsNotSelected().performClick()
        composeRule.onNodeWithText(condition).assertDoesNotExist()
        assertThat(settings.current.playbackHandoffMode).isEqualTo(PlaybackHandoffMode.CAPSULE)
        composeRule.onNodeWithText(capsule).assertIsDisplayed()
    }

    @Test
    fun mainBackdropSwitchIsOffByDefaultAndPersistsBothChoices() {
        val repository = InMemoryAppSettingsRepository()
        composeRule.setSettingsContent(settingsRepository = repository)
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        val toggle = composeRule.onNodeWithText(context.getString(R.string.settings_main_backdrop))
        toggle.assertIsDisplayed().assertIsOff()
        assertThat(repository.current.mainBackdropEnabled).isFalse()
        toggle.performTouchInput { click(Offset(width * 0.9f, center.y)) }
        toggle.assertIsOn()
        assertThat(repository.mutations).isEqualTo(1)
        assertThat(repository.current).isEqualTo(AppSettings(mainBackdropEnabled = true))
        toggle.performTouchInput { click(Offset(width * 0.2f, center.y)) }
        toggle.assertIsOff()
        assertThat(repository.mutations).isEqualTo(2)
        assertThat(repository.current).isEqualTo(AppSettings())
    }

    @Test
    fun playerBarSwitchChangesOnlyTheCollapsedBar() {
        val repository = InMemoryAppSettingsRepository()
        composeRule.setSettingsContent(settingsRepository = repository)
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        val toggle = composeRule.onNodeWithText(context.getString(R.string.settings_player_bar_backdrop))
        toggle.performScrollTo().assertIsOff().performClick()
        toggle.assertIsOn()
        assertThat(repository.current).isEqualTo(AppSettings(playerBarBackdropEnabled = true))
        toggle.performClick().assertIsOff()
        assertThat(repository.current).isEqualTo(AppSettings())
        assertThat(repository.mutations).isEqualTo(2)
    }

    @Test
    fun playerBackdropChoosesAllModesWithoutChangingTheMainSwitch() {
        val repository = InMemoryAppSettingsRepository()
        composeRule.setSettingsContent(settingsRepository = repository)
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        val title = context.getString(R.string.settings_player_backdrop)
        val options = listOf(
            PlayerBackdropMode.THEME to R.string.settings_player_backdrop_theme_summary,
            PlayerBackdropMode.STATIC to R.string.settings_player_backdrop_static_summary,
            PlayerBackdropMode.DYNAMIC to R.string.settings_player_backdrop_dynamic_summary,
        )
        for ((index, option) in options.withIndex()) {
            val (mode, summary) = option
            composeRule.onNodeWithText(title).performScrollTo().assertIsDisplayed().performTouchInput { click() }
            composeRule.onNode(isDialog()).assertIsDisplayed()
            val current = options.single { it.first == repository.current.playerBackdropMode }
            composeRule.onNodeWithText(context.getString(current.second)).assertIsSelected()
            composeRule.onNodeWithText(context.getString(summary))
                .performScrollTo().assertIsDisplayed().performTouchInput { click() }
            composeRule.onNode(isDialog()).assertDoesNotExist()
            composeRule.onNodeWithText(context.getString(mode.labelRes())).assertIsDisplayed()
            assertThat(repository.mutations).isEqualTo(index + 1)
            assertThat(repository.current).isEqualTo(AppSettings(playerBackdropMode = mode))
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h580dp-port")
    fun firstTapMarksTheSelectionAndKeepsThePanelStableUntilTheWriteCompletes() {
        val write = CompletableDeferred<Unit>()
        val repository = InMemoryAppSettingsRepository().apply { beforeWrite = { write.await() } }
        composeRule.setSettingsContent(settingsRepository = repository)
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_player_backdrop))
            .performScrollTo().performTouchInput { click() }
        val target = composeRule.onNodeWithText(context.getString(R.string.settings_player_backdrop_static_summary))
        val initialBounds = target.performScrollTo().assertIsNotSelected().fetchSemanticsNode().boundsInRoot
        target.performTouchInput { click() }
        target.assertIsSelected().assertIsNotEnabled()
        assertThat(target.fetchSemanticsNode().boundsInRoot).isEqualTo(initialBounds)
        assertThat(repository.mutations).isEqualTo(1)
        target.performTouchInput { click() }
        assertThat(repository.mutations).isEqualTo(1)
        write.complete(Unit)
        composeRule.waitForIdle()
        composeRule.onNode(isDialog()).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_player_backdrop_static)).assertIsDisplayed()
        assertThat(repository.current.playerBackdropMode).isEqualTo(PlayerBackdropMode.STATIC)
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land")
    fun failedBackdropChoiceStaysOpenForRetryAndCanBeDismissedInLandscape() {
        val repository = InMemoryAppSettingsRepository().apply { beforeWrite = { throw IOException() } }
        composeRule.setSettingsContent(settingsRepository = repository)
        composeRule.onNodeWithTag(SettingsTestTags.page(SettingsPage.Playback)).performClick()
        val title = context.getString(R.string.settings_player_backdrop)
        composeRule.onNodeWithTag(SettingsTestTags.LandscapeRight).performScrollToNode(hasText(title))
        val entry = composeRule.onNodeWithText(title)
        val target = composeRule.onNodeWithText(context.getString(R.string.settings_player_backdrop_static_summary))
        val selected = composeRule.onNodeWithText(context.getString(R.string.settings_player_backdrop_dynamic_summary))
        val failure = composeRule.onNodeWithText(context.getString(R.string.settings_save_failed))
        entry.performScrollTo().performTouchInput { click() }
        target.performScrollTo().performTouchInput { click() }
        failure.performScrollTo().assertIsDisplayed()
        selected.assertIsSelected()
        target.assertIsEnabled().assertIsNotSelected()
        composeRule.onNodeWithContentDescription(context.getString(R.string.common_close))
            .performScrollTo().performTouchInput { click() }
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertThat(repository.current.playerBackdropMode).isEqualTo(PlayerBackdropMode.DYNAMIC)
        entry.performTouchInput { click() }
        failure.assertDoesNotExist()
        target.performScrollTo().performTouchInput { click() }
        failure.performScrollTo().assertIsDisplayed()
        repository.beforeWrite = {}
        target.performScrollTo().performTouchInput { click() }
        composeRule.onNode(isDialog()).assertDoesNotExist()
        assertThat(repository.current.playerBackdropMode).isEqualTo(PlayerBackdropMode.STATIC)
        assertThat(repository.mutations).isEqualTo(3)
    }

    @Test
    fun lyricsFontSizeSliderShowsItsRangeAndPersistsIndependentlyOfCacheLimit() {
        val repository = InMemoryAppSettingsRepository()
        composeRule.setSettingsContent(settingsRepository = repository)
        val playback = context.getString(R.string.settings_playback)
        val title = context.getString(R.string.settings_lyrics_font_size)

        fun openPlaybackAndCheckLyricsFontSize(expectedPercent: Int) {
            composeRule.onNodeWithText(playback).performClick()
            composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(title))
            composeRule.onNodeWithText(title).assertIsDisplayed()
            val expectedValue = context.getString(R.string.settings_lyrics_font_size_value, expectedPercent)
            composeRule.onNodeWithText(expectedValue).assertIsDisplayed()
        }

        openPlaybackAndCheckLyricsFontSize(110)
        val slider = composeRule.onNodeWithContentDescription(title)
        val range = slider.performScrollTo().fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertThat(range).isEqualTo(ProgressBarRangeInfo(110f, 80f..140f, 11))

        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(125f) }
        composeRule.waitForIdle()
        assertThat(repository.current).isEqualTo(AppSettings(lyricsFontScalePercent = 125))

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_back)).performClick()
        openPlaybackAndCheckLyricsFontSize(125)
    }

    @Test
    fun secondaryLyricsModeDialogAndShortcutTogglePersistIndependently() {
        val settingsRepository = InMemoryAppSettingsRepository()
        composeRule.setSettingsContent(settingsRepository = settingsRepository)

        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).performClick()
        val lyricsTitle = context.getString(R.string.settings_lyrics_translation)
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(lyricsTitle))
        composeRule
            .onNodeWithText(lyricsTitle)
            .assertIsDisplayed()
            .performClick()
        val translation = context.getString(R.string.settings_lyrics_secondary_mode_translation_summary)
        val romanization = context.getString(R.string.settings_lyrics_secondary_mode_romanization_summary)
        val close = context.getString(R.string.common_close)
        composeRule.onNodeWithText(translation).assertIsSelected()
        composeRule.onNodeWithText(romanization).assertIsNotSelected()
        composeRule.onNodeWithContentDescription(close).performClick()
        composeRule.onNodeWithText(translation).assertDoesNotExist()
        assertThat(settingsRepository.current.secondaryLyricsMode).isEqualTo(SecondaryLyricsMode.TRANSLATION)

        composeRule.onNodeWithText(context.getString(R.string.settings_lyrics_translation)).performClick()
        composeRule.onNodeWithText(romanization).performScrollTo().assertIsDisplayed().performClick()
        composeRule.onNodeWithText(romanization).assertDoesNotExist()
        composeRule.onNodeWithText(context.getString(R.string.settings_lyrics_translation)).performClick()
        composeRule.onNodeWithText(romanization).assertIsSelected()
        composeRule.onNodeWithContentDescription(close).performClick()
        composeRule.waitForIdle()

        assertThat(settingsRepository.current.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.ROMANIZATION)
        assertThat(settingsRepository.current.showPlayerLyricsTranslationButton).isTrue()

        val shortcut = context.getString(R.string.settings_player_lyrics_translation_button)
        composeRule.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(shortcut))
        composeRule.onNodeWithText(shortcut).assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertThat(settingsRepository.current.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.ROMANIZATION)
        assertThat(settingsRepository.current.showPlayerLyricsTranslationButton).isFalse()
    }

    @Test
    fun profileAndServerDetailsKeepTheirExistingActions() {
        composeRule.setSettingsContent()

        composeRule.waitForIdle()
        composeRule.onNodeWithText(context.getString(R.string.settings_profile)).performClick()
        composeRule.onNodeWithText("Lin Chen").assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.settings_edit_profile))
            .performClick()
        composeRule.onNodeWithTag(SettingsDialogTestTags.DisplayName).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.common_cancel)).performClick()

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_back)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_server)).performClick()
        composeRule.onNodeWithText("https://localhost:3000").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land")
    fun compactLandscapeSettingsShowsIndependentGroupedColumns() {
        composeRule.setSettingsContent()

        composeRule.waitForIdle()
        val leftBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.LandscapeLeft)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val rightBounds =
            composeRule
                .onNodeWithTag(SettingsTestTags.LandscapeRight)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertThat(leftBounds.right).isLessThan(rightBounds.left)
        composeRule.onNodeWithText("Lin Chen").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_playback)).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.page(SettingsPage.Playback)).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.LandscapeRight).performScrollToIndex(2)
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land")
    fun compactLandscapeProfileDialogKeepsBothFieldsAndConfirmVisible() {
        composeRule.setContent {
            XyMusicTheme(darkTheme = false) {
                EditProfileDialog(
                    profile = profile(),
                    onDismiss = {},
                    onSave = { _, _ -> },
                )
            }
        }

        val displayNameBounds =
            composeRule
                .onNodeWithTag(SettingsDialogTestTags.DisplayName)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val bioBounds =
            composeRule
                .onNodeWithTag(SettingsDialogTestTags.Bio)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertThat(displayNameBounds.right).isLessThan(bioBounds.left)
        composeRule.onNodeWithTag(SettingsDialogTestTags.Confirm).assertIsDisplayed()
    }

    private fun ComposeContentTestRule.setSettingsContent(
        settingsRepository: InMemoryAppSettingsRepository = InMemoryAppSettingsRepository(),
        onBack: () -> Unit = {},
    ) {
        val viewModel =
            SettingsViewModel(
                profileUseCases = ProfileUseCases(FakeProfileRepository(profile())),
                appSettingsUseCases = AppSettingsUseCases(settingsRepository),
                authUseCases = AuthUseCases(SuccessAuthRepository()),
                ioDispatcher = Dispatchers.Unconfined,
                avatarImageNormalizer =
                object : AvatarImageNormalizer {
                    override fun normalize(source: AvatarImageSource): AvatarUploadCommand = AvatarUploadCommand(
                        fileName = "avatar.jpg",
                        contentType = "image/jpeg",
                        content = byteArrayOf(1),
                    )
                },
            )
        setContent {
            XyMusicTheme(darkTheme = false) {
                SettingsScreen(
                    serverEndpoint = checkNotNull(ServerEndpoint.parse("localhost", "3000")),
                    onServerEndpointChanged = {},
                    onBack = onBack,
                    viewModel = viewModel,
                )
            }
        }
    }

    private fun profile() = UserProfile(
        id = "user-1",
        username = "linchen",
        displayName = "Lin Chen",
        bio = "Listening across devices",
        avatar = null,
        role = UserRole.USER,
        status = UserStatus.ACTIVE,
        version = 1,
        createdAtEpochMillis = 1_000,
        updatedAtEpochMillis = 1_000,
    )
}

private class FakeProfileRepository(initialProfile: UserProfile) : ProfileRepository {
    private val profileFlow = MutableStateFlow<UserProfile?>(initialProfile)
    override val profile: Flow<UserProfile?> = profileFlow

    override suspend fun refresh(): SettingsResult<UserProfile> =
        SettingsResult.Success(checkNotNull(profileFlow.value))

    override suspend fun update(command: UpdateProfileCommand): SettingsResult<UserProfile> =
        SettingsResult.Success(checkNotNull(profileFlow.value))

    override suspend fun uploadAvatar(command: AvatarUploadCommand): SettingsResult<UserProfile> =
        SettingsResult.Success(checkNotNull(profileFlow.value))

    override suspend fun logoutAllSessions(): SettingsResult<Unit> = SettingsResult.Success(Unit)
}

private class InMemoryAppSettingsRepository(initialSettings: AppSettings = AppSettings()) : AppSettingsRepository {
    private val settingsFlow = MutableStateFlow(initialSettings)
    override val settings: Flow<AppSettings> = settingsFlow
    var beforeWrite: suspend () -> Unit = {}
    var mutations = 0
        private set
    val current: AppSettings
        get() = settingsFlow.value

    override suspend fun update(settings: AppSettings) {
        settingsFlow.value = settings
    }

    override suspend fun mutate(transform: (AppSettings) -> AppSettings) {
        mutations++
        beforeWrite()
        settingsFlow.value = transform(settingsFlow.value)
    }

    override suspend fun reset() {
        settingsFlow.value = AppSettings()
    }
}

private class SuccessAuthRepository : AuthRepository {
    override suspend fun register(command: RegisterCommand) = error("Not used")

    override suspend fun login(command: LoginCommand) = error("Not used")

    override suspend fun logout(): AuthResult<Unit> = AuthResult.Success(Unit)
}
