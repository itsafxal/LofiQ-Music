package com.lofiq.feature.queue

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import com.lofiq.feature.player.createImmersiveScrollConnection
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.model.QueueItem
import com.lofiq.core.model.QueueSourceType
import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.playback.engine.PlaybackEngine
import com.lofiq.ui.components.ArtworkImage
import com.lofiq.ui.components.WaveformIndicator
import com.lofiq.ui.components.glass.GlassSwitch
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.*
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val QueueRowCardShape = RoundedCornerShape(12.dp)
private val QueueRowThumbShape = RoundedCornerShape(8.dp)

@Immutable
private data class QueueSheetStateSnapshot(
    val currentSong: Song?,
    val queue: List<Song>,
    val queueItems: List<QueueItem>,
    val currentIndex: Int,
    val isPlaying: Boolean,
    val queueSourceType: QueueSourceType
)

internal fun computeQueueDragOffsetY(
    isDragging: Boolean,
    dragStartRelIndex: Int,
    draggedCurrentIndex: Int,
    measuredRowHeightPx: Float,
    defaultRowHeightPx: Float,
    accumulatedDragY: Float
): Float {
    if (!isDragging || dragStartRelIndex < 0) return 0f
    val effectiveRowHeight = if (measuredRowHeightPx > 0f) measuredRowHeightPx else defaultRowHeightPx
    if (effectiveRowHeight <= 0f) return 0f
    return (dragStartRelIndex - draggedCurrentIndex) * effectiveRowHeight + accumulatedDragY
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueSheet(
    playbackEngine: PlaybackEngine,
    onDismiss: () -> Unit
) {
    val isLiquidGlass = isLiquidGlassActive()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = if (isLiquidGlass) Color(0xFF101016).copy(alpha = 0.95f) else BackgroundBlack,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(vertical = 12.dp)
                    .width(44.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        if (isLiquidGlass) Brush.horizontalGradient(
                            listOf(Color.White.copy(alpha = 0.15f), Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.15f))
                        ) else Brush.horizontalGradient(listOf(Color.White.copy(alpha = 0.25f), Color.White.copy(alpha = 0.25f)))
                    )
            )
        }
    ) {
        val connectivityState by playbackEngine.connectivityState.collectAsStateWithLifecycle()
        val isWaitingForNetwork by playbackEngine.isWaitingForNetworkFlow.collectAsStateWithLifecycle()
        val sheetOpenedAtMs = remember { System.currentTimeMillis() }
        var showSheetNetPopup by remember { mutableStateOf(false) }
        var shownOfflineOutage by remember { mutableStateOf(false) }

        LaunchedEffect(connectivityState.status, connectivityState.transitionTimestampMs) {
            when (connectivityState.status) {
                NetworkConnectivityStatus.OFFLINE,
                NetworkConnectivityStatus.LIMITED_UNVALIDATED -> {
                    if (connectivityState.transitionTimestampMs > sheetOpenedAtMs && !shownOfflineOutage) {
                        shownOfflineOutage = true
                        showSheetNetPopup = true
                        kotlinx.coroutines.delay(3_500L)
                        showSheetNetPopup = false
                    }
                }
                NetworkConnectivityStatus.ONLINE,
                NetworkConnectivityStatus.RECONNECTED -> {
                    shownOfflineOutage = false
                    showSheetNetPopup = false
                }
                NetworkConnectivityStatus.SWITCHING -> Unit
            }
        }

        Box(modifier = Modifier.fillMaxWidth()) {
            QueueContent(
                playbackEngine = playbackEngine,
                onDismiss = onDismiss,
                isImmersiveMode = false,
                isContentExpanded = true
            )
            com.lofiq.ui.components.NetworkConnectivityBanner(
                visible = showSheetNetPopup || connectivityState.status == NetworkConnectivityStatus.RECONNECTED,
                status = connectivityState.status,
                isWaitingForPlaybackRecovery = isWaitingForNetwork &&
                    connectivityState.status != NetworkConnectivityStatus.RECONNECTED,
                floatingLevelA = false,
                compactMode = true,
                onRetry = {},
                onListenOffline = {},
                onOpenInternetSettings = {},
                onDismiss = {
                    if (connectivityState.status == NetworkConnectivityStatus.RECONNECTED) {
                        playbackEngine.acknowledgeReconnectedNotice()
                    } else {
                        showSheetNetPopup = false
                    }
                },
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
fun QueueContent(
    playbackEngine: PlaybackEngine,
    onDismiss: () -> Unit,
    isImmersiveMode: Boolean = false,
    isContentExpanded: Boolean = true,
    onRequestExpand: () -> Unit = {},
    onRequestCollapseCompact: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    // Isolate QueueContent from 5-second position ticks so scrolling/dragging never recomposes on position updates
    val queueSnapshotFlow = remember(playbackEngine) {
        playbackEngine.playerState
            .map { st ->
                QueueSheetStateSnapshot(
                    currentSong = st.currentSong,
                    queue = st.queue,
                    queueItems = st.queueItems,
                    currentIndex = st.currentQueueIndex,
                    isPlaying = st.isPlaying,
                    queueSourceType = st.queueSourceType
                )
            }
            .distinctUntilChanged()
    }
    val playerState by queueSnapshotFlow.collectAsStateWithLifecycle(
        initialValue = with(playbackEngine.playerState.value) {
            QueueSheetStateSnapshot(
                currentSong = currentSong,
                queue = queue,
                queueItems = queueItems,
                currentIndex = currentQueueIndex,
                isPlaying = isPlaying,
                queueSourceType = queueSourceType
            )
        }
    )
    val smartRecommendations by playbackEngine.smartRecommendations.collectAsStateWithLifecycle()
    val isSmartAutoplay by playbackEngine.isSmartAutoplay.collectAsStateWithLifecycle()

    val currentSong = playerState.currentSong
    val queue = playerState.queue
    val queueItems = playerState.queueItems
    val currentIndex = playerState.currentIndex

    val haptics = rememberHaptics()
    val lazyListState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val isLiquidGlass = isLiquidGlassActive()
    val isPerfMode = LocalPerformanceModeEnabled.current

    // Authoritative upcoming queue items extracted from queueItems
    val upcomingItems = remember(queueItems, currentIndex) {
        if (currentIndex in queueItems.indices) {
            queueItems.subList((currentIndex + 1).coerceAtMost(queueItems.size), queueItems.size)
        } else {
            queueItems
        }
    }

    // Local mutable list for real-time interactive drag reordering
    var localUpcomingItems by remember(upcomingItems) { mutableStateOf(upcomingItems) }

    val density = LocalDensity.current
    val defaultRowHeightPx = with(density) { 68.dp.toPx() }

    // Active drag-and-drop state
    var draggedItemId by remember { mutableStateOf<String?>(null) }
    var dragStartRelIndex by remember { mutableIntStateOf(-1) }
    var draggedCurrentIndex by remember { mutableIntStateOf(-1) }
    var accumulatedDragY by remember { mutableFloatStateOf(0f) }
    var rowHeightPx by remember { mutableFloatStateOf(0f) }
    var autoScrollJob by remember { mutableStateOf<Job?>(null) }

    // Synchronize local list whenever upcomingItems changes externally, unless user is actively dragging
    LaunchedEffect(upcomingItems) {
        if (draggedItemId == null) {
            localUpcomingItems = upcomingItems
        }
    }

    // Drag handlers
    val onStartDrag: (index: Int, itemId: String) -> Unit = { index, itemId ->
        draggedItemId = itemId
        dragStartRelIndex = index
        draggedCurrentIndex = index
        accumulatedDragY = 0f
        haptics.play(Haptic.Select)
    }

    val onDrag: (dragAmountY: Float) -> Unit = { dragAmountY ->
        accumulatedDragY += dragAmountY

        val visibleItems = lazyListState.layoutInfo.visibleItemsInfo
        val measuredItemHeight = visibleItems.firstOrNull { it.key == draggedItemId }?.size?.toFloat()
        val effectiveRowHeight = measuredItemHeight ?: (if (rowHeightPx > 0f) rowHeightPx else defaultRowHeightPx)

        // Auto-scroll when dragging near viewport bounds
        if (visibleItems.isNotEmpty()) {
            val firstIndex = visibleItems.first().index
            val lastIndex = visibleItems.last().index
            val scrollDelta = 16f
            if (draggedCurrentIndex <= firstIndex + 1 && accumulatedDragY < -10f) {
                if (autoScrollJob?.isActive != true) {
                    autoScrollJob = coroutineScope.launch {
                        lazyListState.scrollBy(-scrollDelta)
                        accumulatedDragY -= scrollDelta
                    }
                }
            } else if (draggedCurrentIndex >= lastIndex - 2 && accumulatedDragY > 10f) {
                if (autoScrollJob?.isActive != true) {
                    autoScrollJob = coroutineScope.launch {
                        lazyListState.scrollBy(scrollDelta)
                        accumulatedDragY += scrollDelta
                    }
                }
            }
        }

        if (effectiveRowHeight > 0f && localUpcomingItems.isNotEmpty() && dragStartRelIndex >= 0) {
            val slotDelta = (accumulatedDragY / effectiveRowHeight).roundToInt()
            val targetIndex = (dragStartRelIndex + slotDelta).coerceIn(0, localUpcomingItems.lastIndex)
            if (targetIndex != draggedCurrentIndex && targetIndex in localUpcomingItems.indices) {
                val mutable = localUpcomingItems.toMutableList()
                val item = mutable.removeAt(draggedCurrentIndex)
                mutable.add(targetIndex, item)
                localUpcomingItems = mutable
                draggedCurrentIndex = targetIndex
                haptics.play(Haptic.Tick)
            }
        }
    }

    val onEndDrag: () -> Unit = {
        autoScrollJob?.cancel()
        if (draggedItemId != null) {
            haptics.play(Haptic.ToggleOn)
            draggedItemId = null
            draggedCurrentIndex = -1
            dragStartRelIndex = -1
            accumulatedDragY = 0f
            // Commit authoritative reordered queue to playback engine using QueueItem to support duplicates safely!
            playbackEngine.reorderUpcomingQueueItems(localUpcomingItems)
        }
    }

    val onCancelDrag: () -> Unit = {
        autoScrollJob?.cancel()
        draggedItemId = null
        draggedCurrentIndex = -1
        dragStartRelIndex = -1
        accumulatedDragY = 0f
        localUpcomingItems = upcomingItems
    }

    val currentExpanded by rememberUpdatedState(isContentExpanded)
    val expandThresholdPx = with(density) { 44.dp.toPx() }
    val collapseThresholdPx = with(density) { 56.dp.toPx() }
    val immersiveScrollConnection = remember(isImmersiveMode, lazyListState, expandThresholdPx, collapseThresholdPx) {
        createImmersiveScrollConnection(
            isImmersiveMode = isImmersiveMode,
            isExpandedProvider = { currentExpanded },
            isAtTopBoundaryProvider = {
                lazyListState.firstVisibleItemIndex == 0 && lazyListState.firstVisibleItemScrollOffset <= 2
            },
            isInteractionBusyProvider = { draggedItemId != null },
            expandThresholdPx = expandThresholdPx,
            collapseThresholdPx = collapseThresholdPx,
            onExpand = onRequestExpand,
            onCollapseToCompact = onRequestCollapseCompact
        )
    }

    val containerShape = remember { RoundedCornerShape(24.dp) }
    val queueIds = remember(queue) { queue.map { it.id }.toSet() }
    val queueCanonicalKeys = remember(queue) {
        queue.map { ArtistIdentityNormalizer.canonicalTrackIdentity(it) }.toSet()
    }
    val visibleRecommendations = remember(smartRecommendations, queueIds, queueCanonicalKeys) {
        smartRecommendations.filter { rec ->
            rec.id !in queueIds &&
                ArtistIdentityNormalizer.canonicalTrackIdentity(rec) !in queueCanonicalKeys
        }
    }

    Box(
        modifier = modifier
            .then(
                if (isImmersiveMode) {
                    Modifier
                        .fillMaxSize()
                        .clip(containerShape)
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = if (isLiquidGlass) 0.24f else 0.72f),
                                    Color.Black.copy(alpha = if (isLiquidGlass) 0.34f else 0.78f)
                                )
                            )
                        )
                        .border(
                            width = 0.75.dp,
                            color = Color.White.copy(alpha = if (isLiquidGlass) 0.16f else 0.14f),
                            shape = containerShape
                        )
                } else {
                    Modifier.fillMaxWidth()
                }
            )
            .nestedScroll(immersiveScrollConnection)
    ) {
        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isImmersiveMode) Modifier.fillMaxSize() else Modifier)
                .then(if (!isImmersiveMode || isContentExpanded) Modifier.navigationBarsPadding() else Modifier),
            contentPadding = PaddingValues(
                start = if (isImmersiveMode) 16.dp else 20.dp,
                end = if (isImmersiveMode) 16.dp else 20.dp,
                top = if (isImmersiveMode) 12.dp else 4.dp,
                bottom = if (isImmersiveMode) 16.dp else 24.dp
            )
        ) {
            // Top Sheet Title & Actions
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Smart Playing Queue",
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Bold,
                                color = AccentWhite,
                                fontSize = if (isImmersiveMode) 19.sp else 22.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "${queue.size} tracks",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = TextSecondary,
                                    fontSize = 12.sp
                                )
                            )
                            Text(
                                text = "•",
                                color = TextTertiary,
                                fontSize = 10.sp
                            )
                            val sourceLabel = when {
                                playerState.queueSourceType == QueueSourceType.LOCAL_MUSIC -> "Local Music"
                                playerState.queueSourceType == QueueSourceType.DOWNLOADS -> "Downloads"
                                !isSmartAutoplay -> when (playerState.queueSourceType) {
                                    QueueSourceType.ALBUM -> "Album • Autoplay Off"
                                    QueueSourceType.PLAYLIST -> "Playlist • Autoplay Off"
                                    QueueSourceType.LIKED_SONGS -> "Liked Songs • Autoplay Off"
                                    else -> "Autoplay Off"
                                }
                                playerState.queueSourceType == QueueSourceType.ALBUM -> "Album + Smart Radio"
                                playerState.queueSourceType == QueueSourceType.PLAYLIST -> "Playlist + Smart Radio"
                                playerState.queueSourceType == QueueSourceType.ARTIST_RADIO -> "Artist Radio"
                                playerState.queueSourceType == QueueSourceType.SONG_RADIO -> "Song Radio"
                                playerState.queueSourceType == QueueSourceType.RECENTLY_PLAYED -> "Recently Played"
                                playerState.queueSourceType == QueueSourceType.SEARCH_RESULT -> "Search Radio"
                                playerState.queueSourceType == QueueSourceType.HOME_SHELF -> "Smart Discovery"
                                playerState.queueSourceType == QueueSourceType.LIKED_SONGS -> "Liked Songs"
                                else -> "Smart Autoplay"
                            }
                            Text(
                                text = sourceLabel,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = if (isSmartAutoplay) Color(0xFFC084FC) else TextSecondary,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp
                                )
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.padding(start = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (isImmersiveMode) {
                            IconButton(
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    if (isContentExpanded) onRequestCollapseCompact() else onRequestExpand()
                                },
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.12f))
                            ) {
                                Icon(
                                    imageVector = if (isContentExpanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                                    contentDescription = if (isContentExpanded) "Show Player Controls" else "Expand Queue",
                                    tint = AccentWhite,
                                    modifier = Modifier.size(17.dp)
                                )
                            }
                        }

                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.12f))
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close Queue",
                                tint = AccentWhite,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Smart Autoplay Liquid Glass Toggle Pill
                val isOfflineCollection = playerState.queueSourceType == QueueSourceType.LOCAL_MUSIC ||
                    playerState.queueSourceType == QueueSourceType.DOWNLOADS
                if (!isOfflineCollection) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                Brush.horizontalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.09f),
                                        Color.White.copy(alpha = 0.05f)
                                    )
                                )
                            )
                            .border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(16.dp)
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Smart Autoplay",
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = AccentWhite,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.5.sp
                                )
                            )
                            Text(
                                text = if (isSmartAutoplay) {
                                    "Keep playing matching songs when queue ends"
                                } else {
                                    "Playback stops cleanly after queued tracks"
                                },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = TextSecondary,
                                    fontSize = 11.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        GlassSwitch(
                            checked = isSmartAutoplay,
                            onCheckedChange = { checked ->
                                haptics.play(if (checked) Haptic.ToggleOn else Haptic.ToggleOff)
                                playbackEngine.setSmartAutoplay(checked)
                            }
                        )
                    }
                }
            }

            // 1. Now Playing Section (Frosted Glass Card)
            if (currentSong != null) {
                item {
                    Text(
                        text = "NOW PLAYING",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TextSecondary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            letterSpacing = 1.2.sp
                        ),
                        modifier = Modifier.padding(bottom = 8.dp, start = 2.dp)
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.15f),
                                        Color.White.copy(alpha = 0.06f)
                                    )
                                )
                            )
                            .border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = 0.18f),
                                shape = RoundedCornerShape(16.dp)
                            )
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ArtworkImage(
                                artworkUrl = currentSong.highResArtworkUrl.ifEmpty { currentSong.artworkUrl },
                                size = 52.dp,
                                shape = RoundedCornerShape(10.dp)
                            )

                            Spacer(modifier = Modifier.width(14.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = currentSong.title,
                                    style = MaterialTheme.typography.bodyLarge.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = AccentWhite,
                                        fontSize = 15.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = currentSong.artist,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = TextSecondary,
                                        fontSize = 12.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            if (playerState.isPlaying) {
                                WaveformIndicator(modifier = Modifier.padding(horizontal = 8.dp))
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                }
            }

            // 2. Up Next Header & Clear Action
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "UP NEXT (${localUpcomingItems.size})",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TextSecondary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            letterSpacing = 1.2.sp
                        )
                    )

                    if (localUpcomingItems.isNotEmpty()) {
                        Text(
                            text = "Clear Upcoming",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = Color(0xFFEF4444),
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { playbackEngine.clearUpcomingQueue() }
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // 3. Upcoming Queue Items with Long-Press Drag & Drop Reorder
            if (localUpcomingItems.isEmpty()) {
                val isOfflineCollection = playerState.queueSourceType == QueueSourceType.LOCAL_MUSIC ||
                    playerState.queueSourceType == QueueSourceType.DOWNLOADS
                val emptyUpcomingText = when {
                    isOfflineCollection -> "End of offline queue"
                    !isSmartAutoplay -> "Smart Autoplay is turned off"
                    else -> "Smart autoplay is preparing matching tracks..."
                }
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = emptyUpcomingText,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = TextSecondary,
                                fontSize = 13.sp
                            )
                        )
                    }
                }
            } else {
                itemsIndexed(
                    items = localUpcomingItems,
                    key = { _, item -> item.id }
                ) { relIndex, queueItem ->
                    val actualIndex = currentIndex + 1 + relIndex
                    val isDragging = (draggedItemId == queueItem.id)
                    val dragOffsetProvider: () -> Float = {
                        computeQueueDragOffsetY(
                            isDragging = (draggedItemId == queueItem.id),
                            dragStartRelIndex = dragStartRelIndex,
                            draggedCurrentIndex = draggedCurrentIndex,
                            measuredRowHeightPx = rowHeightPx,
                            defaultRowHeightPx = defaultRowHeightPx,
                            accumulatedDragY = accumulatedDragY
                        )
                    }

                    UpcomingQueueRow(
                        queueItem = queueItem,
                        isDragging = isDragging,
                        isAnyDragging = (draggedItemId != null),
                        dragOffsetProvider = dragOffsetProvider,
                        onRowHeightMeasured = { h -> if (rowHeightPx <= 0f && h > 0f) rowHeightPx = h },
                        onStartDrag = { onStartDrag(relIndex, queueItem.id) },
                        onDrag = onDrag,
                        onEndDrag = onEndDrag,
                        onCancelDrag = onCancelDrag,
                        onPlay = {
                            if (draggedItemId == null) {
                                playbackEngine.playQueueItem(actualIndex)
                            }
                        },
                        onPlayNext = { playbackEngine.enqueuePriorityNext(actualIndex) },
                        onRemove = { playbackEngine.removeQueueItem(actualIndex) }
                    )
                }
            }

            // 4. Smart Recommendations Shelf
            if (visibleRecommendations.isNotEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(24.dp))
                    Text(
                        text = "RECOMMENDED TRACKS",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TextSecondary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            letterSpacing = 1.2.sp
                        ),
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                }

                itemsIndexed(
                    items = visibleRecommendations.take(6),
                    key = { _, song -> "rec_${song.id}" }
                ) { _, song ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ArtworkImage(
                            artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                            size = 46.dp,
                            shape = RoundedCornerShape(8.dp)
                        )

                        Spacer(modifier = Modifier.width(12.dp))

                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Medium,
                                    color = TextPrimary,
                                    fontSize = 13.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = song.artist,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = Color.White.copy(alpha = 0.78f),
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 11.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Play Next button
                        IconButton(
                            onClick = { playbackEngine.playNextInQueue(song) },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                                contentDescription = "Play Next",
                                tint = AccentWhite,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        // Add to Queue button
                        IconButton(
                            onClick = { playbackEngine.addToQueue(song) },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = "Add to Queue",
                                tint = AccentWhite,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LazyItemScope.UpcomingQueueRow(
    queueItem: QueueItem,
    isDragging: Boolean,
    isAnyDragging: Boolean,
    dragOffsetProvider: () -> Float,
    onRowHeightMeasured: (Float) -> Unit,
    onStartDrag: () -> Unit,
    onDrag: (Float) -> Unit,
    onEndDrag: () -> Unit,
    onCancelDrag: () -> Unit,
    onPlay: () -> Unit,
    onPlayNext: () -> Unit,
    onRemove: () -> Unit
) {
    val song = queueItem.song
    var showMenu by remember { mutableStateOf(false) }

    val scale by animateFloatAsState(
        targetValue = if (isDragging) 1.03f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "dragScale"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (!isDragging) Modifier.animateItem() else Modifier)
            .zIndex(if (isDragging) 10f else 0f)
            .padding(vertical = 2.dp)
            .onGloballyPositioned { coords ->
                if (coords.size.height > 0) {
                    onRowHeightMeasured(coords.size.height.toFloat())
                }
            }
    ) {
        // Clean queue row card with draw-phase drag translation & zero idle shadow overhead during scroll
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationY = if (isDragging) dragOffsetProvider() else 0f
                }
                .then(
                    if (isDragging) {
                        Modifier
                            .shadow(elevation = 12.dp, shape = QueueRowCardShape)
                            .clip(QueueRowCardShape)
                            .background(SurfaceElevated)
                            .border(1.dp, BrandTeal.copy(alpha = 0.6f), QueueRowCardShape)
                    } else {
                        Modifier.clip(QueueRowCardShape)
                    }
                )
                .clickable(enabled = !isAnyDragging) {
                    onPlay()
                }
                .padding(vertical = 7.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ArtworkImage(
                artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                size = 46.dp,
                shape = QueueRowThumbShape
            )

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDragging) BrandTeal else TextPrimary,
                        fontSize = 14.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = song.artist,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = Color.White.copy(alpha = 0.78f),
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // 3-dot overflow menu
            Box {
                IconButton(
                    onClick = { if (!isAnyDragging) showMenu = true },
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Options",
                        tint = Color.White.copy(alpha = 0.78f),
                        modifier = Modifier.size(18.dp)
                    )
                }
                DropdownMenu(
                    expanded = showMenu && !isAnyDragging,
                    onDismissRequest = { showMenu = false },
                    modifier = Modifier.background(SurfaceElevated)
                ) {
                    DropdownMenuItem(
                        text = { Text("Play Next", color = AccentWhite, fontSize = 13.sp) },
                        leadingIcon = {
                            Icon(
                                Icons.AutoMirrored.Rounded.PlaylistPlay,
                                contentDescription = null,
                                tint = Color(0xFFC084FC),
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            showMenu = false
                            onPlayNext()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove from Queue", color = Color(0xFFEF4444), fontSize = 13.sp) },
                        leadingIcon = {
                            Icon(
                                Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = Color(0xFFEF4444),
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            showMenu = false
                            onRemove()
                        }
                    )
                }
            }

            // Dedicated Drag Handle with generous 48dp hit area and instant drag-to-reorder
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .pointerInput(queueItem.id) {
                        detectVerticalDragGestures(
                            onDragStart = { onStartDrag() },
                            onDragEnd = { onEndDrag() },
                            onDragCancel = { onCancelDrag() },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                onDrag(dragAmount)
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.DragHandle,
                    contentDescription = "Reorder track",
                    tint = if (isDragging) BrandTeal else AccentWhite.copy(alpha = 0.55f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
