package com.lofiq.feature.lyrics

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.lofiq.feature.player.createImmersiveScrollConnection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.model.Lyrics
import com.lofiq.data.lyrics.model.LyricsLine
import com.lofiq.data.lyrics.model.LyricsLookupStatus
import com.lofiq.data.lyrics.model.LyricsSyncType
import com.lofiq.data.lyrics.share.LyricsShareCardHelper
import com.lofiq.data.lyrics.translation.LyricsTranslationProvider
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.ui.components.ArtworkImage
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

@Composable
fun SyncedLyricsContent(
    playbackEngine: PlaybackEngine,
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
    isImmersiveMode: Boolean = false,
    isContentExpanded: Boolean = true,
    onRequestExpand: () -> Unit = {},
    onRequestCollapseCompact: () -> Unit = {}
) {
    // Observe lightweight song flow (not monolithic playerState)
    val currentSong by playbackEngine.currentSongFlow.collectAsStateWithLifecycle()
    val lyrics by playbackEngine.currentLyrics.collectAsStateWithLifecycle()
    val isLyricsLoading by playbackEngine.isLyricsLoading.collectAsStateWithLifecycle()
    val offsetMs by playbackEngine.lyricsTimingOffsetMs.collectAsStateWithLifecycle()
    val isTranslating by playbackEngine.isTranslatingLyrics.collectAsStateWithLifecycle()
    val translationNotice by playbackEngine.lyricsTranslationNotice.collectAsStateWithLifecycle()

    val isPerfMode = LocalPerformanceModeEnabled.current
    val isReducedMotion = LocalReducedMotionEnabled.current
    val isLiquidGlass = isLiquidGlassActive()
    val brandColor = LocalBrandColor.current
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()

    var showOffsetControls by remember { mutableStateOf(false) }
    var showTranslationPicker by remember { mutableStateOf(false) }
    var isShareSelectionMode by remember { mutableStateOf(false) }
    val selectedShareIndices = remember { mutableStateListOf<Int>() }
    var isGeneratingShareCard by remember { mutableStateOf(false) }

    // Clear selection when track or lyrics change
    LaunchedEffect(currentSong?.id, lyrics?.songId) {
        isShareSelectionMode = false
        selectedShareIndices.clear()
        showOffsetControls = false
    }

    val lines = lyrics?.lines ?: emptyList()
    val syncType = lyrics?.syncType ?: LyricsSyncType.NOT_FOUND
    val containerShape = remember { RoundedCornerShape(24.dp) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(
                if (isImmersiveMode) {
                    Modifier
                        .clip(containerShape)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = if (isLiquidGlass) 0.30f else 0.48f),
                                    Color.Black.copy(alpha = if (isLiquidGlass) 0.22f else 0.36f),
                                    Color.Black.copy(alpha = if (isLiquidGlass) 0.42f else 0.58f)
                                )
                            )
                        )
                        .border(
                            width = 0.75.dp,
                            color = Color.White.copy(alpha = if (isLiquidGlass) 0.16f else 0.12f),
                            shape = containerShape
                        )
                } else {
                    Modifier.background(BackgroundBlack)
                }
            )
    ) {
        val artworkUrl = currentSong?.let { it.highResArtworkUrl.ifEmpty { it.artworkUrl } }.orEmpty()
        if (!isImmersiveMode && !isPerfMode && !isReducedMotion && isLiquidGlass && artworkUrl.isNotBlank()) {
            LyricsBlurredBackdrop(artworkUrl = artworkUrl)
        }

        if (!isImmersiveMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                BackgroundBlack.copy(alpha = 0.78f),
                                Color.Transparent,
                                BackgroundBlack.copy(alpha = 0.92f)
                            )
                        )
                    )
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = if (isImmersiveMode) 16.dp else 20.dp)
        ) {
            // Header: Song info + Source/Format badge + Controls
            if (currentSong != null) {
                LyricsHeaderBar(
                    song = currentSong!!,
                    lyrics = lyrics,
                    syncType = syncType,
                    showOffsetControls = showOffsetControls,
                    showTranslationPicker = showTranslationPicker,
                    isShareSelectionMode = isShareSelectionMode,
                    isTranslating = isTranslating,
                    isImmersiveMode = isImmersiveMode,
                    isContentExpanded = isContentExpanded,
                    onToggleExpand = {
                        haptics.play(Haptic.Tap)
                        if (isContentExpanded) onRequestCollapseCompact() else onRequestExpand()
                    },
                    onToggleOffset = {
                        haptics.play(Haptic.Tap)
                        showOffsetControls = !showOffsetControls
                        if (showOffsetControls) showTranslationPicker = false
                    },
                    onToggleTranslation = {
                        haptics.play(Haptic.Tap)
                        if (lyrics?.translationLanguage != null) {
                            playbackEngine.clearLyricsTranslation()
                            showTranslationPicker = false
                        } else {
                            showTranslationPicker = !showTranslationPicker
                            if (showTranslationPicker) showOffsetControls = false
                        }
                    },
                    onToggleShare = {
                        haptics.play(Haptic.Tap)
                        isShareSelectionMode = !isShareSelectionMode
                        selectedShareIndices.clear()
                    },
                    onClose = onClose
                )
            }

            // Optional Sync Offset Bar
            AnimatedVisibility(visible = showOffsetControls && (syncType == LyricsSyncType.LINE_SYNCED || syncType == LyricsSyncType.WORD_SYNCED)) {
                LyricsOffsetBar(
                    offsetMs = offsetMs,
                    brandColor = brandColor,
                    onAdjust = { delta ->
                        haptics.play(Haptic.Tap)
                        playbackEngine.adjustLyricsTimingOffset(delta)
                    },
                    onReset = {
                        haptics.play(Haptic.Select)
                        playbackEngine.resetLyricsTimingOffset()
                    }
                )
            }

            // Optional Language Picker Bar (Translation triggered only on explicit tap)
            AnimatedVisibility(visible = showTranslationPicker && lines.isNotEmpty()) {
                LyricsTranslationPickerBar(
                    isTranslating = isTranslating,
                    brandColor = brandColor,
                    onSelectLanguage = { tag ->
                        haptics.play(Haptic.Select)
                        showTranslationPicker = false
                        playbackEngine.translateCurrentLyrics(tag)
                    }
                )
            }

            // Translated Banner or Translation Unavailable Notice
            val txLang = lyrics?.translationLanguage
            if (!txLang.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(brandColor.copy(alpha = 0.14f))
                        .border(0.75.dp, brandColor.copy(alpha = 0.30f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (lyrics?.isTranslationMachineGenerated == true) {
                            "Translated to $txLang • Machine translation"
                        } else {
                            "Translated to $txLang"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(color = AccentWhite, fontSize = 11.5.sp)
                    )
                    Text(
                        text = "Original",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = brandColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.5.sp
                        ),
                        modifier = Modifier
                            .clickable { playbackEngine.clearLyricsTranslation() }
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            } else if (!translationNotice.isNullOrBlank()) {
                Text(
                    text = translationNotice!!,
                    style = MaterialTheme.typography.bodySmall.copy(color = BrandTangerine, fontSize = 11.5.sp),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }

            // Share Excerpt Mode Banner
            if (isShareSelectionMode && currentSong != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(brandColor.copy(alpha = 0.16f))
                        .border(1.dp, brandColor.copy(alpha = 0.40f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Select up to ${LyricsShareCardHelper.MAX_SELECTED_LINES} lines (${selectedShareIndices.size}/${LyricsShareCardHelper.MAX_SELECTED_LINES})",
                        style = MaterialTheme.typography.bodySmall.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold)
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelMedium.copy(color = TextSecondary),
                            modifier = Modifier
                                .clickable {
                                    isShareSelectionMode = false
                                    selectedShareIndices.clear()
                                }
                                .padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                        Button(
                            enabled = selectedShareIndices.isNotEmpty() && !isGeneratingShareCard,
                            onClick = {
                                val chosenLines = selectedShareIndices.sorted().mapNotNull { lines.getOrNull(it) }
                                if (chosenLines.isNotEmpty()) {
                                    isGeneratingShareCard = true
                                    scope.launch {
                                        val result = runCatching {
                                            LyricsShareCardHelper.renderAndShareLyricCard(
                                                context = context,
                                                song = currentSong!!,
                                                selectedLines = chosenLines,
                                                accentColorArgb = brandColor.toArgb(),
                                                includeTranslations = !txLang.isNullOrBlank()
                                            )
                                        }
                                        if (result.getOrNull() != true) {
                                            Toast.makeText(
                                                context,
                                                "Unable to generate share card",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        isGeneratingShareCard = false
                                        isShareSelectionMode = false
                                        selectedShareIndices.clear()
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = brandColor, contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Text(if (isGeneratingShareCard) "Rendering..." else "Share Card", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Main Body States
            when {
                isLyricsLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            CircularProgressIndicator(
                                color = brandColor,
                                modifier = Modifier.size(36.dp),
                                strokeWidth = 3.dp
                            )
                            Text(
                                text = "Fetching synced lyrics...",
                                style = MaterialTheme.typography.bodyMedium.copy(color = TextSecondary, fontSize = 14.sp)
                            )
                        }
                    }
                }

                syncType == LyricsSyncType.NOT_FOUND || lines.isEmpty() -> {
                    LyricsUnavailableState(
                        lyrics = lyrics,
                        isOnlineNow = playbackEngine.isOnlineNow(),
                        hasSong = currentSong != null,
                        onRetry = {
                            playbackEngine.refreshConnectivityState()
                            playbackEngine.refreshLyrics()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }

                else -> {
                    SyncedLyricsBody(
                        playbackEngine = playbackEngine,
                        activeSongId = currentSong?.id,
                        lyrics = lyrics!!,
                        lines = lines,
                        syncType = syncType,
                        offsetMs = offsetMs,
                        isPerfMode = isPerfMode,
                        isReducedMotion = isReducedMotion,
                        isLiquidGlass = isLiquidGlass,
                        brandColor = brandColor,
                        isShareSelectionMode = isShareSelectionMode,
                        selectedShareIndices = selectedShareIndices,
                        isImmersiveMode = isImmersiveMode,
                        isContentExpanded = isContentExpanded,
                        onRequestExpand = onRequestExpand,
                        onRequestCollapseCompact = onRequestCollapseCompact,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsBlurredBackdrop(artworkUrl: String) {
    val context = LocalContext.current
    val request = remember(artworkUrl, context) {
        ImageRequest.Builder(context)
            .data(artworkUrl)
            .size(96, 96)
            .precision(Precision.INEXACT)
            .allowHardware(true)
            .crossfade(false)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 0.22f }
            .blur(24.dp)
    )
}

internal data class WordHighlightState(
    val activeWordIndex: Int = -1,
    val sungWordCount: Int = 0
)

internal fun computeWordHighlightState(
    line: LyricsLine,
    adjustedPosMs: Long
): WordHighlightState {
    if (line.words.isEmpty()) return WordHighlightState()
    var sungCount = 0
    var currentWordIdx = -1
    line.words.forEachIndexed { idx, word ->
        when {
            adjustedPosMs in word.startMs until word.endMs -> currentWordIdx = idx
            adjustedPosMs >= word.endMs -> sungCount++
        }
    }
    return WordHighlightState(activeWordIndex = currentWordIdx, sungWordCount = sungCount)
}

@Composable
private fun SyncedLyricsBody(
    playbackEngine: PlaybackEngine,
    activeSongId: String?,
    lyrics: Lyrics,
    lines: List<LyricsLine>,
    syncType: LyricsSyncType,
    offsetMs: Long,
    isPerfMode: Boolean,
    isReducedMotion: Boolean,
    isLiquidGlass: Boolean,
    brandColor: Color,
    isShareSelectionMode: Boolean,
    selectedShareIndices: MutableList<Int>,
    isImmersiveMode: Boolean,
    isContentExpanded: Boolean,
    onRequestExpand: () -> Unit,
    onRequestCollapseCompact: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isSyncedTiming = syncType == LyricsSyncType.LINE_SYNCED || syncType == LyricsSyncType.WORD_SYNCED
    var activeIndex by remember(lyrics) {
        mutableIntStateOf(
            if (isSyncedTiming) {
                lyrics.resolveActiveLineIndex(playbackEngine.playbackProgress.value.positionMs, offsetMs)
            } else -1
        )
    }

    // Collect high-frequency playback ticks inside a coroutine and only invalidate Compose when active line index changes
    LaunchedEffect(playbackEngine, lyrics, offsetMs, isSyncedTiming) {
        if (!isSyncedTiming) {
            activeIndex = -1
            return@LaunchedEffect
        }
        playbackEngine.playbackProgress.collect { progress ->
            val resolved = lyrics.resolveActiveLineIndex(progress.positionMs, offsetMs)
            if (resolved != activeIndex) {
                activeIndex = resolved
            }
        }
    }

    val listState = rememberLazyListState()
    var lastManualScrollMs by remember { mutableLongStateOf(0L) }
    var isAutoFollowPaused by remember { mutableStateOf(false) }

    // Detect manual scrolling without fighting user gestures
    LaunchedEffect(listState.isScrollInProgress) {
        if (listState.isScrollInProgress && (syncType == LyricsSyncType.LINE_SYNCED || syncType == LyricsSyncType.WORD_SYNCED)) {
            lastManualScrollMs = System.currentTimeMillis()
            isAutoFollowPaused = true
        } else if (isAutoFollowPaused) {
            delay(4500L)
            if (System.currentTimeMillis() - lastManualScrollMs >= 4400L) {
                isAutoFollowPaused = false
            }
        }
    }

    LaunchedEffect(activeIndex, isPerfMode, isReducedMotion, isAutoFollowPaused, isShareSelectionMode) {
        if (!isAutoFollowPaused && !isShareSelectionMode && activeIndex in lines.indices) {
            val targetScroll = (activeIndex - 2).coerceAtLeast(0)
            if (isPerfMode || isReducedMotion) {
                listState.scrollToItem(targetScroll)
            } else {
                listState.animateScrollToItem(targetScroll)
            }
        }
    }

    val rowShape = remember { RoundedCornerShape(16.dp) }
    val density = LocalDensity.current
    val currentExpanded by rememberUpdatedState(isContentExpanded)
    val expandThresholdPx = with(density) { 44.dp.toPx() }
    val collapseThresholdPx = with(density) { 56.dp.toPx() }
    val immersiveScrollConnection = remember(isImmersiveMode, listState, expandThresholdPx, collapseThresholdPx) {
        createImmersiveScrollConnection(
            isImmersiveMode = isImmersiveMode,
            isExpandedProvider = { currentExpanded },
            isAtTopBoundaryProvider = {
                listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 2
            },
            expandThresholdPx = expandThresholdPx,
            collapseThresholdPx = collapseThresholdPx,
            onExpand = onRequestExpand,
            onCollapseToCompact = onRequestCollapseCompact
        )
    }

    Box(modifier = modifier.nestedScroll(immersiveScrollConnection)) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .then(if (isImmersiveMode && isContentExpanded) Modifier.navigationBarsPadding() else Modifier),
            contentPadding = PaddingValues(
                top = if (isImmersiveMode) 10.dp else 24.dp,
                bottom = if (isImmersiveMode && !isContentExpanded) 48.dp else 120.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            itemsIndexed(
                items = lines,
                key = { idx, line -> "lyric_${idx}_${line.timeMs}" }
            ) { index, line ->
                val isActive = index == activeIndex
                val isPast = activeIndex >= 0 && index < activeIndex
                val isSelectedForShare = index in selectedShareIndices

                val focusFraction by animateFloatAsState(
                    targetValue = if (isActive) 1f else 0f,
                    animationSpec = if (isPerfMode || isReducedMotion) snap() else spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    ),
                    label = "lyricFocus_$index"
                )

                val rowAlpha = when {
                    isShareSelectionMode -> if (isSelectedForShare) 1f else 0.72f
                    isActive -> 1f
                    isPast -> 0.44f
                    else -> 0.34f
                }

                val direction = if (line.isRtl) LayoutDirection.Rtl else LocalLayoutDirection.current

                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .graphicsLayer {
                                val s = if (isPerfMode || isReducedMotion) 1f else 1f + 0.035f * focusFraction
                                scaleX = s
                                scaleY = s
                                alpha = rowAlpha
                            }
                            .clip(rowShape)
                            .then(
                                when {
                                    isSelectedForShare -> Modifier
                                        .background(brandColor.copy(alpha = 0.24f))
                                        .border(1.25.dp, brandColor, rowShape)
                                    isActive && isLiquidGlass -> Modifier
                                        .background(brandColor.copy(alpha = 0.16f))
                                        .border(1.dp, brandColor.copy(alpha = 0.35f), rowShape)
                                    isActive -> Modifier.background(Color.White.copy(alpha = 0.08f))
                                    else -> Modifier
                                }
                            )
                            .clickable {
                                if (isShareSelectionMode) {
                                    if (isSelectedForShare) {
                                        selectedShareIndices.remove(index)
                                    } else if (selectedShareIndices.size < LyricsShareCardHelper.MAX_SELECTED_LINES) {
                                        selectedShareIndices.add(index)
                                    }
                                } else if ((syncType == LyricsSyncType.LINE_SYNCED || syncType == LyricsSyncType.WORD_SYNCED) &&
                                    line.timeMs >= 0L &&
                                    activeSongId != null &&
                                    playbackEngine.currentSongFlow.value?.id == activeSongId
                                ) {
                                    playbackEngine.seekTo(line.timeMs)
                                    isAutoFollowPaused = false
                                }
                            }
                            .padding(vertical = 10.dp, horizontal = 14.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (syncType == LyricsSyncType.WORD_SYNCED && line.hasWordTiming && isActive) {
                                WordSyncedLineText(
                                    line = line,
                                    playbackEngine = playbackEngine,
                                    offsetMs = offsetMs,
                                    brandColor = brandColor
                                )
                            } else {
                                Text(
                                    text = line.text.ifBlank { "♪" },
                                    style = MaterialTheme.typography.headlineSmall.copy(
                                        fontWeight = if (isActive) FontWeight.Bold else if (line.isBackgroundVocal) FontWeight.Normal else FontWeight.SemiBold,
                                        color = if (isActive) AccentWhite else if (line.isBackgroundVocal) TextTertiary else TextSecondary,
                                        fontSize = if (line.isBackgroundVocal) 16.sp else if (isActive) 22.sp else 18.5.sp,
                                        lineHeight = if (line.isBackgroundVocal) 22.sp else if (isActive) 31.sp else 27.sp
                                    )
                                )
                            }
                            if (!line.translation.isNullOrBlank()) {
                                Text(
                                    text = line.translation,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = if (isActive) Color.White.copy(alpha = 0.85f) else TextTertiary,
                                        fontSize = if (isActive) 15.sp else 13.5.sp,
                                        lineHeight = 20.sp
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Floating Resume Sync Pill shown only when user manually scrolls away
        AnimatedVisibility(
            visible = isAutoFollowPaused && !isShareSelectionMode && activeIndex in lines.indices,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xFF1A1B24).copy(alpha = 0.92f))
                    .border(1.dp, brandColor.copy(alpha = 0.55f), RoundedCornerShape(24.dp))
                    .clickable {
                        isAutoFollowPaused = false
                    }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Rounded.MyLocation, contentDescription = null, tint = brandColor, modifier = Modifier.size(16.dp))
                Text("Resume Sync", color = AccentWhite, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun WordSyncedLineText(
    line: LyricsLine,
    playbackEngine: PlaybackEngine,
    offsetMs: Long,
    brandColor: Color
) {
    var highlightState by remember(line) {
        mutableStateOf(
            computeWordHighlightState(
                line = line,
                adjustedPosMs = (playbackEngine.playbackProgress.value.positionMs + offsetMs).coerceAtLeast(0L)
            )
        )
    }
    var adjustedPosMs by remember(line) {
        mutableLongStateOf((playbackEngine.playbackProgress.value.positionMs + offsetMs).coerceAtLeast(0L))
    }

    LaunchedEffect(playbackEngine, line, offsetMs) {
        playbackEngine.playbackProgress.collect { progress ->
            val pos = (progress.positionMs + offsetMs).coerceAtLeast(0L)
            val next = computeWordHighlightState(line, pos)
            if (next != highlightState) {
                adjustedPosMs = pos
                highlightState = next
            }
        }
    }

    val annotated = remember(line.words, highlightState, brandColor) {
        buildAnnotatedString {
            line.words.forEachIndexed { idx, word ->
                if (idx > 0 && !word.appendToPrevious) append(" ")
                val isCurrentWord = idx == highlightState.activeWordIndex
                val isSung = adjustedPosMs >= word.endMs
                val style = when {
                    isCurrentWord -> SpanStyle(color = AccentWhite, fontWeight = FontWeight.ExtraBold)
                    isSung -> SpanStyle(color = Color.White.copy(alpha = 0.95f), fontWeight = FontWeight.Bold)
                    else -> SpanStyle(color = Color.White.copy(alpha = 0.42f), fontWeight = FontWeight.SemiBold)
                }
                withStyle(style) {
                    append(word.text)
                }
            }
        }
    }
    Text(
        text = annotated,
        style = MaterialTheme.typography.headlineSmall.copy(
            fontSize = if (line.isBackgroundVocal) 17.sp else 22.sp,
            lineHeight = if (line.isBackgroundVocal) 24.sp else 31.sp
        )
    )
}

@Composable
private fun LyricsHeaderBar(
    song: Song,
    lyrics: Lyrics?,
    syncType: LyricsSyncType,
    showOffsetControls: Boolean,
    showTranslationPicker: Boolean,
    isShareSelectionMode: Boolean,
    isTranslating: Boolean,
    isImmersiveMode: Boolean,
    isContentExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onToggleOffset: () -> Unit,
    onToggleTranslation: () -> Unit,
    onToggleShare: () -> Unit,
    onClose: (() -> Unit)?
) {
    val syncLabel = when (syncType) {
        LyricsSyncType.WORD_SYNCED -> "Word-Synced"
        LyricsSyncType.LINE_SYNCED -> "Synced"
        LyricsSyncType.PLAIN -> "Plain"
        LyricsSyncType.NOT_FOUND -> ""
    }
    val sourceTag = remember(lyrics?.source, syncLabel) {
        if (lyrics != null && syncType != LyricsSyncType.NOT_FOUND) {
            buildString {
                append(lyrics.source)
                if (syncLabel.isNotBlank()) append(" • $syncLabel")
            }
        } else ""
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp, bottom = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            ArtworkImage(
                artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                size = 42.dp,
                shape = RoundedCornerShape(10.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Bold,
                        color = AccentWhite,
                        fontSize = 15.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = song.artist,
                        style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary, fontSize = 11.5.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (sourceTag.isNotBlank()) {
                        Text(
                            text = "• $sourceTag",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = AccentWhite.copy(alpha = 0.72f),
                                fontSize = 10.5.sp
                            ),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (syncType == LyricsSyncType.LINE_SYNCED || syncType == LyricsSyncType.WORD_SYNCED) {
                IconButton(onClick = onToggleOffset, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = "Lyrics Timing Offset",
                        tint = if (showOffsetControls) LocalBrandColor.current else AccentWhite,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            if (lyrics != null && lyrics.lines.isNotEmpty()) {
                IconButton(onClick = onToggleTranslation, modifier = Modifier.size(44.dp)) {
                    if (isTranslating) {
                        CircularProgressIndicator(
                            color = LocalBrandColor.current,
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Translate,
                            contentDescription = "Translate Lyrics",
                            tint = if (showTranslationPicker || lyrics.translationLanguage != null) LocalBrandColor.current else AccentWhite,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (lyrics.canShareExcerpt) {
                    IconButton(onClick = onToggleShare, modifier = Modifier.size(44.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.IosShare,
                            contentDescription = "Share Lyrics Card",
                            tint = if (isShareSelectionMode) LocalBrandColor.current else AccentWhite,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
            if (isImmersiveMode) {
                IconButton(onClick = onToggleExpand, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = if (isContentExpanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                        contentDescription = if (isContentExpanded) "Show Player Controls" else "Expand Lyrics",
                        tint = AccentWhite,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (onClose != null) {
                IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close Lyrics",
                        tint = AccentWhite,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsOffsetBar(
    offsetMs: Long,
    brandColor: Color,
    onAdjust: (Long) -> Unit,
    onReset: () -> Unit
) {
    val secFormatted = String.format(Locale.US, "%+.2fs", offsetMs / 1000.0)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.07f))
            .border(0.75.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Sync $secFormatted",
            style = MaterialTheme.typography.labelMedium.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onAdjust(-250L) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("-0.25s", color = AccentWhite, fontSize = 12.sp)
            }
            TextButton(onClick = { onAdjust(250L) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text("+0.25s", color = AccentWhite, fontSize = 12.sp)
            }
            if (abs(offsetMs) > 0L) {
                TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Reset", color = brandColor, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun LyricsTranslationPickerBar(
    isTranslating: Boolean,
    brandColor: Color,
    onSelectLanguage: (String) -> Unit
) {
    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(LyricsTranslationProvider.SUPPORTED_LANGUAGES, key = { it.tag }) { lang ->
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.09f))
                    .border(0.75.dp, brandColor.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                    .clickable(enabled = !isTranslating) { onSelectLanguage(lang.tag) }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text(lang.displayName, color = AccentWhite, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun LyricsUnavailableState(
    lyrics: Lyrics?,
    isOnlineNow: Boolean,
    hasSong: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    val status = lyrics?.status ?: LyricsLookupStatus.NOT_FOUND
    val isOffline = status == LyricsLookupStatus.OFFLINE || lyrics?.source == "Offline" || !isOnlineNow
    val headline = when {
        isOffline -> "Lyrics Unavailable Offline"
        status == LyricsLookupStatus.MISMATCH_REJECTED -> "Exact Recording Lyrics Not Found"
        status == LyricsLookupStatus.ERROR -> "Temporary Lyrics Error"
        else -> "Lyrics Not Available"
    }
    val subline = when {
        isOffline -> "Connect to Wi-Fi or mobile data to load synchronized lyrics."
        status == LyricsLookupStatus.MISMATCH_REJECTED -> "Found lyrics belonged to a different recording version and were withheld."
        status == LyricsLookupStatus.ERROR -> "A lyrics provider timed out. Tap retry to try again."
        else -> "No synchronized lyrics found for this recording yet."
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = if (isOffline) Icons.Rounded.WifiOff else Icons.Rounded.MusicOff,
                contentDescription = null,
                tint = if (isOffline) BrandTangerine else TextTertiary,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = headline,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.Bold,
                    color = AccentWhite,
                    fontSize = 17.sp
                )
            )
            Text(
                text = subline,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = TextSecondary,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center
                ),
                modifier = Modifier.padding(horizontal = 28.dp)
            )
            if (hasSong) {
                Button(
                    onClick = onRetry,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White.copy(alpha = 0.15f),
                        contentColor = AccentWhite
                    ),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Retry Fetch", fontSize = 13.sp)
                }
            }
        }
    }
}
