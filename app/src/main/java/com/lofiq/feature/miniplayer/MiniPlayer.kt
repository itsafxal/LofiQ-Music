package com.lofiq.feature.miniplayer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import com.lofiq.core.common.ArtworkUtils
import com.lofiq.core.model.LofiQPlayerState
import com.lofiq.core.model.Song
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.ui.animation.LiquidPlayPauseButton
import com.lofiq.ui.animation.liquidPressEffect
import com.lofiq.ui.components.ArtworkImage
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.LiquidGlassOptics
import com.lofiq.ui.theme.LiquidGlassTokens
import com.lofiq.ui.theme.LocalAppBackdrop
import com.lofiq.ui.theme.LocalBrandColor
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import com.lofiq.ui.theme.LocalReducedMotionEnabled
import com.lofiq.ui.theme.isGlassRenderEffectSupported
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.isLiveBackdrop
import com.lofiq.ui.theme.liquidGlass
import kotlin.math.roundToInt

/**
 * LofiQ Floating Frosted Glass Mini Player with Haptics and Swipe-Down-To-Stop.
 * Morphs cleanly between the full-width stacked bar (compactFraction = 0f) and the
 * compact side-by-side capsule (compactFraction = 1f) with circular artwork, Play/Pause,
 * Next Track, and lower-edge progress indicator while keeping a single shared playback session.
 */
private val MINI_EXPANDED_SHAPE = RoundedCornerShape(18.dp)
private val MINI_COMPACT_SHAPE = RoundedCornerShape(32.dp)
private val MINI_ARTWORK_EXPANDED_SHAPE = RoundedCornerShape(10.dp)

@Composable
fun MiniPlayer(
    playbackEngine: PlaybackEngine,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onDismissSession: ((Long) -> Unit)? = null,
    compactFraction: Float = 0f,
    horizontalMargin: Dp = 14.dp,
    verticalMargin: Dp = 4.dp
) {
    val currentSong by playbackEngine.currentSongFlow.collectAsState()
    val isPlaying by playbackEngine.isPlayingFlow.collectAsState()
    val isBuffering = com.lofiq.ui.components.rememberDebouncedPlaybackBuffering(playbackEngine)
    val sessionGeneration by playbackEngine.playbackSessionGeneration.collectAsState()
    val song = currentSong ?: return

    MiniPlayer(
        currentSong = song,
        isPlaying = isPlaying,
        isBuffering = isBuffering,
        playbackEngine = playbackEngine,
        onPlayPauseClick = { playbackEngine.togglePlayPause() },
        onNextClick = { playbackEngine.next() },
        onClick = onClick,
        onDismiss = onDismiss,
        modifier = modifier,
        sessionKey = sessionGeneration,
        onDismissSession = onDismissSession,
        compactFraction = compactFraction,
        horizontalMargin = horizontalMargin,
        verticalMargin = verticalMargin
    )
}

@Composable
fun MiniPlayer(
    currentSong: Song,
    isPlaying: Boolean,
    isBuffering: Boolean = false,
    playbackEngine: PlaybackEngine? = null,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    sessionKey: Long = 0L,
    onDismissSession: ((Long) -> Unit)? = null,
    compactFraction: Float = 0f,
    horizontalMargin: Dp = 14.dp,
    verticalMargin: Dp = 4.dp
) {
    val haptics = rememberHaptics()
    val isLiquidGlass = isLiquidGlassActive()
    val isPerfMode = LocalPerformanceModeEnabled.current
    val isReducedMotion = LocalReducedMotionEnabled.current
    val reduceMotion = isPerfMode || isReducedMotion
    val brandColor = LocalBrandColor.current
    val festiveTheme = com.lofiq.core.theme.LocalFestiveTheme.current
    val clampedCompact = compactFraction.coerceIn(0f, 1f)

    val miniPlayerInteractionSource = remember { MutableInteractionSource() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnDismissSession by rememberUpdatedState(onDismissSession)

    var dragOffsetY by remember(sessionKey) { mutableFloatStateOf(0f) }
    var isDismissed by remember(sessionKey) { mutableStateOf(false) }
    var dismissedSessionKey by remember(sessionKey) { mutableLongStateOf(sessionKey) }
    var hasNotifiedDismiss by remember(sessionKey) { mutableStateOf(false) }

    val animatedOffsetY by animateFloatAsState(
        targetValue = if (isDismissed) 200f else dragOffsetY,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "miniPlayerDragOffset",
        finishedListener = {
            if (isDismissed && !hasNotifiedDismiss) {
                hasNotifiedDismiss = true
                val sessionCallback = currentOnDismissSession
                if (sessionCallback != null) {
                    sessionCallback(dismissedSessionKey)
                } else {
                    currentOnDismiss()
                }
            }
        }
    )

    // Artwork Playback Scale Animation (Subtle breathing scale when playing)
    val artworkScale by animateFloatAsState(
        targetValue = if (isPlaying && !reduceMotion) 1.0f else 0.95f,
        animationSpec = if (isReducedMotion) snap() else spring(
            dampingRatio = Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "miniPlayerArtworkScale"
    )

    val outerShape = when {
        clampedCompact >= 0.98f -> MINI_COMPACT_SHAPE
        clampedCompact <= 0.02f -> MINI_EXPANDED_SHAPE
        else -> RoundedCornerShape(lerp(18.dp, 32.dp, clampedCompact))
    }
    val artworkSize = lerp(46.dp, 42.dp, clampedCompact)
    val artworkShape = when {
        clampedCompact >= 0.98f -> CircleShape
        clampedCompact <= 0.02f -> MINI_ARTWORK_EXPANDED_SHAPE
        else -> RoundedCornerShape(lerp(10.dp, artworkSize / 2, clampedCompact))
    }
    val playPauseSize = lerp(42.dp, 40.dp, clampedCompact)
    val playPauseIconSize = lerp(24.dp, 21.dp, clampedCompact)
    val nextButtonSize = lerp(40.dp, 40.dp, clampedCompact)
    val rowVerticalPadding = lerp(8.dp, 9.dp, clampedCompact)
    val rowStartPadding = lerp(12.dp, 8.dp, clampedCompact)
    val rowEndPadding = lerp(12.dp, 8.dp, clampedCompact)
    val minContainerHeight = lerp(62.dp, 64.dp, clampedCompact)
    val nextTrackVisibility = (1f - clampedCompact * 2.2f).coerceIn(0f, 1f)
    val borderBrush = remember(isLiquidGlass, festiveTheme.isActive, festiveTheme.primaryColor, festiveTheme.secondaryColor) {
        when {
            festiveTheme.isActive -> Brush.horizontalGradient(
                colors = listOf(
                    festiveTheme.primaryColor.copy(alpha = 0.48f),
                    Color.White.copy(alpha = 0.34f),
                    festiveTheme.secondaryColor.copy(alpha = 0.44f)
                )
            )
            isLiquidGlass -> LiquidGlassTokens.specularBorder(0.42f)
            else -> Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.20f),
                    Color.White.copy(alpha = 0.06f)
                )
            )
        }
    }
    val backgroundBrush = remember(isLiquidGlass, festiveTheme.isActive, festiveTheme.primaryColor, festiveTheme.secondaryColor) {
        if (isLiquidGlass) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF1E1E26).copy(alpha = 0.88f),
                    Color(0xFF101016).copy(alpha = 0.94f)
                )
            )
        } else {
            // 100% opaque surface avoids unblurred list/artwork bleed-through in Performance Mode
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF1C1C23),
                    Color(0xFF13131A)
                )
            )
        }
    }
    val optimalArtworkUrl = remember(currentSong.id, currentSong.highResArtworkUrl, currentSong.artworkUrl) {
        ArtworkUtils.getOptimalArtwork(currentSong)
    }

    val backdrop = LocalAppBackdrop.current
    val hasFullLevelAGlass = isLiquidGlass && isGlassRenderEffectSupported() && backdrop.isLiveBackdrop()
    val settledShadowEnabled = clampedCompact !in 0.02f..0.98f

    val miniSurfaceModifier = if (hasFullLevelAGlass) {
        Modifier
            .liquidGlass(
                shape = outerShape,
                backdrop = backdrop,
                tintAlpha = LiquidGlassOptics.DEFAULT_SURFACE_OPACITY,
                enableShadow = settledShadowEnabled,
                shadowElevationDp = 16f,
                classicSurfaceColor = Color(0xFF15151B)
            )
            .then(
                if (festiveTheme.isActive) {
                    Modifier.border(width = 1.dp, brush = borderBrush, shape = outerShape)
                } else {
                    Modifier
                }
            )
    } else {
        Modifier
            .shadow(
                elevation = when {
                    !settledShadowEnabled -> 0.dp
                    isLiquidGlass -> 8.dp
                    else -> 6.dp
                },
                shape = outerShape,
                spotColor = Color.Black.copy(alpha = if (isLiquidGlass) 0.56f else 0.42f)
            )
            .border(
                width = 1.dp,
                brush = borderBrush,
                shape = outerShape
            )
            .clip(outerShape)
            .background(backgroundBrush)
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalMargin, vertical = verticalMargin)
            .offset { IntOffset(0, animatedOffsetY.roundToInt()) }
            .graphicsLayer {
                alpha = (1f - (animatedOffsetY / 180f)).coerceIn(0f, 1f)
            }
            .draggable(
                orientation = Orientation.Vertical,
                enabled = !isDismissed,
                state = rememberDraggableState { delta ->
                    if (delta > 0 || dragOffsetY > 0) {
                        dragOffsetY = (dragOffsetY + delta).coerceAtLeast(0f)
                    }
                },
                onDragStopped = { velocity ->
                    if (dragOffsetY > 60f || velocity > 400f) {
                        haptics.play(Haptic.ToggleOff)
                        dismissedSessionKey = sessionKey
                        isDismissed = true
                    } else {
                        dragOffsetY = 0f
                    }
                }
            )
            .then(miniSurfaceModifier)
            .clickable(
                enabled = !isDismissed,
                interactionSource = miniPlayerInteractionSource,
                indication = LocalIndication.current
            ) {
                haptics.play(Haptic.Expand)
                onClick()
            }
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minContainerHeight)
                .then(
                    if (festiveTheme.isActive) {
                        Modifier.background(
                            Brush.horizontalGradient(
                                listOf(
                                    festiveTheme.primaryColor.copy(alpha = 0.12f),
                                    Color.Transparent,
                                    festiveTheme.secondaryColor.copy(alpha = 0.10f)
                                )
                            )
                        )
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        start = rowStartPadding,
                        end = rowEndPadding,
                        top = rowVerticalPadding,
                        bottom = rowVerticalPadding
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // High-Res Artwork morphing smoothly from rounded-square to CircleShape in compact mode
                Box(
                    modifier = Modifier.graphicsLayer {
                        scaleX = artworkScale
                        scaleY = artworkScale
                    }
                ) {
                    ArtworkImage(
                        artworkUrl = optimalArtworkUrl,
                        contentDescription = currentSong.title,
                        size = artworkSize,
                        shape = artworkShape
                    )
                    if (festiveTheme.isActive) {
                        com.lofiq.ui.components.FestiveOrnamentBadge(
                            festiveTheme = festiveTheme,
                            size = lerp(18.dp, 15.dp, clampedCompact),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 5.dp, y = (-5).dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(lerp(12.dp, 8.dp, clampedCompact)))

                // Title & Artist with animated text transitions
                Column(modifier = Modifier.weight(1f)) {
                    AnimatedContent(
                        targetState = currentSong.title,
                        transitionSpec = {
                            if (isPerfMode) {
                                fadeIn(tween(100)) togetherWith fadeOut(tween(100))
                            } else {
                                (fadeIn(tween(200)) + scaleIn(initialScale = 0.95f)) togetherWith
                                    (fadeOut(tween(150)) + scaleOut(targetScale = 0.95f))
                            }
                        },
                        label = "miniPlayerTitleAnim"
                    ) { title ->
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = AccentWhite,
                                fontSize = if (clampedCompact >= 0.5f) 14.5.sp else 14.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(1.dp))
                    Text(
                        text = currentSong.artist,
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = Color.White.copy(alpha = 0.70f),
                            fontSize = if (clampedCompact >= 0.5f) 12.5.sp else 12.sp,
                            fontWeight = FontWeight.Normal
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.width(lerp(8.dp, 4.dp, clampedCompact)))

                // Smooth Liquid Play / Pause Button (shows smooth circular spinner during active buffering)
                LiquidPlayPauseButton(
                    isPlaying = isPlaying,
                    isBuffering = isBuffering,
                    onClick = onPlayPauseClick,
                    size = playPauseSize,
                    iconSize = playPauseIconSize
                )

                // Next Track Button — retained in expanded mode, omitted in compact mode
                if (nextTrackVisibility > 0.01f) {
                    Spacer(modifier = Modifier.width(6.dp * nextTrackVisibility))

                    Box(
                        modifier = Modifier
                            .size(nextButtonSize * nextTrackVisibility)
                            .graphicsLayer {
                                alpha = nextTrackVisibility
                                scaleX = nextTrackVisibility
                                scaleY = nextTrackVisibility
                            }
                            .clip(CircleShape)
                            .background(Color.Transparent)
                            .liquidPressEffect(
                                haptic = Haptic.SkipNext,
                                contentDescription = "Next Track",
                                onClick = onNextClick
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Next Track",
                            tint = AccentWhite,
                            modifier = Modifier.size(24.dp * nextTrackVisibility)
                        )
                    }
                }
            }

            // Hairline Animated Progress Indicator along the lower edge — isolated recomposition & corner-safe inset
            if (playbackEngine != null) {
                val progressInset = lerp(10.dp, 26.dp, clampedCompact)
                MiniPlayerProgress(
                    playbackEngine = playbackEngine,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = progressInset)
                        .clip(CircleShape)
                )
            }
        }
    }
}

@Composable
private fun MiniPlayerProgress(
    playbackEngine: PlaybackEngine,
    modifier: Modifier = Modifier
) {
    val progressState by playbackEngine.playbackProgress.collectAsState()
    val festiveTheme = com.lofiq.core.theme.LocalFestiveTheme.current
    val activeColor = if (festiveTheme.isActive) {
        androidx.compose.ui.graphics.lerp(AccentWhite, festiveTheme.primaryColor, 0.32f)
    } else {
        AccentWhite.copy(alpha = 0.90f)
    }
    LinearProgressIndicator(
        progress = { progressState.progressFraction },
        modifier = modifier
            .fillMaxWidth()
            .height(2.5.dp),
        color = activeColor,
        trackColor = Color.White.copy(alpha = 0.10f)
    )
}

@Composable
fun MiniPlayer(
    playerState: LofiQPlayerState,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentSong = playerState.currentSong ?: return
    MiniPlayer(
        currentSong = currentSong,
        isPlaying = playerState.isPlaying,
        playbackEngine = null,
        onPlayPauseClick = onPlayPauseClick,
        onNextClick = onNextClick,
        onClick = onClick,
        onDismiss = onDismiss,
        modifier = modifier
    )
}
