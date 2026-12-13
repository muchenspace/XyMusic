package com.xymusic.app.domain.settings

data class AppSettings(
    val theme: ThemePreference = ThemePreference.LIGHT,
    val mobileDataPolicy: MobileDataPolicy = MobileDataPolicy.ALLOW_STREAMING,
    val cacheLimitMiB: Int = 512,
    val showLyricsTranslation: Boolean = true,
    val showPlayerLyricsTranslationButton: Boolean = true,
    val dnsSettings: DnsSettings = DnsSettings(),
) {
    init {
        require(cacheLimitMiB in 128..4_096) { "cacheLimitMiB must be between 128 and 4096" }
    }
}

enum class ThemePreference {
    LIGHT,
    DARK,
    ;

    fun toggled(): ThemePreference = if (this == DARK) LIGHT else DARK
}

enum class MobileDataPolicy { ALLOW_STREAMING, WIFI_ONLY }
