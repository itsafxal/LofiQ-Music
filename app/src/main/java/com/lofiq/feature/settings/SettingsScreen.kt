package com.lofiq.feature.settings

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadForOffline
import androidx.compose.material.icons.rounded.FitScreen
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.lofiq.R
import com.lofiq.auth.LoginDialog
import com.lofiq.auth.UserAccount
import com.lofiq.core.common.AppVersionProvider
import com.lofiq.core.common.NetworkTransportType
import com.lofiq.core.model.AudioQuality
import com.lofiq.data.spotify.SpotifyAccount
import com.lofiq.feature.profile.ProfileViewModel
import com.lofiq.feature.spotify.SpotifyLoginDialog
import com.lofiq.ui.components.glass.GlassButton
import com.lofiq.ui.components.glass.GlassCard
import com.lofiq.ui.components.glass.GlassDialog
import com.lofiq.ui.components.glass.GlassPreset
import com.lofiq.ui.components.glass.GlassSwitch
import com.lofiq.ui.components.glass.specularGlassBorder
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.BrandTangerine
import com.lofiq.ui.theme.LiquidGlassTokens
import com.lofiq.ui.theme.LocalBrandColor
import com.lofiq.ui.theme.SurfaceCard
import com.lofiq.ui.theme.TextSecondary
import com.lofiq.ui.theme.TextTertiary
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.lightweightLiquidGlass
import kotlinx.coroutines.launch

private enum class AccountServiceType(
    val displayName: String,
    val iconRes: Int,
    val brandAccent: Color,
    val disconnectedDescription: String
) {
    YOUTUBE_MUSIC(
        displayName = "YouTube Music",
        iconRes = R.drawable.ic_youtube_music,
        brandAccent = Color(0xFFFF0033),
        disconnectedDescription = "Connect your YouTube Music account to automatically sync playlists, liked songs, and personalized mixes."
    ),
    SPOTIFY(
        displayName = "Spotify",
        iconRes = R.drawable.ic_spotify,
        brandAccent = Color(0xFF1DB954),
        disconnectedDescription = "Connect your Spotify account to import playlists and sync your liked library inside LofiQ."
    )
}

@Composable
fun SettingsScreen(
    onNavigateBack: (() -> Unit)? = null,
    onNavigateToEqualizer: () -> Unit = {},
    onNavigateToLocalMusic: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER")
    onNavigateToDiagnostics: () -> Unit = {},
    onNavigateToAppearance: () -> Unit = {},
    onNavigateToSeekbarStyle: () -> Unit = {},
    onNavigateToMusicPreferences: () -> Unit = {},
    onNavigateToDeveloper: () -> Unit = {},
    hasActiveSong: Boolean = false,
    viewModel: SettingsViewModel = hiltViewModel(),
    profileViewModel: ProfileViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        viewModel.refreshStorageStats()
    }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val userAccount by profileViewModel.authRepository.userAccount.collectAsStateWithLifecycle(initialValue = UserAccount.GUEST)
    val isYouTubeSyncing by profileViewModel.isYouTubeSyncing.collectAsStateWithLifecycle()
    val spotifyAccount by profileViewModel.spotifyAuthRepository.spotifyAccount.collectAsStateWithLifecycle(initialValue = SpotifyAccount.GUEST)
    val isSpotifySyncing by profileViewModel.isSpotifySyncing.collectAsStateWithLifecycle()

    var activeCategoryName by rememberSaveable { mutableStateOf<String?>(null) }
    val activeCategory = activeCategoryName?.let { name ->
        runCatching { SettingsCategory.valueOf(name) }.getOrNull()
    }
    var activeQualityTarget by remember { mutableStateOf<NetworkTransportType?>(null) }
    var showDownloadQualityDialog by remember { mutableStateOf(false) }
    var showDownloadFolderDialog by remember { mutableStateOf(false) }
    var showCrossfadeDialog by remember { mutableStateOf(false) }

    val downloadFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            val granted = com.lofiq.data.download.SafDownloadStorage.takePersistableTreePermission(context, treeUri)
            if (granted) {
                viewModel.setDownloadSafTreeUri(treeUri.toString())
                Toast.makeText(context, "Download folder updated for future downloads", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "Could not obtain persistent write permission for selected folder", Toast.LENGTH_LONG).show()
            }
        }
    }
    var showClearCacheConfirm by remember { mutableStateOf(false) }
    var showDeleteDownloadsConfirm by remember { mutableStateOf(false) }
    var activeServiceDialog by remember { mutableStateOf<AccountServiceType?>(null) }
    var pendingLoginService by remember { mutableStateOf<AccountServiceType?>(null) }
    var pendingSignOutService by remember { mutableStateOf<AccountServiceType?>(null) }

    val isGlass = isLiquidGlassActive()
    val brandColor = LocalBrandColor.current
    val installedVersion = remember { AppVersionProvider.resolveVersion(context) }
    val bottomScrollPadding = if (hasActiveSong) 220.dp else 140.dp

    LaunchedEffect(activeCategory) {
        if (activeCategory == SettingsCategory.STORAGE || activeCategory == null) {
            viewModel.refreshStorageStats()
        }
    }

    BackHandler(enabled = activeCategory != null) {
        activeCategoryName = null
    }

    val catalogSnapshot = remember(
        userAccount,
        spotifyAccount,
        uiState,
        installedVersion
    ) {
        val performanceSummary = when {
            uiState.performanceModeEnabled -> "Performance"
            uiState.liquidGlassEnabled -> "Glass"
            else -> "Balanced"
        }
        val updateStatusText = when {
            uiState.isCheckingUpdate -> "Checking for updates..."
            uiState.updateInfo != null -> "Update available: v${uiState.updateInfo!!.versionName}"
            else -> "Check for new versions"
        }
        SettingsCatalogSnapshot(
            isYouTubeConnected = userAccount.isLoggedIn,
            youtubeName = userAccount.name.ifBlank { userAccount.email },
            isSpotifyConnected = spotifyAccount.isLoggedIn,
            spotifyName = spotifyAccount.name.ifBlank { spotifyAccount.email },
            isFullScreenArtworkEnabled = uiState.fullScreenArtworkEnabled,
            isLiquidGlassEnabled = uiState.liquidGlassEnabled,
            isDynamicAmbienceEnabled = uiState.dynamicBackground,
            isSeamlessPlayEnabled = uiState.crossfadeSeconds > 0,
            performanceModeSummary = performanceSummary,
            wifiAudioQuality = uiState.wifiAudioQuality,
            mobileAudioQuality = uiState.mobileAudioQuality,
            activeTransport = uiState.activeNetworkTransport,
            downloadQuality = uiState.downloadQuality,
            downloadWifiOnly = uiState.downloadWifiOnly,
            downloadFolderLabel = uiState.downloadFolderLabel,
            downloadedCount = uiState.downloadedCount,
            downloadedBytes = uiState.downloadedBytes,
            isDeletingDownloads = uiState.isDeletingDownloads,
            installedVersionText = "${installedVersion.displayVersion} (${installedVersion.displayBuild})",
            updateStatusText = updateStatusText
        )
    }

    val allSections = remember(catalogSnapshot) {
        buildSettingsCatalog(catalogSnapshot)
    }

    val filteredSections = remember(searchQuery, allSections) {
        filterSettingsSections(allSections, searchQuery)
    }

    val renderEntry: @Composable (SettingsCatalogEntry) -> Unit = { entry ->
        when (entry.id) {
            SettingsItemId.YOUTUBE_ACCOUNT -> AccountServiceRow(
                service = AccountServiceType.YOUTUBE_MUSIC,
                title = entry.title,
                subtitle = entry.subtitle,
                isConnected = userAccount.isLoggedIn,
                avatarUrl = userAccount.avatarUrl,
                onClick = {
                    haptics.play(Haptic.Tap)
                    activeServiceDialog = AccountServiceType.YOUTUBE_MUSIC
                }
            )

            SettingsItemId.SPOTIFY_ACCOUNT -> AccountServiceRow(
                service = AccountServiceType.SPOTIFY,
                title = entry.title,
                subtitle = entry.subtitle,
                isConnected = spotifyAccount.isLoggedIn,
                avatarUrl = spotifyAccount.avatarUrl,
                onClick = {
                    haptics.play(Haptic.Tap)
                    activeServiceDialog = AccountServiceType.SPOTIFY
                }
            )

            SettingsItemId.APP_ICON_AND_COLOR -> {
                val iconPreviewColor = remember(uiState.customBrandColorHex, uiState.appIconTheme) {
                    uiState.customBrandColorHex?.takeIf { it.isNotBlank() }?.let { hex ->
                        runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrNull()
                    } ?: uiState.appIconTheme.primaryColor
                }
                SettingsNavigationRow(
                    icon = Icons.Rounded.Palette,
                    title = entry.title,
                    subtitle = entry.subtitle,
                    trailingContent = {
                        Box(
                            modifier = Modifier
                                .size(16.dp)
                                .clip(CircleShape)
                                .background(iconPreviewColor)
                                .border(1.2.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                        )
                    },
                    onClick = {
                        haptics.play(Haptic.Tap)
                        onNavigateToAppearance()
                    }
                )
            }

            SettingsItemId.FULL_SCREEN_ARTWORK -> SettingsToggleRow(
                icon = Icons.Rounded.FitScreen,
                title = entry.title,
                subtitle = entry.subtitle,
                checked = uiState.fullScreenArtworkEnabled,
                accentColor = brandColor,
                onCheckedChange = { checked ->
                    haptics.play(Haptic.Tap)
                    viewModel.setFullScreenArtworkEnabled(checked)
                }
            )

            SettingsItemId.SEEKBAR_STYLE -> SettingsNavigationRow(
                icon = Icons.Rounded.LinearScale,
                title = entry.title,
                subtitle = "Customize player progress bar",
                trailingContent = {
                    SettingsTrailingValue(text = uiState.seekbarStyle.label)
                },
                onClick = {
                    haptics.play(Haptic.Tap)
                    onNavigateToSeekbarStyle()
                }
            )

            SettingsItemId.LIQUID_GLASS -> SettingsToggleRow(
                icon = Icons.Rounded.BlurOn,
                title = entry.title,
                subtitle = entry.subtitle,
                checked = isGlass,
                enabled = !uiState.performanceModeEnabled,
                accentColor = brandColor,
                onCheckedChange = { checked ->
                    haptics.play(Haptic.Tap)
                    viewModel.setLiquidGlassEnabled(checked)
                }
            )

            SettingsItemId.DYNAMIC_AMBIENCE -> SettingsToggleRow(
                icon = Icons.Rounded.Wallpaper,
                title = entry.title,
                subtitle = entry.subtitle,
                checked = uiState.dynamicBackground,
                accentColor = brandColor,
                onCheckedChange = { checked ->
                    haptics.play(Haptic.Tap)
                    viewModel.setDynamicBackground(checked)
                }
            )

            SettingsItemId.PERFORMANCE_MODE -> SettingsToggleRow(
                icon = Icons.Rounded.Speed,
                title = entry.title,
                subtitle = entry.subtitle,
                checked = uiState.performanceModeEnabled,
                accentColor = brandColor,
                onCheckedChange = { checked ->
                    haptics.play(Haptic.Tap)
                    viewModel.setPerformanceModeEnabled(checked)
                }
            )

            SettingsItemId.EQUALIZER -> SettingsNavigationRow(
                icon = Icons.Rounded.GraphicEq,
                title = entry.title,
                subtitle = entry.subtitle,
                onClick = {
                    haptics.play(Haptic.Tap)
                    onNavigateToEqualizer()
                }
            )

            SettingsItemId.SEAMLESS_PLAY -> SettingsNavigationRow(
                icon = Icons.Rounded.AutoAwesome,
                title = entry.title,
                subtitle = "Smooth crossfade between tracks",
                trailingContent = {
                    SettingsTrailingValue(
                        text = if (uiState.crossfadeSeconds > 0) "${uiState.crossfadeSeconds}s" else "Off"
                    )
                },
                onClick = {
                    haptics.play(Haptic.Tap)
                    showCrossfadeDialog = true
                }
            )

            SettingsItemId.MUSIC_PREFERENCES -> SettingsNavigationRow(
                icon = Icons.Rounded.MusicNote,
                title = entry.title,
                subtitle = entry.subtitle,
                onClick = {
                    haptics.play(Haptic.Tap)
                    onNavigateToMusicPreferences()
                }
            )

            SettingsItemId.WIFI_STREAMING_QUALITY -> SettingsNavigationRow(
                icon = Icons.Rounded.Wifi,
                title = entry.title,
                subtitle = entry.subtitle,
                titleBadge = if (uiState.activeNetworkTransport == NetworkTransportType.WIFI) "IN USE" else null,
                trailingContent = {
                    SettingsTrailingValue(text = shortQualityLabel(uiState.wifiAudioQuality))
                },
                onClick = {
                    haptics.play(Haptic.Tap)
                    activeQualityTarget = NetworkTransportType.WIFI
                }
            )

            SettingsItemId.MOBILE_DATA_STREAMING_QUALITY -> SettingsNavigationRow(
                icon = Icons.Rounded.SignalCellularAlt,
                title = entry.title,
                subtitle = entry.subtitle,
                titleBadge = if (uiState.activeNetworkTransport == NetworkTransportType.MOBILE_DATA) "IN USE" else null,
                trailingContent = {
                    SettingsTrailingValue(text = shortQualityLabel(uiState.mobileAudioQuality))
                },
                onClick = {
                    haptics.play(Haptic.Tap)
                    activeQualityTarget = NetworkTransportType.MOBILE_DATA
                }
            )

            SettingsItemId.LOCAL_MUSIC -> SettingsNavigationRow(
                icon = Icons.Rounded.FolderCopy,
                title = entry.title,
                subtitle = entry.subtitle,
                onClick = {
                    haptics.play(Haptic.Tap)
                    onNavigateToLocalMusic()
                }
            )

            SettingsItemId.DOWNLOAD_QUALITY -> SettingsNavigationRow(
                icon = Icons.Rounded.DownloadForOffline,
                title = entry.title,
                subtitle = entry.subtitle,
                trailingContent = {
                    SettingsTrailingValue(text = shortQualityLabel(uiState.downloadQuality))
                },
                onClick = {
                    haptics.play(Haptic.Tap)
                    showDownloadQualityDialog = true
                }
            )

            SettingsItemId.DOWNLOAD_WIFI_ONLY -> SettingsToggleRow(
                icon = Icons.Rounded.Wifi,
                title = entry.title,
                subtitle = entry.subtitle,
                checked = uiState.downloadWifiOnly,
                accentColor = brandColor,
                onCheckedChange = { checked ->
                    haptics.play(Haptic.Tap)
                    viewModel.setDownloadWifiOnly(checked)
                }
            )

            SettingsItemId.DOWNLOAD_FOLDER -> SettingsNavigationRow(
                icon = Icons.Rounded.FolderOpen,
                title = entry.title,
                subtitle = entry.subtitle,
                titleBadge = when (uiState.downloadFolderStatus) {
                    com.lofiq.data.download.SafDownloadStorage.SafFolderStatus.PERMISSION_REVOKED -> "PERMISSION REVOKED"
                    com.lofiq.data.download.SafDownloadStorage.SafFolderStatus.UNAVAILABLE_OR_DISCONNECTED -> "UNAVAILABLE"
                    else -> null
                },
                onClick = {
                    haptics.play(Haptic.Tap)
                    showDownloadFolderDialog = true
                }
            )

            SettingsItemId.CLEAR_CACHE -> SettingsNavigationRow(
                icon = Icons.Rounded.CleaningServices,
                title = entry.title,
                subtitle = entry.subtitle,
                onClick = {
                    haptics.play(Haptic.Tap)
                    showClearCacheConfirm = true
                }
            )

            SettingsItemId.DELETE_DOWNLOADS -> SettingsNavigationRow(
                icon = Icons.Rounded.DeleteOutline,
                iconTint = if (uiState.downloadedCount > 0) Color(0xFFF87171) else TextSecondary,
                titleColor = if (uiState.downloadedCount > 0) Color(0xFFFCA5A5) else AccentWhite,
                title = entry.title,
                subtitle = entry.subtitle,
                showChevron = uiState.downloadedCount > 0 && !uiState.isDeletingDownloads,
                trailingContent = if (uiState.isDeletingDownloads) {
                    {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = brandColor
                        )
                    }
                } else {
                    null
                },
                onClick = {
                    haptics.play(Haptic.Tap)
                    if (uiState.isDeletingDownloads) return@SettingsNavigationRow
                    if (uiState.downloadedCount <= 0) {
                        Toast.makeText(context, "No downloaded songs to remove", Toast.LENGTH_SHORT).show()
                    } else {
                        showDeleteDownloadsConfirm = true
                    }
                }
            )

            SettingsItemId.CHECK_FOR_UPDATES -> SettingsNavigationRow(
                icon = Icons.Rounded.SystemUpdate,
                title = entry.title,
                subtitle = entry.subtitle,
                trailingContent = if (uiState.isCheckingUpdate) {
                    {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = brandColor
                        )
                    }
                } else {
                    null
                },
                onClick = {
                    haptics.play(Haptic.Tap)
                    viewModel.checkForUpdates()
                }
            )

            SettingsItemId.APPLICATION_INFO -> SettingsNavigationRow(
                icon = Icons.Rounded.Info,
                title = entry.title,
                subtitle = "Version ${installedVersion.displayVersion} (${installedVersion.displayBuild})",
                showChevron = false,
                onClick = {
                    haptics.play(Haptic.Tap)
                    Toast.makeText(
                        context,
                        "LofiQ Music ${installedVersion.displayVersion} (${installedVersion.displayBuild})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )

            SettingsItemId.DEVELOPER_CREDITS -> SettingsNavigationRow(
                icon = Icons.Rounded.Person,
                title = entry.title,
                subtitle = entry.subtitle,
                onClick = {
                    haptics.play(Haptic.Tap)
                    onNavigateToDeveloper()
                }
            )
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = activeCategory,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "settingsCategoryTransition"
        ) { currentCategory ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = bottomScrollPadding)
            ) {
                // Top Header (Circular Glass Back Button + Title)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                ) {
                    val showBack = currentCategory != null || onNavigateBack != null
                    if (showBack) {
                        Surface(
                            onClick = {
                                haptics.play(Haptic.Tap)
                                if (currentCategory != null) {
                                    activeCategoryName = null
                                } else {
                                    onNavigateBack?.invoke()
                                }
                            },
                            shape = CircleShape,
                            color = if (isGlass) Color.Transparent else Color.White.copy(alpha = 0.07f),
                            border = if (isGlass) null else BorderStroke(0.75.dp, Color.White.copy(alpha = 0.14f)),
                            modifier = Modifier
                                .size(36.dp)
                                .then(
                                    if (isGlass) {
                                        Modifier.lightweightLiquidGlass(
                                            shape = CircleShape,
                                            surfaceTint = Color.White.copy(alpha = 0.08f),
                                            tintAlpha = 0.48f,
                                            rimAlpha = 0.22f
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowBackIosNew,
                                    contentDescription = "Back",
                                    tint = AccentWhite,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = currentCategory?.title ?: "Settings",
                                style = MaterialTheme.typography.displayLarge.copy(
                                    fontSize = if (currentCategory == null) 30.sp else 26.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = AccentWhite,
                                    letterSpacing = (-0.6).sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (currentCategory != null) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = currentCategory.subtitle,
                                    color = TextSecondary,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (currentCategory == null) {
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = CircleShape,
                                color = if (isGlass) LiquidGlassTokens.PillGlassFill else Color.White.copy(alpha = 0.06f),
                                border = BorderStroke(0.75.dp, Color.White.copy(alpha = 0.09f))
                            ) {
                                Text(
                                    text = installedVersion.displayVersion,
                                    color = TextSecondary,
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                if (currentCategory == null) {
                    SettingsSearchBar(
                        query = searchQuery,
                        onQueryChange = viewModel::setSearchQuery,
                        onClear = viewModel::clearSearchQuery,
                        onSearchSubmit = { focusManager.clearFocus() },
                        isGlass = isGlass,
                        accentColor = brandColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    if (searchQuery.isNotBlank()) {
                        if (filteredSections.isEmpty()) {
                            EmptySettingsSearchState(
                                query = searchQuery,
                                onClearSearch = viewModel::clearSearchQuery
                            )
                        } else {
                            filteredSections.forEach { section ->
                                SettingsSectionHeader(title = section.header)

                                SettingsGroupContainer(isGlass = isGlass) {
                                    section.entries.forEachIndexed { index, entry ->
                                        if (index > 0) {
                                            HorizontalDivider(
                                                modifier = Modifier.padding(start = 52.dp, end = 16.dp),
                                                thickness = 0.6.dp,
                                                color = Color.White.copy(alpha = 0.06f)
                                            )
                                        }
                                        renderEntry(entry)
                                    }
                                }
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(6.dp))

                        SettingsGroupContainer(isGlass = isGlass) {
                            SettingsCategory.entries.forEachIndexed { index, category ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 52.dp, end = 16.dp),
                                        thickness = 0.6.dp,
                                        color = Color.White.copy(alpha = 0.06f)
                                    )
                                }
                                SettingsNavigationRow(
                                    icon = categoryIcon(category),
                                    title = category.title,
                                    subtitle = category.subtitle,
                                    onClick = {
                                        haptics.play(Haptic.Tap)
                                        focusManager.clearFocus()
                                        activeCategoryName = category.name
                                    }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(26.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 24.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.app_logo_transparent),
                                contentDescription = null,
                                modifier = Modifier
                                    .size(18.dp)
                                    .alpha(0.65f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "LofiQ ${installedVersion.displayVersion} • ${installedVersion.displayBuild}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = TextTertiary,
                                    fontSize = 12.sp
                                )
                            )
                        }
                    }
                } else {
                    val categorySections = remember(allSections, currentCategory) {
                        getCategorySections(allSections, currentCategory)
                    }

                    categorySections.forEach { section ->
                        SettingsSectionHeader(title = section.header)

                        SettingsGroupContainer(isGlass = isGlass) {
                            section.entries.forEachIndexed { index, entry ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 52.dp, end = 16.dp),
                                        thickness = 0.6.dp,
                                        color = Color.White.copy(alpha = 0.06f)
                                    )
                                }
                                renderEntry(entry)
                            }
                        }

                        if (!section.footer.isNullOrBlank()) {
                            Text(
                                text = section.footer,
                                color = TextTertiary,
                                fontSize = 12.sp,
                                lineHeight = 16.5.sp,
                                modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp)
                            )
                        }
                    }
                }
            }
        }

        // Update Notification Dialog (Liquid Glass Modal)
        if (uiState.updateInfo != null) {
            val update = uiState.updateInfo!!
            GlassDialog(
                onDismissRequest = {
                    if (!uiState.isDownloadingUpdate) {
                        viewModel.dismissUpdateDialog()
                    }
                },
                icon = Icons.Rounded.RocketLaunch,
                title = "New Update Available!",
                confirmButton = {
                    val confirmContentColor =
                        if (uiState.activeBrandColor.luminance() > 0.5f) Color.Black else Color.White
                    GlassButton(
                        onClick = { viewModel.downloadAndInstallUpdate(context, update) },
                        enabled = !uiState.isDownloadingUpdate,
                        isPrimary = true,
                        accentColor = uiState.activeBrandColor,
                        modifier = Modifier.height(42.dp)
                    ) {
                        if (uiState.isDownloadingUpdate) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = confirmContentColor
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = confirmContentColor
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (uiState.isDownloadingUpdate) "Downloading..." else "Update Now",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.5.sp,
                            color = confirmContentColor
                        )
                    }
                },
                dismissButton = if (!uiState.isDownloadingUpdate) {
                    {
                        GlassButton(
                            onClick = { viewModel.dismissUpdateDialog() },
                            preset = GlassPreset.SUBTLE,
                            modifier = Modifier.height(42.dp)
                        ) {
                            Text(
                                text = "Later",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.5.sp,
                                color = TextSecondary
                            )
                        }
                    }
                } else {
                    null
                }
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "LofiQ V${update.versionName} (${update.apkSize})",
                            color = AccentWhite,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        if (update.releaseDate.isNotBlank()) {
                            Text(
                                text = update.releaseDate,
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "What's New:",
                        color = AccentWhite,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 200.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        update.releaseNotes.forEach { note ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 3.dp)
                            ) {
                                Text(
                                    text = "•",
                                    color = BrandTangerine,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(end = 8.dp)
                                )
                                Text(
                                    text = note,
                                    color = TextSecondary,
                                    fontSize = 13.sp,
                                    lineHeight = 18.sp
                                )
                            }
                        }
                    }

                    if (uiState.isDownloadingUpdate) {
                        Spacer(modifier = Modifier.height(16.dp))
                        LinearProgressIndicator(
                            progress = { uiState.downloadProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = BrandTangerine,
                            trackColor = Color.White.copy(alpha = 0.12f)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Downloading update... ${(uiState.downloadProgress * 100).toInt()}%",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }

        LaunchedEffect(uiState.isUpToDate) {
            if (uiState.isUpToDate) {
                Toast.makeText(context, "LofiQ is up to date!", Toast.LENGTH_SHORT).show()
                viewModel.dismissUpdateDialog()
            }
        }

        LaunchedEffect(uiState.updateError) {
            uiState.updateError?.let { error ->
                Toast.makeText(context, error, Toast.LENGTH_LONG).show()
            }
        }

        activeQualityTarget?.let { transport ->
            val dialogTitle = when (transport) {
                NetworkTransportType.WIFI -> "Wi-Fi Streaming Quality"
                NetworkTransportType.MOBILE_DATA -> "Mobile Data Streaming Quality"
                NetworkTransportType.NONE -> "Streaming Quality"
            }
            val currentQuality = when (transport) {
                NetworkTransportType.MOBILE_DATA -> uiState.mobileAudioQuality
                else -> uiState.wifiAudioQuality
            }
            AudioQualityPickerDialog(
                title = dialogTitle,
                selectedQuality = currentQuality,
                onSelect = { quality ->
                    when (transport) {
                        NetworkTransportType.MOBILE_DATA -> viewModel.setMobileAudioQuality(quality)
                        else -> viewModel.setWifiAudioQuality(quality)
                    }
                    activeQualityTarget = null
                },
                onDismiss = { activeQualityTarget = null }
            )
        }

        if (showDownloadQualityDialog) {
            AudioQualityPickerDialog(
                title = "Download Quality",
                selectedQuality = uiState.downloadQuality,
                onSelect = { quality ->
                    viewModel.setDownloadQuality(quality)
                    showDownloadQualityDialog = false
                },
                onDismiss = { showDownloadQualityDialog = false }
            )
        }

        if (showDownloadFolderDialog) {
            val safStatus = uiState.downloadFolderStatus
            val hasCustomFolder = !uiState.downloadSafTreeUri.isNullOrBlank()
            GlassDialog(
                onDismissRequest = { showDownloadFolderDialog = false },
                icon = Icons.Rounded.FolderOpen,
                title = "Offline Download Folder",
                confirmButton = {
                    val btnColor = if (brandColor.luminance() > 0.5f) Color.Black else Color.White
                    GlassButton(
                        onClick = {
                            showDownloadFolderDialog = false
                            downloadFolderLauncher.launch(null)
                        },
                        isPrimary = true,
                        accentColor = brandColor,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Choose Folder", fontWeight = FontWeight.Bold, color = btnColor)
                    }
                },
                dismissButton = {
                    if (hasCustomFolder) {
                        GlassButton(
                            onClick = {
                                viewModel.clearDownloadSafTreeUri()
                                showDownloadFolderDialog = false
                                Toast.makeText(context, "Reset to default Music/LofiQ folder", Toast.LENGTH_SHORT).show()
                            },
                            preset = GlassPreset.SUBTLE
                        ) {
                            Text("Reset Default", color = TextSecondary)
                        }
                    } else {
                        GlassButton(
                            onClick = { showDownloadFolderDialog = false },
                            preset = GlassPreset.SUBTLE
                        ) {
                            Text("Close", color = TextSecondary)
                        }
                    }
                }
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Current folder: ${uiState.downloadFolderLabel}",
                        color = AccentWhite,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (safStatus == com.lofiq.data.download.SafDownloadStorage.SafFolderStatus.PERMISSION_REVOKED ||
                        safStatus == com.lofiq.data.download.SafDownloadStorage.SafFolderStatus.UNAVAILABLE_OR_DISCONNECTED
                    ) {
                        Text(
                            text = "The previously authorized folder is unavailable or permission was revoked. Re-select a writable folder or reset to default.",
                            color = Color(0xFFFBBF24),
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp
                        )
                    }
                    Text(
                        text = "Applies to new downloads using Android Storage Access Framework. Existing downloaded songs remain accessible without moving or deleting.",
                        color = TextSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        }

        if (showClearCacheConfirm) {
            GlassDialog(
                onDismissRequest = { showClearCacheConfirm = false },
                icon = Icons.Rounded.CleaningServices,
                title = "Clear Cache?",
                confirmButton = {
                    val btnColor = if (brandColor.luminance() > 0.5f) Color.Black else Color.White
                    GlassButton(
                        onClick = {
                            showClearCacheConfirm = false
                            viewModel.clearCache()
                            Toast.makeText(context, "Cache cleared", Toast.LENGTH_SHORT).show()
                        },
                        isPrimary = true,
                        accentColor = brandColor,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Clear Cache", fontWeight = FontWeight.Bold, color = btnColor)
                    }
                },
                dismissButton = {
                    GlassButton(
                        onClick = { showClearCacheConfirm = false },
                        preset = GlassPreset.SUBTLE
                    ) {
                        Text("Cancel", color = TextSecondary)
                    }
                }
            ) {
                Text(
                    text = "This only clears temporary resolved stream URLs. Downloaded songs, local music, playlists, liked songs, and accounts will not be affected.",
                    color = TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            }
        }

        if (showDeleteDownloadsConfirm) {
            val songCountLabel = if (uiState.downloadedCount == 1) "1 song" else "${uiState.downloadedCount} songs"
            val sizeLabel = formatStorageSize(uiState.downloadedBytes)
            GlassDialog(
                onDismissRequest = {
                    if (!uiState.isDeletingDownloads) showDeleteDownloadsConfirm = false
                },
                icon = Icons.Rounded.DeleteOutline,
                title = "Delete Downloaded Songs?",
                confirmButton = {
                    GlassButton(
                        onClick = {
                            showDeleteDownloadsConfirm = false
                            viewModel.deleteAllDownloads { removed ->
                                val msg = if (removed == 1) {
                                    "Deleted 1 downloaded song"
                                } else {
                                    "Deleted $removed downloaded songs"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = !uiState.isDeletingDownloads,
                        isPrimary = true,
                        accentColor = Color(0xFFEF4444),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Delete All", fontWeight = FontWeight.Bold, color = Color.White)
                    }
                },
                dismissButton = {
                    GlassButton(
                        onClick = { showDeleteDownloadsConfirm = false },
                        enabled = !uiState.isDeletingDownloads,
                        preset = GlassPreset.SUBTLE
                    ) {
                        Text("Cancel", color = TextSecondary)
                    }
                }
            ) {
                Text(
                    text = "Remove offline downloads ($songCountLabel, $sizeLabel) from device storage? Your playlists, liked songs, and local device audio files will stay intact.",
                    color = TextSecondary,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            }
        }

        if (showCrossfadeDialog) {
            SeamlessPlayDialog(
                currentSeconds = uiState.crossfadeSeconds,
                onDismiss = { showCrossfadeDialog = false },
                onSave = { viewModel.setCrossfadeSeconds(it) }
            )
        }

        activeServiceDialog?.let { service ->
            val isConnected = when (service) {
                AccountServiceType.YOUTUBE_MUSIC -> userAccount.isLoggedIn
                AccountServiceType.SPOTIFY -> spotifyAccount.isLoggedIn
            }
            val displayName = when (service) {
                AccountServiceType.YOUTUBE_MUSIC -> userAccount.name.ifBlank { "YouTube Music User" }
                AccountServiceType.SPOTIFY -> spotifyAccount.name.ifBlank { "Spotify User" }
            }
            val secondaryDetail = when (service) {
                AccountServiceType.YOUTUBE_MUSIC -> userAccount.email ?: "Account connected"
                AccountServiceType.SPOTIFY -> spotifyAccount.email
                    ?: spotifyAccount.product?.replaceFirstChar { it.uppercase() }
                    ?: "Account connected"
            }
            val avatarUrl = when (service) {
                AccountServiceType.YOUTUBE_MUSIC -> userAccount.avatarUrl
                AccountServiceType.SPOTIFY -> spotifyAccount.avatarUrl
            }
            val isSyncing = when (service) {
                AccountServiceType.YOUTUBE_MUSIC -> isYouTubeSyncing
                AccountServiceType.SPOTIFY -> isSpotifySyncing
            }

            ConnectedServiceDialog(
                service = service,
                isConnected = isConnected,
                accountName = displayName,
                accountDetail = secondaryDetail,
                avatarUrl = avatarUrl,
                isSyncing = isSyncing,
                accentColor = brandColor,
                onDismiss = { activeServiceDialog = null },
                onConnect = {
                    activeServiceDialog = null
                    pendingLoginService = service
                },
                onSync = {
                    haptics.play(Haptic.Tap)
                    when (service) {
                        AccountServiceType.YOUTUBE_MUSIC -> {
                            profileViewModel.syncYouTubeLibrary { liked, playlists ->
                                Toast.makeText(
                                    context,
                                    "YouTube Music synced ($liked songs, $playlists playlists)",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }

                        AccountServiceType.SPOTIFY -> {
                            profileViewModel.syncSpotifyLibrary { liked, playlists ->
                                Toast.makeText(
                                    context,
                                    "Spotify synced ($liked songs, $playlists playlists)",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                },
                onDisconnect = {
                    haptics.play(Haptic.Tap)
                    activeServiceDialog = null
                    pendingSignOutService = service
                }
            )
        }

        when (pendingLoginService) {
            AccountServiceType.YOUTUBE_MUSIC -> {
                LoginDialog(
                    onDismiss = { pendingLoginService = null },
                    onAuthSuccess = { cookies ->
                        profileViewModel.onYouTubeCookiesCaptured(cookies) { success, account ->
                            pendingLoginService = null
                            val message = if (success) {
                                "Connected as ${account.name} & library synced!"
                            } else {
                                "YouTube Music connected, syncing..."
                            }
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }

            AccountServiceType.SPOTIFY -> {
                SpotifyLoginDialog(
                    onDismiss = { pendingLoginService = null },
                    onAuthSuccess = { cookies ->
                        profileViewModel.onSpotifyCookiesCaptured(cookies) { success ->
                            pendingLoginService = null
                            val message = if (success) {
                                "Spotify connected & library synced!"
                            } else {
                                "Spotify connected, syncing..."
                            }
                            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }

            null -> Unit
        }

        pendingSignOutService?.let { service ->
            SignOutServiceConfirmDialog(
                serviceName = service.displayName,
                onDismiss = { pendingSignOutService = null },
                onConfirm = {
                    pendingSignOutService = null
                    scope.launch {
                        when (service) {
                            AccountServiceType.YOUTUBE_MUSIC -> {
                                profileViewModel.authRepository.signOut()
                                Toast.makeText(context, "Logged out of YouTube Music", Toast.LENGTH_SHORT).show()
                            }

                            AccountServiceType.SPOTIFY -> {
                                profileViewModel.signOutSpotify()
                                Toast.makeText(context, "Disconnected Spotify", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun SettingsSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    onSearchSubmit: () -> Unit,
    isGlass: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val shape = CircleShape
    val containerModifier = if (isGlass) {
        modifier
            .heightIn(min = 48.dp)
            .lightweightLiquidGlass(
                shape = shape,
                surfaceTint = Color(0xFF1A1A22).copy(alpha = 0.72f),
                tintAlpha = 0.72f,
                rimAlpha = 0.24f,
                classicSurfaceColor = SurfaceCard
            )
    } else {
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(SurfaceCard)
            .border(0.75.dp, Color.White.copy(alpha = 0.08f), shape)
    }

    Row(
        modifier = containerModifier.padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = TextSecondary,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart
        ) {
            if (query.isEmpty()) {
                Text(
                    text = "Search settings",
                    color = TextTertiary,
                    fontSize = 14.sp,
                    modifier = Modifier.clearAndSetSemantics {}
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = AccentWhite,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Normal
                ),
                cursorBrush = SolidColor(accentColor),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSearchSubmit() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Search settings" }
            )
        }
        if (query.isNotEmpty()) {
            IconButton(
                onClick = onClear,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Clear search",
                    tint = TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun SettingsTrailingValue(text: String) {
    Text(
        text = text,
        color = TextSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun SettingsSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmall.copy(
            color = TextTertiary,
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
            letterSpacing = 0.9.sp
        ),
        modifier = Modifier.padding(start = 22.dp, end = 20.dp, top = 18.dp, bottom = 7.dp)
    )
}

@Composable
private fun SettingsGroupContainer(
    isGlass: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    val groupModifier = if (isGlass) {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF1E1E26).copy(alpha = 0.68f),
                        Color(0xFF121217).copy(alpha = 0.78f)
                    )
                )
            )
            .border(0.75.dp, specularGlassBorder(0.24f), shape)
    } else {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(shape)
            .background(SurfaceCard)
            .border(0.75.dp, Color.White.copy(alpha = 0.07f), shape)
    }

    Column(modifier = groupModifier, content = content)
}

@Composable
private fun AccountServiceRow(
    service: AccountServiceType,
    title: String,
    subtitle: String,
    isConnected: Boolean,
    avatarUrl: String?,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(34.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isConnected && !avatarUrl.isNullOrBlank()) {
                AsyncImage(
                    model = avatarUrl,
                    contentDescription = "$title profile",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF121216))
                        .padding(1.5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = service.iconRes),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(service.brandAccent.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = service.iconRes),
                        contentDescription = title,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    color = AccentWhite,
                    fontSize = 15.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = TextSecondary,
                    fontSize = 12.5.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(8.dp))

        Surface(
            shape = CircleShape,
            color = if (isConnected) Color(0xFF10B981).copy(alpha = 0.14f) else Color.White.copy(alpha = 0.06f),
            border = BorderStroke(
                0.75.dp,
                if (isConnected) Color(0xFF10B981).copy(alpha = 0.34f) else Color.White.copy(alpha = 0.10f)
            )
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                if (isConnected) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF34D399))
                    )
                }
                Text(
                    text = if (isConnected) "Connected" else "Connect",
                    color = if (isConnected) Color(0xFF34D399) else TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        Spacer(modifier = Modifier.width(6.dp))

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = TextTertiary,
            modifier = Modifier.size(18.dp)
        )
    }
}

private fun categoryIcon(category: SettingsCategory): ImageVector = when (category) {
    SettingsCategory.ACCOUNTS -> Icons.Rounded.Person
    SettingsCategory.PLAYER_UI -> Icons.Rounded.Palette
    SettingsCategory.NETWORK -> Icons.Rounded.Wifi
    SettingsCategory.STORAGE -> Icons.Rounded.Storage
    SettingsCategory.SYSTEM_ABOUT -> Icons.Rounded.SystemUpdate
}

@Composable
private fun SettingsNavigationRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    iconTint: Color = AccentWhite.copy(alpha = 0.86f),
    titleColor: Color = AccentWhite,
    titleBadge: String? = null,
    showChevron: Boolean = true,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.width(26.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(21.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Medium,
                        color = titleColor,
                        fontSize = 15.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (!titleBadge.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color.White.copy(alpha = 0.12f),
                        border = BorderStroke(0.5.dp, Color.White.copy(alpha = 0.16f))
                    ) {
                        Text(
                            text = titleBadge,
                            color = AccentWhite.copy(alpha = 0.9f),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.4.sp,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = TextSecondary,
                    fontSize = 12.5.sp,
                    lineHeight = 16.5.sp
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(8.dp))
            trailingContent()
        }

        if (showChevron) {
            Spacer(modifier = Modifier.width(6.dp))

            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = TextTertiary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    accentColor: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { role = Role.Switch }
            .clickable(enabled = enabled, role = Role.Switch) { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.width(26.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = when {
                    !enabled -> TextTertiary
                    checked -> accentColor
                    else -> AccentWhite.copy(alpha = 0.82f)
                },
                modifier = Modifier.size(21.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) AccentWhite else TextSecondary,
                    fontSize = 15.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(10.dp))

        GlassSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            activeColor = accentColor
        )
    }
}

@Composable
private fun EmptySettingsSearchState(
    query: String,
    onClearSearch: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.06f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.SearchOff,
                contentDescription = null,
                tint = TextSecondary,
                modifier = Modifier.size(26.dp)
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = "No matching settings",
            color = AccentWhite,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Nothing matched \"${query.trim()}\". Try searching for quality, equalizer, spotify, or theme.",
            color = TextSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(16.dp))
        GlassButton(
            onClick = onClearSearch,
            preset = GlassPreset.SUBTLE,
            shape = CircleShape
        ) {
            Text(
                text = "Clear search",
                color = AccentWhite,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun AudioQualityPickerDialog(
    title: String = "Streaming Quality",
    selectedQuality: AudioQuality,
    onSelect: (AudioQuality) -> Unit,
    onDismiss: () -> Unit
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        icon = Icons.Rounded.HighQuality,
        title = title,
        confirmButton = {
            GlassButton(
                onClick = onDismiss,
                modifier = Modifier.height(40.dp)
            ) {
                Text("Close", color = AccentWhite, fontWeight = FontWeight.SemiBold)
            }
        }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AudioQuality.entries.forEach { quality ->
                val isSelected = selectedQuality == quality
                GlassCard(
                    preset = if (isSelected) GlassPreset.ELEVATED else GlassPreset.SUBTLE,
                    padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    onClick = { onSelect(quality) },
                    hasGlow = isSelected,
                    glowColor = BrandTangerine,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        role = Role.RadioButton
                        this.selected = isSelected
                    }
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = BrandTangerine,
                                unselectedColor = TextSecondary
                            )
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = quality.label,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = if (isSelected) AccentWhite else TextSecondary,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                )
                                if (quality == AudioQuality.AUTO) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "Recommended",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = Color(0xFF10B981),
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        ),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(Color(0xFF10B981).copy(alpha = 0.15f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = quality.subtitle,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = TextSecondary.copy(alpha = 0.85f),
                                    fontSize = 11.5.sp
                                )
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectedServiceDialog(
    service: AccountServiceType,
    isConnected: Boolean,
    accountName: String,
    accountDetail: String,
    avatarUrl: String?,
    isSyncing: Boolean,
    accentColor: Color,
    onDismiss: () -> Unit,
    onConnect: () -> Unit,
    onSync: () -> Unit,
    onDisconnect: () -> Unit
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        icon = null,
        title = null,
        confirmButton = {
            GlassButton(
                onClick = onDismiss,
                preset = GlassPreset.SUBTLE,
                modifier = Modifier.height(40.dp)
            ) {
                Text("Close", color = TextSecondary, fontWeight = FontWeight.SemiBold)
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(service.brandAccent.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = service.iconRes),
                        contentDescription = service.displayName,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = service.displayName,
                        color = AccentWhite,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                    Text(
                        text = if (isConnected) "Account Connected" else "Not Connected",
                        color = if (isConnected) Color(0xFF34D399) else TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            if (isConnected) {
                GlassCard(
                    preset = GlassPreset.SUBTLE,
                    padding = PaddingValues(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.1f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (!avatarUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = avatarUrl,
                                    contentDescription = "Avatar",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.Person,
                                    contentDescription = null,
                                    tint = AccentWhite,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = accountName,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                color = AccentWhite,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = accountDetail,
                                fontSize = 12.sp,
                                color = TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF10B981).copy(alpha = 0.15f),
                            border = BorderStroke(1.dp, Color(0xFF10B981).copy(alpha = 0.3f))
                        ) {
                            Text(
                                text = "Connected",
                                color = Color(0xFF34D399),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }

                val actionContentColor = if (accentColor.luminance() > 0.5f) Color.Black else Color.White
                GlassButton(
                    onClick = onSync,
                    enabled = !isSyncing,
                    isPrimary = true,
                    accentColor = accentColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(22.dp)
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = actionContentColor
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Syncing...",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = actionContentColor
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Sync,
                            contentDescription = null,
                            tint = actionContentColor,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Sync Library",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = actionContentColor
                        )
                    }
                }

                GlassButton(
                    onClick = onDisconnect,
                    preset = GlassPreset.SUBTLE,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(22.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Logout,
                        contentDescription = null,
                        tint = Color(0xFFF87171),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Disconnect ${service.displayName}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = Color(0xFFF87171)
                    )
                }
            } else {
                Text(
                    text = service.disconnectedDescription,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp
                    )
                )

                val connectContentColor = if (accentColor.luminance() > 0.5f) Color.Black else Color.White
                GlassButton(
                    onClick = onConnect,
                    isPrimary = true,
                    accentColor = accentColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                    shape = RoundedCornerShape(22.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Login,
                        contentDescription = null,
                        tint = connectContentColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Connect ${service.displayName}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp,
                        color = connectContentColor
                    )
                }
            }
        }
    }
}

@Composable
private fun SignOutServiceConfirmDialog(
    serviceName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        icon = Icons.AutoMirrored.Rounded.Logout,
        title = "Disconnect $serviceName?",
        confirmButton = {
            GlassButton(
                onClick = onConfirm,
                isPrimary = true,
                accentColor = Color(0xFFEF4444),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text("Disconnect", fontWeight = FontWeight.Bold, color = Color.White)
            }
        },
        dismissButton = {
            GlassButton(
                onClick = onDismiss,
                preset = GlassPreset.SUBTLE
            ) {
                Text("Cancel", color = TextSecondary)
            }
        }
    ) {
        Text(
            text = "Are you sure you want to disconnect your $serviceName account? Your local and downloaded music will remain safe.",
            color = TextSecondary,
            fontSize = 13.5.sp,
            lineHeight = 19.sp
        )
    }
}
