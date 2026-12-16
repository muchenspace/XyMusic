package com.xymusic.app.domain.settings

data class AppSettings(
    val theme: ThemePreference = ThemePreference.LIGHT,
    val mainBackdropEnabled: Boolean = false,
    val mobileDataPolicy: MobileDataPolicy = MobileDataPolicy.ALLOW_STREAMING,
    val cacheLimitMiB: Int = 512,
    val secondaryLyricsMode: SecondaryLyricsMode = SecondaryLyricsMode.TRANSLATION,
    val showPlayerLyricsTranslationButton: Boolean = true,
    val dnsSettings: DnsSettings = DnsSettings(),
    val playbackHandoffMode: PlaybackHandoffMode = PlaybackHandoffMode.CAPSULE,
) {
    init {
        require(cacheLimitMiB in 128..4_096) { "cacheLimitMiB must be between 128 and 4096" }
    }
}

enum class PlaybackHandoffMode { CAPSULE, SILENT }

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
