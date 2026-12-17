package com.xymusic.app.domain.settings

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class AppSettingsTest {
    @Test
    fun cacheLimitWithinBoundsIsAccepted() {
        assertThat(AppSettings(cacheLimitMiB = 128).cacheLimitMiB).isEqualTo(128)
        assertThat(AppSettings(cacheLimitMiB = 4_096).cacheLimitMiB).isEqualTo(4_096)
    }

    @Test
    fun cacheLimitOutOfBoundsIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { AppSettings(cacheLimitMiB = 127) }
        assertThrows(IllegalArgumentException::class.java) { AppSettings(cacheLimitMiB = 4_097) }
    }

    @Test
    fun themePreferenceOnlySupportsLightAndDarkAndTogglesBetweenThem() {
        assertThat(ThemePreference.entries).containsExactly(ThemePreference.LIGHT, ThemePreference.DARK).inOrder()
        assertThat(AppSettings().theme).isEqualTo(ThemePreference.LIGHT)
        assertThat(ThemePreference.LIGHT.toggled()).isEqualTo(ThemePreference.DARK)
        assertThat(ThemePreference.DARK.toggled()).isEqualTo(ThemePreference.LIGHT)
    }

    @Test
    fun lyricsSecondarySettingsDefaultToTranslationAndShortcutEnabled() {
        val defaults = AppSettings()

        assertThat(defaults.secondaryLyricsMode).isEqualTo(SecondaryLyricsMode.TRANSLATION)
        assertThat(defaults.showPlayerLyricsTranslationButton).isTrue()
    }

    @Test
    fun lyricsFontScaleDefaultsTo110AndAcceptsEveryFivePercentStep() {
        assertThat(AppSettings().lyricsFontScalePercent).isEqualTo(110)
        for (percent in 80..140 step 5) {
            assertThat(AppSettings(lyricsFontScalePercent = percent).lyricsFontScalePercent).isEqualTo(percent)
        }
    }

    @Test
    fun lyricsFontScaleRejectsValuesOutsideTheRangeOrBetweenSteps() {
        for (percent in listOf(75, 79, 81, 112, 139, 141, 145)) {
            assertThrows(IllegalArgumentException::class.java) { AppSettings(lyricsFontScalePercent = percent) }
        }
    }

    @Test
    fun secondaryLyricsModeResolvesActiveTrackWithFallback() {
        assertThat(SecondaryLyricsMode.OFF.resolveActiveTrack(hasTranslation = true, hasRomanization = true))
            .isEqualTo(ActiveSecondaryLyricsTrack.NONE)

        // Translation-first falls back to romanization on Cantonese tracks without translation.
        assertThat(SecondaryLyricsMode.TRANSLATION.resolveActiveTrack(hasTranslation = true, hasRomanization = true))
            .isEqualTo(ActiveSecondaryLyricsTrack.TRANSLATION)
        assertThat(SecondaryLyricsMode.TRANSLATION.resolveActiveTrack(hasTranslation = false, hasRomanization = true))
            .isEqualTo(ActiveSecondaryLyricsTrack.ROMANIZATION)
        assertThat(SecondaryLyricsMode.TRANSLATION.resolveActiveTrack(hasTranslation = false, hasRomanization = false))
            .isEqualTo(ActiveSecondaryLyricsTrack.NONE)

        // Romanization-first falls back to translation on tracks with only translation.
        assertThat(SecondaryLyricsMode.ROMANIZATION.resolveActiveTrack(hasTranslation = true, hasRomanization = true))
            .isEqualTo(ActiveSecondaryLyricsTrack.ROMANIZATION)
        assertThat(SecondaryLyricsMode.ROMANIZATION.resolveActiveTrack(hasTranslation = true, hasRomanization = false))
            .isEqualTo(ActiveSecondaryLyricsTrack.TRANSLATION)
        assertThat(SecondaryLyricsMode.ROMANIZATION.resolveActiveTrack(hasTranslation = false, hasRomanization = false))
            .isEqualTo(ActiveSecondaryLyricsTrack.NONE)
    }

    @Test
    fun secondaryLyricsModeCyclesByAvailableTracks() {
        // Both tracks: TRANSLATION -> ROMANIZATION -> OFF -> TRANSLATION
        assertThat(SecondaryLyricsMode.TRANSLATION.cycled(hasTranslation = true, hasRomanization = true))
            .isEqualTo(SecondaryLyricsMode.ROMANIZATION)
        assertThat(SecondaryLyricsMode.ROMANIZATION.cycled(hasTranslation = true, hasRomanization = true))
            .isEqualTo(SecondaryLyricsMode.OFF)
        assertThat(SecondaryLyricsMode.OFF.cycled(hasTranslation = true, hasRomanization = true))
            .isEqualTo(SecondaryLyricsMode.TRANSLATION)

        // Romanization-only (Cantonese): active fallback toggles directly to OFF, then back to ROMANIZATION
        assertThat(SecondaryLyricsMode.TRANSLATION.cycled(hasTranslation = false, hasRomanization = true))
            .isEqualTo(SecondaryLyricsMode.OFF)
        assertThat(SecondaryLyricsMode.ROMANIZATION.cycled(hasTranslation = false, hasRomanization = true))
            .isEqualTo(SecondaryLyricsMode.OFF)
        assertThat(SecondaryLyricsMode.OFF.cycled(hasTranslation = false, hasRomanization = true))
            .isEqualTo(SecondaryLyricsMode.ROMANIZATION)

        // Translation-only (English): active fallback toggles directly to OFF, then back to TRANSLATION
        assertThat(SecondaryLyricsMode.TRANSLATION.cycled(hasTranslation = true, hasRomanization = false))
            .isEqualTo(SecondaryLyricsMode.OFF)
        assertThat(SecondaryLyricsMode.ROMANIZATION.cycled(hasTranslation = true, hasRomanization = false))
            .isEqualTo(SecondaryLyricsMode.OFF)
        assertThat(SecondaryLyricsMode.OFF.cycled(hasTranslation = true, hasRomanization = false))
            .isEqualTo(SecondaryLyricsMode.TRANSLATION)
    }
}
