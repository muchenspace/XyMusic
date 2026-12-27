package com.xymusic.app.feature.settings.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.domain.settings.DnsSettings
import com.xymusic.app.domain.settings.MobileDataPolicy
import com.xymusic.app.domain.settings.PlaybackHandoffMode
import com.xymusic.app.domain.settings.SecondaryLyricsMode
import com.xymusic.app.domain.settings.ThemePreference
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

private val Context.xyMusicSettingsDataStore by preferencesDataStore(name = "xy_music_settings")

@Singleton
class DataStoreAppSettingsRepository
@Inject
constructor(@ApplicationContext context: Context) :
    AppSettingsRepository {
    private val dataStore = context.xyMusicSettingsDataStore

    override val settings: Flow<AppSettings> =
        dataStore.data
            .catch { failure ->
                if (failure is IOException) {
                    emit(
                        androidx.datastore.preferences.core
                            .emptyPreferences(),
                    )
                } else {
                    throw failure
                }
            }.map(::toSettings)

    override suspend fun update(settings: AppSettings) {
        mutate { settings }
    }

    override suspend fun mutate(transform: (AppSettings) -> AppSettings) {
        dataStore.edit { values ->
            val settings = transform(toSettings(values))
            values[Keys.THEME] = settings.theme.name
            values[Keys.MAIN_BACKDROP_ENABLED] = settings.mainBackdropEnabled
            values[Keys.PLAYER_BAR_BACKDROP_ENABLED] = settings.playerBarBackdropEnabled
            values[Keys.PLAYER_BACKDROP_MODE] = settings.playerBackdropMode.name
            values[Keys.MOBILE_DATA_POLICY] = settings.mobileDataPolicy.name
            values[Keys.PLAYBACK_HANDOFF_MODE] = settings.playbackHandoffMode.name
            values[Keys.CACHE_LIMIT_MIB] = settings.cacheLimitMiB
            values[Keys.SECONDARY_LYRICS_MODE] = settings.secondaryLyricsMode.name
            values[Keys.LYRICS_FONT_SCALE_PERCENT] = settings.lyricsFontScalePercent
            values[Keys.SHOW_PLAYER_LYRICS_TRANSLATION_BUTTON] = settings.showPlayerLyricsTranslationButton
            values[Keys.CUSTOM_DNS_ENABLED] = settings.dnsSettings.customDnsEnabled
            values[Keys.DNS_SERVER] = settings.dnsSettings.dnsServer
            values[Keys.DOH_ENABLED] = settings.dnsSettings.dohEnabled
            values[Keys.DOH_URL] = settings.dnsSettings.dohUrl
            values[Keys.DISABLE_DNS_CACHE] = settings.dnsSettings.disableDnsCache
        }
    }

    override suspend fun reset() {
        dataStore.updateData { emptyPreferences() }
    }

    private fun toSettings(values: Preferences): AppSettings = AppSettings(
        theme = values[Keys.THEME].enumOrDefault(ThemePreference.LIGHT),
        mainBackdropEnabled = values[Keys.MAIN_BACKDROP_ENABLED] ?: false,
        playerBarBackdropEnabled = values[Keys.PLAYER_BAR_BACKDROP_ENABLED] ?: false,
        playerBackdropMode = values[Keys.PLAYER_BACKDROP_MODE].enumOrDefault(AppSettings.DEFAULT_PLAYER_BACKDROP_MODE),
        playbackHandoffMode = values[Keys.PLAYBACK_HANDOFF_MODE].enumOrDefault(PlaybackHandoffMode.CAPSULE),
        mobileDataPolicy =
        values[Keys.MOBILE_DATA_POLICY].enumOrDefault(
            MobileDataPolicy.ALLOW_STREAMING,
        ),
        cacheLimitMiB =
        (values[Keys.CACHE_LIMIT_MIB] ?: DEFAULT_CACHE_LIMIT_MIB).coerceIn(
            MIN_CACHE_LIMIT_MIB,
            MAX_CACHE_LIMIT_MIB,
        ),
        secondaryLyricsMode =
        values[Keys.SECONDARY_LYRICS_MODE].enumOrDefault(SecondaryLyricsMode.TRANSLATION),
        lyricsFontScalePercent = AppSettings.normalizeLyricsFontScalePercent(
            values[Keys.LYRICS_FONT_SCALE_PERCENT] ?: AppSettings.DEFAULT_LYRICS_FONT_SCALE_PERCENT,
        ),
        showPlayerLyricsTranslationButton = values[Keys.SHOW_PLAYER_LYRICS_TRANSLATION_BUTTON] ?: true,
        dnsSettings = DnsSettings(
            customDnsEnabled = values[Keys.CUSTOM_DNS_ENABLED] ?: true,
            dnsServer = values[Keys.DNS_SERVER] ?: DnsSettings.DEFAULT_DNS_SERVER,
            dohEnabled = values[Keys.DOH_ENABLED] ?: true,
            dohUrl = values[Keys.DOH_URL] ?: DnsSettings.DEFAULT_DOH_URL,
            disableDnsCache = values[Keys.DISABLE_DNS_CACHE] ?: false,
        ),
    )

    private inline fun <reified T : Enum<T>> String?.enumOrDefault(default: T): T =
        this?.let { value -> enumValues<T>().firstOrNull { it.name == value } } ?: default

    private object Keys {
        val THEME = stringPreferencesKey("theme")
        val MAIN_BACKDROP_ENABLED = booleanPreferencesKey("main_backdrop_enabled")
        val PLAYER_BAR_BACKDROP_ENABLED = booleanPreferencesKey("player_bar_backdrop_enabled")
        val PLAYER_BACKDROP_MODE = stringPreferencesKey("player_backdrop_mode")
        val MOBILE_DATA_POLICY = stringPreferencesKey("mobile_data_policy")
        val PLAYBACK_HANDOFF_MODE = stringPreferencesKey("playback_handoff_mode")
        val CACHE_LIMIT_MIB = intPreferencesKey("cache_limit_mib")
        val SECONDARY_LYRICS_MODE = stringPreferencesKey("secondary_lyrics_mode")
        val LYRICS_FONT_SCALE_PERCENT = intPreferencesKey("lyrics_font_scale_percent")
        val SHOW_PLAYER_LYRICS_TRANSLATION_BUTTON = booleanPreferencesKey("show_player_lyrics_translation_button")
        val CUSTOM_DNS_ENABLED = booleanPreferencesKey("custom_dns_enabled")
        val DNS_SERVER = stringPreferencesKey("dns_server")
        val DOH_ENABLED = booleanPreferencesKey("doh_enabled")
        val DOH_URL = stringPreferencesKey("doh_url")
        val DISABLE_DNS_CACHE = booleanPreferencesKey("disable_dns_cache")
    }

    private companion object {
        const val DEFAULT_CACHE_LIMIT_MIB = 512
        const val MIN_CACHE_LIMIT_MIB = 128
        const val MAX_CACHE_LIMIT_MIB = 4_096
    }
}
