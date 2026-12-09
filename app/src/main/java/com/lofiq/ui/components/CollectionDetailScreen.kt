package com.lofiq.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.lofiq.core.common.TimeFormatUtils
import com.lofiq.core.model.Song
import com.lofiq.data.download.DownloadState
import com.lofiq.data.download.TrackDownloadInfo
import com.lofiq.ui.backdrop.backdrops.emptyBackdrop
import com.lofiq.ui.backdrop.backdrops.layerBackdrop
import com.lofiq.ui.backdrop.backdrops.rememberLayerBackdrop
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.*

private val AccentGold = Color(0xFFE8C857)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CollectionDetailScreen(
    title: String,
    subtitle: String,
    typeLabel: String = "PLAYLIST",
    artworkUrl: String = "",
    tracks: List<Song>,
    isPlaying: Boolean = false,
    currentSongId: String? = null,
    onBack: () -> Unit,
    onPlaySong: (Song, List<Song>) -> Unit,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onToggleFavorite: ((Song) -> Unit)? = null,
    onSongMoreClick: ((Song) -> Unit)? = null,
    onCollectionMoreClick: (() -> Unit)? = null,
    onSyncClick: (() -> Unit)? = null,
    heroPlaceholderIcon: ImageVector = Icons.AutoMirrored.Rounded.QueueMusic,
    emptyStateMessage: String = "No songs in this collection.",
    isLoading: Boolean = false,
    errorMessage: String? = null,
    onRetry: (() -> Unit)? = null,
    topBarExtraAction: (@Composable () -> Unit)? = null,
    headerBottomContent: (@Composable () -> Unit)? = null,
    isLoadingMoreTracks: Boolean = false,
    hasMoreTracks: Boolean = false,
    loadMoreTracksError: String? = null,
    onLoadMoreTracks: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val brandColor = LocalBrandColor.current
    val isLiquidGlass = isLiquidGlassActive()
    val contextMenuTrigger = LocalSongContextMenu.current
    val downloadManager = LocalTrackDownloadManager.current
    val haptics = rememberHaptics()
    var searchQuery by remember { mutableStateOf("") }
    var isSearchActive by remember { mutableStateOf(false) }
    var bulkNoticeMessage by remember { mutableStateOf<String?>(null) }

    val supportsBulkDownload = remember(typeLabel, downloadManager) {
        downloadManager != null && typeLabel.uppercase() !in setOf("OFFLINE", "ON DEVICE", "LOCAL", "FILES")
    }
    val allDownloadStates by (downloadManager?.downloads ?: remember { kotlinx.coroutines.flow.flowOf(emptyMap<String, TrackDownloadInfo>()) }).collectAsState(initial = emptyMap())
    val downloadableTracks = remember(tracks) {
        tracks.filter { it.id.isNotBlank() && it.providerId != "local" }.distinctBy { it.id }
    }
    val collectionDownloadSummary = remember(downloadableTracks, allDownloadStates, supportsBulkDownload) {
        if (!supportsBulkDownload || downloadableTracks.isEmpty()) {
            null
        } else {
            var completedCount = 0
            var activeCount = 0
            var pausedOrWaitingCount = 0
            var waitingWifiCount = 0
            var waitingNetworkCount = 0
            var progressSum = 0f

            for (song in downloadableTracks) {
                val info = allDownloadStates[song.id]
                when {
                    info?.state == DownloadState.COMPLETED || song.providerId == "local_download" -> {
                        completedCount++
                        progressSum += 1f
                    }
                    info?.state == DownloadState.DOWNLOADING ||
                        info?.state == DownloadState.VERIFYING ||
                        info?.state == DownloadState.RESOLVING ||
                        info?.state == DownloadState.QUEUED -> {
                        activeCount++
                        progressSum += info.progress.coerceIn(0f, 0.99f)
                    }
                    info?.state == DownloadState.PAUSED -> {
                        pausedOrWaitingCount++
                        progressSum += info.progress.coerceIn(0f, 0.99f)
                    }
                    info?.state == DownloadState.WAITING_FOR_WIFI -> {
                        pausedOrWaitingCount++
                        waitingWifiCount++
                    }
                    info?.state == DownloadState.WAITING_FOR_NETWORK -> {
                        pausedOrWaitingCount++
                        waitingNetworkCount++
                    }
                }
            }

            Triple(
                Triple(completedCount, activeCount, pausedOrWaitingCount),
                Triple(waitingWifiCount, waitingNetworkCount, downloadableTracks.size),
                (progressSum / downloadableTracks.size.toFloat()).coerceIn(0f, 1f)
            )
        }
    }

    LaunchedEffect(bulkNoticeMessage) {
        if (bulkNoticeMessage != null) {
            kotlinx.coroutines.delay(3_200L)
            bulkNoticeMessage = null
        }
    }

    val filteredTracks = remember(tracks, searchQuery) {
        if (searchQuery.isBlank()) tracks
        else tracks.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
            it.artist.contains(searchQuery, ignoreCase = true)
        }
    }

    // Determine backdrop artwork: artworkUrl or first track's artwork
    val backdropUrl = remember(artworkUrl, tracks) {
        artworkUrl.ifBlank { tracks.firstOrNull()?.highResArtworkUrl?.ifEmpty { tracks.firstOrNull()?.artworkUrl } ?: "" }
    }

    // Collect first 4 distinct artworks for 2x2 collage when no single image is provided
    val collageArtworks = remember(tracks, artworkUrl) {
        if (artworkUrl.isNotBlank()) emptyList()
        else tracks.mapNotNull { it.artworkUrl.takeIf { url -> url.isNotBlank() } }.distinct().take(4)
    }

    // Calculate duration summary
    val durationSummary = remember(tracks) {
        val totalSecs = tracks.sumOf { it.durationSeconds }
        if (totalSecs <= 0) ""
        else {
            val hrs = totalSecs / 3600
            val mins = (totalSecs % 3600) / 60
            if (hrs > 0) "$hrs HR $mins MIN" else "$mins MIN"
        }
    }

    val detailBgBackdropDraw: androidx.compose.ui.graphics.drawscope.ContentDrawScope.() -> Unit = remember {
        {
            drawRect(BackgroundBlack)
            drawContent()
        }
    }
    val detailBgBackdrop = rememberLayerBackdrop(onDraw = detailBgBackdropDraw)
    val useDetailBgBackdrop = isLiquidGlass && backdropUrl.isNotBlank() && isGlassRenderEffectSupported()

    Box(
        modifier = modifier.fillMaxSize().background(BackgroundBlack)
    ) {
        // Dynamic Ambient Blurred Backdrop with Enhanced Dark Scrim for High Legibility
        if (backdropUrl.isNotBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (useDetailBgBackdrop) Modifier.layerBackdrop(detailBgBackdrop) else Modifier)
            ) {
                DynamicArtworkBackground(
                    artworkUrl = backdropUrl,
                    scrimBrush = Brush.verticalGradient(
                        0.00f to Color.Black.copy(alpha = 0.50f),
                        0.25f to Color.Black.copy(alpha = 0.60f),
                        0.55f to Color.Black.copy(alpha = 0.76f),
                        1.00f to Color.Black.copy(alpha = 0.92f)
                    )
                )
            }
        }

        val navBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val safeTopInsets = WindowInsets.statusBars.union(WindowInsets.displayCutout)
            .only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)

        val detailListState = rememberLazyListState()
        LaunchedEffect(detailListState, filteredTracks.size, hasMoreTracks, isLoadingMoreTracks, searchQuery) {
            if (onLoadMoreTracks == null || !hasMoreTracks || searchQuery.isNotBlank()) return@LaunchedEffect
            snapshotFlow {
                val info = detailListState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                val total = info.totalItemsCount
                total > 0 && lastVisible >= (total - 4)
            }.collect { nearEnd ->
                if (nearEnd && hasMoreTracks && !isLoadingMoreTracks && loadMoreTracksError == null) {
                    onLoadMoreTracks()
                }
            }
        }

        LazyColumn(
            state = detailListState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 0.dp, bottom = 175.dp + navBarBottom)
        ) {
            // TOP HEADER SECTION
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top))
                        .padding(start = 20.dp, end = 20.dp, top = 64.dp, bottom = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {

                    // HERO ARTWORK: 2x2 Collage OR Single Square Artwork
                    Box(
                        modifier = Modifier
                            .size(230.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .then(
                                if (isLiquidGlass) {
                                    Modifier
                                        .background(LiquidGlassTokens.GlassCard)
                                        .border(LiquidGlassTokens.specularBorderStroke(0.35f), RoundedCornerShape(20.dp))
                                } else {
                                    Modifier
                                        .background(Color.Black.copy(alpha = 0.35f))
                                        .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(20.dp))
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (artworkUrl.isNotBlank()) {
                            AsyncImage(
                                model = ImageRequest.Builder(LocalContext.current)
                                    .data(artworkUrl)
                                    .size(512, 512)
                                    .precision(coil.size.Precision.INEXACT)
                                    .crossfade(true)
                                    .build(),
                                contentDescription = title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else if (collageArtworks.size >= 4) {
                            // Authentic 2x2 Album Art Collage
                            Column(modifier = Modifier.fillMaxSize()) {
                                Row(modifier = Modifier.weight(1f)) {
                                    AsyncImage(model = collageArtworks[0], contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight())
                                    AsyncImage(model = collageArtworks[1], contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight())
                                }
                                Row(modifier = Modifier.weight(1f)) {
                                    AsyncImage(model = collageArtworks[2], contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight())
                                    AsyncImage(model = collageArtworks[3], contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.weight(1f).fillMaxHeight())
                                }
                            }
                        } else if (tracks.isNotEmpty() && tracks.first().artworkUrl.isNotBlank()) {
                            AsyncImage(
                                model = tracks.first().artworkUrl,
                                contentDescription = title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = heroPlaceholderIcon,
                                contentDescription = null,
                                tint = AccentWhite.copy(alpha = 0.6f),
                                modifier = Modifier.size(64.dp)
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // TITLE
                    Text(
                        text = title,
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            color = AccentWhite,
                            fontSize = 25.sp,
                            letterSpacing = (-0.4).sp
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    // SUBTITLE (Golden Accent)
                    if (subtitle.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = AccentGold,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // METADATA LINE: "PLAYLIST • 9 TRACKS • 31 MIN"
                    Spacer(modifier = Modifier.height(6.dp))
                    val metaLine = buildString {
                        append(typeLabel.uppercase())
                        append(" • ${tracks.size} TRACKS")
                        if (durationSummary.isNotBlank()) {
                            append(" • $durationSummary")
                        }
                    }
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = Color.White.copy(alpha = 0.78f),
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.5.sp,
                            letterSpacing = 0.8.sp
                        )
                    )

                    Spacer(modifier = Modifier.height(20.dp))

                    // ACTION BUTTONS ROW (Shuffle, Download All, Big Play, Search, More)
                    val actionsEnabled = tracks.isNotEmpty() && !isLoading
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Shuffle Button
                        IconButton(
                            onClick = onShuffle,
                            enabled = actionsEnabled,
                            modifier = Modifier
                                .size(46.dp)
                                .alpha(if (actionsEnabled) 1f else 0.38f)
                                .clip(CircleShape)
                                .then(
                                    if (isLiquidGlass) {
                                        Modifier
                                            .background(LiquidGlassTokens.PillGlassFill)
                                            .border(LiquidGlassTokens.specularBorderStroke(0.35f), CircleShape)
                                    } else {
                                        Modifier.background(Color.White.copy(alpha = 0.12f))
                                    }
                                )
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shuffle,
                                contentDescription = "Shuffle",
                                tint = AccentWhite,
                                modifier = Modifier.size(21.dp)
                            )
                        }

                        if (supportsBulkDownload) {
                            Spacer(modifier = Modifier.width(14.dp))

                            val counts = collectionDownloadSummary?.first
                            val completedCount = counts?.first ?: 0
                            val activeCount = counts?.second ?: 0
                            val pausedCount = counts?.third ?: 0
                            val totalEligible = collectionDownloadSummary?.second?.third ?: downloadableTracks.size
                            val aggregateProgress = collectionDownloadSummary?.third ?: 0f
                            val allCompleted = totalEligible > 0 && completedCount == totalEligible

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(46.dp)
                                    .alpha(if (actionsEnabled && downloadableTracks.isNotEmpty()) 1f else 0.38f)
                                    .clip(CircleShape)
                                    .then(
                                        if (isLiquidGlass) {
                                            Modifier
                                                .background(
                                                    if (activeCount > 0 || allCompleted) LiquidGlassTokens.GlassPillActive
                                                    else LiquidGlassTokens.PillGlassFill
                                                )
                                                .border(LiquidGlassTokens.specularBorderStroke(0.35f), CircleShape)
                                        } else {
                                            Modifier.background(
                                                if (activeCount > 0 || allCompleted) Color.White.copy(alpha = 0.22f)
                                                else Color.White.copy(alpha = 0.12f)
                                            )
                                        }
                                    )
                                    .clickable(enabled = actionsEnabled && downloadableTracks.isNotEmpty()) {
                                        haptics.play(Haptic.Tap)
                                        val mgr = downloadManager ?: return@clickable
                                        when {
                                            allCompleted -> {
                                                bulkNoticeMessage = "All $totalEligible tracks saved offline as MP3"
                                            }
                                            activeCount > 0 -> {
                                                mgr.pauseBatchDownloads(downloadableTracks.map { it.id })
                                                bulkNoticeMessage = "Paused bulk download ($completedCount / $totalEligible saved)"
                                            }
                                            else -> {
                                                mgr.downloadSongs(downloadableTracks) { res ->
                                                    bulkNoticeMessage = when {
                                                        res.insufficientSpace -> "Insufficient storage space to start bulk download"
                                                        res.enqueuedCount > 0 -> "Downloading ${res.enqueuedCount} MP3s in background"
                                                        res.alreadyDownloadedCount == downloadableTracks.size -> "All $totalEligible tracks already saved as MP3"
                                                        else -> "Download queue updated"
                                                    }
                                                }
                                            }
                                        }
                                    }
                            ) {
                                if (activeCount > 0) {
                                    CircularProgressIndicator(
                                        progress = { aggregateProgress.coerceIn(0.06f, 1f) },
                                        modifier = Modifier.size(40.dp),
                                        strokeWidth = 2.dp,
                                        color = AccentWhite,
                                        trackColor = Color.White.copy(alpha = 0.15f)
                                    )
                                }
                                Icon(
                                    imageVector = when {
                                        allCompleted -> Icons.Rounded.DownloadDone
                                        activeCount > 0 -> Icons.Rounded.Pause
                                        pausedCount > 0 -> Icons.Rounded.Downloading
                                        else -> Icons.Rounded.FileDownload
                                    },
                                    contentDescription = when {
                                        allCompleted -> "Downloaded"
                                        activeCount > 0 -> "Pause bulk download"
                                        else -> "Download playlist as MP3"
                                    },
                                    tint = AccentWhite,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(if (supportsBulkDownload) 14.dp else 20.dp))

                        // Hero Solid White Play Button
                        IconButton(
                            onClick = onPlayAll,
                            enabled = actionsEnabled,
                            modifier = Modifier
                                .size(58.dp)
                                .alpha(if (actionsEnabled) 1f else 0.42f)
                                .clip(CircleShape)
                                .background(AccentWhite)
                        ) {
                            val isPlayingThis = isPlaying && tracks.any { it.id == currentSongId }
                            Icon(
                                imageVector = if (isPlayingThis) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = "Play",
                                tint = BackgroundBlack,
                                modifier = Modifier.size(32.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(if (supportsBulkDownload) 14.dp else 20.dp))

                        // Search Button
                        IconButton(
                            onClick = {
                                isSearchActive = !isSearchActive
                                if (!isSearchActive) searchQuery = ""
                            },
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .then(
                                    if (isLiquidGlass) {
                                        Modifier
                                            .background(if (isSearchActive) LiquidGlassTokens.GlassPillActive else LiquidGlassTokens.PillGlassFill)
                                            .border(LiquidGlassTokens.specularBorderStroke(0.35f), CircleShape)
                                    } else {
                                        Modifier.background(if (isSearchActive) Color.White.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.12f))
                                    }
                                )
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = "Search",
                                tint = AccentWhite,
                                modifier = Modifier.size(21.dp)
                            )
                        }

                        Spacer(modifier = Modifier.width(if (supportsBulkDownload) 14.dp else 20.dp))

                        // More Button
                        IconButton(
                            onClick = { onCollectionMoreClick?.invoke() },
                            modifier = Modifier
                                .size(46.dp)
                                .clip(CircleShape)
                                .then(
                                    if (isLiquidGlass) {
                                        Modifier
                                            .background(LiquidGlassTokens.PillGlassFill)
                                            .border(LiquidGlassTokens.specularBorderStroke(0.35f), CircleShape)
                                    } else {
                                        Modifier.background(Color.White.copy(alpha = 0.12f))
                                    }
                                )
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreHoriz,
                                contentDescription = "More",
                                tint = AccentWhite,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }

                    // BULK DOWNLOAD LIVE PROGRESS / STATUS PILL
                    val batchCounts = collectionDownloadSummary?.first
                    val batchMeta = collectionDownloadSummary?.second
                    val batchActive = (batchCounts?.second ?: 0) > 0
                    val batchPaused = (batchCounts?.third ?: 0) > 0
                    val showStatusBanner = supportsBulkDownload && (batchActive || batchPaused || bulkNoticeMessage != null)
                    AnimatedVisibility(
                        visible = showStatusBanner,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        val completed = batchCounts?.first ?: 0
                        val total = batchMeta?.third ?: downloadableTracks.size
                        val waitingWifi = (batchMeta?.first ?: 0) > 0
                        val waitingNet = (batchMeta?.second ?: 0) > 0
                        val progress = collectionDownloadSummary?.third ?: 0f

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 14.dp)
                                .border(
                                    LiquidGlassTokens.specularBorderStroke(0.3f),
                                    RoundedCornerShape(18.dp)
                                ),
                            shape = RoundedCornerShape(18.dp),
                            color = if (isLiquidGlass) LiquidGlassTokens.PillGlassFill else Color.White.copy(alpha = 0.08f)
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = when {
                                            bulkNoticeMessage != null && !batchActive && !batchPaused -> bulkNoticeMessage!!
                                            batchActive -> "Downloading $completed / $total MP3s (${(progress * 100).toInt()}%)"
                                            waitingWifi -> "Waiting for Wi-Fi • $completed / $total saved"
                                            waitingNet -> "Waiting for internet • $completed / $total saved"
                                            batchPaused -> "Paused • $completed / $total saved"
                                            else -> bulkNoticeMessage.orEmpty()
                                        },
                                        color = AccentWhite,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )

                                    if (batchActive || batchPaused) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = if (batchActive) "Pause" else "Resume",
                                                color = AccentWhite,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(Color.White.copy(alpha = 0.14f))
                                                    .clickable {
                                                        val mgr = downloadManager ?: return@clickable
                                                        if (batchActive) {
                                                            mgr.pauseBatchDownloads(downloadableTracks.map { it.id })
                                                        } else {
                                                            mgr.downloadSongs(downloadableTracks)
                                                        }
                                                    }
                                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                            Text(
                                                text = "Cancel",
                                                color = TextSecondary,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .clickable {
                                                        downloadManager?.cancelBatchDownloads(downloadableTracks.map { it.id })
                                                        bulkNoticeMessage = null
                                                    }
                                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }
                                if (batchActive || batchPaused) {
                                    LinearProgressIndicator(
                                        progress = { progress.coerceIn(0.02f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .clip(RoundedCornerShape(2.dp)),
                                        color = AccentWhite,
                                        trackColor = Color.White.copy(alpha = 0.14f)
                                    )
                                }
                            }
                        }
                    }

                    // INLINE SEARCH BAR (Revealed when search button tapped)
                    AnimatedVisibility(
                        visible = isSearchActive,
                        enter = fadeIn(),
                        exit = fadeOut()
                    ) {
                        Column(modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                            Surface(
                                modifier = Modifier.fillMaxWidth().height(44.dp),
                                shape = RoundedCornerShape(22.dp),
                                color = Color.White.copy(alpha = 0.12f)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Search,
                                        contentDescription = null,
                                        tint = TextSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    androidx.compose.foundation.text.BasicTextField(
                                        value = searchQuery,
                                        onValueChange = { searchQuery = it },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f),
                                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = AccentWhite, fontSize = 14.sp),
                                        decorationBox = { innerTextField ->
                                            if (searchQuery.isEmpty()) {
                                                Text("Find in $title...", color = TextTertiary, fontSize = 14.sp)
                                            }
                                            innerTextField()
                                        }
                                    )
                                    if (searchQuery.isNotEmpty()) {
                                        IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(24.dp)) {
                                            Icon(Icons.Rounded.Close, contentDescription = "Clear", tint = TextSecondary, modifier = Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (headerBottomContent != null) {
                        Spacer(modifier = Modifier.height(14.dp))
                        headerBottomContent()
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                }
            }

            // TRACK LIST ITEMS ("Step step aayit oro-onno-ro aayitt")
            if (filteredTracks.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp, horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            if (isLoading) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(28.dp),
                                    strokeWidth = 2.5.dp,
                                    color = AccentWhite
                                )
                                Text(
                                    text = "Loading tracks...",
                                    color = Color.White.copy(alpha = 0.78f),
                                    fontSize = 14.sp,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                            } else {
                                Text(
                                    text = when {
                                        searchQuery.isNotBlank() -> "No songs match \"$searchQuery\""
                                        !errorMessage.isNullOrBlank() -> errorMessage
                                        else -> emptyStateMessage
                                    },
                                    color = Color.White.copy(alpha = 0.78f),
                                    fontSize = 14.sp,
                                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                                )
                                if (onRetry != null && searchQuery.isBlank()) {
                                    Button(
                                        onClick = onRetry,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = AccentWhite,
                                            contentColor = BackgroundBlack
                                        ),
                                        shape = RoundedCornerShape(20.dp),
                                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text("Retry", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    }
                                } else if (onSyncClick != null && searchQuery.isBlank()) {
                                Button(
                                    onClick = onSyncClick,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = BrandTeal,
                                        contentColor = BackgroundBlack
                                    ),
                                    shape = RoundedCornerShape(20.dp),
                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Sync Now", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                }
                                }
                            }
                        }
                    }
                }
            } else {
                itemsIndexed(filteredTracks, key = { index, song -> "collection_song_${index}_${song.id}" }) { index, song ->
                    val isCurrent = song.id == currentSongId

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .combinedClickable(
                                onClick = { onPlaySong(song, filteredTracks) },
                                onLongClick = {
                                    haptics.play(Haptic.Select)
                                    contextMenuTrigger(song)
                                }
                            )
                            .then(
                                if (isCurrent) Modifier.background(brandColor.copy(alpha = 0.14f))
                                else Modifier
                            )
                            .padding(horizontal = 20.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Artwork Thumbnail
                        Box(
                            modifier = Modifier
                                .size(50.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.White.copy(alpha = 0.08f)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (song.artworkUrl.isNotBlank()) {
                                AsyncImage(
                                    model = ImageRequest.Builder(LocalContext.current)
                                        .data(song.artworkUrl)
                                        .size(160, 160)
                                        .precision(coil.size.Precision.INEXACT)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = song.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.60f),
                                    modifier = Modifier.size(24.dp)
                                )
                            }

                            // Waveform / Equalizer icon if currently playing
                            if (isCurrent && isPlaying) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(Color.Black.copy(alpha = 0.50f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    WaveformIndicator(modifier = Modifier.size(20.dp))
                                }
                            }
                        }

                        Spacer(modifier = Modifier.width(14.dp))

                        // Title & Artist Column
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = song.title,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                    color = if (isCurrent) brandColor else AccentWhite,
                                    fontSize = 15.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = song.artist,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = if (isCurrent) brandColor.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.82f),
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 12.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Subtle offline / download state indicator per track
                        val trackDlInfo = if (supportsBulkDownload) allDownloadStates[song.id] else null
                        if (trackDlInfo != null || song.providerId == "local_download") {
                            when {
                                trackDlInfo?.state == DownloadState.COMPLETED || song.providerId == "local_download" -> {
                                    Icon(
                                        imageVector = Icons.Rounded.OfflinePin,
                                        contentDescription = "Downloaded MP3",
                                        tint = Color.White.copy(alpha = 0.78f),
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                trackDlInfo?.state == DownloadState.DOWNLOADING ||
                                    trackDlInfo?.state == DownloadState.VERIFYING ||
                                    trackDlInfo?.state == DownloadState.RESOLVING -> {
                                    CircularProgressIndicator(
                                        progress = { trackDlInfo.progress.coerceIn(0.05f, 1f) },
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 1.8.dp,
                                        color = AccentWhite,
                                        trackColor = Color.White.copy(alpha = 0.18f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                trackDlInfo?.state == DownloadState.QUEUED -> {
                                    Icon(
                                        imageVector = Icons.Rounded.Schedule,
                                        contentDescription = "Queued for download",
                                        tint = Color.White.copy(alpha = 0.52f),
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                trackDlInfo?.state == DownloadState.PAUSED ||
                                    trackDlInfo?.state == DownloadState.WAITING_FOR_WIFI ||
                                    trackDlInfo?.state == DownloadState.WAITING_FOR_NETWORK -> {
                                    Icon(
                                        imageVector = Icons.Rounded.PauseCircleOutline,
                                        contentDescription = "Download paused or waiting",
                                        tint = Color.White.copy(alpha = 0.55f),
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                trackDlInfo?.state == DownloadState.FAILED -> {
                                    Icon(
                                        imageVector = Icons.Rounded.ErrorOutline,
                                        contentDescription = "Download failed",
                                        tint = Color(0xFFFF8A80).copy(alpha = 0.85f),
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                            }
                        }

                        // Duration on the right
                        if (song.durationSeconds > 0) {
                            Text(
                                text = TimeFormatUtils.formatSeconds(song.durationSeconds),
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = if (isCurrent) brandColor.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.78f),
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 12.5.sp
                                )
                            )
                        }

                        // Three-dot options menu
                        IconButton(
                            onClick = {
                                if (onSongMoreClick != null) {
                                    onSongMoreClick(song)
                                } else {
                                    haptics.play(Haptic.Select)
                                    contextMenuTrigger(song)
                                }
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "Song options",
                                tint = if (isCurrent) brandColor else Color.White.copy(alpha = 0.80f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                if (isLoadingMoreTracks || loadMoreTracksError != null) {
                    item(key = "collection_pagination_footer") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 18.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isLoadingMoreTracks) {
                                CircularProgressIndicator(
                                    color = AccentWhite.copy(alpha = 0.75f),
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp
                                )
                            } else if (loadMoreTracksError != null && onLoadMoreTracks != null) {
                                TextButton(onClick = onLoadMoreTracks) {
                                    Text(
                                        text = "$loadMoreTracksError • Retry",
                                        color = AccentWhite.copy(alpha = 0.85f),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Pinned top bar safely below Android status bar & display cutout across all scroll positions
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Black.copy(alpha = 0.78f),
                        0.68f to Color.Black.copy(alpha = 0.42f),
                        1.0f to Color.Transparent
                    )
                )
                .windowInsetsPadding(safeTopInsets)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(42.dp)
                    .liquidGlass(
                        shape = CircleShape,
                        backdrop = if (useDetailBgBackdrop) detailBgBackdrop else emptyBackdrop(),
                        tintAlpha = 0.34f,
                        enableShadow = false,
                        classicSurfaceColor = Color.Black.copy(alpha = 0.40f),
                        classicBorderColor = Color.Transparent
                    )
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = AccentWhite,
                    modifier = Modifier.size(22.dp)
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { isSearchActive = !isSearchActive },
                    modifier = Modifier
                        .size(42.dp)
                        .liquidGlass(
                            shape = CircleShape,
                            backdrop = if (useDetailBgBackdrop) detailBgBackdrop else emptyBackdrop(),
                            tintAlpha = if (isSearchActive) 0.44f else 0.34f,
                            enableShadow = false,
                            classicSurfaceColor = if (isSearchActive) Color.White.copy(alpha = 0.25f) else Color.Black.copy(alpha = 0.40f),
                            classicBorderColor = Color.Transparent
                        )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "Search",
                        tint = AccentWhite,
                        modifier = Modifier.size(20.dp)
                    )
                }

                if (topBarExtraAction != null) {
                    topBarExtraAction()
                }

                if (onCollectionMoreClick != null) {
                    IconButton(
                        onClick = onCollectionMoreClick,
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .then(
                                if (isLiquidGlass) {
                                    Modifier
                                        .background(LiquidGlassTokens.PillGlassFill)
                                        .border(LiquidGlassTokens.specularBorderStroke(0.35f), CircleShape)
                                } else {
                                    Modifier.background(Color.Black.copy(alpha = 0.40f))
                                }
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreHoriz,
                            contentDescription = "Options",
                            tint = AccentWhite,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}
