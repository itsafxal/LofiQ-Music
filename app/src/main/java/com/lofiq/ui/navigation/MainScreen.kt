package com.lofiq.ui.navigation

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lofiq.auth.AuthRepository
import com.lofiq.auth.UserAccount
import com.lofiq.feature.equalizer.AudioEffectsController
import com.lofiq.feature.equalizer.EqualizerScreen
import com.lofiq.feature.explore.ExploreScreen
import com.lofiq.feature.home.HomeScreen
import com.lofiq.feature.library.LibraryScreen
import com.lofiq.feature.local.LocalMusicScreen
import com.lofiq.feature.miniplayer.MiniPlayer
import com.lofiq.feature.player.FullPlayerSheet
import com.lofiq.feature.profile.ProfileScreen
import com.lofiq.feature.profile.ProfileViewModel
import com.lofiq.feature.search.SearchScreen
import com.lofiq.feature.developer.DeveloperScreen
import com.lofiq.feature.settings.AppIconStudioScreen
import com.lofiq.feature.settings.SeekbarStyleScreen
import com.lofiq.feature.settings.SettingsScreen
import com.lofiq.ui.backdrop.backdrops.layerBackdrop
import com.lofiq.ui.backdrop.backdrops.rememberLayerBackdrop
import com.lofiq.ui.components.AmbientAppAtmosphere
import com.lofiq.ui.components.LocalSongContextMenu
import com.lofiq.ui.components.LocalTrackDownloadManager
import com.lofiq.ui.components.SongContextMenuSheet
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.feature.sync.ListenTogetherBottomSheet
import com.lofiq.feature.sync.ListenTogetherMode
import com.lofiq.ui.components.glass.GlassButton
import com.lofiq.ui.components.glass.GlassDialog
import com.lofiq.ui.components.glass.GlassPreset
import com.lofiq.ui.theme.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Immutable
private data class MainVisualSettings(
    val performanceModeEnabled: Boolean = false,
    val liquidGlassEnabled: Boolean = false,
    val fullScreenArtworkEnabled: Boolean = false,
    val appIconTheme: com.lofiq.core.common.AppIconTheme = com.lofiq.core.common.AppIconTheme.PURPLE,
    val seekbarStyle: com.lofiq.core.model.SeekbarStyle = com.lofiq.core.model.SeekbarStyle.LOFIQ_WAVE,
    val activeBrandColor: Color = AccentWhite
)

@Composable
fun MainScreen(
    playbackEngine: PlaybackEngine,
    sleepTimerManager: com.lofiq.playback.timer.SleepTimerManager? = null,
    downloadManager: com.lofiq.data.download.TrackDownloadManager? = null,
    libraryRepository: com.lofiq.data.repository.LibraryRepository? = null,
    musicRepository: com.lofiq.data.repository.MusicRepository? = null,
    syncManager: com.lofiq.feature.sync.ListenTogetherManager? = null,
    appUpdateManager: com.lofiq.core.update.AppUpdateManager? = null,
    spotifyImportHelper: com.lofiq.data.spotify.SpotifyImportHelper? = null,
    databaseHealthTracker: com.lofiq.core.database.safety.DatabaseHealthTracker? = null,
    databaseRecoveryManager: com.lofiq.core.database.safety.DatabaseRecoveryManager? = null,
    festiveThemeManager: com.lofiq.core.theme.FestiveThemeManager? = null,
    pendingUpdatePrompt: Boolean = false,
    autoStartDownload: Boolean = false,
    onClearUpdateIntent: () -> Unit = {},
    profileViewModel: ProfileViewModel = hiltViewModel(),
    settingsViewModel: com.lofiq.feature.settings.SettingsViewModel = hiltViewModel(),
    onboardingViewModel: com.lofiq.feature.onboarding.MusicOnboardingViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val onboardingState by onboardingViewModel.uiState.collectAsStateWithLifecycle()
    var personalizationRevision by remember { mutableIntStateOf(0) }
    var personalizationUpdate by remember {
        mutableStateOf<Pair<Int, Pair<List<com.lofiq.feature.home.discovery.MusicLanguage>, List<String>>>?>(null)
    }
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route ?: NavScreen.HOME.route
    val adaptiveNavController = rememberAdaptiveNavigationController()
    val isTvDevice = LocalIsTvDevice.current
    LaunchedEffect(isTvDevice) {
        adaptiveNavController.updateTvMode(isTvDevice)
    }
    val isImeVisible = WindowInsets.ime.getBottom(density) > 0

    val completedImport by (spotifyImportHelper?.lastCompletedImport ?: remember { kotlinx.coroutines.flow.flowOf(null) }).collectAsState(initial = null)
    val currentSong by playbackEngine.currentSongFlow.collectAsState()
    val isPlaying by playbackEngine.isPlayingFlow.collectAsState()
    val connectivityState by playbackEngine.connectivityState.collectAsStateWithLifecycle()
    val isWaitingForNetwork by playbackEngine.isWaitingForNetworkFlow.collectAsStateWithLifecycle()
    val rawIsBuffering by playbackEngine.isBufferingFlow.collectAsStateWithLifecycle()
    val bufferingTrackKey by playbackEngine.currentTrackIdFlow.collectAsStateWithLifecycle()
    val bufferingGeneration by playbackEngine.playbackSessionGeneration.collectAsStateWithLifecycle()
    val bufferingOverlayController = remember(coroutineScope) {
        com.lofiq.ui.components.BufferingOverlayController(scope = coroutineScope)
    }
    DisposableEffect(bufferingOverlayController) {
        onDispose { bufferingOverlayController.dispose() }
    }
    LaunchedEffect(rawIsBuffering, bufferingTrackKey, bufferingGeneration) {
        bufferingOverlayController.onPlaybackSignal(
            isBuffering = rawIsBuffering,
            trackKey = bufferingTrackKey,
            generation = bufferingGeneration
        )
    }
    val bufferingUiState by bufferingOverlayController.state.collectAsStateWithLifecycle()
    val offlineActionPrompt by playbackEngine.offlineActionPrompt.collectAsStateWithLifecycle()
    var activeOfflineEpisodeShown by remember { mutableStateOf(false) }
    var isOfflineToastVisible by remember { mutableStateOf(false) }
    var openDownloadsSignal by remember { mutableIntStateOf(0) }
    val userAccount by profileViewModel.authRepository.userAccount.collectAsStateWithLifecycle(initialValue = UserAccount.GUEST)
    val visualSettingsFlow = remember(settingsViewModel) {
        settingsViewModel.uiState
            .map { state ->
                MainVisualSettings(
                    performanceModeEnabled = state.performanceModeEnabled,
                    liquidGlassEnabled = state.liquidGlassEnabled,
                    fullScreenArtworkEnabled = state.fullScreenArtworkEnabled,
                    appIconTheme = state.appIconTheme,
                    seekbarStyle = state.seekbarStyle,
                    activeBrandColor = state.activeBrandColor
                )
            }
            .distinctUntilChanged()
    }
    val settingsState by visualSettingsFlow.collectAsStateWithLifecycle(initialValue = MainVisualSettings())
    val festiveThemeEnabled by settingsViewModel.festiveThemeEnabled.collectAsStateWithLifecycle()
    val dismissedFestiveEventId by settingsViewModel.dismissedFestiveEventId.collectAsStateWithLifecycle()
    val rawFestiveTheme by (festiveThemeManager?.themeState
        ?: remember { kotlinx.coroutines.flow.MutableStateFlow(com.lofiq.core.theme.FestiveThemeState.NONE) })
        .collectAsStateWithLifecycle()
    val effectiveFestiveTheme = if (festiveThemeEnabled) {
        rawFestiveTheme
    } else {
        com.lofiq.core.theme.FestiveThemeState.NONE
    }
    var isFullPlayerVisible by remember { mutableStateOf(false) }
    var contextMenuSong by remember { mutableStateOf<com.lofiq.core.model.Song?>(null) }
    var showListenTogetherSheet by remember { mutableStateOf(false) }
    var listenTogetherInitialMode by remember { mutableStateOf(ListenTogetherMode.CHOICE) }
    val effectsController = playbackEngine.audioEffectsController
    val activeSyncManager = syncManager ?: remember { com.lofiq.feature.sync.ListenTogetherManager(com.lofiq.core.common.DefaultDispatcherProvider()) }

    // Automatic In-App Update Checking State on Launch
    var updateInfo by remember { mutableStateOf<com.lofiq.core.update.UpdateInfo?>(null) }
    var isDownloadingUpdate by remember { mutableStateOf(false) }
    var updateDownloadProgress by remember { mutableFloatStateOf(0f) }
    var isUpdateDialogVisible by remember { mutableStateOf(false) }
    val playbackErrorSnackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(playbackEngine) {
        playbackEngine.playbackErrorFlow.collect { errorMsg ->
            // Avoid showing repeated Retry error snackbars while device lacks validated internet
            if (!playbackEngine.isOnlineNow()) {
                return@collect
            }
            playbackErrorSnackbarHostState.currentSnackbarData?.dismiss()
            val result = playbackErrorSnackbarHostState.showSnackbar(
                message = errorMsg,
                actionLabel = "Retry",
                withDismissAction = true,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                playbackEngine.retryCurrentTrack()
            }
        }
    }

    // Immediate offline warning popup (~3.5s auto-dismiss, once per outage episode) & cleanup on reconnect
    val rawConnectivityStatus = connectivityState.status
    LaunchedEffect(rawConnectivityStatus) {
        when (rawConnectivityStatus) {
            com.lofiq.core.common.NetworkConnectivityStatus.OFFLINE,
            com.lofiq.core.common.NetworkConnectivityStatus.LIMITED_UNVALIDATED -> {
                if (!activeOfflineEpisodeShown) {
                    activeOfflineEpisodeShown = true
                    isOfflineToastVisible = true
                    kotlinx.coroutines.delay(3_500L)
                    isOfflineToastVisible = false
                }
            }
            com.lofiq.core.common.NetworkConnectivityStatus.ONLINE,
            com.lofiq.core.common.NetworkConnectivityStatus.RECONNECTED -> {
                activeOfflineEpisodeShown = false
                isOfflineToastVisible = false
                playbackErrorSnackbarHostState.currentSnackbarData?.dismiss()
            }
            com.lofiq.core.common.NetworkConnectivityStatus.SWITCHING -> Unit
        }
    }

    var lastUpdateCheckMs by remember { mutableStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current

    LaunchedEffect(Unit) {
        if (appUpdateManager != null) {
            lastUpdateCheckMs = System.currentTimeMillis()
            val result = appUpdateManager.checkForUpdateAndNotify(context)
            result.onSuccess { info ->
                if (info.hasUpdate && appUpdateManager.shouldPromptAutomaticUpdate(context, info)) {
                    updateInfo = info
                }
            }
        }
    }

    // Re-check for updates on foreground return (debounced 5 min) so running instances detect new releases promptly
    DisposableEffect(lifecycleOwner, appUpdateManager) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                festiveThemeManager?.refreshOnForegroundResume()
                if (appUpdateManager != null) {
                    val now = System.currentTimeMillis()
                    if (now - lastUpdateCheckMs >= 5 * 60 * 1000L) {
                        lastUpdateCheckMs = now
                        coroutineScope.launch {
                            appUpdateManager.checkForUpdateAndNotify(context).onSuccess { info ->
                                if (info.hasUpdate &&
                                    updateInfo == null &&
                                    appUpdateManager.shouldPromptAutomaticUpdate(context, info, isResumeCheck = true)
                                ) {
                                    updateInfo = info
                                }
                            }
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Surface live FCM / background worker update detections immediately while app is open
    val liveDetectedUpdate by (appUpdateManager?.liveUpdateFlow?.collectAsStateWithLifecycle()
        ?: remember { mutableStateOf(null) })
    LaunchedEffect(liveDetectedUpdate) {
        val detected = liveDetectedUpdate
        if (detected != null && detected.hasUpdate && appUpdateManager != null && updateInfo == null) {
            if (appUpdateManager.shouldPromptAutomaticUpdate(context, detected, isResumeCheck = true)) {
                updateInfo = detected
            }
        }
    }

    LaunchedEffect(pendingUpdatePrompt, autoStartDownload) {
        if (pendingUpdatePrompt && appUpdateManager != null) {
            val currentInfo = updateInfo
            if (currentInfo != null && currentInfo.hasUpdate) {
                if (autoStartDownload && !isDownloadingUpdate) {
                    isDownloadingUpdate = true
                    updateDownloadProgress = 0f
                    coroutineScope.launch {
                        val result = appUpdateManager.downloadApk(
                            context = context,
                            apkUrl = currentInfo.apkUrl,
                            expectedChecksum = currentInfo.checksum,
                            endpointType = currentInfo.resolvedEndpoint
                        ) { progress ->
                            updateDownloadProgress = progress
                        }
                        result.onSuccess { file ->
                            isDownloadingUpdate = false
                            updateInfo = null
                            appUpdateManager.dismissUpdateNotification(context)
                            appUpdateManager.clearDismissedUpdate(context)
                            appUpdateManager.installApk(context, file).onFailure { err ->
                                Toast.makeText(context, err.message ?: "Installation aborted", Toast.LENGTH_LONG).show()
                            }
                        }.onFailure {
                            isDownloadingUpdate = false
                            Toast.makeText(context, "Download failed: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } else {
                val result = appUpdateManager.checkForUpdate(context)
                result.onSuccess { info ->
                    if (info.hasUpdate) {
                        updateInfo = info
                        if (autoStartDownload && !isDownloadingUpdate) {
                            isDownloadingUpdate = true
                            updateDownloadProgress = 0f
                            coroutineScope.launch {
                                val downloadResult = appUpdateManager.downloadApk(
                                    context = context,
                                    apkUrl = info.apkUrl,
                                    expectedChecksum = info.checksum,
                                    endpointType = info.resolvedEndpoint
                                ) { progress ->
                                    updateDownloadProgress = progress
                                }
                                downloadResult.onSuccess { file ->
                                    isDownloadingUpdate = false
                                    updateInfo = null
                                    appUpdateManager.dismissUpdateNotification(context)
                                    appUpdateManager.clearDismissedUpdate(context)
                                    appUpdateManager.installApk(context, file).onFailure { err ->
                                        Toast.makeText(context, err.message ?: "Installation aborted", Toast.LENGTH_LONG).show()
                                    }
                                }.onFailure {
                                    isDownloadingUpdate = false
                                    Toast.makeText(context, "Download failed: ${it.message}", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }
            onClearUpdateIntent()
        }
    }

    LaunchedEffect(playbackEngine, activeSyncManager) {
        activeSyncManager.attachPlaybackEngine(playbackEngine)
    }

    LaunchedEffect(currentSong) {
        if (currentSong == null) {
            isFullPlayerVisible = false
        }
    }

    LaunchedEffect(currentRoute, isFullPlayerVisible, isImeVisible) {
        adaptiveNavController.updateEnvironment(
            route = currentRoute,
            fullPlayerVisible = isFullPlayerVisible,
            imeVisible = isImeVisible
        )
    }

    BackHandler(enabled = isFullPlayerVisible) {
        isFullPlayerVisible = false
    }

    LaunchedEffect(currentSong?.id) {
        val sessionId = playbackEngine.activePlayer.audioSessionId
        if (sessionId != 0) {
            effectsController.setActiveSlot(playbackEngine.isSlotAActiveNow(), sessionId)
        }
    }

    var isAppForegroundStarted by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> isAppForegroundStarted = true
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_PAUSE -> isAppForegroundStarted = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isReducedMotion = remember(context) { isReducedMotionPreferred(context) }
    val isLowSpecDevice = remember { com.lofiq.core.common.DevicePerformanceManager.isLowSpecDevice(context) }
    val effectivePerformanceMode = settingsState.performanceModeEnabled || isLowSpecDevice
    val effectiveLiquidGlass = !settingsState.performanceModeEnabled && settingsState.liquidGlassEnabled && !isLowSpecDevice
    val shouldRecordAppBackdrop = isAppForegroundStarted && effectiveLiquidGlass && isGlassRenderEffectSupported() && !isFullPlayerVisible
    val appBackdropDraw: androidx.compose.ui.graphics.drawscope.ContentDrawScope.() -> Unit = remember {
        {
            drawRect(BackgroundBlack)
            drawContent()
        }
    }
    val appBackdrop = rememberLayerBackdrop(onDraw = appBackdropDraw)

    LaunchedEffect(isAppForegroundStarted) {
        bufferingOverlayController.onForegroundChanged(isAppForegroundStarted)
    }
    var hasSeenInitialRoute by remember { mutableStateOf(false) }
    LaunchedEffect(currentRoute) {
        if (hasSeenInitialRoute) {
            bufferingOverlayController.onTransientInteraction("route_navigation")
        } else {
            hasSeenInitialRoute = true
        }
    }
    var hasSeenInitialIme by remember { mutableStateOf(false) }
    LaunchedEffect(isImeVisible) {
        if (hasSeenInitialIme) {
            bufferingOverlayController.onTransientInteraction(if (isImeVisible) "keyboard_open" else "keyboard_close")
        } else {
            hasSeenInitialIme = true
        }
    }
    var hasSeenInitialFullPlayer by remember { mutableStateOf(false) }
    LaunchedEffect(isFullPlayerVisible) {
        if (hasSeenInitialFullPlayer) {
            bufferingOverlayController.onTransientInteraction("full_player_toggle")
        } else {
            hasSeenInitialFullPlayer = true
        }
    }
    val bufferingNestedScrollConnection = remember(bufferingOverlayController) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(
                available: androidx.compose.ui.geometry.Offset,
                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource
            ): androidx.compose.ui.geometry.Offset {
                if (available.x != 0f || available.y != 0f) {
                    bufferingOverlayController.onTransientInteraction("nested_scroll")
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }

            override suspend fun onPreFling(
                available: androidx.compose.ui.unit.Velocity
            ): androidx.compose.ui.unit.Velocity {
                if (available.x != 0f || available.y != 0f) {
                    bufferingOverlayController.onContinuousInteractionStarted("scroll_fling")
                }
                return androidx.compose.ui.unit.Velocity.Zero
            }

            override suspend fun onPostFling(
                consumed: androidx.compose.ui.unit.Velocity,
                available: androidx.compose.ui.unit.Velocity
            ): androidx.compose.ui.unit.Velocity {
                bufferingOverlayController.onContinuousInteractionEnded("scroll_fling")
                return androidx.compose.ui.unit.Velocity.Zero
            }
        }
    }

    CompositionLocalProvider(
        LocalLiquidGlassEnabled provides effectiveLiquidGlass,
        LocalFullScreenArtworkEnabled provides settingsState.fullScreenArtworkEnabled,
        LocalAppIconTheme provides settingsState.appIconTheme,
        LocalBrandColor provides AccentWhite,
        com.lofiq.core.theme.LocalFestiveTheme provides effectiveFestiveTheme,
        LocalSeekbarStyle provides settingsState.seekbarStyle,
        LocalPerformanceModeEnabled provides effectivePerformanceMode,
        LocalReducedMotionEnabled provides isReducedMotion,
        LocalAppBackdrop provides appBackdrop,
        LocalSongContextMenu provides { song -> contextMenuSong = song },
        LocalTrackDownloadManager provides downloadManager,
        LocalAdaptiveNavController provides adaptiveNavController,
        com.lofiq.ui.components.LocalBufferingInteractionReporter provides { reason ->
            bufferingOverlayController.onTransientInteraction(reason)
        }
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(BackgroundBlack)
                .pointerInput(bufferingOverlayController) {
                    awaitPointerEventScope {
                        var pointerCurrentlyDown = false
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val anyPressed = event.changes.any { it.pressed }
                            if (anyPressed) {
                                if (!pointerCurrentlyDown) {
                                    pointerCurrentlyDown = true
                                    bufferingOverlayController.onContinuousInteractionStarted("pointer_touch")
                                } else if (event.changes.any { it.position != it.previousPosition }) {
                                    bufferingOverlayController.onTransientInteraction("pointer_move")
                                }
                            } else if (pointerCurrentlyDown) {
                                pointerCurrentlyDown = false
                                bufferingOverlayController.onContinuousInteractionEnded("pointer_touch")
                            }
                        }
                    }
                }
        ) {
        val isOnboardingVisible = onboardingState.gateState == com.lofiq.feature.onboarding.OnboardingGateState.SHOW_ONBOARDING
        var fullPlayerAccentColor by remember { mutableStateOf<Color?>(null) }
        LaunchedEffect(isFullPlayerVisible, currentSong?.id) {
            if (!isFullPlayerVisible || currentSong == null) {
                fullPlayerAccentColor = null
            }
        }
        val showCenteredRhythmPulse = bufferingUiState.showCenteredPulse && !isOnboardingVisible
        val supportsRenderEffectBlur = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
        val bufferingBlurTarget = com.lofiq.ui.components.computeBufferingBlurTargetDp(
            isBuffering = showCenteredRhythmPulse,
            supportsRenderEffectBlur = supportsRenderEffectBlur,
            reduceMotion = effectivePerformanceMode || isReducedMotion
        )
        val updateModalBlurTarget = if (
            isUpdateDialogVisible &&
            !effectivePerformanceMode &&
            !isReducedMotion &&
            supportsRenderEffectBlur
        ) {
            12.dp
        } else {
            0.dp
        }
        val targetBufferingBlur = if (updateModalBlurTarget > bufferingBlurTarget) {
            updateModalBlurTarget
        } else {
            bufferingBlurTarget
        }
        val animatedBufferingBlurState = animateDpAsState(
            targetValue = targetBufferingBlur,
            animationSpec = tween(durationMillis = if (targetBufferingBlur > 0.dp) 260 else 150),
            label = "bufferingBackdropBlur"
        )
        val veilAlphaState = animateFloatAsState(
            targetValue = when {
                !showCenteredRhythmPulse -> 0f
                targetBufferingBlur > 0.dp -> 0.08f
                else -> 0.16f
            },
            animationSpec = tween(durationMillis = if (showCenteredRhythmPulse) 240 else 140),
            label = "rhythmPulseVeilAlpha"
        )
        val onboardingBlurTarget = if (
            isOnboardingVisible &&
            !effectivePerformanceMode &&
            supportsRenderEffectBlur
        ) {
            18.dp
        } else {
            0.dp
        }
        // Keep static onboarding blur via Modifier.blur when onboarding modal is open, and drive dynamic
        // buffering blur strictly inside graphicsLayer so blur ramp causes 0 MainScreen recompositions.
        val backgroundBlurModifier = when {
            onboardingBlurTarget > 0.dp -> Modifier.blur(
                radius = onboardingBlurTarget,
                edgeTreatment = BlurredEdgeTreatment.Unbounded
            )
            supportsRenderEffectBlur -> Modifier.graphicsLayer {
                val radiusPx = animatedBufferingBlurState.value.toPx()
                renderEffect = if (radiusPx > 0.5f) {
                    android.graphics.RenderEffect.createBlurEffect(
                        radiusPx,
                        radiusPx,
                        android.graphics.Shader.TileMode.DECAL
                    ).asComposeRenderEffect()
                } else {
                    null
                }
            }
            else -> Modifier
        }

        val focusManager = LocalFocusManager.current
        val keyboardController = LocalSoftwareKeyboardController.current
        val isModalOrPlayerCoveringBackground = isFullPlayerVisible || isOnboardingVisible || isUpdateDialogVisible || showListenTogetherSheet
        LaunchedEffect(isModalOrPlayerCoveringBackground) {
            if (isModalOrPlayerCoveringBackground) {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
            }
        }

        // Shared Level A Backdrop Source: Ambient atmosphere + primary page content (never wraps floating overlays)
        @OptIn(ExperimentalComposeUiApi::class)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (shouldRecordAppBackdrop) Modifier.layerBackdrop(appBackdrop) else Modifier
                )
                .then(
                    if (isModalOrPlayerCoveringBackground) {
                        Modifier
                            .clearAndSetSemantics {}
                            .focusGroup()
                            .focusProperties {
                                canFocus = false
                                @Suppress("DEPRECATION")
                                enter = { FocusRequester.Cancel }
                            }
                    } else {
                        Modifier
                    }
                )
                .then(backgroundBlurModifier)
        ) {
        // Dynamic Atmospheric Song Theme Backdrop (paused cleanly when Full Player covers viewport or app stops)
        AmbientAppAtmosphere(
            currentSong = currentSong,
            isActive = !isFullPlayerVisible && isAppForegroundStarted
        )

        // Subtle Remote-Config / Date-Driven Festive Atmosphere Layer across all tabs & refracted by Liquid Glass
        com.lofiq.ui.components.FestiveAtmosphereOverlay(
            festiveTheme = effectiveFestiveTheme,
            isActive = !isFullPlayerVisible && !isOnboardingVisible && isAppForegroundStarted
        )

        val renderMainNavHost: @Composable (Modifier) -> Unit = { navHostModifier ->
            // Fullscreen edge-to-edge content: screens scroll seamlessly behind floating controls on mobile,
            // or dock inside the Desktop-style workspace beside the Sidebar & Bottom Bar on Android TV.
            NavHost(
                navController = navController,
                startDestination = NavScreen.HOME.route,
                modifier = navHostModifier
                    .nestedScroll(bufferingNestedScrollConnection)
                    .nestedScroll(adaptiveNavController.nestedScrollConnection),
            enterTransition = {
                val fromRoute = initialState.destination.route
                val toRoute = targetState.destination.route
                val tabOrder = listOf(NavScreen.HOME.route, NavScreen.LIBRARY.route, NavScreen.SEARCH.route, NavScreen.PROFILE.route)
                val fromIdx = tabOrder.indexOf(fromRoute)
                val toIdx = tabOrder.indexOf(toRoute)

                if (effectivePerformanceMode) {
                    fadeIn(animationSpec = tween(120))
                } else if (fromIdx != -1 && toIdx != -1) {
                    if (toIdx > fromIdx) {
                        fadeIn(animationSpec = tween(220, easing = LinearOutSlowInEasing)) +
                            slideInHorizontally(animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy)) { (it * 0.08f).toInt() }
                    } else {
                        fadeIn(animationSpec = tween(220, easing = LinearOutSlowInEasing)) +
                            slideInHorizontally(animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy)) { (-it * 0.08f).toInt() }
                    }
                } else {
                    fadeIn(animationSpec = tween(200)) +
                        slideInVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy)) { (it * 0.06f).toInt() }
                }
            },
            exitTransition = {
                val fromRoute = initialState.destination.route
                val toRoute = targetState.destination.route
                val tabOrder = listOf(NavScreen.HOME.route, NavScreen.LIBRARY.route, NavScreen.SEARCH.route, NavScreen.PROFILE.route)
                val fromIdx = tabOrder.indexOf(fromRoute)
                val toIdx = tabOrder.indexOf(toRoute)

                if (effectivePerformanceMode) {
                    fadeOut(animationSpec = tween(100))
                } else if (fromIdx != -1 && toIdx != -1) {
                    if (toIdx > fromIdx) {
                        fadeOut(animationSpec = tween(180, easing = FastOutLinearInEasing)) +
                            slideOutHorizontally(animationSpec = tween(180, easing = FastOutLinearInEasing)) { (-it * 0.08f).toInt() }
                    } else {
                        fadeOut(animationSpec = tween(180, easing = FastOutLinearInEasing)) +
                            slideOutHorizontally(animationSpec = tween(180, easing = FastOutLinearInEasing)) { (it * 0.08f).toInt() }
                    }
                } else {
                    fadeOut(animationSpec = tween(160)) +
                        slideOutVertically(animationSpec = tween(160)) { (-it * 0.06f).toInt() }
                }
            },
            popEnterTransition = {
                if (effectivePerformanceMode) {
                    fadeIn(animationSpec = tween(120))
                } else {
                    fadeIn(animationSpec = tween(200)) +
                        slideInVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioNoBouncy)) { (-it * 0.06f).toInt() }
                }
            },
            popExitTransition = {
                if (effectivePerformanceMode) {
                    fadeOut(animationSpec = tween(100))
                } else {
                    fadeOut(animationSpec = tween(160)) +
                        slideOutVertically(animationSpec = tween(160)) { (it * 0.06f).toInt() }
                }
            }
        ) {
            composable(NavScreen.HOME.route) {
                HomeScreen(
                    onNavigateToSearch = {
                        navController.navigate(NavScreen.SEARCH.route)
                    },
                    onNavigateToSettings = {
                        navController.navigate("settings")
                    },
                    onOpenListenTogether = {
                        listenTogetherInitialMode = ListenTogetherMode.JOIN
                        showListenTogetherSheet = true
                    },
                    onNavigateToDownloads = {
                        openDownloadsSignal++
                        navController.navigate(NavScreen.LIBRARY.route) {
                            popUpTo(NavScreen.HOME.route) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    },
                    onNavigateToLocalMusic = {
                        navController.navigate("local_music")
                    },
                    personalizationUpdate = personalizationUpdate,
                    dismissedFestiveEventId = dismissedFestiveEventId,
                    onDismissFestiveBanner = { eventId ->
                        settingsViewModel.dismissFestiveBanner(eventId)
                    }
                )
            }
            composable(NavScreen.LIBRARY.route) {
                LibraryScreen(
                    onNavigateToLocalMusic = {
                        navController.navigate("local_music")
                    },
                    onNavigateToSettings = {
                        navController.navigate("settings")
                    },
                    openDownloadsSignal = openDownloadsSignal
                )
            }
            composable(NavScreen.SEARCH.route) {
                SearchScreen(
                    onSongPlay = { isFullPlayerVisible = true }
                )
            }
            composable(NavScreen.PROFILE.route) {
                ProfileScreen(
                    onNavigateBack = {
                        val popped = navController.popBackStack(NavScreen.HOME.route, inclusive = false)
                        if (!popped) {
                            navController.popBackStack()
                        }
                    },
                    onNavigateToEqualizer = { navController.navigate("equalizer") },
                    onNavigateToLocalMusic = { navController.navigate("local_music") },
                    onNavigateToAppearance = { navController.navigate("app_icon_theme") },
                    onNavigateToDeveloper = { navController.navigate("developer") },
                    hasActiveSong = currentSong != null,
                    viewModel = settingsViewModel,
                    renderUpdateDialog = false
                )
            }
            composable("explore") {
                ExploreScreen(
                    onNavigateToSettings = {
                        navController.navigate("settings")
                    }
                )
            }
            composable(
                route = "search_query/{query}",
                arguments = listOf(navArgument("query") { type = NavType.StringType })
            ) { backStackEntry ->
                val query = backStackEntry.arguments?.getString("query").orEmpty()
                SearchScreen(
                    initialQuery = query,
                    onSongPlay = { isFullPlayerVisible = true }
                )
            }
            composable("settings") {
                SettingsScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToEqualizer = { navController.navigate("equalizer") },
                    onNavigateToLocalMusic = { navController.navigate("local_music") },
                    onNavigateToAppearance = { navController.navigate("app_icon_theme") },
                    onNavigateToSeekbarStyle = { navController.navigate("seekbar_style") },
                    onNavigateToMusicPreferences = { navController.navigate("music_preferences") },
                    onNavigateToDeveloper = { navController.navigate("developer") },
                    hasActiveSong = currentSong != null,
                    viewModel = settingsViewModel,
                    renderUpdateDialog = false
                )
            }
            composable("music_preferences") {
                com.lofiq.feature.onboarding.MusicPreferencesScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onPreferencesSaved = { langs, artists ->
                        val nextRev = ++personalizationRevision
                        personalizationUpdate = nextRev to (langs to artists)
                    },
                    viewModel = onboardingViewModel
                )
            }
            composable("developer") {
                DeveloperScreen(
                    onNavigateBack = { navController.popBackStack() },
                    hasActiveSong = currentSong != null
                )
            }
            composable("seekbar_style") {
                SeekbarStyleScreen(
                    onNavigateBack = { navController.popBackStack() },
                    viewModel = settingsViewModel
                )
            }
            composable("app_icon_theme") {
                AppIconStudioScreen(
                    onNavigateBack = { navController.popBackStack() },
                    hasActiveSong = currentSong != null,
                    viewModel = settingsViewModel
                )
            }
            composable("equalizer") {
                EqualizerScreen(
                    effectsController = effectsController,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable("local_music") {
                LocalMusicScreen(
                    playbackEngine = playbackEngine,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
        }
        }

        if (isTvDevice) {
            val sidebarFocusRequester = remember { FocusRequester() }
            val contentFocusRequester = remember { FocusRequester() }
            val miniPlayerFocusRequester = remember { FocusRequester() }
            val isTvCompleted = onboardingState.gateState == com.lofiq.feature.onboarding.OnboardingGateState.COMPLETED
            val hasTvMiniPlayer = isTvCompleted && currentSong != null && !isFullPlayerVisible

            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (isTvCompleted) {
                        TvDesktopSidebar(
                            currentRoute = currentRoute,
                            sidebarFocusRequester = sidebarFocusRequester,
                            contentFocusRequester = contentFocusRequester,
                            miniPlayerFocusRequester = miniPlayerFocusRequester,
                            hasMiniPlayer = hasTvMiniPlayer,
                            onSelectRoute = { targetRoute ->
                                if (targetRoute == NavScreen.HOME.route) {
                                    val onHomeRoot = currentRoute == NavScreen.HOME.route &&
                                        !adaptiveNavController.hasCompactLock("home_detail")
                                    adaptiveNavController.onHomeButtonActivated(isCurrentlyOnHomeRoot = onHomeRoot)
                                    if (currentRoute != NavScreen.HOME.route) {
                                        navController.navigate(NavScreen.HOME.route) {
                                            popUpTo(navController.graph.findStartDestination().id) {
                                                inclusive = false
                                                saveState = false
                                            }
                                            launchSingleTop = true
                                            restoreState = false
                                        }
                                        navController.popBackStack(NavScreen.HOME.route, inclusive = false)
                                    }
                                } else if (currentRoute != targetRoute) {
                                    navController.navigate(targetRoute) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                }
                            }
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .focusRequester(contentFocusRequester)
                            .focusGroup()
                            .focusProperties {
                                if (isTvCompleted) {
                                    left = sidebarFocusRequester
                                }
                            }
                    ) {
                        renderMainNavHost(Modifier.fillMaxSize())
                    }
                }

                if (hasTvMiniPlayer) {
                    TvDesktopBottomPlayerBar(
                        playbackEngine = playbackEngine,
                        contentFocusRequester = contentFocusRequester,
                        sidebarFocusRequester = sidebarFocusRequester,
                        miniPlayerFocusRequester = miniPlayerFocusRequester,
                        onOpenFullPlayer = { isFullPlayerVisible = true },
                        onDismissSession = {
                            val isSyncConnected = activeSyncManager.syncState.value is com.lofiq.feature.sync.ListenTogetherState.Connected
                            if (isSyncConnected) {
                                activeSyncManager.leaveRoom()
                            }
                            playbackEngine.stop()
                        }
                    )
                }
            }
        } else {
            renderMainNavHost(Modifier.fillMaxSize())
        }
        } // End Shared Level A Backdrop Source

        // Shared Adaptive Liquid Glass Bottom Controls (mobile phones/tablets only; TV uses TvDesktopShell)
        if (!isTvDevice && onboardingState.gateState == com.lofiq.feature.onboarding.OnboardingGateState.COMPLETED) {
            AdaptiveBottomControlsOverlay(
                adaptiveNavController = adaptiveNavController,
                navController = navController,
                currentRoute = currentRoute,
                hasActiveSong = currentSong != null,
                isFullPlayerVisible = isFullPlayerVisible,
                effectivePerformanceMode = effectivePerformanceMode,
                userAvatarUrl = userAccount.avatarUrl,
                isLoggedIn = userAccount.isLoggedIn,
                playbackEngine = playbackEngine,
                activeSyncManager = activeSyncManager,
                onExpandFullPlayer = { isFullPlayerVisible = true },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
            )
        }

        // First-launch Mandatory Centered Liquid Glass Music Preferences Modal (bootstraps legacy multi-language users)
        if (onboardingState.gateState == com.lofiq.feature.onboarding.OnboardingGateState.CHECKING) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(BackgroundBlack.copy(alpha = 0.72f))
            )
        }
        AnimatedVisibility(
            visible = isOnboardingVisible,
            enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.95f, animationSpec = tween(220)),
            exit = fadeOut(tween(180)) + scaleOut(targetScale = 0.96f, animationSpec = tween(180))
        ) {
            com.lofiq.feature.onboarding.MusicOnboardingScreen(
                onFinished = { langs, artists ->
                    val nextRev = ++personalizationRevision
                    personalizationUpdate = nextRev to (langs to artists)
                },
                viewModel = onboardingViewModel
            )
        }

        // Animated Fullscreen Player Overlay with fluid spring physics & shared-element feel
        AnimatedVisibility(
            visible = isFullPlayerVisible && currentSong != null,
            enter = when {
                isReducedMotion -> EnterTransition.None
                effectivePerformanceMode -> slideInVertically(initialOffsetY = { it }, animationSpec = tween(240)) + fadeIn(tween(200))
                else -> slideInVertically(
                    initialOffsetY = { it },
                    animationSpec = spring(dampingRatio = 0.85f, stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow)
                ) + fadeIn(tween(260))
            },
            exit = when {
                isReducedMotion -> ExitTransition.None
                effectivePerformanceMode -> slideOutVertically(targetOffsetY = { it }, animationSpec = tween(180)) + fadeOut(tween(150))
                else -> slideOutVertically(
                    targetOffsetY = { it },
                    animationSpec = spring(dampingRatio = 0.95f, stiffness = androidx.compose.animation.core.Spring.StiffnessMedium)
                ) + fadeOut(tween(220))
            }
        ) {
            val fullPlayerBlurModifier = if (supportsRenderEffectBlur) {
                Modifier.graphicsLayer {
                    val radiusPx = animatedBufferingBlurState.value.toPx()
                    clip = radiusPx > 0.5f
                    renderEffect = if (radiusPx > 0.5f) {
                        android.graphics.RenderEffect.createBlurEffect(
                            radiusPx,
                            radiusPx,
                            android.graphics.Shader.TileMode.CLAMP
                        ).asComposeRenderEffect()
                    } else {
                        null
                    }
                }
            } else {
                Modifier
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(bufferingNestedScrollConnection)
                    .then(fullPlayerBlurModifier)
            ) {
                FullPlayerSheet(
                    playbackEngine = playbackEngine,
                    sleepTimerManager = sleepTimerManager,
                    effectsController = effectsController,
                    downloadManager = downloadManager,
                    libraryRepository = libraryRepository,
                    musicRepository = musicRepository,
                    syncManager = activeSyncManager,
                    seekbarStyle = settingsState.seekbarStyle,
                    onSeekbarStyleChange = { settingsViewModel.setSeekbarStyle(it) },
                    onOpenEqualizer = {
                        isFullPlayerVisible = false
                        navController.navigate("equalizer")
                    },
                    onActiveAccentColorChange = { fullPlayerAccentColor = it },
                    onDismiss = { isFullPlayerVisible = false }
                )
            }
        }

        // Smooth non-blocking contrast veil & single centered Rhythm Pulse indicator across all screens + Full Player
        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val alpha = veilAlphaState.value
                    if (alpha > 0.002f) {
                        drawRect(Color.Black.copy(alpha = alpha))
                    }
                }
        )

        com.lofiq.ui.components.RhythmPulseIndicator(
            visible = showCenteredRhythmPulse,
            accentColor = if (isFullPlayerVisible) {
                fullPlayerAccentColor ?: settingsState.activeBrandColor
            } else {
                settingsState.activeBrandColor
            },
            floatingLevelA = effectiveLiquidGlass && isGlassRenderEffectSupported() && !isFullPlayerVisible,
            modifier = Modifier.align(Alignment.Center)
        )

        // Listen Together Bottom Sheet (Triggered from Quick Pill or Other Entry Points)
        if (showListenTogetherSheet) {
            ListenTogetherBottomSheet(
                syncManager = activeSyncManager,
                initialMode = listenTogetherInitialMode,
                onDismiss = { showListenTogetherSheet = false }
            )
        }

        // Unified Official Black Liquid Glass In-App Update Dialog Host (Launch + Settings/Profile checks)
        GlobalUpdateDialogHost(
            launchUpdateInfo = updateInfo,
            isLaunchDownloading = isDownloadingUpdate,
            launchDownloadProgress = updateDownloadProgress,
            isPlaying = isPlaying,
            accentColor = settingsState.activeBrandColor,
            appUpdateManager = appUpdateManager,
            settingsViewModel = settingsViewModel,
            onVisibilityChanged = { visible -> isUpdateDialogVisible = visible },
            onStartLaunchDownload = { update ->
                if (appUpdateManager != null) {
                    val isPlayStore = appUpdateManager.isInstalledViaGooglePlay(context)
                    if (isPlayStore) {
                        appUpdateManager.openGooglePlayStore(context)
                        updateInfo = null
                    } else {
                        isDownloadingUpdate = true
                        updateDownloadProgress = 0f
                        coroutineScope.launch {
                            val result = appUpdateManager.downloadApk(
                                context = context,
                                apkUrl = update.apkUrl,
                                expectedChecksum = update.checksum,
                                endpointType = update.resolvedEndpoint
                            ) { progress ->
                                updateDownloadProgress = progress
                            }
                            result.onSuccess { file ->
                                isDownloadingUpdate = false
                                updateInfo = null
                                appUpdateManager.dismissUpdateNotification(context)
                                appUpdateManager.clearDismissedUpdate(context)
                                appUpdateManager.installApk(context, file).onFailure { err ->
                                    Toast.makeText(context, err.message ?: "Installation aborted", Toast.LENGTH_LONG).show()
                                }
                            }.onFailure {
                                isDownloadingUpdate = false
                                Toast.makeText(context, "Download failed: ${it.message}", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            },
            onDismissLaunchUpdate = { update ->
                appUpdateManager?.markUpdateDismissed(context, update.versionName, update.versionCode)
                appUpdateManager?.clearLiveUpdatePrompt()
                updateInfo = null
            }
        )

        // Global Celebration Pop-up when Background Playlist Import Completes
        if (completedImport != null) {
            val success = completedImport!!
            com.lofiq.feature.spotify.PlaylistImportSuccessDialog(
                playlistName = success.playlistName,
                importedCount = success.importedCount,
                onDismiss = {
                    spotifyImportHelper?.clearCompletedImport()
                    spotifyImportHelper?.resetImportStatus()
                },
                onOpenPlaylist = {
                    spotifyImportHelper?.clearCompletedImport()
                    spotifyImportHelper?.resetImportStatus()
                    navController.navigate(NavScreen.LIBRARY.route) {
                        popUpTo(NavScreen.HOME.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            )
        }
        // Global Compact Animated Liquid Glass Offline Warning (~3.5s) / Back Online Popup + Subtle Offline Pill
        val status = connectivityState.status
        val isOfflineOrLimited = status == com.lofiq.core.common.NetworkConnectivityStatus.OFFLINE ||
            status == com.lofiq.core.common.NetworkConnectivityStatus.LIMITED_UNVALIDATED
        val isReconnectedNotice = status == com.lofiq.core.common.NetworkConnectivityStatus.RECONNECTED
        val showTransientPopup = !isOnboardingVisible && (isOfflineToastVisible || isReconnectedNotice)
        val showSubtleOfflinePill = !isOnboardingVisible &&
            !showTransientPopup &&
            (isWaitingForNetwork || (isOfflineOrLimited && !isFullPlayerVisible && currentRoute != "settings"))

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            com.lofiq.ui.components.NetworkConnectivityBanner(
                visible = showTransientPopup,
                status = status,
                isWaitingForPlaybackRecovery = isWaitingForNetwork && !isReconnectedNotice,
                floatingLevelA = effectiveLiquidGlass && isGlassRenderEffectSupported() && !isFullPlayerVisible,
                compactMode = true,
                onRetry = {
                    val updated = playbackEngine.refreshConnectivityState()
                    if (updated.isOnlineAndValidated) {
                        playbackEngine.retryPendingNetworkRecovery(forceImmediate = true)
                    }
                },
                onListenOffline = {
                    isOfflineToastVisible = false
                    isFullPlayerVisible = false
                    openDownloadsSignal++
                    navController.navigate(NavScreen.LIBRARY.route) {
                        popUpTo(NavScreen.HOME.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onOpenInternetSettings = {
                    com.lofiq.core.common.NetworkConnectivityUiHelper.openInternetSettings(context)
                },
                onDismiss = {
                    if (isReconnectedNotice) {
                        playbackEngine.acknowledgeReconnectedNotice()
                    } else {
                        isOfflineToastVisible = false
                    }
                }
            )

            com.lofiq.ui.components.PersistentOfflineIndicatorPill(
                visible = showSubtleOfflinePill,
                isWaitingForPlaybackRecovery = isWaitingForNetwork,
                floatingLevelA = effectiveLiquidGlass && isGlassRenderEffectSupported() && !isFullPlayerVisible,
                onClick = {
                    if (isWaitingForNetwork) {
                        val updated = playbackEngine.refreshConnectivityState()
                        if (updated.isOnlineAndValidated) {
                            playbackEngine.retryPendingNetworkRecovery(forceImmediate = true)
                        } else {
                            com.lofiq.core.common.NetworkConnectivityUiHelper.openInternetSettings(context)
                        }
                    } else {
                        isOfflineToastVisible = true
                    }
                }
            )
        }

        SnackbarHost(
            hostState = playbackErrorSnackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = if (currentSong != null) 156.dp else 92.dp)
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = Color(0xFF1E1E26),
                contentColor = Color.White,
                actionColor = settingsState.activeBrandColor,
                shape = RoundedCornerShape(16.dp)
            )
        }

        // Global Song Context Menu Bottom Sheet
        if (contextMenuSong != null) {
            SongContextMenuSheet(
                song = contextMenuSong,
                playbackEngine = playbackEngine,
                downloadManager = downloadManager,
                onDismiss = { contextMenuSong = null }
            )
        }

        // Global Liquid Glass Database Migration / Recovery Protection Dialog (Never auto-deletes user data)
        if (databaseHealthTracker != null) {
            val dbHealth by databaseHealthTracker.state.collectAsStateWithLifecycle()
            val dbDismissed by databaseHealthTracker.dismissedForSession.collectAsStateWithLifecycle()
            var confirmCorruptReset by remember(dbHealth.updatedAtMs) { mutableStateOf(false) }

            if (dbHealth.isDegraded && !dbDismissed) {
                GlassDialog(
                    onDismissRequest = { databaseHealthTracker.dismissNoticeForSession() },
                    title = dbHealth.title,
                    confirmButton = {
                        val accentColor = settingsState.activeBrandColor
                        val accentContent = if (accentColor.luminance() > 0.5f) Color.Black else Color.White
                        if (confirmCorruptReset && dbHealth.requiresExplicitResetConfirmation) {
                            GlassButton(
                                onClick = {
                                    coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                        val ok = databaseRecoveryManager?.executeUserAuthorizedDatabaseReset(userConfirmed = true) == true
                                        if (ok) {
                                            databaseHealthTracker.clearForRetry()
                                        }
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                            confirmCorruptReset = false
                                            Toast.makeText(
                                                context,
                                                if (ok) "Damaged library index cleared. Your downloaded audio files are preserved." else "Could not reset database.",
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                },
                                isPrimary = true,
                                accentColor = Color(0xFFEF4444),
                                modifier = Modifier.height(42.dp)
                            ) {
                                Text("Confirm Reset Index", fontWeight = FontWeight.Bold, fontSize = 13.sp, color = Color.White)
                            }
                        } else if (dbHealth.canRetry) {
                            GlassButton(
                                onClick = {
                                    coroutineScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                        val ok = databaseRecoveryManager?.verifyDatabaseHealth(databaseHealthTracker)
                                            ?: run {
                                                databaseHealthTracker.clearForRetry()
                                                true
                                            }
                                        if (ok) {
                                            downloadManager?.reconcileDownloadsSync()
                                        }
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                            Toast.makeText(
                                                context,
                                                if (ok) "Local library storage restored." else "Library storage still unavailable.",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                },
                                isPrimary = true,
                                accentColor = accentColor,
                                modifier = Modifier.height(42.dp)
                            ) {
                                Text("Retry", fontWeight = FontWeight.Bold, fontSize = 13.5.sp, color = accentContent)
                            }
                        } else {
                            GlassButton(
                                onClick = { databaseHealthTracker.dismissNoticeForSession() },
                                isPrimary = true,
                                accentColor = accentColor,
                                modifier = Modifier.height(42.dp)
                            ) {
                                Text("Continue Safely", fontWeight = FontWeight.Bold, fontSize = 13.5.sp, color = accentContent)
                            }
                        }
                    },
                    dismissButton = {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!confirmCorruptReset && dbHealth.requiresExplicitResetConfirmation && databaseRecoveryManager != null) {
                                GlassButton(
                                    onClick = { confirmCorruptReset = true },
                                    preset = GlassPreset.SUBTLE,
                                    modifier = Modifier.height(42.dp)
                                ) {
                                    Text("Reset Index...", fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = Color(0xFFEF4444))
                                }
                            }
                            GlassButton(
                                onClick = { databaseHealthTracker.dismissNoticeForSession() },
                                preset = GlassPreset.SUBTLE,
                                modifier = Modifier.height(42.dp)
                            ) {
                                Text("Dismiss", fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp, color = TextSecondary)
                            }
                        }
                    }
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = if (confirmCorruptReset) {
                                "Resetting only rebuilds the damaged SQLite database after saving a quarantine copy. Downloaded tracks in Music/LofiQ and Local Music files are NEVER deleted."
                            } else {
                                dbHealth.message
                            },
                            color = TextSecondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                        if (dbHealth.hasBackupCopy && !confirmCorruptReset) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = "Local recovery backup copy preserved in app-private storage.",
                                color = TextPrimary.copy(alpha = 0.8f),
                                fontSize = 11.5.sp
                            )
                        }
                    }
                }
            }
        }

        // Global Liquid Glass Offline Action Dialog (Song / Online Feature Guard)
        val activeOfflinePrompt = offlineActionPrompt
        if (activeOfflinePrompt != null) {
            val songTitle = activeOfflinePrompt.song?.title
            val dialogMessage = activeOfflinePrompt.customMessage ?: if (!songTitle.isNullOrBlank()) {
                "“$songTitle” isn’t downloaded for offline playback. Connect to Wi-Fi or mobile data to stream it, or listen to your downloaded and local tracks."
            } else {
                "Connect to Wi-Fi or mobile data to use this online feature."
            }
            com.lofiq.ui.components.OfflineActionDialog(
                title = activeOfflinePrompt.title,
                message = dialogMessage,
                accentColor = settingsState.activeBrandColor,
                onDismiss = { playbackEngine.dismissOfflineActionPrompt() },
                onTryAgain = { playbackEngine.retryOfflineActionPrompt() },
                onListenOffline = {
                    playbackEngine.dismissOfflineActionPrompt()
                    isFullPlayerVisible = false
                    openDownloadsSignal++
                    navController.navigate(NavScreen.LIBRARY.route) {
                        popUpTo(NavScreen.HOME.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onOpenInternetSettings = {
                    com.lofiq.core.common.NetworkConnectivityUiHelper.openInternetSettings(context)
                }
            )
        }
    }
}
}

@Composable
private fun AdaptiveBottomControlsOverlay(
    adaptiveNavController: AdaptiveNavigationController,
    navController: androidx.navigation.NavHostController,
    currentRoute: String,
    hasActiveSong: Boolean,
    isFullPlayerVisible: Boolean,
    effectivePerformanceMode: Boolean,
    userAvatarUrl: String?,
    isLoggedIn: Boolean,
    playbackEngine: PlaybackEngine,
    activeSyncManager: com.lofiq.feature.sync.ListenTogetherManager,
    onExpandFullPlayer: () -> Unit,
    modifier: Modifier = Modifier
) {
    val navMode = adaptiveNavController.currentMode
    val compactTarget = adaptiveNavController.compactNavTarget
    val reduceMotion = LocalReducedMotionEnabled.current
    val compactFraction by animateFloatAsState(
        targetValue = if (navMode == AdaptiveNavMode.COMPACT) 1f else 0f,
        animationSpec = when {
            reduceMotion -> snap()
            effectivePerformanceMode -> tween(durationMillis = 150)
            else -> spring(
                dampingRatio = 0.84f,
                stiffness = Spring.StiffnessMediumLow
            )
        },
        label = "adaptiveNavCompactFraction"
    )

    val navigateToHomeRoot: () -> Unit = remember(currentRoute, navController, adaptiveNavController) {
        {
            val onHomeRoot = currentRoute == NavScreen.HOME.route && !adaptiveNavController.hasCompactLock("home_detail")
            adaptiveNavController.onHomeButtonActivated(isCurrentlyOnHomeRoot = onHomeRoot)
            if (currentRoute != NavScreen.HOME.route) {
                navController.navigate(NavScreen.HOME.route) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        inclusive = false
                        saveState = false
                    }
                    launchSingleTop = true
                    restoreState = false
                }
                navController.popBackStack(NavScreen.HOME.route, inclusive = false)
            }
        }
    }

    val navigateToLibraryRoot: () -> Unit = remember(currentRoute, navController, adaptiveNavController) {
        {
            adaptiveNavController.notifyReturnLibraryRequested()
            if (currentRoute != NavScreen.LIBRARY.route) {
                val poppedExisting = navController.previousBackStackEntry?.destination?.route == NavScreen.LIBRARY.route &&
                    navController.popBackStack()
                if (!poppedExisting) {
                    navController.navigate(NavScreen.LIBRARY.route) {
                        popUpTo(navController.graph.findStartDestination().id) {
                            saveState = true
                        }
                        launchSingleTop = true
                        restoreState = true
                    }
                }
            }
        }
    }

    val navigateToSearchRoot: () -> Unit = remember(currentRoute, navController, adaptiveNavController) {
        {
            adaptiveNavController.expandFromUserAction()
            if (currentRoute == NavScreen.SEARCH.route || currentRoute.startsWith("search_query")) {
                adaptiveNavController.notifySearchFocusRequested()
            } else {
                navController.navigate(NavScreen.SEARCH.route) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }
    }

    AnimatedVisibility(
        visible = navMode != AdaptiveNavMode.HIDDEN,
        enter = if (effectivePerformanceMode) {
            fadeIn(tween(130))
        } else {
            slideInVertically(initialOffsetY = { it }) + fadeIn(tween(200))
        },
        exit = if (effectivePerformanceMode) {
            fadeOut(tween(110))
        } else {
            slideOutVertically(targetOffsetY = { it }) + fadeOut(tween(160))
        },
        modifier = modifier
    ) {
        val density = LocalDensity.current
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            val totalWidth = maxWidth
            val hasMiniPlayer = hasActiveSong && !isFullPlayerVisible
            val expandedMiniHeight = 66.dp
            val stackedGap = 8.dp
            val expandedTotalHeight = if (hasMiniPlayer) {
                EXPANDED_NAV_HEIGHT + stackedGap + expandedMiniHeight
            } else {
                EXPANDED_NAV_HEIGHT
            }

            // Keep outer height stable during compactFraction morph so collapse/expand doesn't remeasure ancestor bounds per frame.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(expandedTotalHeight),
                contentAlignment = Alignment.BottomStart
            ) {
                val onTabNavigate: (NavScreen) -> Unit = remember(currentRoute, navController, adaptiveNavController, navigateToHomeRoot) {
                    { screen ->
                        adaptiveNavController.expandFromUserAction()
                        if (screen == NavScreen.HOME) {
                            navigateToHomeRoot()
                        } else {
                            if (currentRoute == screen.route) {
                                navController.popBackStack(screen.route, inclusive = false)
                            } else {
                                navController.navigate(screen.route) {
                                    popUpTo(navController.graph.findStartDestination().id) {
                                        saveState = true
                                    }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        }
                    }
                }
                val compactButtonAction = if (compactTarget == NavScreen.LIBRARY) navigateToLibraryRoot else navigateToHomeRoot

                BottomNavBar(
                    currentRoute = currentRoute,
                    onNavigate = onTabNavigate,
                    userAvatarUrl = userAvatarUrl,
                    isLoggedIn = isLoggedIn,
                    compactFraction = compactFraction,
                    compactTarget = compactTarget,
                    onCompactHomeClick = compactButtonAction,
                    availableWidth = totalWidth,
                    applyOuterPadding = false,
                    modifier = Modifier.align(Alignment.BottomStart)
                )

                val compactMiniWidth = computeCompactMiniPlayerWidthDp(
                    totalWidthDp = totalWidth.value,
                    buttonSizeDp = COMPACT_HOME_BUTTON_SIZE.value,
                    gapDp = COMPACT_NAV_GAP.value
                ).dp
                val miniWidth = lerp(totalWidth, compactMiniWidth, compactFraction)
                val miniOffsetX = with(density) {
                    lerp(0.dp, COMPACT_HOME_BUTTON_SIZE + COMPACT_NAV_GAP, compactFraction).roundToPx()
                }
                val miniOffsetY = with(density) {
                    lerp(-(EXPANDED_NAV_HEIGHT + stackedGap), 0.dp, compactFraction).roundToPx()
                }

                AnimatedVisibility(
                    visible = hasMiniPlayer,
                    enter = if (effectivePerformanceMode) {
                        slideInVertically(initialOffsetY = { it }) + fadeIn(tween(150))
                    } else {
                        slideInVertically(
                            initialOffsetY = { it },
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioLowBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        ) + fadeIn(tween(220))
                    },
                    exit = if (effectivePerformanceMode) {
                        slideOutVertically(targetOffsetY = { it }) + fadeOut(tween(120))
                    } else {
                        slideOutVertically(
                            targetOffsetY = { it },
                            animationSpec = tween(180)
                        ) + fadeOut(tween(180))
                    },
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .offset { IntOffset(miniOffsetX, miniOffsetY) }
                        .width(miniWidth)
                ) {
                    val handleMiniPlayerDismiss: (Long?) -> Unit = remember(activeSyncManager, playbackEngine) {
                        { expectedGeneration ->
                            val isSyncConnected = activeSyncManager.syncState.value is com.lofiq.feature.sync.ListenTogetherState.Connected
                            if (isSyncConnected) {
                                activeSyncManager.leaveRoom()
                            }
                            if (expectedGeneration != null) {
                                playbackEngine.stopIfSessionMatches(expectedGeneration)
                            } else {
                                playbackEngine.stop()
                            }
                        }
                    }
                    val onMiniDismiss = remember(handleMiniPlayerDismiss) { { handleMiniPlayerDismiss(null) } }
                    val onMiniDismissSession = remember(handleMiniPlayerDismiss) {
                        { expectedGeneration: Long -> handleMiniPlayerDismiss(expectedGeneration) }
                    }

                    MiniPlayer(
                        playbackEngine = playbackEngine,
                        onClick = onExpandFullPlayer,
                        onDismiss = onMiniDismiss,
                        onDismissSession = onMiniDismissSession,
                        compactFraction = compactFraction,
                        horizontalMargin = 0.dp,
                        verticalMargin = 0.dp,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                CompactSearchNavButton(
                    compactFraction = compactFraction,
                    onClick = navigateToSearchRoot,
                    modifier = Modifier.align(Alignment.BottomEnd)
                )
            }
        }
    }
}

@Composable
private fun GlobalUpdateDialogHost(
    launchUpdateInfo: com.lofiq.core.update.UpdateInfo?,
    isLaunchDownloading: Boolean,
    launchDownloadProgress: Float,
    isPlaying: Boolean,
    accentColor: Color,
    appUpdateManager: com.lofiq.core.update.AppUpdateManager?,
    settingsViewModel: com.lofiq.feature.settings.SettingsViewModel,
    onVisibilityChanged: (Boolean) -> Unit,
    onStartLaunchDownload: (com.lofiq.core.update.UpdateInfo) -> Unit,
    onDismissLaunchUpdate: (com.lofiq.core.update.UpdateInfo) -> Unit
) {
    val context = LocalContext.current
    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()

    val isLaunchActive = launchUpdateInfo != null
    val activeInfo = launchUpdateInfo ?: settingsState.updateInfo
    val activeDownloading = if (isLaunchActive) isLaunchDownloading else settingsState.isDownloadingUpdate
    val activeProgress = if (isLaunchActive) launchDownloadProgress else settingsState.downloadProgress
    val isPlayStore = appUpdateManager?.isInstalledViaGooglePlay(context) == true

    LaunchedEffect(activeInfo != null) {
        onVisibilityChanged(activeInfo != null)
    }

    com.lofiq.ui.components.UpdateAvailableDialog(
        updateInfo = activeInfo,
        isDownloading = activeDownloading,
        downloadProgress = activeProgress,
        isPlaybackPlaying = isPlaying,
        isPlayStoreInstall = isPlayStore,
        accentColor = accentColor,
        useHostOverlay = true,
        onUpdateClick = { update ->
            if (isLaunchActive) {
                onStartLaunchDownload(update)
            } else if (isPlayStore) {
                appUpdateManager?.openGooglePlayStore(context)
                settingsViewModel.dismissUpdateDialog()
            } else {
                settingsViewModel.downloadAndInstallUpdate(context, update)
            }
        },
        onDismiss = {
            if (isLaunchActive) {
                launchUpdateInfo?.let(onDismissLaunchUpdate)
            } else {
                settingsViewModel.dismissUpdateDialog()
            }
        }
    )
}
