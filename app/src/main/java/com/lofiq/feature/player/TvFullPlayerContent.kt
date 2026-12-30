package com.lofiq.feature.player

import android.content.Context
import android.media.AudioManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Article
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lofiq.R
import com.lofiq.core.model.LofiQPlayerState
import com.lofiq.core.model.PlaybackRepeatMode
import com.lofiq.core.model.SeekbarStyle
import com.lofiq.core.model.Song
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.feature.equalizer.AudioEffectsController
import com.lofiq.feature.lyrics.SyncedLyricsContent
import com.lofiq.feature.queue.QueueContent
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.ui.components.DynamicArtworkBackground
import com.lofiq.ui.components.rememberDebouncedPlaybackBuffering
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.ArtworkAtmospherePalette
import com.lofiq.ui.theme.BackgroundBlack
import com.lofiq.ui.theme.TextSecondary
import com.lofiq.ui.theme.TextTertiary
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class TvPlayerRightTab {
    NONE,
    LYRICS,
    QUEUE,
    EQUALIZER
}

/**
 * Exact Desktop-style widescreen Now Playing experience tailored for Smart TVs:
 * - Dynamic blurred artwork backdrop + subtle radial highlight
 * - Top-left circular `<` back button + LofiQ brand mark with artwork-adaptive `Q`
 * - Centered widescreen artwork + track header (`HD`, Favorite, More) + `Lyrics >` pill +
 *   default LofiQ Wave seekbar + 5 transport controls (auto-focusing Play/Pause on launch)
 * - Right-edge centered vertical frosted glass `[Lyrics | Play Next Queue]` pill
 * - Bottom-right compact `[Equalizer | Volume - / % / +]` pill
 * - Animated Glass Right Panel sliding open cleanly for Lyrics, Queue, or Inline Equalizer & DSP
 */
@Composable
fun TvFullPlayerContent(
    playbackEngine: PlaybackEngine,
    playerState: LofiQPlayerState,
    currentSong: Song,
    optimalArtworkUrl: String,
    extractedPalette: ArtworkAtmospherePalette?,
    isFavorite: Boolean,
    seekbarStyle: SeekbarStyle,
    effectsController: AudioEffectsController?,
    libraryRepository: LibraryRepository?,
    onOpenActionsMenu: () -> Unit,
    onOpenSeekbarStyle: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    val isBuffering = rememberDebouncedPlaybackBuffering(playbackEngine)
    val playPauseFocusRequester = remember { FocusRequester() }
    val moreButtonFocusRequester = remember { FocusRequester() }
    val lyricsInlinePillFocusRequester = remember { FocusRequester() }
    val repeatButtonFocusRequester = remember { FocusRequester() }
    val rightLyricsFocusRequester = remember { FocusRequester() }
    val rightQueueFocusRequester = remember { FocusRequester() }
    val eqButtonFocusRequester = remember { FocusRequester() }

    var rightTab by remember { mutableStateOf(TvPlayerRightTab.NONE) }
    val audioManager = remember(context) {
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val maxMusicVol = remember(audioManager) {
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
    }
    var currentVol by remember(audioManager) {
        mutableIntStateOf(audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8)
    }

    val dynamicQAccent = remember(extractedPalette) {
        extractedPalette?.takeIf { !it.isGrayscale }?.let { it.vibrant ?: it.dominant } ?: AccentWhite
    }

    LaunchedEffect(Unit) {
        runCatching { playPauseFocusRequester.requestFocus() }
    }

    BackHandler {
        if (rightTab != TvPlayerRightTab.NONE) {
            rightTab = TvPlayerRightTab.NONE
        } else {
            onDismiss()
        }
    }

    fun toggleRightTab(target: TvPlayerRightTab) {
        haptics.play(Haptic.Tap)
        rightTab = if (rightTab == target) TvPlayerRightTab.NONE else target
    }

    fun adjustVolume(delta: Int) {
        if (audioManager == null) return
        val next = (currentVol + delta).coerceIn(0, maxMusicVol)
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
            currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundBlack)
    ) {
        // 1. Dynamic Blurred Artwork Background
        DynamicArtworkBackground(
            artworkUrl = optimalArtworkUrl,
            palette = extractedPalette
        )

        // Contrast scrim so text & focus outlines pop cleanly over bright album art
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.25f),
                            Color.Black.copy(alpha = 0.62f)
                        )
                    )
                )
        )

        // 2. Top-Left Header: `<` Back button + LofiQ (dynamic Q accent)
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 28.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            TvFocusCircleButton(
                icon = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                size = 38.dp,
                iconSize = 20.dp,
                onClick = {
                    haptics.play(Haptic.Tap)
                    if (rightTab != TvPlayerRightTab.NONE) {
                        rightTab = TvPlayerRightTab.NONE
                    } else {
                        onDismiss()
                    }
                }
            )
            Text(
                text = "LofiQ",
                color = AccentWhite,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 21.sp,
                    letterSpacing = (-0.4).sp
                )
            )
        }

        // 3. Main Split-Aware Workspace (Deck Left/Center + Animated Right Side Glass Panel)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 52.dp, end = 78.dp, top = 74.dp, bottom = 68.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            // Left / Center Now Playing Deck
            Row(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = if (rightTab != TvPlayerRightTab.NONE) 28.dp else 0.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(36.dp, Alignment.CenterHorizontally)
            ) {
                val artSize = if (rightTab != TvPlayerRightTab.NONE) 225.dp else 270.dp
                Box(
                    modifier = Modifier
                        .size(artSize)
                        .shadow(28.dp, RoundedCornerShape(22.dp), ambientColor = Color.Black)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color.Black.copy(alpha = 0.4f))
                        .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(22.dp))
                ) {
                    Crossfade(targetState = optimalArtworkUrl, label = "tvFullPlayerArtwork") { url ->
                        AsyncImage(
                            model = ImageRequest.Builder(context)
                                .data(url.ifBlank { R.drawable.app_logo })
                                .size(640, 640)
                                .crossfade(220)
                                .error(R.drawable.app_logo)
                                .fallback(R.drawable.app_logo)
                                .build(),
                            contentDescription = currentSong.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .width(if (rightTab != TvPlayerRightTab.NONE) 360.dp else 430.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = currentSong.title,
                                    style = MaterialTheme.typography.headlineSmall.copy(
                                        color = AccentWhite,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 24.sp
                                    ),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = dynamicQAccent.copy(alpha = 0.22f),
                                    border = BorderStroke(1.dp, dynamicQAccent.copy(alpha = 0.5f))
                                ) {
                                    Text(
                                        text = "HD",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = AccentWhite,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.sp
                                        ),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = currentSong.artist,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    color = Color.White.copy(alpha = 0.78f),
                                    fontSize = 14.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TvFocusCircleButton(
                                icon = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = if (isFavorite) "Remove from Liked Songs" else "Add to Liked Songs",
                                size = 38.dp,
                                iconSize = 19.dp,
                                iconTint = if (isFavorite) Color(0xFFFF4D6D) else AccentWhite,
                                onClick = {
                                    haptics.play(if (isFavorite) Haptic.ToggleOff else Haptic.Select)
                                    scope.launch { libraryRepository?.toggleFavorite(currentSong) }
                                }
                            )
                            TvFocusCircleButton(
                                icon = Icons.Rounded.MoreHoriz,
                                contentDescription = "More Options",
                                size = 38.dp,
                                iconSize = 20.dp,
                                modifier = Modifier
                                    .focusRequester(moreButtonFocusRequester)
                                    .focusProperties { right = rightLyricsFocusRequester },
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    onOpenActionsMenu()
                                }
                            )
                        }
                    }

                    // Compact `Lyrics >` Pill (matches Desktop reference)
                    var lyricsPillFocused by remember { mutableStateOf(false) }
                    val lyricsActive = rightTab == TvPlayerRightTab.LYRICS
                    Surface(
                        onClick = { toggleRightTab(TvPlayerRightTab.LYRICS) },
                        shape = RoundedCornerShape(18.dp),
                        color = when {
                            lyricsPillFocused -> AccentWhite
                            lyricsActive -> Color.White.copy(alpha = 0.24f)
                            else -> Color.White.copy(alpha = 0.12f)
                        },
                        border = BorderStroke(
                            if (lyricsPillFocused) 2.dp else 1.dp,
                            if (lyricsPillFocused) AccentWhite else Color.White.copy(alpha = 0.22f)
                        ),
                        modifier = Modifier
                            .onFocusChanged { lyricsPillFocused = it.isFocused }
                            .focusRequester(lyricsInlinePillFocusRequester)
                            .focusProperties { right = rightLyricsFocusRequester }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Article,
                                contentDescription = null,
                                tint = if (lyricsPillFocused) BackgroundBlack else AccentWhite,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = "Lyrics",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    color = if (lyricsPillFocused) BackgroundBlack else AccentWhite,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp
                                )
                            )
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = if (lyricsPillFocused) BackgroundBlack else TextSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    // Default LofiQ Wave Seekbar & Timestamps
                    FullPlayerSeekbarSection(
                        playbackEngine = playbackEngine,
                        durationMs = playerState.durationMs,
                        isPlaying = playerState.isPlaying,
                        isObscured = false,
                        seekbarStyle = seekbarStyle,
                        extractedPalette = extractedPalette,
                        onSeekbarStyleClick = onOpenSeekbarStyle
                    )

                    // 5 Transport Controls: Shuffle | Previous | Play/Pause | Next | Repeat
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TvFocusCircleButton(
                            icon = Icons.Rounded.Shuffle,
                            contentDescription = "Shuffle",
                            size = 42.dp,
                            iconSize = 20.dp,
                            isActive = playerState.isShuffleEnabled,
                            activeTint = dynamicQAccent,
                            onClick = {
                                haptics.play(Haptic.Tap)
                                playbackEngine.toggleShuffle()
                            }
                        )

                        TvFocusCircleButton(
                            icon = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous Track",
                            size = 46.dp,
                            iconSize = 26.dp,
                            onClick = {
                                haptics.play(Haptic.SkipPrevious)
                                playbackEngine.previous()
                            }
                        )

                        var playFocused by remember { mutableStateOf(false) }
                        Surface(
                            onClick = {
                                haptics.play(Haptic.Tap)
                                playbackEngine.togglePlayPause()
                            },
                            shape = CircleShape,
                            color = if (playFocused) AccentWhite else Color.White.copy(alpha = 0.92f),
                            border = if (playFocused) BorderStroke(3.dp, Color(0xFF9E8CFF)) else null,
                            modifier = Modifier
                                .size(62.dp)
                                .onFocusChanged { playFocused = it.isFocused }
                                .focusRequester(playPauseFocusRequester)
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                if (isBuffering) {
                                    CircularProgressIndicator(
                                        color = BackgroundBlack,
                                        strokeWidth = 3.dp,
                                        modifier = Modifier.size(26.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (playerState.isPlaying) "Pause" else "Play",
                                        tint = BackgroundBlack,
                                        modifier = Modifier.size(32.dp)
                                    )
                                }
                            }
                        }

                        TvFocusCircleButton(
                            icon = Icons.Rounded.SkipNext,
                            contentDescription = "Next Track",
                            size = 46.dp,
                            iconSize = 26.dp,
                            onClick = {
                                haptics.play(Haptic.SkipNext)
                                playbackEngine.next()
                            }
                        )

                        val repeatIcon = if (playerState.repeatMode == PlaybackRepeatMode.ONE) {
                            Icons.Rounded.RepeatOne
                        } else {
                            Icons.Rounded.Repeat
                        }
                        TvFocusCircleButton(
                            icon = repeatIcon,
                            contentDescription = "Repeat",
                            size = 42.dp,
                            iconSize = 20.dp,
                            isActive = playerState.repeatMode != PlaybackRepeatMode.OFF,
                            activeTint = dynamicQAccent,
                            modifier = Modifier
                                .focusRequester(repeatButtonFocusRequester)
                                .focusProperties {
                                    right = rightQueueFocusRequester
                                    down = eqButtonFocusRequester
                                },
                            onClick = {
                                haptics.play(Haptic.Tap)
                                playbackEngine.toggleRepeat()
                            }
                        )
                    }
                }
            }

            // Right Animated Glass Side Panel (Lyrics | Play Next Queue | Inline Equalizer & DSP)
            AnimatedVisibility(
                visible = rightTab != TvPlayerRightTab.NONE,
                enter = expandHorizontally(expandFrom = Alignment.End) + fadeIn(),
                exit = shrinkHorizontally(shrinkTowards = Alignment.End) + fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = Color(0xFF101016).copy(alpha = 0.78f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                    modifier = Modifier
                        .width(380.dp)
                        .fillMaxHeight()
                ) {
                    when (rightTab) {
                        TvPlayerRightTab.LYRICS -> {
                            SyncedLyricsContent(
                                playbackEngine = playbackEngine,
                                onClose = { rightTab = TvPlayerRightTab.NONE },
                                isImmersiveMode = false,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(12.dp)
                            )
                        }
                        TvPlayerRightTab.QUEUE -> {
                            QueueContent(
                                playbackEngine = playbackEngine,
                                onDismiss = { rightTab = TvPlayerRightTab.NONE },
                                isImmersiveMode = false,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(12.dp)
                            )
                        }
                        TvPlayerRightTab.EQUALIZER -> {
                            TvInlineEqualizerPanel(
                                effectsController = effectsController,
                                accentColor = dynamicQAccent,
                                onClose = { rightTab = TvPlayerRightTab.NONE },
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp)
                            )
                        }
                        TvPlayerRightTab.NONE -> Unit
                    }
                }
            }
        }

        // 4. Right-Edge Centered Vertical Glass Capsule: [Lyrics | Play Next Queue]
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color.Black.copy(alpha = 0.42f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 22.dp)
        ) {
            Column(
                modifier = Modifier.padding(6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TvFocusCircleButton(
                    icon = Icons.AutoMirrored.Rounded.Article,
                    contentDescription = "Lyrics",
                    size = 38.dp,
                    iconSize = 19.dp,
                    isActive = rightTab == TvPlayerRightTab.LYRICS,
                    activeTint = dynamicQAccent,
                    modifier = Modifier
                        .focusRequester(rightLyricsFocusRequester)
                        .focusProperties {
                            up = moreButtonFocusRequester
                            down = rightQueueFocusRequester
                            if (rightTab == TvPlayerRightTab.NONE) {
                                left = lyricsInlinePillFocusRequester
                            }
                        },
                    onClick = { toggleRightTab(TvPlayerRightTab.LYRICS) }
                )
                HorizontalDivider(
                    color = Color.White.copy(alpha = 0.16f),
                    modifier = Modifier.width(22.dp)
                )
                TvFocusCircleButton(
                    icon = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = "Play Next Queue",
                    size = 38.dp,
                    iconSize = 19.dp,
                    isActive = rightTab == TvPlayerRightTab.QUEUE,
                    activeTint = dynamicQAccent,
                    modifier = Modifier
                        .focusRequester(rightQueueFocusRequester)
                        .focusProperties {
                            up = rightLyricsFocusRequester
                            down = eqButtonFocusRequester
                            if (rightTab == TvPlayerRightTab.NONE) {
                                left = repeatButtonFocusRequester
                            }
                        },
                    onClick = { toggleRightTab(TvPlayerRightTab.QUEUE) }
                )
            }
        }

        // 5. Bottom-Right Compact Audio Capsule: [Equalizer | Volume - / % / +]
        val volPercent = ((currentVol.toFloat() / maxMusicVol.toFloat()) * 100f).roundToInt()
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color.Black.copy(alpha = 0.42f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 22.dp, bottom = 20.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TvFocusCircleButton(
                    icon = Icons.Rounded.Tune,
                    contentDescription = "Equalizer & DSP",
                    size = 34.dp,
                    iconSize = 18.dp,
                    isActive = rightTab == TvPlayerRightTab.EQUALIZER,
                    activeTint = dynamicQAccent,
                    modifier = Modifier
                        .focusRequester(eqButtonFocusRequester)
                        .focusProperties {
                            up = rightQueueFocusRequester
                            left = repeatButtonFocusRequester
                        },
                    onClick = { toggleRightTab(TvPlayerRightTab.EQUALIZER) }
                )

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(18.dp)
                        .background(Color.White.copy(alpha = 0.18f))
                )

                TvFocusCircleButton(
                    icon = Icons.AutoMirrored.Rounded.VolumeDown,
                    contentDescription = "Volume Down",
                    size = 34.dp,
                    iconSize = 18.dp,
                    modifier = Modifier.focusProperties { up = rightQueueFocusRequester },
                    onClick = {
                        haptics.play(Haptic.Tap)
                        adjustVolume(-1)
                    }
                )

                Icon(
                    imageVector = if (volPercent == 0) {
                        Icons.AutoMirrored.Rounded.VolumeMute
                    } else {
                        Icons.AutoMirrored.Rounded.VolumeUp
                    },
                    contentDescription = null,
                    tint = AccentWhite.copy(alpha = 0.85f),
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "$volPercent%",
                    style = MaterialTheme.typography.labelMedium.copy(
                        color = AccentWhite,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                )

                TvFocusCircleButton(
                    icon = Icons.AutoMirrored.Rounded.VolumeUp,
                    contentDescription = "Volume Up",
                    size = 34.dp,
                    iconSize = 18.dp,
                    modifier = Modifier.focusProperties { up = rightQueueFocusRequester },
                    onClick = {
                        haptics.play(Haptic.Tap)
                        adjustVolume(+1)
                    }
                )
            }
        }
    }
}

@Composable
private fun TvInlineEqualizerPanel(
    effectsController: AudioEffectsController?,
    accentColor: Color,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (effectsController == null) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text("Equalizer unavailable", color = TextSecondary)
        }
        return
    }
    val scrollState = rememberScrollState()
    val presetScroll = rememberScrollState()
    val bassPct = (effectsController.bassBoostStrength * 100f).roundToInt()
    val virtPct = (effectsController.virtualizerStrength * 100f).roundToInt()

    Column(
        modifier = modifier.verticalScroll(scrollState),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.GraphicEq, contentDescription = null, tint = accentColor, modifier = Modifier.size(20.dp))
                Text(
                    text = "Equalizer & DSP",
                    style = MaterialTheme.typography.titleMedium.copy(
                        color = AccentWhite,
                        fontWeight = FontWeight.Bold
                    )
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(
                    checked = effectsController.isEnabled,
                    onCheckedChange = { effectsController.toggleEnabled(it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = BackgroundBlack,
                        checkedTrackColor = AccentWhite
                    )
                )
                TvFocusCircleButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Close Equalizer",
                    size = 32.dp,
                    iconSize = 17.dp,
                    onClick = onClose
                )
            }
        }

        Text(
            text = "Presets",
            style = MaterialTheme.typography.labelLarge.copy(color = TextSecondary, fontWeight = FontWeight.SemiBold)
        )
        Row(
            modifier = Modifier.horizontalScroll(presetScroll),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            effectsController.presets.forEachIndexed { idx, preset ->
                val isSelected = effectsController.selectedPresetIndex == idx
                var focused by remember { mutableStateOf(false) }
                Surface(
                    onClick = { effectsController.applyPreset(idx) },
                    shape = RoundedCornerShape(16.dp),
                    color = when {
                        focused -> AccentWhite
                        isSelected -> Color.White.copy(alpha = 0.22f)
                        else -> Color.White.copy(alpha = 0.08f)
                    },
                    border = BorderStroke(
                        if (focused) 2.dp else 1.dp,
                        if (focused || isSelected) AccentWhite else Color.White.copy(alpha = 0.14f)
                    ),
                    modifier = Modifier.onFocusChanged { focused = it.isFocused }
                ) {
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = if (focused) BackgroundBlack else AccentWhite,
                            fontWeight = FontWeight.SemiBold
                        ),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
        }

        TvDspStepperRow(
            label = "Bass Boost",
            valueText = "$bassPct%",
            onDecrease = { effectsController.setBassBoost((effectsController.bassBoostStrength - 0.1f).coerceIn(0f, 1f)) },
            onIncrease = { effectsController.setBassBoost((effectsController.bassBoostStrength + 0.1f).coerceIn(0f, 1f)) }
        )

        TvDspStepperRow(
            label = "Spatial Virtualizer",
            valueText = "$virtPct%",
            onDecrease = { effectsController.setVirtualizer((effectsController.virtualizerStrength - 0.1f).coerceIn(0f, 1f)) },
            onIncrease = { effectsController.setVirtualizer((effectsController.virtualizerStrength + 0.1f).coerceIn(0f, 1f)) }
        )
    }
}

@Composable
private fun TvDspStepperRow(
    label: String,
    valueText: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(label, color = AccentWhite, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                Text(valueText, color = TextSecondary, fontSize = 12.sp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvFocusCircleButton(
                    icon = Icons.Rounded.Remove,
                    contentDescription = "Decrease $label",
                    size = 34.dp,
                    iconSize = 18.dp,
                    onClick = onDecrease
                )
                TvFocusCircleButton(
                    icon = Icons.Rounded.Add,
                    contentDescription = "Increase $label",
                    size = 34.dp,
                    iconSize = 18.dp,
                    onClick = onIncrease
                )
            }
        }
    }
}

@Composable
private fun TvFocusCircleButton(
    icon: ImageVector,
    contentDescription: String,
    size: Dp,
    iconSize: Dp,
    isActive: Boolean = false,
    activeTint: Color = AccentWhite,
    iconTint: Color = AccentWhite,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val bgColor = when {
        isFocused -> AccentWhite
        isActive -> activeTint.copy(alpha = 0.24f)
        else -> Color.White.copy(alpha = 0.10f)
    }
    val borderStroke = BorderStroke(
        width = if (isFocused) 2.dp else 1.dp,
        color = when {
            isFocused -> AccentWhite
            isActive -> activeTint.copy(alpha = 0.65f)
            else -> Color.White.copy(alpha = 0.18f)
        }
    )
    val resolvedTint = when {
        isFocused -> BackgroundBlack
        isActive -> activeTint
        else -> iconTint
    }

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = bgColor,
        border = borderStroke,
        modifier = modifier
            .size(size)
            .onFocusChanged { isFocused = it.isFocused }
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = resolvedTint,
                modifier = Modifier.size(iconSize)
            )
        }
    }
}
