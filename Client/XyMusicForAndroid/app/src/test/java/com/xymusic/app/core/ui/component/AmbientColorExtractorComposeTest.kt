package com.xymusic.app.core.ui.component

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkPaletteExtractor
import com.xymusic.app.domain.artwork.ArtworkPaletteUseCases
import com.xymusic.app.domain.artwork.ArtworkSwatch
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.feature.player.presentation.rememberArtworkPalette
import com.xymusic.app.testing.ComposeTestApplication
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class)
class AmbientColorExtractorComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cachedPaletteFollowsArtworkIdentityChanges() {
        val firstKey = "artwork:first:v1"
        val secondKey = "artwork:second:v1"
        val firstPalette = ArtworkPalette(ArtworkSwatch(Rgb(0x112233), 1.0))
        val secondPalette = ArtworkPalette(ArtworkSwatch(Rgb(0x665544), 1.0))
        val palettes = ArtworkPaletteUseCases(
            ArtworkPaletteExtractor { _, key -> if (key == firstKey) firstPalette else secondPalette },
            Dispatchers.Main.immediate,
        )
        lateinit var selectArtwork: (String) -> Unit
        val observedPalette = AtomicReference<ArtworkPalette?>()
        composeRule.setContent {
            var artworkKey by remember { mutableStateOf(firstKey) }
            selectArtwork = { artworkKey = it }
            observedPalette.set(
                rememberArtworkPalette(
                    palettes = palettes,
                    artworkUrl = "https://media.example.test/$artworkKey.jpg",
                    cacheKey = artworkKey,
                ),
            )
            Text(artworkKey)
        }
        composeRule.waitForIdle()
        assertThat(observedPalette.get()).isEqualTo(firstPalette)

        composeRule.runOnIdle { selectArtwork(secondKey) }
        composeRule.onNodeWithText(secondKey).assertExists()
        composeRule.waitForIdle()

        assertThat(observedPalette.get()).isEqualTo(secondPalette)
    }
}
