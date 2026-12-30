package com.lofiq.ui.navigation

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.core.common.ArtworkUtils
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.ui.components.ArtworkImage
import com.lofiq.ui.components.FestiveBrandLogo
import com.lofiq.ui.components.rememberDebouncedPlaybackBuffering
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.BackgroundBlack
import com.lofiq.ui.theme.TextSecondary
import com.lofiq.ui.theme.TextTertiary

private data class TvSidebarItem(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val TV_PRIMARY_ITEMS = listOf(
    TvSidebarItem(NavScreen.HOME.route, "Home", Icons.Rounded.Home),
    TvSidebarItem(NavScreen.SEARCH.route, "Search", Icons.Rounded.Search),
    TvSidebarItem(NavScreen.LIBRARY.route, "Library", Icons.AutoMirrored.Rounded.QueueMusic)
)

private val TV_TOOL_ITEMS = listOf(
    TvSidebarItem("local_music", "On-Device", Icons.Rounded.Folder),
    TvSidebarItem("equalizer", "Equalizer", Icons.Rounded.Equalizer),
    TvSidebarItem("settings", "Settings", Icons.Rounded.Settings)
)

/**
 * Obsidian Black Left Navigation Sidebar strictly for Smart TVs.
 * Shows an unmistakable bright white pill on the currently D-pad focused item while
 * keeping the active screen gently marked with a left accent indicator.
 */
@Composable
fun TvDesktopSidebar(
    currentRoute: String,
    sidebarFocusRequester: FocusRequester,
    contentFocusRequester: FocusRequester,
    miniPlayerFocusRequester: FocusRequester?,
    hasMiniPlayer: Boolean,
    onSelectRoute: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptics = rememberHaptics()
    val festiveTheme = com.lofiq.core.theme.LocalFestiveTheme.current
    val scrollState = rememberScrollState()

    val normalizedActiveRoute = remember(currentRoute) {
        when {
            currentRoute.startsWith("search_query") -> NavScreen.SEARCH.route
            currentRoute in listOf(
                NavScreen.HOME.route,
                NavScreen.SEARCH.route,
                NavScreen.LIBRARY.route,
                "local_music",
                "equalizer",
                "settings"
            ) -> currentRoute
            else -> NavScreen.HOME.route
        }
    }

    Row(
        modifier = modifier
            .width(208.dp)
            .fillMaxHeight()
            .background(Color(0xFF0C0C10))
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(scrollState)
                .padding(horizontal = 14.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Brand Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FestiveBrandLogo(
                    size = 30.dp,
                    festiveTheme = festiveTheme
                )
                Column {
                    Text(
                        text = "LofiQ",
                        style = MaterialTheme.typography.titleMedium.copy(
                            color = AccentWhite,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 17.sp,
                            letterSpacing = (-0.3).sp
                        )
                    )
                    Text(
                        text = "SMART TV",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TextTertiary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 9.5.sp,
                            letterSpacing = 0.9.sp
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            TV_PRIMARY_ITEMS.forEach { item ->
                val isSelected = normalizedActiveRoute == item.route
                TvSidebarNavRow(
                    item = item,
                    isSelected = isSelected,
                    modifier = Modifier
                        .then(if (isSelected) Modifier.focusRequester(sidebarFocusRequester) else Modifier)
                        .focusProperties { right = contentFocusRequester },
                    onClick = {
                        haptics.play(Haptic.Tap)
                        onSelectRoute(item.route)
                    }
                )
            }

            HorizontalDivider(
                color = Color.White.copy(alpha = 0.08f),
                modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
            )

            Text(
                text = "LIBRARY & TOOLS",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = TextTertiary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 10.sp,
                    letterSpacing = 1.0.sp
                ),
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
            )

            TV_TOOL_ITEMS.forEachIndexed { idx, item ->
                val isSelected = normalizedActiveRoute == item.route
                val isLast = idx == TV_TOOL_ITEMS.lastIndex
                TvSidebarNavRow(
                    item = item,
                    isSelected = isSelected,
                    modifier = Modifier
                        .then(if (isSelected) Modifier.focusRequester(sidebarFocusRequester) else Modifier)
                        .focusProperties {
                            right = contentFocusRequester
                            if (isLast && hasMiniPlayer && miniPlayerFocusRequester != null) {
                                down = miniPlayerFocusRequester
                            }
                        },
                    onClick = {
                        haptics.play(Haptic.Tap)
                        onSelectRoute(item.route)
                    }
                )
            }
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(Color.White.copy(alpha = 0.08f))
        )
    }
}

@Composable
private fun TvSidebarNavRow(
    item: TvSidebarItem,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var isFocused by remember { mutableStateOf(false) }

    val containerColor = when {
        isFocused -> AccentWhite
        isSelected -> Color.White.copy(alpha = 0.09f)
        else -> Color.Transparent
    }
    val borderStroke = when {
        isFocused -> BorderStroke(2.dp, AccentWhite)
        isSelected -> BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
        else -> null
    }
    val contentColor = when {
        isFocused -> BackgroundBlack
        isSelected -> AccentWhite
        else -> TextSecondary
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = borderStroke,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { isFocused = it.isFocused }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (isSelected && !isFocused) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .height(16.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(AccentWhite)
                )
            }
            Icon(
                imageVector = item.icon,
                contentDescription = item.label,
                tint = contentColor,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = item.label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = contentColor,
                    fontWeight = if (isFocused || isSelected) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 14.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Full-width bottom player bar docked cleanly beneath the Smart TV workspace.
 * Every control explicitly maps `up = contentFocusRequester` so pressing UP on the remote
 * ALWAYS moves focus cleanly back up to songs/lists above without trapping.
 */
@Composable
fun TvDesktopBottomPlayerBar(
    playbackEngine: PlaybackEngine,
    contentFocusRequester: FocusRequester,
    sidebarFocusRequester: FocusRequester,
    miniPlayerFocusRequester: FocusRequester,
    onOpenFullPlayer: () -> Unit,
    onDismissSession: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentSong by playbackEngine.currentSongFlow.collectAsState()
    val isPlaying by playbackEngine.isPlayingFlow.collectAsState()
    val isBuffering = rememberDebouncedPlaybackBuffering(playbackEngine)
    val song = currentSong ?: return
    val haptics = rememberHaptics()
    val artworkUrl = ArtworkUtils.getOptimalArtwork(song)

    var trackFocused by remember { mutableStateOf(false) }
    var prevFocused by remember { mutableStateOf(false) }
    var playFocused by remember { mutableStateOf(false) }
    var nextFocused by remember { mutableStateOf(false) }
    var expandFocused by remember { mutableStateOf(false) }
    var closeFocused by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF0D0D12))
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.08f))
        )

        TvBottomBarProgress(playbackEngine = playbackEngine)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(74.dp)
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Focusable Now Playing Track Card -> opens Full Player
            Surface(
                onClick = {
                    haptics.play(Haptic.Expand)
                    onOpenFullPlayer()
                },
                shape = RoundedCornerShape(14.dp),
                color = if (trackFocused) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f),
                border = BorderStroke(
                    width = if (trackFocused) 2.dp else 1.dp,
                    color = if (trackFocused) AccentWhite else Color.White.copy(alpha = 0.08f)
                ),
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 16.dp)
                    .onFocusChanged { trackFocused = it.isFocused }
                    .focusProperties {
                        up = contentFocusRequester
                        left = sidebarFocusRequester
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ArtworkImage(
                        artworkUrl = artworkUrl,
                        contentDescription = song.title,
                        size = 44.dp,
                        shape = RoundedCornerShape(10.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        AnimatedContent(
                            targetState = song.title,
                            transitionSpec = { fadeIn() togetherWith fadeOut() },
                            label = "tvBottomTitle"
                        ) { title ->
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = AccentWhite,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = song.artist,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = TextSecondary,
                                fontSize = 12.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Center: Explicit D-pad Transport Controls (always exit UP back to content)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    onClick = {
                        haptics.play(Haptic.SkipPrevious)
                        playbackEngine.previous()
                    },
                    shape = CircleShape,
                    color = if (prevFocused) AccentWhite else Color.White.copy(alpha = 0.08f),
                    border = BorderStroke(
                        if (prevFocused) 2.dp else 1.dp,
                        if (prevFocused) AccentWhite else Color.White.copy(alpha = 0.14f)
                    ),
                    modifier = Modifier
                        .size(40.dp)
                        .onFocusChanged { prevFocused = it.isFocused }
                        .focusProperties { up = contentFocusRequester }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "Previous Track",
                            tint = if (prevFocused) BackgroundBlack else AccentWhite,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                Surface(
                    onClick = {
                        haptics.play(Haptic.Tap)
                        playbackEngine.togglePlayPause()
                    },
                    shape = CircleShape,
                    color = if (playFocused) Color(0xFFDCD2FF) else AccentWhite,
                    border = if (playFocused) BorderStroke(3.dp, Color(0xFF9E8CFF)) else null,
                    modifier = Modifier
                        .size(46.dp)
                        .onFocusChanged { playFocused = it.isFocused }
                        .focusRequester(miniPlayerFocusRequester)
                        .focusProperties { up = contentFocusRequester }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                color = BackgroundBlack,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(20.dp)
                            )
                        } else {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = BackgroundBlack,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                Surface(
                    onClick = {
                        haptics.play(Haptic.SkipNext)
                        playbackEngine.next()
                    },
                    shape = CircleShape,
                    color = if (nextFocused) AccentWhite else Color.White.copy(alpha = 0.08f),
                    border = BorderStroke(
                        if (nextFocused) 2.dp else 1.dp,
                        if (nextFocused) AccentWhite else Color.White.copy(alpha = 0.14f)
                    ),
                    modifier = Modifier
                        .size(40.dp)
                        .onFocusChanged { nextFocused = it.isFocused }
                        .focusProperties { up = contentFocusRequester }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "Next Track",
                            tint = if (nextFocused) BackgroundBlack else AccentWhite,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            // Right: Expand Full Player & Stop/Close
            Row(
                modifier = Modifier.padding(start = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = {
                        haptics.play(Haptic.Expand)
                        onOpenFullPlayer()
                    },
                    shape = CircleShape,
                    color = if (expandFocused) AccentWhite else Color.White.copy(alpha = 0.08f),
                    border = BorderStroke(
                        if (expandFocused) 2.dp else 1.dp,
                        if (expandFocused) AccentWhite else Color.White.copy(alpha = 0.14f)
                    ),
                    modifier = Modifier
                        .size(38.dp)
                        .onFocusChanged { expandFocused = it.isFocused }
                        .focusProperties { up = contentFocusRequester }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInFull,
                            contentDescription = "Open Full Player",
                            tint = if (expandFocused) BackgroundBlack else AccentWhite,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Surface(
                    onClick = {
                        haptics.play(Haptic.ToggleOff)
                        onDismissSession()
                    },
                    shape = CircleShape,
                    color = if (closeFocused) AccentWhite else Color.White.copy(alpha = 0.06f),
                    border = BorderStroke(
                        if (closeFocused) 2.dp else 1.dp,
                        if (closeFocused) AccentWhite else Color.White.copy(alpha = 0.12f)
                    ),
                    modifier = Modifier
                        .size(38.dp)
                        .onFocusChanged { closeFocused = it.isFocused }
                        .focusProperties { up = contentFocusRequester }
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Stop Playback",
                            tint = if (closeFocused) BackgroundBlack else TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TvBottomBarProgress(
    playbackEngine: PlaybackEngine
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
        modifier = Modifier
            .fillMaxWidth()
            .height(2.5.dp),
        color = activeColor,
        trackColor = Color.White.copy(alpha = 0.08f)
    )
}
