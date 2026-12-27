package com.xymusic.app.domain.settings

data class AppSettings(
    val theme: ThemePreference = ThemePreference.LIGHT,
    val mainBackdropEnabled: Boolean = false,
    val playerBarBackdropEnabled: Boolean = false,
    val playerBackdropMode: PlayerBackdropMode = DEFAULT_PLAYER_BACKDROP_MODE,
    val mobileDataPolicy: MobileDataPolicy = MobileDataPolicy.ALLOW_STREAMING,
    val cacheLimitMiB: Int = 512,
    val secondaryLyricsMode: SecondaryLyricsMode = SecondaryLyricsMode.TRANSLATION,
    val lyricsFontScalePercent: Int = DEFAULT_LYRICS_FONT_SCALE_PERCENT,
    val showPlayerLyricsTranslationButton: Boolean = true,
    val dnsSettings: DnsSettings = DnsSettings(),
    val playbackHandoffMode: PlaybackHandoffMode = PlaybackHandoffMode.CAPSULE,
) {
    init {
        require(cacheLimitMiB in 128..4_096) { "cacheLimitMiB must be between 128 and 4096" }
        require(lyricsFontScalePercent == normalizeLyricsFontScalePercent(lyricsFontScalePercent)) {
            "lyricsFontScalePercent must be between 80 and 140 in increments of 5"
        }
    }

    companion object {
        val DEFAULT_PLAYER_BACKDROP_MODE = PlayerBackdropMode.DYNAMIC
        const val DEFAULT_LYRICS_FONT_SCALE_PERCENT = 110
        const val MIN_LYRICS_FONT_SCALE_PERCENT = 80
        const val MAX_LYRICS_FONT_SCALE_PERCENT = 140
        const val LYRICS_FONT_SCALE_STEP = 5

        fun normalizeLyricsFontScalePercent(value: Int): Int {
            val bounded = value.coerceIn(MIN_LYRICS_FONT_SCALE_PERCENT, MAX_LYRICS_FONT_SCALE_PERCENT)
            val offset = bounded - MIN_LYRICS_FONT_SCALE_PERCENT
            val steps = (offset + LYRICS_FONT_SCALE_STEP / 2) / LYRICS_FONT_SCALE_STEP
            return MIN_LYRICS_FONT_SCALE_PERCENT + steps * LYRICS_FONT_SCALE_STEP
        }
    }
}

enum class PlaybackHandoffMode { CAPSULE, SILENT }

enum class PlayerBackdropMode { THEME, STATIC, DYNAMIC }

enum class SecondaryLyricsMode {
    TRANSLATION,
    ROMANIZATION,
    OFF,
    ;

    fun resolveActiveTrack(hasTranslation: Boolean, hasRomanization: Boolean): ActiveSecondaryLyricsTrack =
        when (this) {
            OFF -> ActiveSecondaryLyricsTrack.NONE
            TRANSLATION -> when {
                hasTranslation -> ActiveSecondaryLyricsTrack.TRANSLATION
                hasRomanization -> ActiveSecondaryLyricsTrack.ROMANIZATION
                else -> ActiveSecondaryLyricsTrack.NONE
            }
            ROMANIZATION -> when {
                hasRomanization -> ActiveSecondaryLyricsTrack.ROMANIZATION
                hasTranslation -> ActiveSecondaryLyricsTrack.TRANSLATION
                else -> ActiveSecondaryLyricsTrack.NONE
            }
        }

    fun cycled(hasTranslation: Boolean, hasRomanization: Boolean): SecondaryLyricsMode {
        val active = resolveActiveTrack(hasTranslation, hasRomanization)
        return when {
            hasTranslation && hasRomanization -> when (active) {
                ActiveSecondaryLyricsTrack.TRANSLATION -> ROMANIZATION
                ActiveSecondaryLyricsTrack.ROMANIZATION -> OFF
                ActiveSecondaryLyricsTrack.NONE -> TRANSLATION
            }
            hasTranslation -> if (active == ActiveSecondaryLyricsTrack.TRANSLATION) OFF else TRANSLATION
            hasRomanization -> if (active == ActiveSecondaryLyricsTrack.ROMANIZATION) OFF else ROMANIZATION
            else -> when (this) {
                TRANSLATION -> ROMANIZATION
                ROMANIZATION -> OFF
                OFF -> TRANSLATION
            }
        }
    }
}

enum class ActiveSecondaryLyricsTrack {
    NONE,
    TRANSLATION,
    ROMANIZATION,
}

enum class ThemePreference {
    LIGHT,
    DARK,
    ;

    fun toggled(): ThemePreference = if (this == DARK) LIGHT else DARK
}

enum class MobileDataPolicy { ALLOW_STREAMING, WIFI_ONLY }
