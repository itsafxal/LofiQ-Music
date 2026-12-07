package com.lofiq.feature.settings

import com.lofiq.core.common.NetworkTransportType
import com.lofiq.core.model.AudioQuality
import java.util.Locale

enum class SettingsCategory(
    val title: String,
    val subtitle: String,
    val searchKeywords: String
) {
    ACCOUNTS(
        title = "Accounts",
        subtitle = "YouTube Music, Spotify",
        searchKeywords = "account login profile youtube music spotify connect disconnect sync"
    ),
    PLAYER_UI(
        title = "Player & UI",
        subtitle = "Appearance, playback and audio",
        searchKeywords = "appearance app icon color full screen artwork accent seekbar liquid glass dynamic atmosphere glow performance mode equalizer dsp seamless play"
    ),
    NETWORK(
        title = "Network",
        subtitle = "Wi-Fi, mobile data and streaming quality",
        searchKeywords = "network wifi wi-fi mobile data cellular streaming quality audio bandwidth"
    ),
    STORAGE(
        title = "Storage",
        subtitle = "Local music, cache and downloads",
        searchKeywords = "storage local music device songs cache resolution clear delete downloads offline"
    ),
    SYSTEM_ABOUT(
        title = "System, About & Updates",
        subtitle = "Version, updates and developer credits",
        searchKeywords = "updates check ota version build app info credits developer afsal"
    )
}

enum class SettingsItemId {
    YOUTUBE_ACCOUNT,
    SPOTIFY_ACCOUNT,
    APP_ICON_AND_COLOR,
    FULL_SCREEN_ARTWORK,
    SEEKBAR_STYLE,
    LIQUID_GLASS,
    DYNAMIC_AMBIENCE,
    PERFORMANCE_MODE,
    EQUALIZER,
    SEAMLESS_PLAY,
    MUSIC_PREFERENCES,
    WIFI_STREAMING_QUALITY,
    MOBILE_DATA_STREAMING_QUALITY,
    DOWNLOAD_QUALITY,
    DOWNLOAD_WIFI_ONLY,
    DOWNLOAD_FOLDER,
    LOCAL_MUSIC,
    CLEAR_CACHE,
    DELETE_DOWNLOADS,
    CHECK_FOR_UPDATES,
    APPLICATION_INFO,
    DEVELOPER_CREDITS
}

data class SettingsCatalogEntry(
    val id: SettingsItemId,
    val title: String,
    val subtitle: String,
    val searchTerms: String = "",
    val trailingValue: String? = null
)

data class SettingsSection(
    val id: String,
    val header: String,
    val category: SettingsCategory,
    val entries: List<SettingsCatalogEntry>,
    val footer: String? = null
)

data class SettingsCatalogSnapshot(
    val isYouTubeConnected: Boolean = false,
    val youtubeName: String? = null,
    val isSpotifyConnected: Boolean = false,
    val spotifyName: String? = null,
    val isFullScreenArtworkEnabled: Boolean = false,
    val isLiquidGlassEnabled: Boolean = true,
    val isDynamicAmbienceEnabled: Boolean = true,
    val isSeamlessPlayEnabled: Boolean = true,
    val performanceModeSummary: String = "Auto",
    val wifiAudioQuality: AudioQuality = AudioQuality.AUTO,
    val mobileAudioQuality: AudioQuality = AudioQuality.AUTO,
    val activeTransport: NetworkTransportType = NetworkTransportType.NONE,
    val downloadQuality: AudioQuality = AudioQuality.HIGH,
    val downloadWifiOnly: Boolean = false,
    val downloadFolderLabel: String = "Music/LofiQ (Default)",
    val downloadedCount: Int = 0,
    val downloadedBytes: Long = 0L,
    val isClearingCache: Boolean = false,
    val isDeletingDownloads: Boolean = false,
    val installedVersionText: String = "",
    val updateStatusText: String = "Check for new versions"
)

fun shortQualityLabel(quality: AudioQuality): String = when (quality) {
    AudioQuality.AUTO -> "Auto"
    AudioQuality.HIGH -> "High"
    AudioQuality.STANDARD -> "Standard"
    AudioQuality.DATA_SAVER -> "Data Saver"
}

fun formatStorageSize(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    if (bytes < 1024L * 1024L) {
        val kb = (bytes / 1024L).coerceAtLeast(1L)
        return "$kb KB"
    }
    if (bytes < 1024L * 1024L * 1024L) {
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
    return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

fun buildSettingsCatalog(snapshot: SettingsCatalogSnapshot): List<SettingsSection> {
    val ytStatus = if (snapshot.isYouTubeConnected) {
        snapshot.youtubeName?.takeIf { it.isNotBlank() } ?: "Connected"
    } else {
        "Not connected"
    }
    val spotifyStatus = if (snapshot.isSpotifyConnected) {
        snapshot.spotifyName?.takeIf { it.isNotBlank() } ?: "Connected"
    } else {
        "Not connected"
    }
    val downloadsSubtitle = if (snapshot.isDeletingDownloads) {
        "Deleting downloaded songs..."
    } else if (snapshot.downloadedCount <= 0) {
        "No downloaded songs stored"
    } else {
        val songLabel = if (snapshot.downloadedCount == 1) "1 song" else "${snapshot.downloadedCount} songs"
        "$songLabel • ${formatStorageSize(snapshot.downloadedBytes)}"
    }

    return listOf(
        SettingsSection(
            id = "accounts_connected",
            header = "Connected Services",
            category = SettingsCategory.ACCOUNTS,
            entries = listOf(
                SettingsCatalogEntry(
                    id = SettingsItemId.YOUTUBE_ACCOUNT,
                    title = "YouTube Music",
                    subtitle = ytStatus,
                    searchTerms = "youtube google account library playlists sign in sign out"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.SPOTIFY_ACCOUNT,
                    title = "Spotify",
                    subtitle = spotifyStatus,
                    searchTerms = "spotify playlists connect disconnect sync account"
                )
            )
        ),
        SettingsSection(
            id = "player_ui_appearance",
            header = "Appearance & Interface",
            category = SettingsCategory.PLAYER_UI,
            entries = listOf(
                SettingsCatalogEntry(
                    id = SettingsItemId.APP_ICON_AND_COLOR,
                    title = "App Icon & Color",
                    subtitle = "Launcher icon and accent color",
                    searchTerms = "app icon color accent branding custom palette launcher"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.FULL_SCREEN_ARTWORK,
                    title = "Full Screen Artwork",
                    subtitle = if (snapshot.isFullScreenArtworkEnabled) {
                        "Enabled • Edge-to-edge player poster"
                    } else {
                        "Disabled • Floating card on blurred atmosphere"
                    },
                    searchTerms = "full screen artwork poster blur card player image",
                    trailingValue = if (snapshot.isFullScreenArtworkEnabled) "On" else "Off"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.SEEKBAR_STYLE,
                    title = "Seekbar Style",
                    subtitle = "Progress bar visuals",
                    searchTerms = "seekbar scrubber waveform progress style player"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.LIQUID_GLASS,
                    title = "Liquid Glass UI",
                    subtitle = "Translucent surfaces & blur",
                    searchTerms = "glass blur translucent ui material effect",
                    trailingValue = if (snapshot.isLiquidGlassEnabled) "On" else "Off"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.DYNAMIC_AMBIENCE,
                    title = "Dynamic Atmosphere Glow",
                    subtitle = "Subtle album-art color aura behind app UI",
                    searchTerms = "glow ambient background colors artwork aura",
                    trailingValue = if (snapshot.isDynamicAmbienceEnabled) "On" else "Off"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.PERFORMANCE_MODE,
                    title = "Performance Mode",
                    subtitle = "Smoothness vs visual effects (${snapshot.performanceModeSummary})",
                    searchTerms = "performance smooth effects battery blur lag tier",
                    trailingValue = snapshot.performanceModeSummary
                )
            )
        ),
        SettingsSection(
            id = "player_ui_playback",
            header = "Playback & Audio",
            category = SettingsCategory.PLAYER_UI,
            entries = listOf(
                SettingsCatalogEntry(
                    id = SettingsItemId.EQUALIZER,
                    title = "Equalizer & Audio DSP",
                    subtitle = "Frequency presets & bass boost",
                    searchTerms = "eq equalizer bass treble sound preset dsp audio"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.SEAMLESS_PLAY,
                    title = "Seamless Play",
                    subtitle = "Gapless transition & gentle volume blending",
                    searchTerms = "seamless crossfade gapless playback fade volume blending",
                    trailingValue = if (snapshot.isSeamlessPlayEnabled) "On" else "Off"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.MUSIC_PREFERENCES,
                    title = "Music Preferences",
                    subtitle = "Preferred languages & favourite artists",
                    searchTerms = "music preferences languages artists personalization recommendations onboarding"
                )
            )
        ),
        SettingsSection(
            id = "network_streaming",
            header = "Streaming Quality",
            category = SettingsCategory.NETWORK,
            entries = listOf(
                SettingsCatalogEntry(
                    id = SettingsItemId.WIFI_STREAMING_QUALITY,
                    title = "Wi-Fi",
                    subtitle = if (snapshot.activeTransport == NetworkTransportType.WIFI) {
                        "Preferred quality on Wi-Fi networks"
                    } else {
                        "Preferred quality when connected to Wi-Fi"
                    },
                    searchTerms = "wifi wi-fi streaming audio quality auto high standard data saver",
                    trailingValue = shortQualityLabel(snapshot.wifiAudioQuality)
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.MOBILE_DATA_STREAMING_QUALITY,
                    title = "Mobile Data",
                    subtitle = if (snapshot.activeTransport == NetworkTransportType.MOBILE_DATA) {
                        "Preferred quality on cellular data"
                    } else {
                        "Preferred quality when using mobile data"
                    },
                    searchTerms = "mobile data cellular 4g 5g lte streaming audio quality auto high standard data saver",
                    trailingValue = shortQualityLabel(snapshot.mobileAudioQuality)
                )
            ),
            footer = "Changes apply smoothly when fetching upcoming tracks. Downloaded and local music are unaffected."
        ),
        SettingsSection(
            id = "storage_management",
            header = "Device & Offline Storage",
            category = SettingsCategory.STORAGE,
            entries = listOf(
                SettingsCatalogEntry(
                    id = SettingsItemId.LOCAL_MUSIC,
                    title = "Local Music",
                    subtitle = "Manage on-device audio folders and scans",
                    searchTerms = "local music device audio folders mp3 flac scan"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.DOWNLOAD_QUALITY,
                    title = "Download Quality",
                    subtitle = "Preferred audio quality for offline downloads",
                    searchTerms = "download quality offline bitrate high standard data saver",
                    trailingValue = shortQualityLabel(snapshot.downloadQuality)
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.DOWNLOAD_WIFI_ONLY,
                    title = "Wi-Fi Only Downloads",
                    subtitle = "Pause and wait when using mobile data",
                    searchTerms = "wifi only cellular data save downloads",
                    trailingValue = if (snapshot.downloadWifiOnly) "On" else "Off"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.DOWNLOAD_FOLDER,
                    title = "Download Folder",
                    subtitle = snapshot.downloadFolderLabel,
                    searchTerms = "download downloads folder directory location storage saf sd card"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.CLEAR_CACHE,
                    title = "Clear Cache",
                    subtitle = if (snapshot.isClearingCache) "Clearing cached stream metadata..." else "Clear temporary resolved stream URLs",
                    searchTerms = "cache resolution temp stream urls clear free space"
                ),
                SettingsCatalogEntry(
                    id = SettingsItemId.DELETE_DOWNLOADS,
                    title = "Delete Downloaded Songs",
                    subtitle = downloadsSubtitle,
                    searchTerms = "delete remove downloads offline songs storage space"
                )
            )
        ),
        SettingsSection(
            id = "system_updates",
            header = "Updates",
            category = SettingsCategory.SYSTEM_ABOUT,
            entries = listOf(
                SettingsCatalogEntry(
                    id = SettingsItemId.CHECK_FOR_UPDATES,
                    title = "Check for Updates",
                    subtitle = snapshot.updateStatusText,
                    searchTerms = "update version release download ota check"
                )
            )
        ),
        SettingsSection(
            id = "system_about_app",
            header = "Application Information",
            category = SettingsCategory.SYSTEM_ABOUT,
            entries = listOf(
                SettingsCatalogEntry(
                    id = SettingsItemId.APPLICATION_INFO,
                    title = "LofiQ Music",
                    subtitle = snapshot.installedVersionText.ifBlank { "Version information unavailable" },
                    searchTerms = "about app version build number lofiq music info"
                )
            )
        ),
        SettingsSection(
            id = "system_credits",
            header = "Credits",
            category = SettingsCategory.SYSTEM_ABOUT,
            entries = listOf(
                SettingsCatalogEntry(
                    id = SettingsItemId.DEVELOPER_CREDITS,
                    title = "Developer & Credits",
                    subtitle = "Built by Afsal",
                    searchTerms = "developer credits author license about afsal"
                )
            )
        )
    )
}

fun getCategorySections(
    sections: List<SettingsSection>,
    category: SettingsCategory
): List<SettingsSection> = sections.filter { it.category == category }

fun filterSettingsSections(
    sections: List<SettingsSection>,
    query: String
): List<SettingsSection> {
    val trimmed = query.trim().lowercase()
    if (trimmed.isEmpty()) return sections

    return sections.mapNotNull { section ->
        val headerMatches = section.header.lowercase().contains(trimmed) ||
            section.category.title.lowercase().contains(trimmed)
        val filteredEntries = if (headerMatches) {
            section.entries
        } else {
            section.entries.filter { entry ->
                entry.title.lowercase().contains(trimmed) ||
                    entry.subtitle.lowercase().contains(trimmed) ||
                    entry.searchTerms.lowercase().contains(trimmed)
            }
        }
        if (filteredEntries.isEmpty()) null else section.copy(entries = filteredEntries)
    }
}
