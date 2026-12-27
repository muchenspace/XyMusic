package com.xymusic.app.feature.settings.data

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.MobileDataPolicy
import com.xymusic.app.domain.settings.PlaybackHandoffMode
import com.xymusic.app.domain.settings.PlayerBackdropMode
import com.xymusic.app.domain.settings.SecondaryLyricsMode
import com.xymusic.app.domain.settings.ThemePreference
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DataStoreAppSettingsRepositoryTest {
    @After
    fun clearPersistedSettings() = runTest {
        repository().reset()
    }

    @Test
    fun emptyStoreUsesLightThemeWithoutMainBackdrop() = runTest {
        val repository = repository().also { it.reset() }

        val settings = repository.settings.first()

        assertThat(settings.theme).isEqualTo(ThemePreference.LIGHT)
        assertThat(settings.mainBackdropEnabled).isFalse()
        assertThat(settings.playerBarBackdropEnabled).isFalse()
        assertThat(settings.playerBackdropMode).isEqualTo(PlayerBackdropMode.DYNAMIC)
        assertThat(settings.lyricsFontScalePercent).isEqualTo(110)
    }

    @Test
    fun playerModesPersistIndependentlyOfTheHomeBackdropAndResetToDynamic() = runTest {
        val store = repository().also { it.reset() }
        store.mutate { it.copy(mainBackdropEnabled = true) }
        PlayerBackdropMode.entries.forEach { mode ->
            store.mutate { it.copy(playerBackdropMode = mode) }
            val restored = repository().settings.first()
            assertThat(restored.playerBackdropMode).isEqualTo(mode)
            assertThat(restored.mainBackdropEnabled).isTrue()
        }
        store.rawDataStore().edit { it[stringPreferencesKey("player_backdrop_mode")] = "unknown" }
        assertThat(store.settings.first().playerBackdropMode).isEqualTo(PlayerBackdropMode.DYNAMIC)
        store.mutate { it.copy(playerBackdropMode = PlayerBackdropMode.THEME) }
        store.reset()
        assertThat(store.settings.first()).isEqualTo(AppSettings())
    }

    @Test
    fun barOptInPersistsIndependentlyOfMainAndPlayerModes() = runTest {
        val store = repository().also { it.reset() }
        store.mutate { it.copy(playerBarBackdropEnabled = true) }
        for (mode in PlayerBackdropMode.entries) {
            store.mutate { it.copy(playerBackdropMode = mode) }
            val restored = repository().settings.first()
            assertThat(restored.playerBarBackdropEnabled).isTrue()
            assertThat(restored.mainBackdropEnabled).isFalse()
            assertThat(restored.playerBackdropMode).isEqualTo(mode)
        }
        store.mutate { it.copy(playerBarBackdropEnabled = false, mainBackdropEnabled = true) }
        assertThat(repository().settings.first()).isEqualTo(AppSettings(mainBackdropEnabled = true))
    }

    @Test
    fun handoffModeIsLocalAndResetsToCapsule() = runTest {
        val repository = repository().also { it.reset() }
        assertThat(repository.settings.first().playbackHandoffMode).isEqualTo(PlaybackHandoffMode.CAPSULE)
        repository.mutate { it.copy(playbackHandoffMode = PlaybackHandoffMode.SILENT) }
        repository.mutate { it.copy(theme = ThemePreference.DARK) }
        assertThat(repository.settings.first().playbackHandoffMode).isEqualTo(PlaybackHandoffMode.SILENT)
        repository.reset()
        assertThat(repository.settings.first().playbackHandoffMode).isEqualTo(PlaybackHandoffMode.CAPSULE)
    }

    @Test
    fun persistedEnumNamesRemainReadable() = runTest {
        val repository = repository().also { it.reset() }
        ThemePreference.entries.forEach { theme ->
            repository.rawDataStore().edit { values ->
                values[stringPreferencesKey("theme")] = theme.name
            }
            assertThat(repository.settings.first().theme).isEqualTo(theme)
        }
        MobileDataPolicy.entries.forEach { policy ->
            repository.rawDataStore().edit { values ->
                values[stringPreferencesKey("mobile_data_policy")] = policy.name
            }
            assertThat(repository.settings.first().mobileDataPolicy).isEqualTo(policy)
        }
        SecondaryLyricsMode.entries.forEach { mode ->
            repository.rawDataStore().edit { values ->
                values[stringPreferencesKey("secondary_lyrics_mode")] = mode.name
            }
            assertThat(repository.settings.first().secondaryLyricsMode).isEqualTo(mode)
        }
    }

    @Test
    fun everySettingSurvivesRepositoryRecreation() = runTest {
        val repository = repository().also { it.reset() }
        val expected =
            AppSettings(
                theme = ThemePreference.DARK,
                mainBackdropEnabled = true,
                playerBarBackdropEnabled = true,
                mobileDataPolicy = MobileDataPolicy.WIFI_ONLY,
                cacheLimitMiB = 4_096,
                secondaryLyricsMode = SecondaryLyricsMode.ROMANIZATION,
                lyricsFontScalePercent = 135,
                showPlayerLyricsTranslationButton = false,
            )

        repository.update(expected)

        assertThat(repository().settings.first()).isEqualTo(expected)
    }

    @Test
    fun resetRestoresEveryDefaultSetting() = runTest {
        val repository = repository().also { it.reset() }
        repository.update(
            AppSettings(
                theme = ThemePreference.DARK,
                mainBackdropEnabled = true,
                playerBarBackdropEnabled = true,
                mobileDataPolicy = MobileDataPolicy.WIFI_ONLY,
                cacheLimitMiB = 2_048,
                secondaryLyricsMode = SecondaryLyricsMode.OFF,
                lyricsFontScalePercent = 80,
                showPlayerLyricsTranslationButton = false,
            ),
        )

        repository.reset()

        assertThat(repository.settings.first()).isEqualTo(AppSettings())
    }

    @Test
    fun storedLyricsFontScaleIsClampedAndRoundedToTheNearestStep() = runTest {
        val repository = repository().also { it.reset() }
        val key = intPreferencesKey("lyrics_font_scale_percent")
        for ((raw, expected) in listOf(Int.MIN_VALUE to 80, 112 to 110, 113 to 115, Int.MAX_VALUE to 140)) {
            repository.rawDataStore().edit { it[key] = raw }
            assertThat(repository.settings.first().lyricsFontScalePercent).isEqualTo(expected)
        }
    }

    @Test
    fun removedAndUnknownEnumsFallBackAndCacheLimitIsClamped() = runTest {
        val repository = repository().also { it.reset() }
        listOf("SYSTEM", "PEACH_PINK", "OCEAN_BLUE", "TWILIGHT_PURPLE", "UNKNOWN_THEME").forEach { legacyTheme ->
            repository.rawDataStore().edit { values ->
                values[stringPreferencesKey("theme")] = legacyTheme
            }
            assertThat(repository.settings.first().theme).isEqualTo(ThemePreference.LIGHT)
        }
        repository.rawDataStore().edit { values ->
            values[stringPreferencesKey("mobile_data_policy")] = "CELLULAR_ONLY"
            values[stringPreferencesKey("secondary_lyrics_mode")] = "UNKNOWN_MODE"
            values[intPreferencesKey("cache_limit_mib")] = Int.MIN_VALUE
        }

        assertThat(repository.settings.first())
            .isEqualTo(AppSettings(cacheLimitMiB = 128))

        repository.rawDataStore().edit { values ->
            values[intPreferencesKey("cache_limit_mib")] = Int.MAX_VALUE
        }

        assertThat(repository.settings.first().cacheLimitMiB).isEqualTo(4_096)
    }

    @Test
    fun concurrentFieldMutationsPreserveBothUpdates() = runTest {
        val repository = repository().also { it.reset() }

        listOf(
            async { repository.mutate { it.copy(theme = ThemePreference.DARK) } },
            async { repository.mutate { it.copy(mobileDataPolicy = MobileDataPolicy.WIFI_ONLY) } },
        ).awaitAll()

        val settings = repository.settings.first()
        assertThat(settings.theme).isEqualTo(ThemePreference.DARK)
        assertThat(settings.mobileDataPolicy).isEqualTo(MobileDataPolicy.WIFI_ONLY)
    }

    private fun repository(): DataStoreAppSettingsRepository = DataStoreAppSettingsRepository(
        ApplicationProvider.getApplicationContext<Application>(),
    )

    @Suppress("UNCHECKED_CAST")
    private fun DataStoreAppSettingsRepository.rawDataStore(): DataStore<Preferences> = javaClass
        .getDeclaredField("dataStore")
        .apply { isAccessible = true }
        .get(this) as DataStore<Preferences>
}
