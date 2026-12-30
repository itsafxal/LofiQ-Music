package com.lofiq.feature.player

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.Coil
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lofiq.core.common.TimeFormatUtils
import com.lofiq.core.common.rememberCurrentAudioDevice
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.SeekbarStyle
import com.lofiq.data.lyrics.model.LyricsSyncType
import com.lofiq.feature.lyrics.SyncedLyricsContent
import com.lofiq.feature.queue.QueueContent
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.ui.components.AnimatedWaveformSeekbar
import com.lofiq.ui.components.seekbar.CustomPlayerSeekbar
import com.lofiq.ui.components.DynamicArtworkBackground
import com.lofiq.ui.components.ThinSlider
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntOffset
import com.lofiq.ui.animation.LiquidPlayPauseButton
import com.lofiq.ui.animation.liquidPressEffect
import com.lofiq.ui.backdrop.backdrops.LayerBackdrop
import com.lofiq.ui.backdrop.backdrops.layerBackdrop
import com.lofiq.ui.backdrop.backdrops.rememberLayerBackdrop
import com.lofiq.ui.theme.isGlassRenderEffectSupported
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.LocalPerformanceModeEnabled

/**
 * Production LofiQ Unified Artwork Player:
 *
 * 1. FULL-SCREEN DYNAMIC BACKDROP: Extracted artwork palette mesh & soft blurred photographic atmosphere
 * 2. SHARP HERO ARTWORK: Edge-to-edge at top, with progressive DstIn multi-stop dissolution
 * 3. FLOATING TOP BAR: Translucent collapse chevron, "PLAYING FROM", and Queue action
 * 4. METADATA & ACTIONS: Prominent title, artist, favorite chip, and more options menu
 * 5. LYRICS / STATUS LINE: Subtle status caption above progress bar
 * 6. RESPONSIVE SEEKBAR: Hairline ThinSlider with elapsed and remaining (-X:XX) timestamps
 * 7. TRANSPORT CONTROLS: Shuffle, Previous, Dominant Circular Play/Pause, Next, Repeat
 * 8. VOLUME SLIDER ROW: System volume ThinSlider with volume icons
 * 9. SECONDARY NAVIGATION: Lyrics icon, Frosted Capsule (Headphones / Artist), and Queue button
 */
@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface FullPlayerAudioPipelineEntryPoint {
    fun audioPipelineMonitor(): com.lofiq.playback.engine.AudioPipelineMonitor
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullPlayerSheet(
    playbackEngine: PlaybackEngine,
    sleepTimerManager: com.lofiq.playback.timer.SleepTimerManager? = null,
    effectsController: com.lofiq.feature.equalizer.AudioEffectsController? = null,
    downloadManager: com.lofiq.data.download.TrackDownloadManager? = null,
    libraryRepository: com.lofiq.data.repository.LibraryRepository? = null,
    musicRepository: com.lofiq.data.repository.MusicRepository? = null,
    syncManager: com.lofiq.feature.sync.ListenTogetherManager? = null,
    audioPipelineMonitor: com.lofiq.playback.engine.AudioPipelineMonitor? = null,
    seekbarStyle: com.lofiq.core.model.SeekbarStyle = com.lofiq.ui.theme.LocalSeekbarStyle.current,
    onSeekbarStyleChange: ((com.lofiq.core.model.SeekbarStyle) -> Unit)? = null,
    onOpenEqualizer: (() -> Unit)? = null,
    onActiveAccentColorChange: ((Color) -> Unit)? = null,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val haptics = rememberHaptics()

    val activePipelineMonitor = audioPipelineMonitor ?: remember {
        runCatching {
            dagger.hilt.android.EntryPointAccessors.fromApplication(
                context,
                FullPlayerAudioPipelineEntryPoint::class.java
            ).audioPipelineMonitor()
        }.getOrNull()
    }
    val emptyPipelineInfoFlow = remember { kotlinx.coroutines.flow.MutableStateFlow(com.lofiq.core.audio.pipeline.AudioPipelineInfo()) }
    val pipelineInfo by (activePipelineMonitor?.pipelineInfo ?: emptyPipelineInfoFlow).collectAsState()
    var showAudioPipelineDialog by remember { mutableStateOf(false) }
    val playerState by playbackEngine.playerState.collectAsState()
    val currentLyrics by playbackEngine.currentLyrics.collectAsState()
    val isLyricsLoading by playbackEngine.isLyricsLoading.collectAsState()
    val emptyTimerStateFlow = remember { MutableStateFlow(com.lofiq.playback.timer.SleepTimerState()) }
    val timerState by (sleepTimerManager?.timerState ?: emptyTimerStateFlow).collectAsState()

    val (audioDevice, openAudioPicker) = rememberCurrentAudioDevice(
        routingManager = playbackEngine.audioRoutingManager,
        pipelineSummary = pipelineInfo.outputEntrySummary,
        onOpenAudioPipeline = { showAudioPipelineDialog = true }
    )

    // Sync active audio output device once on sheet open without continuous polling loop
    LaunchedEffect(Unit) {
        playbackEngine.audioRoutingManager.refreshRoutes()
    }

    val currentSong = playerState.currentSong ?: return

    val isFavoriteFlow = remember(currentSong.id) {
        libraryRepository?.isFavorite(currentSong.id) ?: kotlinx.coroutines.flow.flowOf(currentSong.isFavorite)
    }
    val isFavorite by isFavoriteFlow.collectAsState(initial = currentSong.isFavorite)

    val songDownloadFlow = remember(currentSong.id, downloadManager) {
        downloadManager?.downloads
            ?.map { it[currentSong.id] ?: com.lofiq.data.download.TrackDownloadInfo(currentSong.id) }
            ?.distinctUntilChanged()
            ?: kotlinx.coroutines.flow.flowOf(com.lofiq.data.download.TrackDownloadInfo(currentSong.id))
    }
    val downloadInfo by songDownloadFlow.collectAsStateWithLifecycle(
        initialValue = com.lofiq.data.download.TrackDownloadInfo(currentSong.id)
    )
    val isDownloaded = downloadInfo.state == com.lofiq.data.download.DownloadState.COMPLETED || (downloadManager?.isDownloaded(currentSong) == true)
    val isDownloading = downloadInfo.state == com.lofiq.data.download.DownloadState.DOWNLOADING ||
        downloadInfo.state == com.lofiq.data.download.DownloadState.RESOLVING ||
        downloadInfo.state == com.lofiq.data.download.DownloadState.VERIFYING ||
        downloadInfo.state == com.lofiq.data.download.DownloadState.QUEUED ||
        downloadInfo.state == com.lofiq.data.download.DownloadState.WAITING_FOR_NETWORK ||
        downloadInfo.state == com.lofiq.data.download.DownloadState.WAITING_FOR_WIFI
    val downloadProgress = downloadInfo.progress

    var savedModeOrdinal by rememberSaveable { mutableIntStateOf(FullPlayerContentMode.NORMAL_PLAYER.ordinal) }
    var savedExpanded by rememberSaveable { mutableStateOf(false) }
    val presentation = FullPlayerPresentationState(
        mode = FullPlayerContentMode.entries.getOrElse(savedModeOrdinal) { FullPlayerContentMode.NORMAL_PLAYER },
        isExpanded = savedExpanded
    )
    val bufferingInteractionReporter = com.lofiq.ui.components.LocalBufferingInteractionReporter.current
    fun updatePresentation(next: FullPlayerPresentationState) {
        if (next != presentation) {
            bufferingInteractionReporter("player_presentation_change")
        }
        savedModeOrdinal = next.mode.ordinal
        savedExpanded = next.isExpanded
    }
    var showActionsSheet by remember { mutableStateOf(false) }
    // Non-snapshot coordinate holder avoids recomposing FullPlayerSheet on every vertical swipe-dismiss drag frame
    val overlayBoundsTracker = remember { PlayerOverlayBoundsTracker() }
    var dislikedSongIds by remember { mutableStateOf(emptySet<String>()) }
    val isDisliked = currentSong.id in dislikedSongIds
    var showEqualizerSheet by remember { mutableStateOf(false) }
    var showSleepTimerSheet by remember { mutableStateOf(false) }
    var showAddToPlaylistDialog by remember { mutableStateOf(false) }
    var showAlbumSheet by remember { mutableStateOf(false) }
    var showListenTogetherSheet by remember { mutableStateOf(false) }
    var showSeekbarStyleSheet by remember { mutableStateOf(false) }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            downloadManager?.downloadSong(currentSong, saveToPublicStorage = true)
            Toast.makeText(
                context,
                "Downloading '${currentSong.title}' to Music/LofiQ...",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            // Permission denied: save inside app storage as requested
            downloadManager?.downloadSong(currentSong, saveToPublicStorage = false)
            Toast.makeText(
                context,
                "Storage permission denied: saving '${currentSong.title}' to in-app storage",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    BackHandler {
        if (showAudioPipelineDialog) {
            showAudioPipelineDialog = false
        } else if (showSeekbarStyleSheet) {
            showSeekbarStyleSheet = false
        } else if (showActionsSheet) {
            showActionsSheet = false
        } else if (showEqualizerSheet) {
            showEqualizerSheet = false
        } else if (showSleepTimerSheet) {
            showSleepTimerSheet = false
        } else if (showAddToPlaylistDialog) {
            showAddToPlaylistDialog = false
        } else if (showAlbumSheet) {
            showAlbumSheet = false
        } else if (showListenTogetherSheet) {
            showListenTogetherSheet = false
        } else if (presentation.isOverlayContentActive) {
            updatePresentation(presentation.closeContent())
        } else {
            onDismiss()
        }
    }

    // Gesture drag tracking
    var swipeOffsetX by remember { mutableFloatStateOf(0f) }
    var dismissDragY by remember { mutableFloatStateOf(0f) }
    var totalDragX by remember { mutableFloatStateOf(0f) }
    var totalDragY by remember { mutableFloatStateOf(0f) }

    val optimalArtworkUrl = remember(currentSong.artworkUrl, currentSong.highResArtworkUrl, currentSong.id) {
        com.lofiq.core.common.ArtworkUtils.getOptimalArtwork(currentSong)
    }

    val fallbackArtworkUrl = remember(currentSong.id, optimalArtworkUrl) {
        com.lofiq.core.common.ArtworkUtils.getFallbackArtwork(currentSong)
    }

    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()

    var extractedPalette by remember { mutableStateOf<ArtworkAtmospherePalette?>(null) }

    LaunchedEffect(optimalArtworkUrl) {
        if (optimalArtworkUrl.isBlank()) {
            extractedPalette = null
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            try {
                val loader = Coil.imageLoader(context)
                val req = ImageRequest.Builder(context)
                    .data(optimalArtworkUrl)
                    .size(128, 128)
                    .allowHardware(false)
                    .build()
                val result = loader.execute(req)
                val bitmap = (result.drawable as? BitmapDrawable)?.bitmap
                if (bitmap != null) {
                    extractedPalette = ArtworkColorUtils.extractAtmospherePalette(bitmap)
                } else {
                    extractedPalette = null
                }
            } catch (_: Exception) {
                extractedPalette = null
            }
        }
    }

    val isTvDevice = LocalIsTvDevice.current
    val isFullScreenArtwork = LocalFullScreenArtworkEnabled.current
    val isLiquidGlass = isLiquidGlassActive()
    val isPerfMode = LocalPerformanceModeEnabled.current
    val isReducedMotion = LocalReducedMotionEnabled.current
    val reduceMotion = isPerfMode || isReducedMotion
    val brandColor = LocalBrandColor.current
    val festiveTheme = com.lofiq.core.theme.LocalFestiveTheme.current
    val activeGlowColor = extractedPalette?.vibrant ?: brandColor
    LaunchedEffect(activeGlowColor) {
        onActiveAccentColorChange?.invoke(activeGlowColor)
    }
    val showArtworkBufferingPulse = com.lofiq.ui.components.rememberDebouncedPlaybackBuffering(playbackEngine)

    val animatedSwipeX by animateFloatAsState(
        targetValue = swipeOffsetX,
        animationSpec = when {
            isReducedMotion -> androidx.compose.animation.core.snap()
            isPerfMode -> spring(dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy, stiffness = androidx.compose.animation.core.Spring.StiffnessHigh)
            else -> spring(dampingRatio = androidx.compose.animation.core.Spring.DampingRatioLowBouncy, stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow)
        },
        label = "fullPlayerSwipeX"
    )

    val animatedDismissY by animateFloatAsState(
        targetValue = dismissDragY,
        animationSpec = if (isReducedMotion) androidx.compose.animation.core.snap()
        else spring(dampingRatio = androidx.compose.animation.core.Spring.DampingRatioNoBouncy, stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow),
        label = "fullPlayerDismissY"
    )

    val playingAuraScale by animateFloatAsState(
        targetValue = if (playerState.isPlaying && !reduceMotion) 1.0f else 0.95f,
        animationSpec = if (isReducedMotion) androidx.compose.animation.core.snap()
        else spring(dampingRatio = androidx.compose.animation.core.Spring.DampingRatioLowBouncy, stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow),
        label = "playingAuraScale"
    )

    val actionsOverflowTransition = updateTransition(
        targetState = showActionsSheet,
        label = "playerActionsOverflowTransition"
    )
    val actionsBlurRadius = rememberPlayerOverflowBlurRadius(actionsOverflowTransition)
    val hasOverlaySheets = actionsOverflowTransition.currentState ||
        actionsOverflowTransition.targetState ||
        showEqualizerSheet ||
        showSleepTimerSheet ||
        showAddToPlaylistDialog ||
        showAlbumSheet ||
        showListenTogetherSheet ||
        showSeekbarStyleSheet ||
        showAudioPipelineDialog
    val hasModalOverlay = hasOverlaySheets || !presentation.shouldShowLowerControls
    val allowRootSwipeGestures = !presentation.isOverlayContentActive && !hasOverlaySheets

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { overlayBoundsTracker.rootBounds = it.boundsInRoot() }
            .offset { IntOffset(0, animatedDismissY.roundToInt()) }
            .graphicsLayer {
                val progress = (animatedDismissY / 1000f).coerceIn(0f, 0.12f)
                scaleX = 1f - progress
                scaleY = 1f - progress
                if (animatedDismissY > 5f) {
                    clip = true
                    shape = RoundedCornerShape((progress * 260f).dp)
                }
            }
            .background(BackgroundBlack)
            .pointerInput(currentSong.id, allowRootSwipeGestures) {
                if (!allowRootSwipeGestures) return@pointerInput
                detectDragGestures(
                    onDragStart = {
                        swipeOffsetX = 0f
                        dismissDragY = 0f
                        totalDragX = 0f
                        totalDragY = 0f
                    },
                    onDragEnd = {
                        if (abs(totalDragX) > abs(totalDragY)) {
                            // Horizontal Swipe -> Change Song
                            if (swipeOffsetX < -70f) {
                                haptics.play(Haptic.SkipNext)
                                playbackEngine.next()
                            } else if (swipeOffsetX > 70f) {
                                haptics.play(Haptic.SkipPrevious)
                                playbackEngine.previous()
                            }
                        } else {
                            // Vertical Swipe -> Dismiss or Open Immersive Queue from normal player
                            if (totalDragY > 100f) {
                                onDismiss()
                            } else if (totalDragY < -45f) {
                                haptics.play(Haptic.Expand)
                                updatePresentation(presentation.openQueue())
                            }
                        }
                        swipeOffsetX = 0f
                        dismissDragY = 0f
                        totalDragX = 0f
                        totalDragY = 0f
                    },
                    onDragCancel = {
                        swipeOffsetX = 0f
                        dismissDragY = 0f
                        totalDragX = 0f
                        totalDragY = 0f
                    },
                    onDrag = { change, dragAmount ->
                        totalDragX += dragAmount.x
                        totalDragY += dragAmount.y
                        if (abs(totalDragX) > abs(totalDragY)) {
                            change.consume()
                            swipeOffsetX += dragAmount.x * 0.85f
                        } else {
                            change.consume()
                            if (totalDragY > 0f) {
                                dismissDragY = totalDragY
                            }
                        }
                    }
                )
            }
    ) {
        val playerBackdropDraw: androidx.compose.ui.graphics.drawscope.ContentDrawScope.() -> Unit = remember {
            {
                drawRect(BackgroundBlack)
                drawContent()
            }
        }
        val playerBgBackdrop = rememberLayerBackdrop(onDraw = playerBackdropDraw)
        val playerMenuBackdrop = rememberLayerBackdrop(onDraw = playerBackdropDraw)
        val capturePlayerBgBackdrop = isLiquidGlass && isGlassRenderEffectSupported()
        val capturePlayerMenuBackdrop = capturePlayerBgBackdrop &&
            (actionsOverflowTransition.currentState || actionsOverflowTransition.targetState)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (actionsBlurRadius > 0.dp) {
                        Modifier.blur(
                            radius = actionsBlurRadius,
                            edgeTreatment = BlurredEdgeTreatment.Unbounded
                        )
                    } else {
                        Modifier
                    }
                )
                .then(
                    if (capturePlayerMenuBackdrop) Modifier.layerBackdrop(playerMenuBackdrop) else Modifier
                )
        ) {
        if (isTvDevice) {
            TvFullPlayerContent(
                playbackEngine = playbackEngine,
                playerState = playerState,
                currentSong = currentSong,
                optimalArtworkUrl = optimalArtworkUrl,
                extractedPalette = extractedPalette,
                isFavorite = isFavorite,
                seekbarStyle = seekbarStyle,
                effectsController = effectsController,
                libraryRepository = libraryRepository,
                onOpenActionsMenu = { showActionsSheet = true },
                onOpenSeekbarStyle = { showSeekbarStyleSheet = true },
                onDismiss = onDismiss,
                modifier = Modifier.fillMaxSize()
            )
        } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (capturePlayerBgBackdrop) Modifier.layerBackdrop(playerBgBackdrop) else Modifier
                )
        ) {
        // =========================================================================
        // LAYER 1: Full-Screen Artwork-Driven Atmosphere Backdrop
        // =========================================================================
        DynamicArtworkBackground(
            artworkUrl = optimalArtworkUrl,
            palette = extractedPalette
        )

        // =========================================================================
        // LAYER 2: Sharp Hero Artwork (Fixed Edge-to-Edge at Top with Progressive Dissolution)
        // =========================================================================
        val heroArtworkAlpha by animateFloatAsState(
            targetValue = if (isFullScreenArtwork && !presentation.isOverlayContentActive && optimalArtworkUrl.isNotBlank()) 1f else 0f,
            animationSpec = if (reduceMotion) snap() else tween(260),
            label = "heroArtworkVisibilityAlpha"
        )
        if (heroArtworkAlpha > 0.01f && optimalArtworkUrl.isNotBlank()) {
            Crossfade(
                targetState = optimalArtworkUrl,
                animationSpec = tween(
                    durationMillis = 500,
                    easing = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
                ),
                label = "SharpHeroArtworkCrossfade",
                modifier = Modifier.graphicsLayer { alpha = heroArtworkAlpha }
            ) { targetUrl ->
                if (targetUrl.isNotBlank()) {
                    AsyncImage(
                        model = ImageRequest.Builder(LocalContext.current)
                            .data(targetUrl)
                            .size(720, 720)
                            .precision(coil.size.Precision.INEXACT)
                            .crossfade(250)
                            .build(),
                        contentDescription = "Artwork for ${currentSong.title}",
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .fillMaxHeight(0.50f)
                            .graphicsLayer {
                                // Scale up 1.34x to eliminate any 4:3 or 16:9 pillarbox side borders baked into thumbnails
                                scaleX = 1.34f
                                scaleY = 1.34f
                                transformOrigin = TransformOrigin(0.5f, 0.35f)
                                compositingStrategy = CompositingStrategy.Offscreen
                            }
                            .drawWithContent {
                                drawContent()

                                // LofiQ HERO_FADE_FRACTION (0.42f) progressive dissolution
                                drawRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(Color.Black, Color.Transparent),
                                        startY = size.height * 0.58f,
                                        endY = size.height
                                    ),
                                    blendMode = BlendMode.DstIn
                                )
                            }
                    )
                }
            }
        }

        // Subtle Seasonal / Festive Atmosphere Overlay Inside Full Player (visible above both artwork modes)
        com.lofiq.ui.components.FestiveAtmosphereOverlay(
            festiveTheme = festiveTheme,
            isActive = !presentation.isOverlayContentActive,
            glowAlphaScale = 0.55f,
            particleAlphaScale = 0.85f
        )

        // =========================================================================
        // LAYER 3: Top Status Bar & Header Scrim (Ensures Legibility Over Bright Art)
        // =========================================================================
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .height(if (isFullScreenArtwork && !presentation.isOverlayContentActive) statusBarTop + 104.dp else statusBarTop + 56.dp)
                .background(
                    Brush.verticalGradient(
                        colorStops = if (isFullScreenArtwork && !presentation.isOverlayContentActive) {
                            arrayOf(
                                0.0f to Color.Black.copy(alpha = 0.62f),
                                0.55f to Color.Black.copy(alpha = 0.34f),
                                1.0f to Color.Transparent
                            )
                        } else {
                            arrayOf(
                                0.0f to Color.Black.copy(alpha = 0.45f),
                                1.0f to Color.Transparent
                            )
                        }
                    )
                )
        )

        // =========================================================================
        // LAYER 4: Player UI Content Deck
        // =========================================================================
        } // End playerBgBackdrop Layers 1-3 capture
        CompositionLocalProvider(LocalAppBackdrop provides playerBgBackdrop) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(
                    WindowInsets.statusBars
                        .union(WindowInsets.displayCutout)
                        .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                )
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 1. Unified Compact Header Bar Directly Below Status Bar / Cutout (Drag Pill Removed)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                PlayerCircularGlassActionButton(
                    onClick = onDismiss,
                    contentDescription = "Collapse Player",
                    backdrop = playerBgBackdrop,
                    captureBackdrop = capturePlayerBgBackdrop
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Collapse Player",
                        tint = AccentWhite,
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (festiveTheme.isActive) {
                            com.lofiq.ui.components.FestiveMiniEmblem(
                                festiveTheme = festiveTheme,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                        Text(
                            text = "NOW PLAYING",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.SansSerif,
                                color = Color.White.copy(alpha = 0.85f),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.2.sp
                            )
                        )
                        if (festiveTheme.isActive) {
                            com.lofiq.ui.components.FestiveMiniEmblem(
                                festiveTheme = festiveTheme,
                                modifier = Modifier.size(11.dp)
                            )
                        }
                    }
                    Text(
                        text = if (currentSong.album.isNotBlank()) currentSong.album else "Search",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = FontFamily.SansSerif,
                            color = Color.White.copy(alpha = 0.68f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                PlayerCircularGlassActionButton(
                    onClick = {
                        haptics.play(Haptic.Tap)
                        showActionsSheet = !showActionsSheet
                    },
                    contentDescription = "More Options",
                    backdrop = playerBgBackdrop,
                    captureBackdrop = capturePlayerBgBackdrop,
                    visualModifier = Modifier.onGloballyPositioned {
                        overlayBoundsTracker.moreButtonBounds = it.boundsInRoot()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "More Options",
                        tint = AccentWhite,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // Central Integrated Deck: Normal Artwork OR Immersive Queue OR Immersive Lyrics
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                AnimatedContent(
                    targetState = presentation.mode,
                    transitionSpec = {
                        if (reduceMotion) {
                            fadeIn(tween(100)) togetherWith fadeOut(tween(100))
                        } else {
                            (fadeIn(tween(220)) + scaleIn(
                                initialScale = 0.96f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                )
                            )) togetherWith (fadeOut(tween(160)) + scaleOut(
                                targetScale = 0.96f,
                                animationSpec = tween(160)
                            ))
                        }
                    },
                    label = "fullPlayerCenterContentMode",
                    modifier = Modifier.fillMaxSize()
                ) { mode ->
                    when (mode) {
                        FullPlayerContentMode.NORMAL_PLAYER -> {
                            if (isFullScreenArtwork) {
                                // Flexible space letting sharp hero artwork shine in upper half
                                Spacer(modifier = Modifier.fillMaxSize())
                            } else {
                                // Responsive Floating Rounded Square Poster Card over blurred dynamic atmosphere
                                BoxWithConstraints(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(top = 2.dp, bottom = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    val artworkSize = minOf(maxWidth * 0.92f, maxHeight).coerceAtLeast(120.dp)
                                    Box(
                                        modifier = Modifier
                                            .size(artworkSize)
                                            .graphicsLayer {
                                                translationX = if (!isPerfMode) animatedSwipeX else 0f
                                                rotationZ = if (!isPerfMode) (animatedSwipeX / 42f).coerceIn(-7f, 7f) else 0f
                                                alpha = if (!isPerfMode) 1f - (abs(animatedSwipeX) / 800f).coerceIn(0f, 0.35f) else 1f
                                                scaleX = playingAuraScale
                                                scaleY = playingAuraScale
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Crossfade(
                                            targetState = optimalArtworkUrl,
                                            animationSpec = tween(
                                                durationMillis = 400,
                                                easing = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
                                            ),
                                            label = "PosterCardCrossfade"
                                        ) { targetUrl ->
                                            if (isLiquidGlass) {
                                                // Translucent Optical Liquid Glass Rim Framing Crisp Artwork Without Heavy Opaque Bezel
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .shadow(
                                                            elevation = 24.dp,
                                                            shape = RoundedCornerShape(26.dp),
                                                            spotColor = activeGlowColor.copy(alpha = 0.34f),
                                                            ambientColor = Color.Black.copy(alpha = 0.56f)
                                                        )
                                                        .clip(RoundedCornerShape(26.dp))
                                                        .background(
                                                            Brush.linearGradient(
                                                                colors = listOf(
                                                                    Color.White.copy(alpha = 0.14f),
                                                                    activeGlowColor.copy(alpha = 0.08f),
                                                                    Color.Black.copy(alpha = 0.16f)
                                                                )
                                                            )
                                                        )
                                                        .border(
                                                            width = 1.dp,
                                                            brush = Brush.linearGradient(
                                                                colorStops = arrayOf(
                                                                    0.0f to Color.White.copy(alpha = 0.42f),
                                                                    0.38f to Color.White.copy(alpha = 0.14f),
                                                                    0.75f to activeGlowColor.copy(alpha = 0.18f),
                                                                    1.0f to Color.White.copy(alpha = 0.20f)
                                                                )
                                                            ),
                                                            shape = RoundedCornerShape(26.dp)
                                                        )
                                                        .padding(2.dp)
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .clip(RoundedCornerShape(24.dp))
                                                    ) {
                                                        AsyncImage(
                                                            model = ImageRequest.Builder(LocalContext.current)
                                                                .data(targetUrl.ifBlank { com.lofiq.R.drawable.app_logo })
                                                                .size(720, 720)
                                                                .precision(coil.size.Precision.INEXACT)
                                                                .crossfade(250)
                                                                .error(com.lofiq.R.drawable.app_logo)
                                                                .fallback(com.lofiq.R.drawable.app_logo)
                                                                .build(),
                                                            contentDescription = "Artwork for ${currentSong.title}",
                                                            contentScale = ContentScale.Crop,
                                                            modifier = Modifier.fillMaxSize()
                                                        )

                                                        if (!isPerfMode) {
                                                            // Subtle Optical Specular Highlight Across Top-Left Corner
                                                            Box(
                                                                modifier = Modifier
                                                                    .fillMaxSize()
                                                                    .background(
                                                                        Brush.linearGradient(
                                                                            0.0f to Color.White.copy(alpha = 0.10f),
                                                                            0.28f to Color.White.copy(alpha = 0.02f),
                                                                            0.65f to Color.Transparent,
                                                                            1.0f to Color.Black.copy(alpha = 0.06f)
                                                                        )
                                                                    )
                                                            )
                                                        }

                                                        // Fine Inner Optical Catchlight Rim
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxSize()
                                                                .border(
                                                                    width = 0.75.dp,
                                                                    brush = Brush.verticalGradient(
                                                                        listOf(
                                                                            Color.White.copy(alpha = 0.24f),
                                                                            Color.Transparent,
                                                                            Color.White.copy(alpha = 0.08f)
                                                                        )
                                                                    ),
                                                                    shape = RoundedCornerShape(24.dp)
                                                                )
                                                        )
                                                    }
                                                }
                                            } else {
                                                Surface(
                                                    modifier = Modifier.fillMaxSize(),
                                                    shape = RoundedCornerShape(26.dp),
                                                    shadowElevation = 24.dp,
                                                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                                                    color = Color.Black.copy(alpha = 0.30f)
                                                ) {
                                                    AsyncImage(
                                                        model = ImageRequest.Builder(LocalContext.current)
                                                            .data(targetUrl.ifBlank { com.lofiq.R.drawable.app_logo })
                                                            .size(720, 720)
                                                            .precision(coil.size.Precision.INEXACT)
                                                            .crossfade(true)
                                                            .error(com.lofiq.R.drawable.app_logo)
                                                            .fallback(com.lofiq.R.drawable.app_logo)
                                                            .build(),
                                                        contentDescription = "Artwork for ${currentSong.title}",
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .clip(RoundedCornerShape(26.dp))
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        FullPlayerContentMode.QUEUE -> {
                            QueueContent(
                                playbackEngine = playbackEngine,
                                onDismiss = { updatePresentation(presentation.closeContent()) },
                                isImmersiveMode = true,
                                isContentExpanded = presentation.isExpanded,
                                onRequestExpand = { updatePresentation(presentation.expandContent()) },
                                onRequestCollapseCompact = { updatePresentation(presentation.collapseToCompact()) },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(vertical = 4.dp)
                            )
                        }

                        FullPlayerContentMode.LYRICS -> {
                            SyncedLyricsContent(
                                playbackEngine = playbackEngine,
                                onClose = { updatePresentation(presentation.closeContent()) },
                                isImmersiveMode = true,
                                isContentExpanded = presentation.isExpanded,
                                onRequestExpand = { updatePresentation(presentation.expandContent()) },
                                onRequestCollapseCompact = { updatePresentation(presentation.collapseToCompact()) },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // 2. Collapsible Lower Content Deck (Hides smoothly when Queue/Lyrics expands)
            val palette = extractedPalette
            val adaptiveAccent = remember(palette) {
                palette?.takeIf { !it.isGrayscale }?.let { it.vibrant ?: it.dominant }
            }
            AnimatedVisibility(
                visible = presentation.shouldShowLowerControls,
                enter = if (reduceMotion) {
                    fadeIn(tween(100))
                } else {
                    expandVertically(
                        expandFrom = Alignment.Top,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMediumLow
                        )
                    ) + fadeIn(tween(220))
                },
                exit = if (reduceMotion) {
                    fadeOut(tween(100))
                } else {
                    shrinkVertically(
                        shrinkTowards = Alignment.Top,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioNoBouncy,
                            stiffness = Spring.StiffnessMedium
                        )
                    ) + fadeOut(tween(150))
                }
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (!presentation.shouldShowLowerControls) Modifier.clearAndSetSemantics {} else Modifier
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Track Information & Action Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 2.dp, end = 2.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Left: Song title & artist (wide layout with smooth playing marquee + clean ellipsis)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                        horizontalAlignment = Alignment.Start
                    ) {
                        Text(
                            text = currentSong.title,
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontFamily = FontFamily.SansSerif,
                                fontWeight = FontWeight.Bold,
                                color = AccentWhite,
                                fontSize = 22.sp,
                                letterSpacing = (-0.3).sp,
                                lineHeight = 26.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (reduceMotion || presentation.isOverlayContentActive || !playerState.isPlaying || hasModalOverlay) {
                                Modifier
                            } else {
                                Modifier.basicMarquee(
                                    iterations = Int.MAX_VALUE,
                                    repeatDelayMillis = 2200,
                                    velocity = 28.dp
                                )
                            }
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = currentSong.artist,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontFamily = FontFamily.SansSerif,
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Right: Single-rim optical glass Favorite + Queue actions with non-overlapping touch bounds
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        PlayerCircularGlassActionButton(
                            onClick = {
                                haptics.play(Haptic.Select)
                                coroutineScope.launch {
                                    libraryRepository?.toggleFavorite(currentSong)
                                }
                            },
                            contentDescription = if (isFavorite) "Remove from favorites" else "Add to favorites",
                            backdrop = playerBgBackdrop,
                            captureBackdrop = capturePlayerBgBackdrop
                        ) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = if (isFavorite) "Remove from favorites" else "Add to favorites",
                                tint = if (isFavorite) Color(0xFFE91E63) else AccentWhite,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        PlayerCircularGlassActionButton(
                            onClick = {
                                haptics.play(Haptic.Tap)
                                updatePresentation(presentation.toggleQueue())
                            },
                            contentDescription = if (presentation.mode == FullPlayerContentMode.QUEUE) "Close Queue" else "Open Queue",
                            backdrop = playerBgBackdrop,
                            captureBackdrop = capturePlayerBgBackdrop
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                contentDescription = if (presentation.mode == FullPlayerContentMode.QUEUE) "Close Queue" else "Open Queue",
                                tint = if (presentation.mode == FullPlayerContentMode.QUEUE) (adaptiveAccent ?: brandColor) else AccentWhite,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // 3. Lyrics Preview + Compact Optical Glass Audio Pipeline Capsule
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FullPlayerLyricLine(
                        playbackEngine = playbackEngine,
                        currentLyrics = currentLyrics,
                        isLyricsLoading = isLyricsLoading,
                        isObscured = hasModalOverlay,
                        onShowLyrics = {
                            haptics.play(Haptic.Tap)
                            updatePresentation(presentation.toggleLyrics())
                        },
                        modifier = Modifier.weight(1f, fill = true)
                    )

                    Spacer(modifier = Modifier.width(10.dp))

                    val badgeLabel = when (val q = pipelineInfo.trackInfo.qualityBadge) {
                        "", "Unknown" -> if (isDownloaded || currentSong.providerId == "local") "Offline" else "Audio"
                        else -> q
                    }

                    val badgeColor = when (badgeLabel) {
                        "Hi-Res" -> Color(0xFF38BDF8)
                        "Lossless" -> Color(0xFF34D399)
                        "Offline" -> Color(0xFF34D399)
                        "HQ" -> Color(0xFFE5C16C)
                        "Standard" -> Color(0xFF93C5FD)
                        else -> Color(0xFFCBD5E1)
                    }

                    val verifiedSampleRate = when {
                        pipelineInfo.trackInfo.sampleRateHz > 0 -> pipelineInfo.trackInfo.compactSampleRate
                        pipelineInfo.decoder.outputSampleRateHz > 0 -> pipelineInfo.decoder.compactSampleRate
                        pipelineInfo.output.sampleRateHz > 0 -> pipelineInfo.output.compactSampleRate
                        else -> null
                    }

                    com.lofiq.feature.player.pipeline.AudioPipelineBadge(
                        badgeLabel = badgeLabel,
                        badgeColor = badgeColor,
                        sampleRateText = verifiedSampleRate,
                        isPlaying = playerState.isPlaying,
                        isVisible = !hasModalOverlay,
                        adaptiveAccent = adaptiveAccent,
                        backdrop = if (capturePlayerBgBackdrop) playerBgBackdrop else null,
                        onClick = { showAudioPipelineDialog = true }
                    )
                }

                // 4. Progress Slider & Timestamps (Isolated from FullPlayerSheet recomposition)
                FullPlayerSeekbarSection(
                    playbackEngine = playbackEngine,
                    durationMs = playerState.durationMs,
                    isPlaying = playerState.isPlaying && !hasModalOverlay,
                    isObscured = hasModalOverlay,
                    seekbarStyle = seekbarStyle,
                    extractedPalette = extractedPalette,
                    onSeekbarStyleClick = { showSeekbarStyleSheet = true }
                )

                // 5. Three Balanced Floating Liquid Glass Playback Controls (Previous, Play/Pause, Next)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(26.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val secondaryControlModifier = if (capturePlayerBgBackdrop) {
                        Modifier
                            .size(54.dp)
                            .liquidGlass(
                                shape = CircleShape,
                                backdrop = playerBgBackdrop,
                                tintAlpha = 0.20f,
                                enableShadow = false,
                                highlightAlpha = 0.44f,
                                rimColor = Color.White.copy(alpha = 0.16f),
                                classicSurfaceColor = Color.White.copy(alpha = 0.10f),
                                classicBorderColor = Color.White.copy(alpha = 0.14f)
                            )
                    } else {
                        Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.16f), CircleShape)
                    }

                    // Lighter Floating Previous Control
                    Box(
                        modifier = Modifier
                            .liquidPressEffect(
                                haptic = null,
                                targetScaleOnPress = 0.90f,
                                onClick = {
                                    haptics.play(Haptic.SkipPrevious)
                                    playbackEngine.previous()
                                }
                            )
                            .then(secondaryControlModifier),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous Track",
                            tint = AccentWhite.copy(alpha = 0.94f),
                            modifier = Modifier.size(30.dp)
                        )
                    }

                    // Primary Circular Optical Glass Play / Pause Control
                    val primaryRimColor = (adaptiveAccent ?: Color.White).copy(
                        alpha = if (adaptiveAccent != null) 0.30f else 0.24f
                    )
                    val primaryBgModifier = if (capturePlayerBgBackdrop) {
                        Modifier
                            .size(72.dp)
                            .liquidGlass(
                                shape = CircleShape,
                                backdrop = playerBgBackdrop,
                                tintAlpha = 0.30f,
                                enableShadow = false,
                                highlightAlpha = 0.60f,
                                rimColor = primaryRimColor,
                                classicSurfaceColor = Color.White.copy(alpha = 0.20f),
                                classicBorderColor = primaryRimColor
                            )
                    } else {
                        Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    colors = listOf(
                                        (adaptiveAccent ?: Color.White).copy(alpha = 0.24f),
                                        Color.White.copy(alpha = 0.14f)
                                    )
                                )
                            )
                            .border(0.9.dp, primaryRimColor, CircleShape)
                    }

                    val mainPlayPauseDesc = when {
                        playerState.isBuffering -> "Buffering playback"
                        playerState.isPlaying -> "Pause"
                        else -> "Play"
                    }
                    Box(
                        modifier = Modifier
                            .liquidPressEffect(
                                haptic = null,
                                targetScaleOnPress = 0.88f,
                                contentDescription = mainPlayPauseDesc,
                                onClick = {
                                    if (playerState.isPlaying) {
                                        haptics.play(Haptic.Pause)
                                    } else {
                                        haptics.play(Haptic.Resume)
                                    }
                                    playbackEngine.togglePlayPause()
                                }
                            )
                            .then(primaryBgModifier),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedContent(
                            targetState = showArtworkBufferingPulse to playerState.isPlaying,
                            transitionSpec = {
                                if (isPerfMode) {
                                    fadeIn(animationSpec = tween(100)) togetherWith fadeOut(animationSpec = tween(100))
                                } else {
                                    (scaleIn(
                                        initialScale = 0.72f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioLowBouncy,
                                            stiffness = Spring.StiffnessMediumLow
                                        )
                                    ) + fadeIn(animationSpec = tween(170))) togetherWith
                                        (scaleOut(targetScale = 0.72f, animationSpec = tween(130)) +
                                            fadeOut(animationSpec = tween(130)))
                                }
                            },
                            label = "fullPlayerPlayPauseMorph"
                        ) { (buffering, playing) ->
                            when {
                                buffering -> {
                                    CircularProgressIndicator(
                                        color = AccentWhite,
                                        strokeWidth = 2.8.dp,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                                playing -> {
                                    Icon(
                                        imageVector = Icons.Rounded.Pause,
                                        contentDescription = "Pause",
                                        tint = AccentWhite,
                                        modifier = Modifier.size(36.dp)
                                    )
                                }
                                else -> {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "Play",
                                        tint = AccentWhite,
                                        modifier = Modifier.size(38.dp)
                                    )
                                }
                            }
                        }
                    }

                    // Lighter Floating Next Control
                    Box(
                        modifier = Modifier
                            .liquidPressEffect(
                                haptic = null,
                                targetScaleOnPress = 0.90f,
                                onClick = {
                                    haptics.play(Haptic.SkipNext)
                                    playbackEngine.next()
                                }
                            )
                            .then(secondaryControlModifier),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Next Track",
                            tint = AccentWhite.copy(alpha = 0.94f),
                            modifier = Modifier.size(30.dp)
                        )
                    }
                }

                // 6. Centered Dual-Control Frosted Glass Capsule (Listen Together / Jam + Audio Output Device)
                val syncState by (syncManager?.syncState ?: MutableStateFlow(com.lofiq.feature.sync.ListenTogetherState.Disconnected)).collectAsState()
                val isJamConnected = syncState is com.lofiq.feature.sync.ListenTogetherState.Connected

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val dualCapsuleShape = RoundedCornerShape(24.dp)
                    val dualCapsuleMod = if (capturePlayerBgBackdrop) {
                        Modifier
                            .height(40.dp)
                            .liquidGlass(
                                shape = dualCapsuleShape,
                                backdrop = playerBgBackdrop,
                                tintAlpha = 0.24f,
                                enableShadow = false,
                                highlightAlpha = 0.50f,
                                rimColor = Color.White.copy(alpha = 0.18f),
                                classicSurfaceColor = Color.White.copy(alpha = 0.10f),
                                classicBorderColor = Color.White.copy(alpha = 0.14f)
                            )
                    } else {
                        Modifier
                            .height(40.dp)
                            .clip(dualCapsuleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.18f), dualCapsuleShape)
                    }
                    Surface(
                        shape = dualCapsuleShape,
                        color = Color.Transparent,
                        modifier = dualCapsuleMod
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                        ) {
                            // Segment 1: Listen Together / Jam
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable {
                                        haptics.play(Haptic.Select)
                                        showListenTogetherSheet = true
                                    }
                                    .padding(horizontal = 13.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Groups,
                                    contentDescription = "Listen Together",
                                    tint = if (isJamConnected) Color(0xFF00E5FF) else AccentWhite.copy(alpha = 0.92f),
                                    modifier = Modifier.size(17.dp)
                                )
                                Text(
                                    text = if (isJamConnected) "Jam" else "Listen Together",
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.SansSerif,
                                        color = if (isJamConnected) Color(0xFF00E5FF) else AccentWhite.copy(alpha = 0.92f),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    maxLines = 1
                                )
                            }

                            // Subtle Glass Divider
                            Box(
                                modifier = Modifier
                                    .width(0.8.dp)
                                    .height(16.dp)
                                    .background(Color.White.copy(alpha = 0.18f))
                            )

                            // Segment 2: Audio Device Route (This Phone / Wired / Bluetooth)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .clickable {
                                        haptics.play(Haptic.Tap)
                                        openAudioPicker()
                                    }
                                    .padding(horizontal = 13.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = audioDevice.icon,
                                    contentDescription = "Audio Route: ${audioDevice.name}",
                                    tint = if (audioDevice.isBluetooth) Color(0xFF7DD3FC) else AccentWhite.copy(alpha = 0.92f),
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = audioDevice.name,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = FontFamily.SansSerif,
                                        color = AccentWhite.copy(alpha = 0.92f),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                // Swipe-up gesture interaction area at bottom of normal player to reveal Queue (plus TalkBack/click fallback)
                if (!presentation.isOverlayContentActive) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 36.dp)
                            .semantics {
                                role = Role.Button
                                contentDescription = "Open Up Next Queue"
                            }
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Open Up Next Queue"
                            ) {
                                haptics.play(Haptic.Expand)
                                updatePresentation(presentation.openQueue())
                            }
                            .pointerInput(Unit) {
                                var swipeUpDrag = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { swipeUpDrag = 0f },
                                    onDragEnd = { swipeUpDrag = 0f },
                                    onDragCancel = { swipeUpDrag = 0f },
                                    onVerticalDrag = { change, dragAmount ->
                                        swipeUpDrag += dragAmount
                                        if (swipeUpDrag < -25f) {
                                            change.consume()
                                            haptics.play(Haptic.Expand)
                                            updatePresentation(presentation.openQueue())
                                            swipeUpDrag = 0f
                                        }
                                    }
                                )
                            }
                    )
                }
            }
            }
        }
        } // End LocalAppBackdrop provider
        }
        } // End blurred player background wrapper

        // Premium Blurred Liquid Glass Player Overflow Menu
        if (actionsOverflowTransition.currentState || actionsOverflowTransition.targetState) {
            val downloadSubtitle = when {
                downloadInfo.state == com.lofiq.data.download.DownloadState.WAITING_FOR_WIFI -> "Waiting for Wi-Fi to resume..."
                downloadInfo.state == com.lofiq.data.download.DownloadState.WAITING_FOR_NETWORK -> "Waiting for internet to resume..."
                downloadInfo.state == com.lofiq.data.download.DownloadState.PAUSED -> "Download paused — tap to resume"
                downloadInfo.state == com.lofiq.data.download.DownloadState.QUEUED -> "Queued for offline download..."
                downloadInfo.state == com.lofiq.data.download.DownloadState.RESOLVING -> "Preparing offline stream..."
                downloadInfo.state == com.lofiq.data.download.DownloadState.VERIFYING -> "Verifying audio file..."
                isDownloading -> "Downloading ${(downloadProgress * 100).toInt()}%..."
                isDownloaded -> "Saved with cover art (playable in external players)"
                else -> "Save to Music/LofiQ with album cover art"
            }
            val timerSubtitle = if (timerState.isActive) {
                if (timerState.isEndOfTrack) "Stops at end of this track"
                else String.format("%02d:%02d remaining", timerState.remainingSeconds / 60, timerState.remainingSeconds % 60)
            } else {
                "Auto-stop music with rotary dial"
            }

            val anchorFractionY = remember(showActionsSheet) {
                val root = overlayBoundsTracker.rootBounds
                val btn = overlayBoundsTracker.moreButtonBounds
                if (root != null && btn != null && root.height > 0f) {
                    ((btn.center.y - root.top) / root.height).coerceIn(0.03f, 0.88f)
                } else {
                    null
                }
            }

            PlayerOverflowMenuOverlay(
                transition = actionsOverflowTransition,
                song = currentSong,
                isFavorite = isFavorite,
                isDisliked = isDisliked,
                isDownloaded = isDownloaded,
                isDownloading = isDownloading,
                downloadProgress = downloadProgress,
                downloadSubtitle = downloadSubtitle,
                timerSubtitle = timerSubtitle,
                hasLyrics = currentLyrics != null,
                hasAlbumAction = musicRepository != null,
                hasSyncManager = syncManager != null,
                backdrop = playerMenuBackdrop,
                anchorFractionY = anchorFractionY,
                onDismiss = { showActionsSheet = false },
                onLikeClick = {
                    if (!isFavorite) {
                        dislikedSongIds = dislikedSongIds - currentSong.id
                    }
                    coroutineScope.launch {
                        libraryRepository?.toggleFavorite(currentSong)
                    }
                },
                onDislikeClick = {
                    val nowDisliked = !isDisliked
                    dislikedSongIds = if (nowDisliked) {
                        dislikedSongIds + currentSong.id
                    } else {
                        dislikedSongIds - currentSong.id
                    }
                    if (nowDisliked) {
                        playbackEngine.markSongDisliked(currentSong, skipIfCurrent = false)
                        if (isFavorite) {
                            coroutineScope.launch {
                                libraryRepository?.toggleFavorite(currentSong)
                            }
                        }
                    }
                    Toast.makeText(
                        context,
                        if (nowDisliked) "We'll suggest less like '${currentSong.title}'" else "Dislike removed",
                        Toast.LENGTH_SHORT
                    ).show()
                },
                onShareClick = {
                    showActionsSheet = false
                    runCatching {
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, currentSong.title)
                            putExtra(Intent.EXTRA_TEXT, buildSongShareText(currentSong))
                        }
                        context.startActivity(Intent.createChooser(shareIntent, "Share Song"))
                    }
                },
                onPlayNextClick = {
                    playbackEngine.playNextInQueue(currentSong)
                    Toast.makeText(context, "Playing next: ${currentSong.title}", Toast.LENGTH_SHORT).show()
                    showActionsSheet = false
                },
                onAddToQueueClick = {
                    playbackEngine.addToQueue(currentSong)
                    Toast.makeText(context, "Added to queue: ${currentSong.title}", Toast.LENGTH_SHORT).show()
                    showActionsSheet = false
                },
                onAddToPlaylistClick = {
                    showActionsSheet = false
                    showAddToPlaylistDialog = true
                },
                onDownloadClick = {
                    if (isDownloaded) {
                        haptics.play(Haptic.Select)
                        val localPath = downloadInfo.localFilePath.orEmpty()
                        val destMsg = if (localPath.contains("Music/LofiQ")) {
                            "Saved in Music/LofiQ on device storage"
                        } else {
                            "Saved in in-app storage"
                        }
                        Toast.makeText(context, destMsg, Toast.LENGTH_SHORT).show()
                    } else if (!isDownloading) {
                        haptics.play(Haptic.Select)
                        val needsStoragePermission = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q &&
                            ContextCompat.checkSelfPermission(
                                context,
                                android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                            ) != PackageManager.PERMISSION_GRANTED

                        if (needsStoragePermission) {
                            storagePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        } else {
                            downloadManager?.downloadSong(currentSong, saveToPublicStorage = true)
                            Toast.makeText(
                                context,
                                "Downloading '${currentSong.title}' to Music/LofiQ...",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                },
                onViewAlbumClick = {
                    showActionsSheet = false
                    showAlbumSheet = true
                },
                onLyricsClick = {
                    showActionsSheet = false
                    updatePresentation(presentation.openLyrics())
                },
                onEqualizerClick = {
                    showActionsSheet = false
                    if (effectsController != null) {
                        showEqualizerSheet = true
                    } else {
                        onOpenEqualizer?.invoke()
                    }
                },
                onSleepTimerClick = {
                    showActionsSheet = false
                    showSleepTimerSheet = true
                },
                onAudioPipelineClick = {
                    showActionsSheet = false
                    showAudioPipelineDialog = true
                },
                onListenTogetherClick = {
                    showActionsSheet = false
                    showListenTogetherSheet = true
                }
            )
        }

        // In-Place Equalizer Modal Bottom Sheet
        if (showEqualizerSheet && effectsController != null) {
            com.lofiq.feature.equalizer.EqualizerBottomSheet(
                effectsController = effectsController,
                onDismiss = { showEqualizerSheet = false }
            )
        }

        // Sleep Timer Sheet (Rotary clock picker / countdown)
        if (showSleepTimerSheet && sleepTimerManager != null) {
            SleepTimerSheet(
                sleepTimerManager = sleepTimerManager,
                onDismiss = { showSleepTimerSheet = false }
            )
        }

        // Add to Playlist Dialog
        if (showAddToPlaylistDialog && libraryRepository != null) {
            com.lofiq.feature.playlist.AddToPlaylistDialog(
                song = currentSong,
                libraryRepository = libraryRepository,
                onDismiss = { showAddToPlaylistDialog = false }
            )
        }

        // View Album Tracks Sheet
        if (showAlbumSheet && musicRepository != null) {
            AlbumSongsSheet(
                albumName = currentSong.album,
                artistName = currentSong.artist,
                artworkUrl = currentSong.artworkUrl.ifEmpty { currentSong.highResArtworkUrl },
                musicRepository = musicRepository,
                playbackEngine = playbackEngine,
                onDismiss = { showAlbumSheet = false }
            )
        }

        // Listen Together Live Room Sheet
        if (showListenTogetherSheet && syncManager != null) {
            com.lofiq.feature.sync.ListenTogetherBottomSheet(
                syncManager = syncManager,
                initialMode = com.lofiq.feature.sync.ListenTogetherMode.CHOICE,
                onDismiss = { showListenTogetherSheet = false }
            )
        }

        if (showSeekbarStyleSheet) {
            com.lofiq.feature.settings.SeekbarStyleBottomSheet(
                currentStyle = seekbarStyle,
                onSelectStyle = { newStyle ->
                    onSeekbarStyleChange?.invoke(newStyle)
                    showSeekbarStyleSheet = false
                },
                onDismiss = { showSeekbarStyleSheet = false }
            )
        }

        if (showAudioPipelineDialog) {
            com.lofiq.feature.player.pipeline.AudioPipelineDialog(
                pipelineInfo = pipelineInfo,
                onDismissRequest = { showAudioPipelineDialog = false },
                onOpenEqualizer = onOpenEqualizer,
                extractedPalette = extractedPalette
            )
        }
    }
}

@Composable
private fun FullPlayerLyricLine(
    playbackEngine: PlaybackEngine,
    currentLyrics: com.lofiq.data.lyrics.model.Lyrics?,
    isLyricsLoading: Boolean,
    isObscured: Boolean,
    onShowLyrics: () -> Unit,
    modifier: Modifier = Modifier
) {
    val timingOffsetMs by playbackEngine.lyricsTimingOffsetMs.collectAsStateWithLifecycle()
    val isSyncedLyrics = currentLyrics?.syncType == LyricsSyncType.LINE_SYNCED ||
        currentLyrics?.syncType == LyricsSyncType.WORD_SYNCED

    var syncedActiveLineIdx by remember(currentLyrics) { mutableIntStateOf(-1) }
    LaunchedEffect(playbackEngine, currentLyrics, timingOffsetMs, isSyncedLyrics, isObscured) {
        val lyricsObj = currentLyrics
        if (!isSyncedLyrics || lyricsObj == null || isObscured) return@LaunchedEffect
        playbackEngine.playbackProgress.collect { progress ->
            val resolved = lyricsObj.resolveActiveLineIndex(progress.positionMs, timingOffsetMs)
            if (resolved != syncedActiveLineIdx) {
                syncedActiveLineIdx = resolved
            }
        }
    }

    val activeLyricText = remember(currentLyrics, syncedActiveLineIdx, isLyricsLoading, isSyncedLyrics) {
        val lines = currentLyrics?.lines
        if (currentLyrics != null && !lines.isNullOrEmpty() && isSyncedLyrics) {
            lines.getOrNull(syncedActiveLineIdx)?.text ?: lines.firstOrNull()?.text ?: "Lyrics available"
        } else if (isLyricsLoading) {
            "Fetching synced lyrics..."
        } else if (!lines.isNullOrEmpty()) {
            lines.firstOrNull()?.text ?: "View lyrics"
        } else {
            "Tap for lyrics"
        }
    }

    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onShowLyrics)
            .padding(vertical = 2.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.FormatQuote,
            contentDescription = null,
            tint = if (isSyncedLyrics) Color(0xFFC084FC) else Color.White.copy(alpha = 0.5f),
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = activeLyricText,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.SansSerif,
                color = if (isSyncedLyrics) AccentWhite else Color.White.copy(alpha = 0.70f),
                fontSize = 13.sp,
                fontWeight = if (isSyncedLyrics) FontWeight.Medium else FontWeight.Normal
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun FullPlayerSeekbarSection(
    playbackEngine: PlaybackEngine,
    durationMs: Long,
    isPlaying: Boolean,
    isObscured: Boolean,
    seekbarStyle: SeekbarStyle,
    extractedPalette: com.lofiq.ui.theme.ArtworkAtmospherePalette?,
    onSeekbarStyleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var observedProgress by remember { mutableStateOf(playbackEngine.playbackProgress.value) }
    LaunchedEffect(playbackEngine, isObscured) {
        if (!isObscured) {
            observedProgress = playbackEngine.playbackProgress.value
            playbackEngine.playbackProgress.collect { progress ->
                observedProgress = progress
            }
        }
    }
    var isUserSeeking by remember { mutableStateOf(false) }
    var seekPositionMs by remember { mutableFloatStateOf(0f) }

    val currentPos = if (isUserSeeking) seekPositionMs.toLong() else observedProgress.positionMs
    val duration = (if (durationMs > 0) durationMs else observedProgress.durationMs).coerceAtLeast(1L)
    val progressFraction = (currentPos.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    val remainingMs = (duration - currentPos).coerceAtLeast(0L)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
    ) {
        CustomPlayerSeekbar(
            progress = progressFraction,
            duration = duration,
            currentPosition = currentPos,
            isPlaying = isPlaying,
            style = seekbarStyle,
            primaryColor = extractedPalette?.vibrant?.takeIf { !extractedPalette.isGrayscale }
                ?: extractedPalette?.dominant?.takeIf { !extractedPalette.isGrayscale },
            secondaryColor = extractedPalette?.secondary?.takeIf { !extractedPalette.isGrayscale }
                ?: extractedPalette?.dominant?.takeIf { !extractedPalette.isGrayscale },
            onSeek = { targetMs ->
                playbackEngine.seekTo(targetMs)
                isUserSeeking = false
            },
            onSeeking = { isSeeking, fraction ->
                isUserSeeking = isSeeking
                seekPositionMs = fraction * duration
            },
            onLongPress = onSeekbarStyleClick,
            modifier = Modifier.fillMaxWidth()
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = TimeFormatUtils.formatMs(currentPos),
                style = MaterialTheme.typography.labelSmall.copy(
                    color = Color.White.copy(alpha = 0.72f),
                    fontWeight = FontWeight.Medium,
                    fontSize = 11.sp,
                    fontFeatureSettings = "tnum"
                )
            )
                Text(
                    text = "-${TimeFormatUtils.formatMs(remainingMs)}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = Color.White.copy(alpha = 0.72f),
                        fontWeight = FontWeight.Medium,
                        fontSize = 11.sp,
                        fontFeatureSettings = "tnum"
                    )
                )
        }
    }
}

@Composable
private fun PlayerCircularGlassActionButton(
    onClick: () -> Unit,
    contentDescription: String,
    backdrop: LayerBackdrop,
    captureBackdrop: Boolean,
    modifier: Modifier = Modifier,
    visualModifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = visualModifier
                .size(40.dp)
                .then(
                    if (captureBackdrop) {
                        Modifier.liquidGlass(
                            shape = CircleShape,
                            backdrop = backdrop,
                            tintAlpha = 0.22f,
                            enableShadow = false,
                            highlightAlpha = 0.44f,
                            rimColor = Color.White.copy(alpha = 0.20f),
                            classicSurfaceColor = Color.White.copy(alpha = 0.14f),
                            classicBorderColor = Color.White.copy(alpha = 0.16f)
                        )
                    } else {
                        Modifier
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.14f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                    }
                ),
            contentAlignment = Alignment.Center,
            content = content
        )
    }
}

private class PlayerOverlayBoundsTracker(
    var rootBounds: Rect? = null,
    var moreButtonBounds: Rect? = null
)

