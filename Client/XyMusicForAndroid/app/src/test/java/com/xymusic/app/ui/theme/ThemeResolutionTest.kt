package com.xymusic.app.ui.theme

import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThemeResolutionTest {
    @Test
    fun colorSchemeMatchesLightAndDarkThemes() {
        assertThat(resolveColorScheme(darkTheme = false)).isSameInstanceAs(LightColors)
        assertThat(resolveColorScheme(darkTheme = true)).isSameInstanceAs(DarkColors)
        assertThat(LightColors.background).isEqualTo(Color(0xFFF8F8F9))
        assertThat(DarkColors.background).isEqualTo(Color(0xFF0D0E10))
        assertThat(LightColors.primary).isEqualTo(Color(0xFF0069D9))
        assertThat(DarkColors.primary).isEqualTo(Color(0xFF64ACFF))
    }

    @Test
    fun xyColorsMatchLightAndDarkThemes() {
        assertThat(resolveXyColors(darkTheme = false)).isSameInstanceAs(LightXyColors)
        assertThat(resolveXyColors(darkTheme = true)).isSameInstanceAs(DarkXyColors)
        assertThat(LightXyColors.isLight).isTrue()
        assertThat(DarkXyColors.isLight).isFalse()
        for (glass in listOf(LightXyColors.glass, DarkXyColors.glass)) {
            assertThat(glass.panel.alpha).isGreaterThan(glass.group.alpha)
            assertThat(glass.group.alpha).isLessThan(1f)
            assertThat(glass.selection).isNotEqualTo(glass.field)
        }
    }
}
