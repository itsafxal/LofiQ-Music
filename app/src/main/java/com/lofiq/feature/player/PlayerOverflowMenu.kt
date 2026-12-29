package com.lofiq.feature.player

import android.os.Build
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.focusProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FormatQuote
import androidx.compose.material.icons.rounded.GroupWork
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.ThumbDown
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.core.model.Song
import com.lofiq.ui.backdrop.Backdrop
import com.lofiq.ui.backdrop.backdrops.emptyBackdrop
import com.lofiq.ui.components.glass.specularGlassBorder
import com.lofiq.ui.components.glass.specularInnerSheen
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.LiquidGlassTokens
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import com.lofiq.ui.theme.TextSecondary
import com.lofiq.ui.theme.isGlassRenderEffectSupported
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.isLiveBackdrop
import com.lofiq.ui.theme.liquidGlass

internal enum class OverflowActionId {
    ADD_TO_PLAYLIST,
    PLAY_NEXT,
    ADD_TO_QUEUE,
    DOWNLOAD,
    OPEN_ALBUM,
    LYRICS,
    EQUALIZER,
    SONG_INFO,
    SLEEP_TIMER,
    LISTEN_TOGETHER
}

internal fun resolveOverflowActionGroups(
    hasAlbumAction: Boolean,
    hasSyncManager: Boolean
): List<List<OverflowActionId>> {
    val groupLibraryAndQueue = buildList {
        add(OverflowActionId.ADD_TO_PLAYLIST)
        add(OverflowActionId.PLAY_NEXT)
        add(OverflowActionId.ADD_TO_QUEUE)
    }
    val groupTrackDetails = buildList {
        add(OverflowActionId.DOWNLOAD)
        if (hasAlbumAction) add(OverflowActionId.OPEN_ALBUM)
        add(OverflowActionId.LYRICS)
    }
    val groupAudioAndTools = buildList {
        add(OverflowActionId.EQUALIZER)
        add(OverflowActionId.SONG_INFO)
        add(OverflowActionId.SLEEP_TIMER)
        if (hasSyncManager) add(OverflowActionId.LISTEN_TOGETHER)
    }
    return listOf(groupLibraryAndQueue, groupTrackDetails, groupAudioAndTools)
}

internal fun computeOverflowPanelWidthDp(screenWidthDp: Int): Float =
    (screenWidthDp * 0.70f).coerceIn(244f, 340f).coerceAtMost((screenWidthDp - 24f).coerceAtLeast(210f))

internal fun computeOverflowTransformOriginY(anchorFractionY: Float?): Float =
    (anchorFractionY ?: 0.06f).coerceIn(0.03f, 0.88f)

internal fun buildSongShareText(song: Song): String {
    val cleanTitle = song.title.trim().ifBlank { "Unknown Track" }
    val cleanArtist = song.artist.trim().ifBlank { "Unknown Artist" }
    val isYouTubeId = song.id.length == 11 && song.id.matches(Regex("^[a-zA-Z0-9_-]{11}$"))
    return if (isYouTubeId) {
        "Listening to $cleanTitle by $cleanArtist on LofiQ\nhttps://music.youtube.com/watch?v=${song.id}"
    } else {
        "Listening to $cleanTitle by $cleanArtist on LofiQ"
    }
}

@Composable
internal fun rememberPlayerOverflowBlurRadius(
    transition: Transition<Boolean>
): Dp {
    val isGlass = isLiquidGlassActive()
    val supportsRealBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val blurRadius by transition.animateDp(
        transitionSpec = {
            if (targetState) tween(durationMillis = 230) else tween(durationMillis = 160)
        },
        label = "playerOverflowBackdropBlur"
    ) { visible ->
        if (visible && isGlass && supportsRealBlur) 18.dp else 0.dp
    }
    return blurRadius
}

/**
 * Tall, right-aligned (~70% screen width) floating Liquid Glass Player Overflow Menu.
 * Features a Like | Dislike | Share header row, grouped existing LofiQ actions,
 * translucent frosted glass letting blurred album colors shine through, and
 * scale/fade transitions originating directly from the active three-dot button.
 */
@Composable
internal fun PlayerOverflowMenuOverlay(
    transition: Transition<Boolean>,
    song: Song,
    isFavorite: Boolean,
    isDisliked: Boolean,
    isDownloaded: Boolean,
    isDownloading: Boolean,
    downloadProgress: Float,
    downloadSubtitle: String,
    timerSubtitle: String,
    hasLyrics: Boolean,
    hasAlbumAction: Boolean,
    hasSyncManager: Boolean,
    backdrop: Backdrop = emptyBackdrop(),
    anchorFractionY: Float? = null,
    onDismiss: () -> Unit,
    onLikeClick: () -> Unit,
    onDislikeClick: () -> Unit,
    onShareClick: () -> Unit,
    onPlayNextClick: () -> Unit,
    onAddToQueueClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onViewAlbumClick: () -> Unit,
    onLyricsClick: () -> Unit,
    onEqualizerClick: () -> Unit,
    onSleepTimerClick: () -> Unit,
    onAudioPipelineClick: () -> Unit,
    onListenTogetherClick: () -> Unit
) {
    val haptics = rememberHaptics()
    val isGlass = isLiquidGlassActive()
    val isPerfMode = LocalPerformanceModeEnabled.current
    val configuration = LocalConfiguration.current

    val originY = computeOverflowTransformOriginY(anchorFractionY)

    val scrimAlpha by transition.animateFloat(
        transitionSpec = {
            if (targetState) tween(durationMillis = 210) else tween(durationMillis = 160)
        },
        label = "playerOverflowScrimAlpha"
    ) { visible ->
        if (visible) 0.24f else 0f
    }

    val panelScaleX by transition.animateFloat(
        transitionSpec = {
            if (isPerfMode) {
                tween(durationMillis = 120)
            } else if (targetState) {
                spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow)
            } else {
                tween(durationMillis = 160, easing = FastOutLinearInEasing)
            }
        },
        label = "playerOverflowPanelScaleX"
    ) { visible ->
        if (visible) 1f else if (isPerfMode) 0.96f else 0.78f
    }

    val panelScaleY by transition.animateFloat(
        transitionSpec = {
            if (isPerfMode) {
                tween(durationMillis = 120)
            } else if (targetState) {
                spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow)
            } else {
                tween(durationMillis = 165, easing = FastOutLinearInEasing)
            }
        },
        label = "playerOverflowPanelScaleY"
    ) { visible ->
        if (visible) 1f else if (isPerfMode) 0.94f else 0.64f
    }

    val panelAlpha by transition.animateFloat(
        transitionSpec = {
            if (targetState) tween(durationMillis = 190) else tween(durationMillis = 145)
        },
        label = "playerOverflowPanelAlpha"
    ) { visible ->
        if (visible) 1f else 0f
    }

    var dragOffsetX by remember(transition.targetState) { mutableFloatStateOf(0f) }

    val panelWidth = computeOverflowPanelWidthDp(configuration.screenWidthDp).dp
    val panelShape = RoundedCornerShape(24.dp)
    val actionGroups = remember(hasAlbumAction, hasSyncManager) {
        resolveOverflowActionGroups(
            hasAlbumAction = hasAlbumAction,
            hasSyncManager = hasSyncManager
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Light click-through blocking scrim preserving visible blurred artwork colors
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrimAlpha))
                .focusProperties { canFocus = false }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )

        val hasLevelAGlass = isGlass && backdrop.isLiveBackdrop() && isGlassRenderEffectSupported() && panelAlpha > 0.01f
        val panelSurfaceModifier = if (hasLevelAGlass) {
            Modifier.liquidGlass(
                shape = panelShape,
                backdrop = backdrop,
                tintAlpha = 0.52f,
                enableShadow = true,
                shadowElevationDp = 24f,
                classicSurfaceColor = LiquidGlassTokens.ClassicSurfaceElevated.copy(alpha = 0.97f),
                layerBlock = {
                    scaleX = panelScaleX
                    scaleY = panelScaleY
                    alpha = panelAlpha
                    translationX = dragOffsetX
                    transformOrigin = TransformOrigin(0.92f, originY)
                }
            )
        } else if (isGlass) {
            Modifier
                .graphicsLayer {
                    scaleX = panelScaleX
                    scaleY = panelScaleY
                    alpha = panelAlpha
                    translationX = dragOffsetX
                    transformOrigin = TransformOrigin(0.92f, originY)
                }
                .shadow(
                    elevation = 24.dp,
                    shape = panelShape,
                    spotColor = Color.Black.copy(alpha = 0.56f),
                    ambientColor = Color.Black.copy(alpha = 0.34f)
                )
                .clip(panelShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF282838).copy(alpha = 0.40f),
                            Color(0xFF15151E).copy(alpha = 0.52f)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = specularGlassBorder(0.52f),
                    shape = panelShape
                )
        } else {
            Modifier
                .graphicsLayer {
                    scaleX = panelScaleX
                    scaleY = panelScaleY
                    alpha = panelAlpha
                    translationX = dragOffsetX
                    transformOrigin = TransformOrigin(0.92f, originY)
                }
                .shadow(
                    elevation = 16.dp,
                    shape = panelShape,
                    spotColor = Color.Black.copy(alpha = 0.55f)
                )
                .clip(panelShape)
                .background(LiquidGlassTokens.ClassicSurfaceElevated)
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.14f),
                    shape = panelShape
                )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(top = 42.dp, end = 12.dp, bottom = 14.dp)
                .width(panelWidth)
                .then(panelSurfaceModifier)
                .draggable(
                    orientation = Orientation.Horizontal,
                    state = rememberDraggableState { delta ->
                        if (delta > 0f || dragOffsetX > 0f) {
                            dragOffsetX = (dragOffsetX + delta).coerceAtLeast(0f)
                        }
                    },
                    onDragStopped = { velocity ->
                        if (dragOffsetX > 64f || velocity > 450f) {
                            haptics.play(Haptic.Tap)
                            onDismiss()
                        } else {
                            dragOffsetX = 0f
                        }
                    }
                )
                .focusProperties { canFocus = false }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            if (isGlass && !hasLevelAGlass) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(specularInnerSheen(0.12f))
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                // Subtle centered glass handle pill at top of panel
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(30.dp)
                        .height(3.5.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.45f))
                )

                Spacer(modifier = Modifier.height(10.dp))

                // Top 3 Equally Spaced Actions: Like | Dislike | Share
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OverflowTopActionItem(
                        icon = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        label = if (isFavorite) "Liked" else "Like",
                        isActive = isFavorite,
                        activeColor = Color(0xFFE91E63),
                        onClick = {
                            haptics.play(Haptic.Select)
                            onLikeClick()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    OverflowTopActionItem(
                        icon = if (isDisliked) Icons.Rounded.ThumbDown else Icons.Outlined.ThumbDown,
                        label = if (isDisliked) "Disliked" else "Dislike",
                        isActive = isDisliked,
                        activeColor = Color(0xFFFF7A70),
                        onClick = {
                            haptics.play(Haptic.Select)
                            onDislikeClick()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    OverflowTopActionItem(
                        icon = Icons.Rounded.Share,
                        label = "Share",
                        isActive = false,
                        activeColor = AccentWhite,
                        onClick = {
                            haptics.play(Haptic.Select)
                            onShareClick()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                actionGroups.forEach { groupItems ->
                    OverflowGroupDivider(isGlass = isGlass)
                    Spacer(modifier = Modifier.height(4.dp))

                    groupItems.forEach { actionId ->
                        when (actionId) {
                            OverflowActionId.ADD_TO_PLAYLIST -> OverflowMenuRow(
                                icon = Icons.AutoMirrored.Rounded.PlaylistAdd,
                                title = "Add to playlist",
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onAddToPlaylistClick()
                                }
                            )

                            OverflowActionId.PLAY_NEXT -> OverflowMenuRow(
                                icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                                title = "Play next",
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onPlayNextClick()
                                }
                            )

                            OverflowActionId.ADD_TO_QUEUE -> OverflowMenuRow(
                                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                                title = "Add to queue",
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onAddToQueueClick()
                                }
                            )

                            OverflowActionId.DOWNLOAD -> OverflowMenuRow(
                                icon = if (isDownloaded) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                                iconTint = if (isDownloaded) Color(0xFF4ADE80) else AccentWhite.copy(alpha = 0.92f),
                                title = if (isDownloaded) "Downloaded" else if (isDownloading) "Downloading..." else "Download",
                                subtitle = if (isDownloading || isDownloaded) downloadSubtitle else null,
                                isDownloading = isDownloading,
                                downloadProgress = downloadProgress,
                                onClick = onDownloadClick
                            )

                            OverflowActionId.OPEN_ALBUM -> OverflowMenuRow(
                                icon = Icons.Rounded.Album,
                                title = "Open album",
                                subtitle = song.album.ifEmpty { "Single Release" },
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    onViewAlbumClick()
                                }
                            )

                            OverflowActionId.LYRICS -> OverflowMenuRow(
                                icon = Icons.Rounded.FormatQuote,
                                title = "Lyrics",
                                subtitle = if (hasLyrics) "Synced lyrics" else null,
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    onLyricsClick()
                                }
                            )

                            OverflowActionId.EQUALIZER -> OverflowMenuRow(
                                icon = Icons.Rounded.Tune,
                                title = "Equalizer",
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onEqualizerClick()
                                }
                            )

                            OverflowActionId.SONG_INFO -> OverflowMenuRow(
                                icon = Icons.Rounded.Info,
                                title = "Song Info",
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    onAudioPipelineClick()
                                }
                            )

                            OverflowActionId.SLEEP_TIMER -> OverflowMenuRow(
                                icon = Icons.Rounded.Bedtime,
                                title = "Sleep timer",
                                subtitle = if (timerSubtitle.contains("remaining") || timerSubtitle.contains("end of")) {
                                    timerSubtitle
                                } else {
                                    null
                                },
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onSleepTimerClick()
                                }
                            )

                            OverflowActionId.LISTEN_TOGETHER -> OverflowMenuRow(
                                icon = Icons.Rounded.GroupWork,
                                title = "Listen together",
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onListenTogetherClick()
                                }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun OverflowTopActionItem(
    icon: ImageVector,
    label: String,
    isActive: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale = if (isPressed) 0.93f else 1f
    val tintColor = if (isActive) activeColor else AccentWhite.copy(alpha = 0.95f)

    Column(
        modifier = modifier
            .scale(scale)
            .clip(RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White.copy(alpha = 0.20f)),
                onClick = onClick
            )
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tintColor,
            modifier = Modifier.size(23.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(
                color = if (isActive) activeColor else AccentWhite.copy(alpha = 0.90f),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun OverflowGroupDivider(isGlass: Boolean) {
    HorizontalDivider(
        color = Color.White.copy(alpha = if (isGlass) 0.13f else 0.08f),
        thickness = 0.6.dp
    )
}

@Composable
private fun OverflowMenuRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    iconTint: Color = AccentWhite.copy(alpha = 0.92f),
    isDownloading: Boolean = false,
    downloadProgress: Float = 0f,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale = if (isPressed) 0.98f else 1f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White.copy(alpha = 0.18f)),
                onClick = onClick
            )
            .padding(horizontal = 4.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            modifier = Modifier.width(24.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isDownloading) {
                CircularProgressIndicator(
                    progress = { downloadProgress },
                    color = Color(0xFF38BDF8),
                    strokeWidth = 2.2.dp,
                    trackColor = Color.White.copy(alpha = 0.16f),
                    modifier = Modifier.size(20.dp)
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(21.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = FontWeight.Normal,
                    color = AccentWhite.copy(alpha = 0.95f),
                    fontSize = 15.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = if (isDownloading) Color(0xFF38BDF8) else TextSecondary.copy(alpha = 0.85f),
                        fontSize = 12.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (isDownloading) {
            Text(
                text = "${(downloadProgress * 100).toInt()}%",
                color = Color(0xFF38BDF8),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
