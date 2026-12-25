package com.lofiq.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.preferencesDataStoreFile
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.SeekbarStyle
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LofiQPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val dataStoreScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val dataStore: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = dataStoreScope,
        produceFile = { context.preferencesDataStoreFile("lofiq_user_preferences") }
    )

    internal suspend fun closeStoreForTest() {
        dataStoreScope.coroutineContext[Job]?.cancelAndJoin()
    }

    private object PreferencesKeys {
        val AUDIO_QUALITY = stringPreferencesKey("audio_quality")
        val WIFI_AUDIO_QUALITY = stringPreferencesKey("wifi_audio_quality")
        val MOBILE_AUDIO_QUALITY = stringPreferencesKey("mobile_audio_quality")
        val REPEAT_MODE = stringPreferencesKey("repeat_mode")
        val SHUFFLE_ENABLED = booleanPreferencesKey("shuffle_enabled")
        val LAST_PLAYED_SONG_ID = stringPreferencesKey("last_played_song_id")
        val LAST_PLAYED_POSITION_MS = longPreferencesKey("last_played_position_ms")
        val EQUALIZER_ENABLED = booleanPreferencesKey("equalizer_enabled")
        val STREAM_OVER_CELLULAR = booleanPreferencesKey("stream_over_cellular")
        val DYNAMIC_BACKGROUND_ENABLED = booleanPreferencesKey("dynamic_background_enabled")
        val LIQUID_GLASS_ENABLED = booleanPreferencesKey("liquid_glass_enabled")
        val FULL_SCREEN_ARTWORK_ENABLED = booleanPreferencesKey("full_screen_artwork_enabled")
        val CROSSFADE_DURATION_SEC = intPreferencesKey("crossfade_duration_sec")
        val PREFETCH_ENABLED = booleanPreferencesKey("prefetch_enabled")
        val YOUTUBE_BANNER_PERMANENTLY_DISMISSED = booleanPreferencesKey("youtube_banner_permanently_dismissed")
        val APP_ICON_THEME = stringPreferencesKey("app_icon_theme")
        val CUSTOM_BRAND_COLOR = stringPreferencesKey("custom_brand_color")
        val SEEKBAR_STYLE = stringPreferencesKey("seekbar_style")
        val PERFORMANCE_MODE_ENABLED = booleanPreferencesKey("performance_mode_enabled")
        val WAS_EXPLICITLY_STOPPED = booleanPreferencesKey("was_explicitly_stopped")
        val SMART_AUTOPLAY_ENABLED = booleanPreferencesKey("smart_autoplay_enabled")
        val QUEUE_SESSION_METADATA_JSON = stringPreferencesKey("queue_session_metadata_v1")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("music_onboarding_completed_v1")
        val PREFERRED_LANGUAGES_CSV = stringPreferencesKey("preferred_music_languages_v1")
        val PREFERRED_ARTISTS_CSV = stringPreferencesKey("preferred_music_artists_v1")
        val PREFERENCE_ACCOUNT_SCOPE = stringPreferencesKey("preferred_music_account_scope_v1")
        val DSP_SETTINGS_JSON = stringPreferencesKey("dsp_settings_v1")
        val DOWNLOAD_QUALITY = stringPreferencesKey("download_quality_v1")
        val DOWNLOAD_SAF_TREE_URI = stringPreferencesKey("download_saf_tree_uri_v1")
        val DOWNLOAD_WIFI_ONLY = booleanPreferencesKey("download_wifi_only_v1")
        val DOWNLOAD_AUTO_RESUME = booleanPreferencesKey("download_auto_resume_v1")
        val LYRICS_TIMING_OFFSETS_JSON = stringPreferencesKey("lyrics_timing_offsets_v1")
        val LYRICS_TRANSLATION_LANGUAGE = stringPreferencesKey("lyrics_translation_lang_v1")
        val FESTIVE_THEME_ENABLED = booleanPreferencesKey("festive_theme_enabled_v1")
        val DISMISSED_FESTIVE_EVENT_ID = stringPreferencesKey("dismissed_festive_event_id_v1")
    }

    val crossfadeDurationSec: Flow<Int> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.CROSSFADE_DURATION_SEC] ?: 8 }

    val prefetchEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.PREFETCH_ENABLED] ?: true }

    val audioQuality: Flow<AudioQuality> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            AudioQuality.fromString(prefs[PreferencesKeys.AUDIO_QUALITY])
        }

    val wifiAudioQuality: Flow<AudioQuality> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            migrateNetworkAudioQuality(
                specificRaw = prefs[PreferencesKeys.WIFI_AUDIO_QUALITY],
                legacyRaw = prefs[PreferencesKeys.AUDIO_QUALITY]
            )
        }

    val downloadQuality: Flow<AudioQuality> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val raw = prefs[PreferencesKeys.DOWNLOAD_QUALITY]
            if (raw != null) AudioQuality.fromString(raw) else AudioQuality.HIGH
        }

    val downloadSafTreeUri: Flow<String?> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.DOWNLOAD_SAF_TREE_URI]?.takeIf { it.isNotBlank() } }

    val downloadWifiOnly: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.DOWNLOAD_WIFI_ONLY] ?: false }

    val downloadAutoResume: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.DOWNLOAD_AUTO_RESUME] ?: true }

    val mobileAudioQuality: Flow<AudioQuality> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            migrateNetworkAudioQuality(
                specificRaw = prefs[PreferencesKeys.MOBILE_AUDIO_QUALITY],
                legacyRaw = prefs[PreferencesKeys.AUDIO_QUALITY]
            )
        }

    val repeatMode: Flow<PlaybackRepeatMode> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val modeStr = prefs[PreferencesKeys.REPEAT_MODE] ?: PlaybackRepeatMode.OFF.name
            try {
                PlaybackRepeatMode.valueOf(modeStr)
            } catch (e: Exception) {
                PlaybackRepeatMode.OFF
            }
        }

    val shuffleEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.SHUFFLE_ENABLED] ?: false }

    val lastPlayedSongId: Flow<String?> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.LAST_PLAYED_SONG_ID] }

    val lastPlayedPositionMs: Flow<Long> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.LAST_PLAYED_POSITION_MS] ?: 0L }

    val dynamicBackgroundEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.DYNAMIC_BACKGROUND_ENABLED] ?: true }

    val liquidGlassEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.LIQUID_GLASS_ENABLED] ?: com.lofiq.core.common.DevicePerformanceManager.shouldDefaultToLiquidGlass(context) }

    val fullScreenArtworkEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.FULL_SCREEN_ARTWORK_ENABLED] ?: false }

    val isYouTubeBannerPermanentlyDismissed: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.YOUTUBE_BANNER_PERMANENTLY_DISMISSED] ?: false }

    val seekbarStyle: Flow<SeekbarStyle> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            SeekbarStyle.fromString(prefs[PreferencesKeys.SEEKBAR_STYLE])
        }

    val performanceModeEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            prefs[PreferencesKeys.PERFORMANCE_MODE_ENABLED]
                ?: com.lofiq.core.common.DevicePerformanceManager.shouldDefaultToPerformanceMode(context)
        }

    val festiveThemeEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.FESTIVE_THEME_ENABLED] ?: true }

    val dismissedFestiveEventId: Flow<String?> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.DISMISSED_FESTIVE_EVENT_ID] }

    val wasExplicitlyStopped: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.WAS_EXPLICITLY_STOPPED] ?: false }

    val smartAutoplayEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.SMART_AUTOPLAY_ENABLED] ?: true }

    val queueSessionMetadataJson: Flow<String?> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.QUEUE_SESSION_METADATA_JSON] }

    val appIconTheme: Flow<String> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.APP_ICON_THEME] ?: "purple" }

    val customBrandColor: Flow<String?> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.CUSTOM_BRAND_COLOR] }

    val onboardingCompletedRaw: Flow<Boolean?> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.ONBOARDING_COMPLETED] }

    val onboardingCompleted: Flow<Boolean> = onboardingCompletedRaw.map { it ?: false }

    val preferenceAccountScope: Flow<String> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.PREFERENCE_ACCOUNT_SCOPE]?.takeIf { it.isNotBlank() } ?: "guest" }

    val equalizerEnabled: Flow<Boolean> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.EQUALIZER_ENABLED] ?: false }

    val dspSettings: Flow<com.lofiq.core.audio.dsp.PersistedDspSettings> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val rawJson = prefs[PreferencesKeys.DSP_SETTINGS_JSON]
            val legacyEnabled = prefs[PreferencesKeys.EQUALIZER_ENABLED] ?: false
            decodePersistedDspSettings(rawJson, legacyEnabled)
        }

    suspend fun setEqualizerEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.EQUALIZER_ENABLED] = enabled
            val current = decodePersistedDspSettings(prefs[PreferencesKeys.DSP_SETTINGS_JSON], enabled)
            prefs[PreferencesKeys.DSP_SETTINGS_JSON] = dspJson.encodeToString(current.copy(isEnabled = enabled))
        }
    }

    suspend fun saveDspSettings(settings: com.lofiq.core.audio.dsp.PersistedDspSettings) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.EQUALIZER_ENABLED] = settings.isEnabled
            prefs[PreferencesKeys.DSP_SETTINGS_JSON] = dspJson.encodeToString(settings)
        }
    }

    val preferredMusicLanguages: Flow<List<String>> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val scope = prefs[PreferencesKeys.PREFERENCE_ACCOUNT_SCOPE]?.takeIf { it.isNotBlank() } ?: "guest"
            val scopedKey = stringPreferencesKey("preferred_music_languages_$scope")
            val raw = prefs[scopedKey] ?: prefs[PreferencesKeys.PREFERRED_LANGUAGES_CSV]
            parsePreferenceList(raw)
        }

    val preferredMusicArtists: Flow<List<String>> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs ->
            val scope = prefs[PreferencesKeys.PREFERENCE_ACCOUNT_SCOPE]?.takeIf { it.isNotBlank() } ?: "guest"
            val scopedKey = stringPreferencesKey("preferred_music_artists_$scope")
            val raw = prefs[scopedKey] ?: prefs[PreferencesKeys.PREFERRED_ARTISTS_CSV]
            parsePreferenceList(raw)
        }

    suspend fun setCrossfadeDurationSec(seconds: Int) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.CROSSFADE_DURATION_SEC] = seconds.coerceIn(0, 12)
        }
    }

    suspend fun setPrefetchEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.PREFETCH_ENABLED] = enabled
        }
    }

    suspend fun setAudioQuality(quality: AudioQuality) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.AUDIO_QUALITY] = quality.name
        }
    }

    suspend fun setWifiAudioQuality(quality: AudioQuality) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.WIFI_AUDIO_QUALITY] = quality.name
        }
    }

    suspend fun setMobileAudioQuality(quality: AudioQuality) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.MOBILE_AUDIO_QUALITY] = quality.name
        }
    }

    suspend fun setRepeatMode(mode: PlaybackRepeatMode) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.REPEAT_MODE] = mode.name
        }
    }

    suspend fun setShuffleEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.SHUFFLE_ENABLED] = enabled
        }
    }

    suspend fun saveLastPlayback(songId: String, positionMs: Long) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.LAST_PLAYED_SONG_ID] = songId
            prefs[PreferencesKeys.LAST_PLAYED_POSITION_MS] = positionMs
        }
    }

    suspend fun setDynamicBackgroundEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.DYNAMIC_BACKGROUND_ENABLED] = enabled
        }
    }

    suspend fun setLiquidGlassEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.LIQUID_GLASS_ENABLED] = enabled
        }
    }

    suspend fun setFullScreenArtworkEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.FULL_SCREEN_ARTWORK_ENABLED] = enabled
        }
    }

    suspend fun setYouTubeBannerPermanentlyDismissed(dismissed: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.YOUTUBE_BANNER_PERMANENTLY_DISMISSED] = dismissed
        }
    }

    suspend fun setAppIconTheme(themeId: String) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.APP_ICON_THEME] = themeId
        }
    }

    suspend fun setCustomBrandColor(hex: String?) {
        dataStore.edit { prefs ->
            if (hex != null) {
                prefs[PreferencesKeys.CUSTOM_BRAND_COLOR] = hex
            } else {
                prefs.remove(PreferencesKeys.CUSTOM_BRAND_COLOR)
            }
        }
    }

    suspend fun setSeekbarStyle(style: SeekbarStyle) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.SEEKBAR_STYLE] = style.name
        }
    }

    suspend fun setPerformanceModeEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.PERFORMANCE_MODE_ENABLED] = enabled
        }
    }

    suspend fun setFestiveThemeEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.FESTIVE_THEME_ENABLED] = enabled
        }
    }

    suspend fun setDismissedFestiveEventId(eventId: String?) {
        dataStore.edit { prefs ->
            if (eventId.isNullOrBlank()) {
                prefs.remove(PreferencesKeys.DISMISSED_FESTIVE_EVENT_ID)
            } else {
                prefs[PreferencesKeys.DISMISSED_FESTIVE_EVENT_ID] = eventId
            }
        }
    }

    suspend fun setExplicitlyStopped(stopped: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.WAS_EXPLICITLY_STOPPED] = stopped
        }
    }

    suspend fun setSmartAutoplayEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.SMART_AUTOPLAY_ENABLED] = enabled
        }
    }

    suspend fun saveQueueSessionMetadata(jsonPayload: String?) {
        dataStore.edit { prefs ->
            if (jsonPayload.isNullOrBlank()) {
                prefs.remove(PreferencesKeys.QUEUE_SESSION_METADATA_JSON)
            } else {
                prefs[PreferencesKeys.QUEUE_SESSION_METADATA_JSON] = jsonPayload
            }
        }
    }

    suspend fun saveMusicOnboardingPreferences(
        languages: List<String>,
        artists: List<String>,
        completed: Boolean = true,
        accountScope: String? = null
    ) {
        dataStore.edit { prefs ->
            val activeScope = accountScope?.takeIf { it.isNotBlank() }
                ?: prefs[PreferencesKeys.PREFERENCE_ACCOUNT_SCOPE]?.takeIf { it.isNotBlank() }
                ?: "guest"
            prefs[PreferencesKeys.PREFERENCE_ACCOUNT_SCOPE] = activeScope
            prefs[PreferencesKeys.ONBOARDING_COMPLETED] = completed

            val cleanLangs = languages.map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val cleanArtists = artists.map { it.trim() }.filter { it.isNotBlank() }.distinct()

            prefs[stringPreferencesKey("preferred_music_languages_$activeScope")] = cleanLangs.joinToString(LIST_DELIMITER)
            prefs[stringPreferencesKey("preferred_music_artists_$activeScope")] = cleanArtists.joinToString(LIST_DELIMITER)
            if (activeScope == "guest") {
                prefs[PreferencesKeys.PREFERRED_LANGUAGES_CSV] = cleanLangs.joinToString(LIST_DELIMITER)
                prefs[PreferencesKeys.PREFERRED_ARTISTS_CSV] = cleanArtists.joinToString(LIST_DELIMITER)
            }
        }
    }

    suspend fun bootstrapExistingUserIfNeeded(
        inferredLanguages: List<String>,
        inferredArtists: List<String>,
        accountScope: String = "guest"
    ) {
        dataStore.edit { prefs ->
            if (prefs[PreferencesKeys.ONBOARDING_COMPLETED] != null) return@edit
            val scope = accountScope.takeIf { it.isNotBlank() } ?: "guest"
            prefs[PreferencesKeys.PREFERENCE_ACCOUNT_SCOPE] = scope
            prefs[PreferencesKeys.ONBOARDING_COMPLETED] = true

            val langKey = stringPreferencesKey("preferred_music_languages_$scope")
            if (prefs[langKey].isNullOrBlank() && inferredLanguages.isNotEmpty()) {
                val joined = inferredLanguages.map { it.trim() }.filter { it.isNotBlank() }.distinct().joinToString(LIST_DELIMITER)
                prefs[langKey] = joined
                if (scope == "guest") prefs[PreferencesKeys.PREFERRED_LANGUAGES_CSV] = joined
            }

            val artistKey = stringPreferencesKey("preferred_music_artists_$scope")
            if (prefs[artistKey].isNullOrBlank() && inferredArtists.isNotEmpty()) {
                val joined = inferredArtists.map { it.trim() }.filter { it.isNotBlank() }.distinct().joinToString(LIST_DELIMITER)
                prefs[artistKey] = joined
                if (scope == "guest") prefs[PreferencesKeys.PREFERRED_ARTISTS_CSV] = joined
            }
        }
    }

    suspend fun setPreferenceAccountScope(scope: String) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.PREFERENCE_ACCOUNT_SCOPE] = scope.takeIf { it.isNotBlank() } ?: "guest"
        }
    }

    suspend fun setDownloadQuality(quality: AudioQuality) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.DOWNLOAD_QUALITY] = quality.name
        }
    }

    suspend fun setDownloadSafTreeUri(uriString: String?) {
        dataStore.edit { prefs ->
            if (uriString.isNullOrBlank()) {
                prefs.remove(PreferencesKeys.DOWNLOAD_SAF_TREE_URI)
            } else {
                prefs[PreferencesKeys.DOWNLOAD_SAF_TREE_URI] = uriString
            }
        }
    }

    suspend fun setDownloadWifiOnly(wifiOnly: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.DOWNLOAD_WIFI_ONLY] = wifiOnly
        }
    }

    suspend fun setDownloadAutoResume(autoResume: Boolean) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.DOWNLOAD_AUTO_RESUME] = autoResume
        }
    }

    val lyricsTranslationLanguage: Flow<String> = dataStore.data
        .catch { emit(emptyPreferences()) }
        .map { prefs -> prefs[PreferencesKeys.LYRICS_TRANSLATION_LANGUAGE]?.takeIf { it.isNotBlank() } ?: "en" }

    suspend fun setLyricsTranslationLanguage(langTag: String) {
        dataStore.edit { prefs ->
            prefs[PreferencesKeys.LYRICS_TRANSLATION_LANGUAGE] = langTag.trim().lowercase().ifBlank { "en" }
        }
    }

    suspend fun getLyricsTimingOffsetMs(canonicalKey: String): Long {
        if (canonicalKey.isBlank()) return 0L
        var result = 0L
        dataStore.edit { prefs ->
            val map = decodeLyricsOffsets(prefs[PreferencesKeys.LYRICS_TIMING_OFFSETS_JSON])
            result = (map[canonicalKey] ?: 0L).coerceIn(-5_000L, 5_000L)
        }
        return result
    }

    suspend fun setLyricsTimingOffsetMs(canonicalKey: String, offsetMs: Long) {
        if (canonicalKey.isBlank()) return
        val clamped = offsetMs.coerceIn(-5_000L, 5_000L)
        dataStore.edit { prefs ->
            val map = decodeLyricsOffsets(prefs[PreferencesKeys.LYRICS_TIMING_OFFSETS_JSON]).toMutableMap()
            if (clamped == 0L) {
                map.remove(canonicalKey)
            } else {
                map[canonicalKey] = clamped
                while (map.size > 100) {
                    val oldestKey = map.keys.firstOrNull() ?: break
                    map.remove(oldestKey)
                }
            }
            prefs[PreferencesKeys.LYRICS_TIMING_OFFSETS_JSON] = dspJson.encodeToString(map)
        }
    }

    private companion object {
        const val LIST_DELIMITER = "||"
        val dspJson = kotlinx.serialization.json.Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun decodeLyricsOffsets(rawJson: String?): LinkedHashMap<String, Long> {
            if (rawJson.isNullOrBlank()) return LinkedHashMap()
            return runCatching {
                dspJson.decodeFromString<Map<String, Long>>(rawJson)
                    .entries
                    .associateTo(LinkedHashMap()) { it.key to it.value }
            }.getOrElse { LinkedHashMap() }
        }

        fun decodePersistedDspSettings(
            rawJson: String?,
            legacyEnabled: Boolean
        ): com.lofiq.core.audio.dsp.PersistedDspSettings {
            if (rawJson.isNullOrBlank()) {
                return com.lofiq.core.audio.dsp.PersistedDspSettings(isEnabled = legacyEnabled)
            }
            return runCatching {
                dspJson.decodeFromString<com.lofiq.core.audio.dsp.PersistedDspSettings>(rawJson)
            }.getOrElse {
                com.lofiq.core.audio.dsp.PersistedDspSettings(isEnabled = legacyEnabled)
            }
        }
    }

    private fun parsePreferenceList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(LIST_DELIMITER).map { it.trim() }.filter { it.isNotBlank() }.distinct()
    }
}

internal fun migrateNetworkAudioQuality(
    specificRaw: String?,
    legacyRaw: String?
): AudioQuality {
    return when {
        specificRaw != null -> AudioQuality.fromString(specificRaw)
        legacyRaw != null -> AudioQuality.fromString(legacyRaw)
        else -> AudioQuality.DEFAULT
    }
}
