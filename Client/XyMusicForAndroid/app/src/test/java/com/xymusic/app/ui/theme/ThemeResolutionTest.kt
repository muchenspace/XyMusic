package com.xymusic.app.ui.theme

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ThemeResolutionTest {
    @Test
    fun colorSchemeMatchesLightAndDarkThemes() {
        assertThat(resolveColorScheme(darkTheme = false)).isSameInstanceAs(LightColors)
        assertThat(resolveColorScheme(darkTheme = true)).isSameInstanceAs(DarkColors)
    }

    @Test
    fun xyColorsMatchLightAndDarkThemes() {
        assertThat(resolveXyColors(darkTheme = false)).isSameInstanceAs(LightXyColors)
        assertThat(resolveXyColors(darkTheme = true)).isSameInstanceAs(DarkXyColors)
    }
}
