package com.xymusic.app.ui.theme

import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThemeResolutionTest {
    @Test
    fun colorSchemeMatchesLightAndDarkThemes() {
        assertThat(resolveColorScheme(darkTheme = false)).isSameInstanceAs(LightColors)
        assertThat(resolveColorScheme(darkTheme = true)).isSameInstanceAs(DarkColors)
        assertThat(LightColors.background).isEqualTo(Color.White)
        assertThat(DarkColors.background).isEqualTo(Color.Black)
    }

    @Test
    fun xyColorsMatchLightAndDarkThemes() {
        assertThat(resolveXyColors(darkTheme = false)).isSameInstanceAs(LightXyColors)
        assertThat(resolveXyColors(darkTheme = true)).isSameInstanceAs(DarkXyColors)
        assertThat(LightXyColors.isLight).isTrue()
        assertThat(DarkXyColors.isLight).isFalse()
    }
}
