package com.lofiq.feature.home

import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.material3.carousel.CarouselDefaults
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import com.lofiq.R
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.lofiq.auth.AccountDialog
import com.lofiq.auth.LoginDialog
import com.lofiq.core.model.Song
import com.lofiq.ui.backdrop.backdrops.layerBackdrop
import com.lofiq.ui.backdrop.backdrops.rememberLayerBackdrop
import com.lofiq.ui.components.*
import com.lofiq.ui.components.glass.ApplyDialogWindowBackdropBlur
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.navigation.LocalAdaptiveNavController
import com.lofiq.ui.navigation.LockCompactNavigationWhileActive
import com.lofiq.ui.theme.*
import kotlinx.coroutines.flow.distinctUntilChanged

private class ProfileMenuAnchorTracker {
    var rootBounds: Rect? = null
    var iconBounds: Rect? = null

    fun resolveBottomPx(): Float? {
        val root = rootBounds ?: return null
        val icon = iconBounds ?: return null
        return (icon.bottom - root.top).coerceAtLeast(0f)
    }

    fun resolveEndPaddingPx(): Float? {
        val root = rootBounds ?: return null
        val icon = iconBounds ?: return null
        return (root.right - icon.right).coerceAtLeast(0f)
    }
}

@Composable
private fun HomeMenuBlurContainer(
    showProfileMenu: Boolean,
    profileMenuTransition: androidx.compose.animation.core.Transition<Boolean>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val isTransitionActive = showProfileMenu || profileMenuTransition.currentState || profileMenuTransition.targetState
    val blurModifier = if (isTransitionActive) {
        val backdropBlurRadius = rememberProfileMenuBlurRadius(profileMenuTransition)
        if (backdropBlurRadius > 0.dp) {
            Modifier.blur(
                radius = backdropBlurRadius,
                edgeTreatment = BlurredEdgeTreatment.Unbounded
            )
        } else {
            Modifier
        }
    } else {
        Modifier
    }

    Box(modifier = modifier.then(blurModifier)) {
        content()
    }
}

@Composable
fun HomeScreen(
    onNavigateToSearch: () -> Unit,
    onNavigateToSettings: () -> Unit = {},
    onOpenListenTogether: () -> Unit = {},
    onNavigateToDownloads: () -> Unit = {},
    onNavigateToLocalMusic: () -> Unit = {},
    personalizationUpdate: Pair<Int, Pair<List<com.lofiq.feature.home.discovery.MusicLanguage>, List<String>>>? = null,
    dismissedFestiveEventId: String? = null,
    onDismissFestiveBanner: (String) -> Unit = {},
    viewModel: HomeViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    LaunchedEffect(personalizationUpdate?.first) {
        val update = personalizationUpdate ?: return@LaunchedEffect
        if (update.first > 0) {
            viewModel.applyExplicitPreferencesAndCreateFeed(
                languages = update.second.first,
                artists = update.second.second
            )
        }
    }
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val currentSong by viewModel.playbackEngine.currentSongFlow.collectAsStateWithLifecycle()
    val isPlaying by viewModel.playbackEngine.isPlayingFlow.collectAsStateWithLifecycle()
    val userAccount by viewModel.userAccount.collectAsStateWithLifecycle()
    val spotifyAccount by viewModel.spotifyAccount.collectAsStateWithLifecycle()
    val isAuthenticating by viewModel.isAuthenticating.collectAsStateWithLifecycle()
    val isYouTubePermanentlyDismissed by viewModel.isYouTubeBannerPermanentlyDismissed.collectAsStateWithLifecycle()
    val isYouTubeSessionDismissed by viewModel.isSessionBannerDismissed.collectAsStateWithLifecycle()
    val artistDetailTracks by viewModel.artistDetailTracks.collectAsStateWithLifecycle()
    val artistDetailArtworkUrl by viewModel.artistDetailArtworkUrl.collectAsStateWithLifecycle()
    val isArtistDetailLoading by viewModel.isArtistDetailLoading.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    var showAccountDialog by remember { mutableStateOf(false) }
    var showProfileMenu by remember { mutableStateOf(false) }
    var showDisconnectConfirmDialog by remember { mutableStateOf(false) }
    var showSpotifyDisconnectConfirmDialog by remember { mutableStateOf(false) }
    var showLoginDialog by remember { mutableStateOf(false) }
    var showSpotifyLoginDialog by remember { mutableStateOf(false) }
    var showDismissDialog by remember { mutableStateOf(false) }
    val anchorTracker = remember { ProfileMenuAnchorTracker() }
    var menuAnchorBottomPx by remember { mutableStateOf<Float?>(null) }
    var menuAnchorEndPaddingPx by remember { mutableStateOf<Float?>(null) }

    var selectedArtistForDetail by remember { mutableStateOf<ArtistCardData?>(null) }
    var selectedShelfForDetail by remember { mutableStateOf<HomeShelf?>(null) }

    val adaptiveNav = LocalAdaptiveNavController.current
    val hasDetailOverlay = selectedArtistForDetail != null || selectedShelfForDetail != null
    LockCompactNavigationWhileActive(key = "home_detail", active = hasDetailOverlay)

    var lastReturnSignal by remember { mutableIntStateOf(adaptiveNav?.homeReturnSignal ?: 0) }
    val currentReturnSignal = adaptiveNav?.homeReturnSignal ?: 0
    LaunchedEffect(currentReturnSignal) {
        if (currentReturnSignal > lastReturnSignal) {
            lastReturnSignal = currentReturnSignal
            if (selectedArtistForDetail != null || selectedShelfForDetail != null) {
                selectedArtistForDetail = null
                selectedShelfForDetail = null
                viewModel.clearArtistCatalog()
            }
        }
    }

    var lastDoubleTapSignal by remember { mutableIntStateOf(adaptiveNav?.homeDoubleTapRefreshSignal ?: 0) }
    val currentDoubleTapSignal = adaptiveNav?.homeDoubleTapRefreshSignal ?: 0
    LaunchedEffect(currentDoubleTapSignal) {
        if (currentDoubleTapSignal > lastDoubleTapSignal) {
            lastDoubleTapSignal = currentDoubleTapSignal
            if (selectedArtistForDetail != null || selectedShelfForDetail != null) {
                selectedArtistForDetail = null
                selectedShelfForDetail = null
                viewModel.clearArtistCatalog()
            }
            adaptiveNav?.expandFromUserAction()
            // Cancel deep scroll momentum safely before smooth scrolling to top
            if (listState.firstVisibleItemIndex > 5) {
                listState.scrollToItem(4)
            }
            listState.animateScrollToItem(0)
            viewModel.refreshFromHomeDoubleTap()
        }
    }

    LaunchedEffect(listState, adaptiveNav, hasDetailOverlay) {
        snapshotFlow {
            listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= 12
        }
            .distinctUntilChanged()
            .collect { atTop ->
                if (atTop && !hasDetailOverlay) {
                    adaptiveNav?.onReachedPrimaryTop()
                }
            }
    }

    LaunchedEffect(
        listState,
        uiState.shelves.size,
        uiState.isInitialLoading,
        uiState.isLoadingMore,
        uiState.hasReachedEndOfFeed,
        hasDetailOverlay
    ) {
        snapshotFlow {
            val info = listState.layoutInfo
            val firstIdx = (info.visibleItemsInfo.firstOrNull()?.index ?: 0).coerceAtLeast(0)
            val lastIdx = (info.visibleItemsInfo.lastOrNull()?.index ?: 0).coerceAtLeast(firstIdx)
            val total = info.totalItemsCount
            val nearEnd = total >= 3 && lastIdx >= (total - 4)
            Triple(nearEnd, (firstIdx - 2).coerceAtLeast(0), (lastIdx - 2).coerceAtLeast(0))
        }
            .distinctUntilChanged()
            .collect { (nearEnd, firstShelfIdx, lastShelfIdx) ->
                if (!hasDetailOverlay && uiState.shelves.isNotEmpty()) {
                    viewModel.onVisibleShelfWindow(firstShelfIdx, lastShelfIdx)
                }
                if (nearEnd && !hasDetailOverlay && !uiState.isInitialLoading && !uiState.isLoadingMore && !uiState.hasReachedEndOfFeed) {
                    viewModel.loadMoreShelves()
                }
            }
    }

    androidx.activity.compose.BackHandler(enabled = hasDetailOverlay) {
        selectedArtistForDetail = null
        selectedShelfForDetail = null
        viewModel.clearArtistCatalog()
    }

    if (selectedArtistForDetail != null) {
        val artist = selectedArtistForDetail!!
        val tracksToDisplay = if (artistDetailTracks.isNotEmpty()) artistDetailTracks else artist.songs
        CollectionDetailScreen(
            title = artist.name,
            subtitle = if (isArtistDetailLoading && tracksToDisplay.size <= artist.songs.size) "Artist • Loading complete catalog..." else "Artist • ${tracksToDisplay.size} Tracks",
            typeLabel = "ARTIST",
            artworkUrl = artistDetailArtworkUrl.ifBlank { artist.artworkUrl },
            tracks = tracksToDisplay,
            isPlaying = isPlaying,
            currentSongId = currentSong?.id,
            onBack = {
                selectedArtistForDetail = null
                viewModel.clearArtistCatalog()
            },
            onPlaySong = { song, queue ->
                haptics.play(Haptic.Tap)
                viewModel.playSong(song, queue)
            },
            onPlayAll = {
                if (tracksToDisplay.isNotEmpty()) {
                    haptics.play(Haptic.Tap)
                    viewModel.playSong(tracksToDisplay.first(), tracksToDisplay)
                }
            },
            onShuffle = {
                if (tracksToDisplay.isNotEmpty()) {
                    haptics.play(Haptic.Tap)
                    val shuffled = tracksToDisplay.shuffled()
                    viewModel.playSong(shuffled.first(), shuffled)
                }
            },
            modifier = modifier
        )
        return
    }

    if (selectedShelfForDetail != null) {
        val initialShelf = selectedShelfForDetail!!
        val shelf = uiState.shelves.firstOrNull { it.id == initialShelf.id } ?: initialShelf
        val detailTracks = if (shelf.id == "shelf_recently_played") {
            viewModel.getFullRecentlyPlayedSongs().ifEmpty { shelf.songs }
        } else {
            shelf.songs
        }
        CollectionDetailScreen(
            title = shelf.title,
            subtitle = shelf.subtitle ?: "Curated Mix",
            typeLabel = if (shelf.id == "shelf_recently_played") "HISTORY" else "COLLECTION",
            artworkUrl = detailTracks.firstOrNull()?.highResArtworkUrl?.ifEmpty { detailTracks.firstOrNull()?.artworkUrl } ?: "",
            tracks = detailTracks,
            isPlaying = isPlaying,
            currentSongId = currentSong?.id,
            onBack = { selectedShelfForDetail = null },
            isLoadingMoreTracks = shelf.isLoadingMore,
            hasMoreTracks = shelf.hasMoreSongs,
            loadMoreTracksError = shelf.paginationError,
            onLoadMoreTracks = if (shelf.hasMoreSongs || shelf.isLoadingMore || shelf.paginationError != null) {
                { viewModel.loadMoreSongsForShelf(shelf.id) }
            } else null,
            onPlaySong = { song, queue ->
                haptics.play(Haptic.Tap)
                val source = if (shelf.id == "shelf_recently_played") {
                    com.lofiq.core.model.QueueSourceType.RECENTLY_PLAYED
                } else {
                    com.lofiq.core.model.QueueSourceType.HOME_SHELF
                }
                viewModel.playSong(song, queue, sourceType = source)
            },
            onPlayAll = {
                if (detailTracks.isNotEmpty()) {
                    haptics.play(Haptic.Tap)
                    val source = if (shelf.id == "shelf_recently_played") {
                        com.lofiq.core.model.QueueSourceType.RECENTLY_PLAYED
                    } else {
                        com.lofiq.core.model.QueueSourceType.HOME_SHELF
                    }
                    viewModel.playSong(detailTracks.first(), detailTracks, sourceType = source)
                }
            },
            onShuffle = {
                if (detailTracks.isNotEmpty()) {
                    haptics.play(Haptic.Tap)
                    val source = if (shelf.id == "shelf_recently_played") {
                        com.lofiq.core.model.QueueSourceType.RECENTLY_PLAYED
                    } else {
                        com.lofiq.core.model.QueueSourceType.HOME_SHELF
                    }
                    val shuffled = detailTracks.shuffled()
                    viewModel.playSong(shuffled.first(), shuffled, sourceType = source)
                }
            },
            modifier = modifier
        )
        return
    }

    val pullToRefreshState = rememberPullToRefreshState()
    val profileMenuTransition = updateTransition(
        targetState = showProfileMenu,
        label = "profileMenuTransition"
    )
    val isHomeGlass = isLiquidGlassActive()
    val homeMenuBackdropDraw: androidx.compose.ui.graphics.drawscope.ContentDrawScope.() -> Unit = remember {
        {
            drawRect(BackgroundBlack)
            drawContent()
        }
    }
    val homeMenuBackdrop = rememberLayerBackdrop(onDraw = homeMenuBackdropDraw)
    val captureHomeBackdrop = isHomeGlass &&
        isGlassRenderEffectSupported() &&
        (profileMenuTransition.currentState || profileMenuTransition.targetState)

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { anchorTracker.rootBounds = it.boundsInRoot() }
    ) {
    HomeMenuBlurContainer(
        showProfileMenu = showProfileMenu,
        profileMenuTransition = profileMenuTransition,
        modifier = Modifier
            .fillMaxSize()
            .then(if (captureHomeBackdrop) Modifier.layerBackdrop(homeMenuBackdrop) else Modifier)
    ) {
    PullToRefreshBox(
        isRefreshing = uiState.isRefreshing,
        onRefresh = {
            haptics.play(Haptic.Select)
            viewModel.refreshFeed()
        },
        state = pullToRefreshState,
        modifier = Modifier.fillMaxSize(),
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullToRefreshState,
                isRefreshing = uiState.isRefreshing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 10.dp),
                containerColor = SurfaceElevated,
                color = Color(0xFFA855F7)
            )
        }
    ) {
        val isTvDevice = LocalIsTvDevice.current
        val bottomScrollPadding = if (isTvDevice) 28.dp else if (currentSong != null) 220.dp else 155.dp
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 0.dp, bottom = bottomScrollPadding)
        ) {
            // Header: Logo + "Listen Now" on Left; Profile Avatar on Right
            item {
                val festiveTheme = com.lofiq.core.theme.LocalFestiveTheme.current
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            FestiveBrandLogo(
                                size = 34.dp,
                                festiveTheme = festiveTheme
                            )
                            FestiveHeaderPill(festiveTheme = festiveTheme)
                        }
                        Text(
                            text = "Listen Now",
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontSize = 28.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = AccentWhite,
                                letterSpacing = (-0.6).sp
                            )
                        )
                    }

                    val isLiquidGlass = isLiquidGlassActive()
                    // Profile / Account Menu Button
                    Surface(
                        onClick = {
                            haptics.play(Haptic.Tap)
                            if (!showProfileMenu) {
                                menuAnchorBottomPx = anchorTracker.resolveBottomPx()
                                menuAnchorEndPaddingPx = anchorTracker.resolveEndPaddingPx()
                            }
                            showProfileMenu = !showProfileMenu
                        },
                        shape = CircleShape,
                        color = if (isLiquidGlass) LiquidGlassTokens.PillGlassFill else Color.White.copy(alpha = 0.08f),
                        border = if (isLiquidGlass) LiquidGlassTokens.specularBorderStroke() else androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.16f)),
                        modifier = Modifier
                            .size(36.dp)
                            .onGloballyPositioned { anchorTracker.iconBounds = it.boundsInRoot() }
                    ) {
                        if (!userAccount?.avatarUrl.isNullOrEmpty()) {
                            AsyncImage(
                                model = userAccount?.avatarUrl,
                                contentDescription = "Profile",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize().clip(CircleShape)
                            )
                        } else {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Person,
                                    contentDescription = "Profile",
                                    tint = AccentWhite,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }


            // Dismissible Festive Greeting Banner (active only during holidays / Remote Config events)
            item {
                val festiveTheme = com.lofiq.core.theme.LocalFestiveTheme.current
                if (festiveTheme.isActive &&
                    festiveTheme.showGreetingBanner &&
                    festiveTheme.eventId != dismissedFestiveEventId
                ) {
                    FestiveGreetingBanner(
                        festiveTheme = festiveTheme,
                        onDismiss = { onDismissFestiveBanner(festiveTheme.eventId) },
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                    )
                }
            }

            // Connect YouTube Music Card (Sleek horizontal card with top-right dismiss affordance)
            if (!userAccount.isLoggedIn && !isYouTubePermanentlyDismissed && !isYouTubeSessionDismissed) {
                item {
                    val isLiquidGlass = isLiquidGlassActive()
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 6.dp),
                        color = if (isLiquidGlass) LiquidGlassTokens.CardGlassFill else Color(0xFF16161A),
                        shape = RoundedCornerShape(20.dp),
                        border = if (isLiquidGlass) LiquidGlassTokens.specularBorderStroke() else androidx.compose.foundation.BorderStroke(
                            width = 1.dp,
                            color = Color.White.copy(alpha = 0.08f)
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 14.dp, top = 14.dp, bottom = 16.dp)
                        ) {
                            // Top Row: Title + Close Button
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Sign in to YouTube Music",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = AccentWhite,
                                        fontSize = 17.sp,
                                        letterSpacing = (-0.3).sp
                                    )
                                )

                                var closeFocused by remember { mutableStateOf(false) }
                                IconButton(
                                    onClick = {
                                        haptics.play(Haptic.Tap)
                                        showDismissDialog = true
                                    },
                                    modifier = Modifier
                                        .size(28.dp)
                                        .onFocusChanged { closeFocused = it.isFocused }
                                        .then(
                                            if (closeFocused) {
                                                Modifier.border(2.dp, AccentWhite, CircleShape)
                                            } else {
                                                Modifier
                                            }
                                        )
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Hide Card",
                                        tint = if (closeFocused) AccentWhite else Color.White.copy(alpha = 0.45f),
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(4.dp))

                            // Bottom Row: Description + Sign In Button
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Sign in to sync personal playlists & liked songs. You can also connect anytime in Settings.",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = TextSecondary,
                                        fontSize = 12.sp,
                                        lineHeight = 16.sp
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 16.dp)
                                )

                                var signInFocused by remember { mutableStateOf(false) }
                                Surface(
                                    onClick = {
                                        haptics.play(Haptic.Select)
                                        if (!viewModel.playbackEngine.isOnlineNow()) {
                                            viewModel.playbackEngine.showOfflineFeaturePrompt(
                                                title = "You're offline",
                                                message = "Connect to Wi-Fi or mobile data to sign in to YouTube Music and sync your library."
                                            ) {
                                                showLoginDialog = true
                                            }
                                        } else {
                                            showLoginDialog = true
                                        }
                                    },
                                    shape = RoundedCornerShape(24.dp),
                                    color = if (signInFocused) Color(0xFFE6DDFF) else Color.White,
                                    border = if (signInFocused) BorderStroke(3.dp, Color(0xFF7C4DFF)) else null,
                                    modifier = Modifier
                                        .height(38.dp)
                                        .onFocusChanged { signInFocused = it.isFocused }
                                        .graphicsLayer {
                                            val s = if (signInFocused) 1.07f else 1f
                                            scaleX = s
                                            scaleY = s
                                        }
                                ) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.padding(horizontal = 20.dp)
                                    ) {
                                        Text(
                                            text = "Sign in",
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontWeight = FontWeight.Bold,
                                                color = Color.Black,
                                                fontSize = 13.sp
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Initial Loading Skeletons (or personalized creation message right after onboarding)
            if ((uiState.isInitialLoading || uiState.isCreatingPersonalizedFeed) && uiState.shelves.isEmpty()) {
                if (uiState.isCreatingPersonalizedFeed) {
                    item(key = "creating_personalized_feed_banner") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = AccentWhite.copy(alpha = 0.85f),
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = "Creating your music experience…",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    color = AccentWhite.copy(alpha = 0.9f),
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 15.sp
                                )
                            )
                        }
                    }
                }
                items(4) { index ->
                    HomeShelfSkeleton(
                        title = when (index) {
                            0 -> "Quick Picks"
                            1 -> "Your Personal Mix"
                            2 -> "New Releases For You"
                            else -> "Favourite Artists"
                        },
                        isArtist = index == 3
                    )
                }
            }

            // Offline / Error Empty State (never loops shimmer indefinitely when offline with empty cache)
            if ((uiState.errorMessage != null || (uiState.isOfflineMode && !uiState.isInitialLoading)) && uiState.shelves.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 28.dp)
                    ) {
                        com.lofiq.ui.components.OfflineEmptyStateCard(
                            title = if (uiState.isOfflineMode) "You're offline" else "Couldn't load Home feed",
                            subtitle = uiState.errorMessage ?: "Connect to Wi-Fi or mobile data to stream music, or enjoy your Downloads and Local Music offline.",
                            onRetry = {
                                haptics.play(Haptic.Tap)
                                viewModel.playbackEngine.refreshConnectivityState()
                                viewModel.loadInitialFeed()
                            },
                            onOpenDownloads = {
                                haptics.play(Haptic.Tap)
                                onNavigateToDownloads()
                            },
                            onOpenLocalMusic = {
                                haptics.play(Haptic.Tap)
                                onNavigateToLocalMusic()
                            },
                            onOpenInternetSettings = {
                                haptics.play(Haptic.Tap)
                                com.lofiq.core.common.NetworkConnectivityUiHelper.openInternetSettings(context)
                            }
                        )
                    }
                }
            }

            // Endless Rich Shelves
            val currentSongId = currentSong?.id
            itemsIndexed(
                items = uiState.shelves,
                key = { _, shelf -> shelf.id },
                contentType = { _, shelf ->
                    if (shelf.id == "shelf_recently_played") "RECENTLY_PLAYED_CAROUSEL" else shelf.layout
                }
            ) { _, shelf ->
                val latestShelf by rememberUpdatedState(shelf)
                val onShelfSongClick = remember(shelf.id) {
                    { song: Song ->
                        haptics.play(Haptic.Tap)
                        val source = if (shelf.id == "shelf_recently_played") {
                            com.lofiq.core.model.QueueSourceType.RECENTLY_PLAYED
                        } else {
                            com.lofiq.core.model.QueueSourceType.HOME_SHELF
                        }
                        viewModel.playSong(song, latestShelf.songs, sourceType = source)
                    }
                }
                val onShelfSelect = remember(shelf.id) {
                    {
                        haptics.play(Haptic.Tap)
                        selectedShelfForDetail = latestShelf
                    }
                }
                val onShelfLoadMore = remember(shelf.id) {
                    { viewModel.loadMoreSongsForShelf(shelf.id) }
                }
                if (shelf.isDehydrated && shelf.songs.isEmpty() && shelf.layout != ShelfLayout.ARTIST_CIRCLE) {
                    HomeDehydratedShelfPlaceholder(shelf = shelf)
                } else when (shelf.layout) {
                    ShelfLayout.CAROUSEL -> {
                        HomeCarouselShelf(
                            shelf = shelf,
                            currentSongId = currentSongId,
                            isPlaying = isPlaying,
                            onSongClick = onShelfSongClick,
                            onShelfClick = onShelfSelect,
                            onLoadMore = onShelfLoadMore
                        )
                    }
                    ShelfLayout.COMPACT_GRID -> {
                        if (shelf.id == "shelf_recently_played") {
                            HomeRecentlyPlayedCarouselShelf(
                                shelf = shelf,
                                currentSongId = currentSongId,
                                isPlaying = isPlaying,
                                onSongClick = onShelfSongClick,
                                onShelfClick = onShelfSelect
                            )
                        } else {
                            val onPlayAllShelf = remember(shelf.id, shelf.songs) {
                                if (shelf.songs.isNotEmpty()) {
                                    {
                                        haptics.play(Haptic.Tap)
                                        viewModel.playSong(shelf.songs.first(), shelf.songs)
                                    }
                                } else null
                            }
                            HomeCompactGridShelf(
                                shelf = shelf,
                                currentSongId = currentSongId,
                                isPlaying = isPlaying,
                                onSongClick = onShelfSongClick,
                                onShelfClick = onShelfSelect,
                                onPlayAll = onPlayAllShelf,
                                onLoadMore = onShelfLoadMore
                            )
                        }
                    }
                    ShelfLayout.FIVE_SONG_LIST -> {
                        val onPlayAllShelf = remember(shelf.id, shelf.songs) {
                            if (shelf.songs.isNotEmpty()) {
                                {
                                    haptics.play(Haptic.Tap)
                                    viewModel.playSong(shelf.songs.first(), shelf.songs)
                                }
                            } else null
                        }
                        HomeFiveSongShelf(
                            shelf = shelf,
                            currentSongId = currentSongId,
                            isPlaying = isPlaying,
                            onSongClick = onShelfSongClick,
                            onShelfClick = onShelfSelect,
                            onPlayAll = onPlayAllShelf,
                            onLoadMore = onShelfLoadMore
                        )
                    }
                    ShelfLayout.ARTIST_CIRCLE -> {
                        val onArtistCardClick = remember(shelf.id) {
                            { artist: ArtistCardData ->
                                haptics.play(Haptic.Tap)
                                selectedArtistForDetail = artist
                                viewModel.loadArtistCatalog(artist)
                            }
                        }
                        HomeArtistShelf(
                            shelf = shelf,
                            onArtistClick = onArtistCardClick
                        )
                    }
                    ShelfLayout.FEATURED_LARGE -> {
                        HomeFeaturedLargeShelf(
                            shelf = shelf,
                            currentSongId = currentSongId,
                            isPlaying = isPlaying,
                            onSongClick = onShelfSongClick,
                            onShelfClick = onShelfSelect,
                            onLoadMore = onShelfLoadMore
                        )
                    }
                    ShelfLayout.DISCOVERY_MIX -> {
                        val onPlayAllShelf = remember(shelf.id, shelf.songs) {
                            if (shelf.songs.isNotEmpty()) {
                                {
                                    haptics.play(Haptic.Tap)
                                    viewModel.playSong(shelf.songs.first(), shelf.songs)
                                }
                            } else null
                        }
                        HomeDiscoveryMixShelf(
                            shelf = shelf,
                            currentSongId = currentSongId,
                            isPlaying = isPlaying,
                            onSongClick = onShelfSongClick,
                            onShelfClick = onShelfSelect,
                            onPlayAll = onPlayAllShelf,
                            onLoadMore = onShelfLoadMore
                        )
                    }
                }
            }

            if (uiState.isLoadingMore) {
                item(key = "pagination_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            color = AccentWhite.copy(alpha = 0.6f),
                            modifier = Modifier.size(24.dp),
                            strokeWidth = 2.dp
                        )
                    }
                }
            } else if (uiState.hasReachedEndOfFeed && uiState.shelves.isNotEmpty() && !uiState.isInitialLoading) {
                item(key = "discovery_end_footer") {
                    val isGlassFooter = isLiquidGlassActive()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            onClick = {
                                haptics.play(Haptic.Select)
                                viewModel.refreshFeed()
                            },
                            shape = RoundedCornerShape(22.dp),
                            color = if (isGlassFooter) LiquidGlassTokens.PillGlassFill else Color.White.copy(alpha = 0.07f),
                            border = if (isGlassFooter) LiquidGlassTokens.specularBorderStroke() else BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Refresh discovery mix",
                                    tint = AccentWhite.copy(alpha = 0.9f),
                                    modifier = Modifier.size(16.dp)
                                )
                                val hasSongShelves = uiState.shelves.any { it.songs.isNotEmpty() }
                                Text(
                                    text = if (hasSongShelves) {
                                        "You're caught up • Tap for fresh mixes"
                                    } else {
                                        "Couldn't load recommendations • Tap to retry"
                                    },
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = AccentWhite.copy(alpha = 0.88f),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 12.5.sp
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Account Profile Dialog
        if (showAccountDialog) {
            AccountDialog(
                userAccount = userAccount,
                isAuthenticating = isAuthenticating,
                onDismiss = { showAccountDialog = false },
                onStartLogin = {
                    showAccountDialog = false
                    showLoginDialog = true
                },
                onRefreshProfile = { viewModel.refreshAuthProfile() },
                onSignOut = { viewModel.signOutAuth() },
                onOpenSettings = onNavigateToSettings
            )
        }

        // Secure In-App YouTube Music Login Dialog
        if (showLoginDialog) {
            LoginDialog(
                onDismiss = { showLoginDialog = false },
                onAuthSuccess = { cookies ->
                    viewModel.onAuthCookiesCaptured(cookies)
                    showLoginDialog = false
                }
            )
        }

        // Secure In-App Spotify Login Dialog
        if (showSpotifyLoginDialog) {
            com.lofiq.feature.spotify.SpotifyLoginDialog(
                onDismiss = { showSpotifyLoginDialog = false },
                onAuthSuccess = { cookies ->
                    viewModel.onSpotifyCookiesCaptured(cookies)
                    showSpotifyLoginDialog = false
                }
            )
        }

        // YouTube Music Card Dismiss Confirmation Dialog
        if (showDismissDialog) {
            var dontShowAgain by remember { mutableStateOf(false) }

            AlertDialog(
                onDismissRequest = { showDismissDialog = false },
                containerColor = Color(0xFF1E1E24),
                shape = RoundedCornerShape(24.dp),
                title = {
                    ApplyDialogWindowBackdropBlur()
                    Text(
                        text = "Hide YouTube Music Card?",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            color = AccentWhite,
                            fontSize = 19.sp
                        )
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            text = "You can always connect or link your YouTube Music account anytime from Settings to automatically sync your playlists and liked songs.",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = TextSecondary,
                                fontSize = 14.sp,
                                lineHeight = 20.sp
                            )
                        )

                        // Interactive "Don't show again" Checkbox Row
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { dontShowAgain = !dontShowAgain }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Checkbox(
                                checked = dontShowAgain,
                                onCheckedChange = { dontShowAgain = it },
                                colors = CheckboxDefaults.colors(
                                    checkedColor = AccentWhite,
                                    uncheckedColor = Color.White.copy(alpha = 0.5f),
                                    checkmarkColor = BackgroundBlack
                                )
                            )
                            Column {
                                Text(
                                    text = "Don't show again",
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = AccentWhite,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                )
                                Text(
                                    text = if (dontShowAgain) "Permanently hide this banner" else "Hide for this session only",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = TextSecondary,
                                        fontSize = 11.sp
                                    )
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            haptics.play(Haptic.Select)
                            showDismissDialog = false
                            viewModel.dismissYouTubeBanner(permanently = dontShowAgain)
                            val msg = if (dontShowAgain) {
                                "Card permanently hidden. Connect anytime in Settings."
                            } else {
                                "Card hidden for now. Connect anytime in Settings."
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Text(
                            text = "Hide",
                            color = AccentWhite,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            haptics.play(Haptic.Tap)
                            showDismissDialog = false
                        }
                    ) {
                        Text(
                            text = "Cancel",
                            color = TextSecondary,
                            fontWeight = FontWeight.Medium,
                            fontSize = 15.sp
                        )
                    }
                }
            )
        }
    }
    }

    if (profileMenuTransition.currentState || profileMenuTransition.targetState) {
        ProfileAccountMenuOverlay(
            transition = profileMenuTransition,
            userAccount = userAccount,
            spotifyAccount = spotifyAccount,
            backdrop = homeMenuBackdrop,
            anchorBottomPx = menuAnchorBottomPx,
            anchorEndPaddingPx = menuAnchorEndPaddingPx,
            onDismiss = { showProfileMenu = false },
            onConnectYouTube = {
                showProfileMenu = false
                if (!viewModel.playbackEngine.isOnlineNow()) {
                    viewModel.playbackEngine.showOfflineFeaturePrompt(
                        title = "You're offline",
                        message = "Connect to Wi-Fi or mobile data to connect your YouTube Music account."
                    ) {
                        showLoginDialog = true
                    }
                } else {
                    showLoginDialog = true
                }
            },
            onRequestDisconnectYouTube = {
                showDisconnectConfirmDialog = true
            },
            onConnectSpotify = {
                showProfileMenu = false
                if (!viewModel.playbackEngine.isOnlineNow()) {
                    viewModel.playbackEngine.showOfflineFeaturePrompt(
                        title = "You're offline",
                        message = "Connect to Wi-Fi or mobile data to connect your Spotify account."
                    ) {
                        showSpotifyLoginDialog = true
                    }
                } else {
                    showSpotifyLoginDialog = true
                }
            },
            onRequestDisconnectSpotify = {
                showSpotifyDisconnectConfirmDialog = true
            },
            onOpenLiveRoom = {
                showProfileMenu = false
                if (!viewModel.playbackEngine.isOnlineNow()) {
                    viewModel.playbackEngine.showOfflineFeaturePrompt(
                        title = "Live Room Unavailable Offline",
                        message = "Live Room requires an active Wi-Fi or mobile data connection."
                    ) {
                        onOpenListenTogether()
                    }
                } else {
                    onOpenListenTogether()
                }
            },
            onOpenSettings = {
                showProfileMenu = false
                onNavigateToSettings()
            }
        )
    }

    if (showDisconnectConfirmDialog) {
        DisconnectYouTubeConfirmationDialog(
            accountName = userAccount.name,
            onDismiss = { showDisconnectConfirmDialog = false },
            onConfirmDisconnect = {
                showDisconnectConfirmDialog = false
                showProfileMenu = false
                viewModel.signOutAuth()
            }
        )
    }

    if (showSpotifyDisconnectConfirmDialog) {
        DisconnectSpotifyConfirmationDialog(
            accountName = spotifyAccount.name,
            onDismiss = { showSpotifyDisconnectConfirmDialog = false },
            onConfirmDisconnect = {
                showSpotifyDisconnectConfirmDialog = false
                showProfileMenu = false
                viewModel.signOutSpotify()
            }
        )
    }
    }
}

@Composable
private fun ShelfHeader(
    title: String,
    subtitle: String?,
    onClick: (() -> Unit)? = null,
    onPlayAll: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null && onPlayAll == null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 20.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = AccentWhite,
                    letterSpacing = (-0.3).sp
                )
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Normal
                    )
                )
            }
        }
        if (onPlayAll != null) {
            val isLiquidGlass = isLiquidGlassActive()
            Surface(
                onClick = onPlayAll,
                shape = RoundedCornerShape(16.dp),
                color = if (isLiquidGlass) LiquidGlassTokens.PillGlassFill else Color.White.copy(alpha = 0.08f),
                border = if (isLiquidGlass) LiquidGlassTokens.specularBorderStroke() else androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Play All",
                        tint = AccentWhite,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Play all",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            color = AccentWhite,
                            fontSize = 12.sp
                        )
                    )
                }
            }
        } else if (onClick != null) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = "See All",
                tint = TextTertiary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun HorizontalShelfPaginationEffect(
    rowListState: LazyListState,
    shelf: HomeShelf,
    itemCount: Int,
    onLoadMore: (() -> Unit)?
) {
    LaunchedEffect(
        rowListState,
        shelf.id,
        itemCount,
        shelf.hasMoreSongs,
        shelf.isLoadingMore,
        shelf.paginationError,
        onLoadMore
    ) {
        if (onLoadMore == null || !shelf.hasMoreSongs || itemCount <= 0) return@LaunchedEffect
        snapshotFlow {
            val info = rowListState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = info.totalItemsCount
            total > 0 && lastVisible >= (total - 3)
        }
            .distinctUntilChanged()
            .collect { nearEnd ->
                if (nearEnd && shelf.hasMoreSongs && !shelf.isLoadingMore && shelf.paginationError == null) {
                    onLoadMore()
                }
            }
    }
}

private fun LazyListScope.shelfTrailingPaginationFooter(
    shelf: HomeShelf,
    onLoadMore: (() -> Unit)?,
    heightDp: Int = 148
) {
    if (!shelf.isLoadingMore && shelf.paginationError == null) return
    item(key = "${shelf.id}_pagination_footer") {
        Box(
            modifier = Modifier
                .width(64.dp)
                .height(heightDp.dp),
            contentAlignment = Alignment.Center
        ) {
            if (shelf.isLoadingMore) {
                CircularProgressIndicator(
                    color = AccentWhite.copy(alpha = 0.72f),
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.dp
                )
            } else if (shelf.paginationError != null && onLoadMore != null) {
                IconButton(
                    onClick = onLoadMore,
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.10f))
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Retry loading more",
                        tint = AccentWhite.copy(alpha = 0.85f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeCarouselShelf(
    shelf: HomeShelf,
    currentSongId: String?,
    isPlaying: Boolean,
    onSongClick: (Song) -> Unit,
    onShelfClick: (() -> Unit)? = null,
    onLoadMore: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (shelf.songs.isEmpty()) return
    val contextMenuTrigger = LocalSongContextMenu.current
    val haptics = rememberHaptics()
    val rowListState = rememberLazyListState()
    HorizontalShelfPaginationEffect(
        rowListState = rowListState,
        shelf = shelf,
        itemCount = shelf.songs.size,
        onLoadMore = onLoadMore
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        ShelfHeader(title = shelf.title, subtitle = shelf.subtitle, onClick = onShelfClick)

        Spacer(modifier = Modifier.height(10.dp))

        LazyRow(
            state = rowListState,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(
                items = shelf.songs,
                key = { index, song -> "${shelf.id}_${index}_${song.id}" }
            ) { _, song ->
                val isCurrent = currentSongId == song.id
                val onCardClick = remember(song.id, onSongClick) { { onSongClick(song) } }
                val onCardLongClick = remember(song.id, contextMenuTrigger) {
                    {
                        haptics.play(Haptic.Select)
                        contextMenuTrigger(song)
                    }
                }
                AlbumCard(
                    title = song.title,
                    subtitle = song.artist,
                    artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                    isPlaying = isPlaying && isCurrent,
                    isCurrent = isCurrent,
                    onClick = onCardClick,
                    onLongClick = onCardLongClick
                )
            }
            shelfTrailingPaginationFooter(shelf = shelf, onLoadMore = onLoadMore, heightDp = 148)
        }
    }
}

internal data class RecentlyPlayedCarouselSpec(
    val preferredItemWidthDp: Float,
    val itemHeightDp: Float,
    val minSmallItemWidthDp: Float,
    val maxSmallItemWidthDp: Float,
    val itemSpacingDp: Float
)

/**
 * Pure JVM-testable responsive sizing helper for the HomeScreen Material 3 Multi-Browse
 * Recently Played carousel (fixed height across all items; keylines yield Large, Medium & Narrow widths).
 */
internal fun computeRecentlyPlayedCarouselSpec(viewportWidthDp: Float): RecentlyPlayedCarouselSpec {
    val safeWidth = viewportWidthDp.coerceAtLeast(300f)
    return when {
        safeWidth >= 600f -> RecentlyPlayedCarouselSpec(
            preferredItemWidthDp = 224f,
            itemHeightDp = 216f,
            minSmallItemWidthDp = 52f,
            maxSmallItemWidthDp = 64f,
            itemSpacingDp = 10f
        )
        safeWidth < 360f -> RecentlyPlayedCarouselSpec(
            preferredItemWidthDp = 166f,
            itemHeightDp = 182f,
            minSmallItemWidthDp = 40f,
            maxSmallItemWidthDp = 52f,
            itemSpacingDp = 8f
        )
        else -> RecentlyPlayedCarouselSpec(
            preferredItemWidthDp = 188f,
            itemHeightDp = 198f,
            minSmallItemWidthDp = 44f,
            maxSmallItemWidthDp = 56f,
            itemSpacingDp = 8f
        )
    }
}

/**
 * Computes smooth draw-phase overlay text alpha as a multi-browse card narrows toward sliver width.
 */
internal fun computeCarouselOverlayTextAlpha(
    visibleWidthPx: Float,
    hideThresholdPx: Float,
    fullThresholdPx: Float
): Float {
    if (fullThresholdPx <= hideThresholdPx) {
        return if (visibleWidthPx >= fullThresholdPx) 1f else 0f
    }
    return ((visibleWidthPx - hideThresholdPx) / (fullThresholdPx - hideThresholdPx)).coerceIn(0f, 1f)
}

/**
 * Official Material 3 Multi-Browse Carousel exclusively for HomeScreen's Recently Played shelf:
 * - Fixed card height & aligned vertical baseline with continuously interpolated visible widths
 * - Keyline-based Large, Medium, and Narrow artwork cards scrolling smoothly with natural edge resting
 * - Aspect-preserving cropping + `maskClip` rounded corners + width-adaptive bottom gradient & text ellipsis
 * - Integrated with `LocalBufferingInteractionReporter` so horizontal scrolling temporarily clears buffering overlays
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    androidx.compose.foundation.ExperimentalFoundationApi::class
)
@Composable
private fun HomeRecentlyPlayedCarouselShelf(
    shelf: HomeShelf,
    currentSongId: String?,
    isPlaying: Boolean,
    onSongClick: (Song) -> Unit,
    onShelfClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val carouselSongs = remember(shelf.songs) { shelf.songs }
    if (carouselSongs.isEmpty()) return

    if (LocalIsTvDevice.current) {
        HomeCarouselShelf(
            shelf = shelf,
            currentSongId = currentSongId,
            isPlaying = isPlaying,
            onSongClick = onSongClick,
            onShelfClick = onShelfClick,
            modifier = modifier
        )
        return
    }

    val context = LocalContext.current
    val contextMenuTrigger = LocalSongContextMenu.current
    val haptics = rememberHaptics()
    val bufferingInteractionReporter = LocalBufferingInteractionReporter.current
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.toFloat()
    val spec = remember(screenWidthDp) { computeRecentlyPlayedCarouselSpec(screenWidthDp) }
    val carouselContentKey = remember(carouselSongs) {
        buildString {
            append(carouselSongs.size)
            carouselSongs.forEach { append('|').append(it.id) }
        }
    }

    val cardShape = remember { RoundedCornerShape(24.dp) }
    val carouselHeight = spec.itemHeightDp.dp
    val density = androidx.compose.ui.platform.LocalDensity.current
    val carouselTargetPx = remember(spec.preferredItemWidthDp, density) {
        with(density) { spec.preferredItemWidthDp.dp.roundToPx() }.coerceIn(320, 440)
    }
    val carouselBottomGradient = remember {
        Brush.verticalGradient(
            0.0f to Color.Transparent,
            0.42f to Color.Black.copy(alpha = 0.44f),
            1.0f to Color.Black.copy(alpha = 0.86f)
        )
    }
    val defaultCardBorder = remember { BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)) }
    val activeCardBorder = remember { BorderStroke(1.5.dp, AccentWhite.copy(alpha = 0.52f)) }
    val minVisibleTextWidthPx = remember(density) { with(density) { 64.dp.roundToPx() } }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
    ) {
        ShelfHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onClick = onShelfClick
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Re-key CarouselState when items are added/reordered so Material 3 recalculates keylines & resets to index 0 cleanly.
        androidx.compose.runtime.key(carouselContentKey) {
            val carouselState = rememberCarouselState { carouselSongs.size }

            LaunchedEffect(carouselState) {
                var hasScrolledAtLeastOnce = false
                snapshotFlow { carouselState.isScrollInProgress }
                    .distinctUntilChanged()
                    .collect { scrolling ->
                        if (scrolling) {
                            hasScrolledAtLeastOnce = true
                            bufferingInteractionReporter("recently_played_carousel_scroll")
                        } else if (hasScrolledAtLeastOnce) {
                            bufferingInteractionReporter("recently_played_carousel_idle")
                        }
                    }
            }

            HorizontalMultiBrowseCarousel(
                state = carouselState,
                preferredItemWidth = spec.preferredItemWidthDp.dp,
                itemSpacing = spec.itemSpacingDp.dp,
                flingBehavior = CarouselDefaults.multiBrowseFlingBehavior(state = carouselState),
                minSmallItemWidth = spec.minSmallItemWidthDp.dp,
                maxSmallItemWidth = spec.maxSmallItemWidthDp.dp,
                contentPadding = PaddingValues(horizontal = 20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(carouselHeight)
            ) { index ->
            val song = carouselSongs.getOrNull(index) ?: return@HorizontalMultiBrowseCarousel
            val isCurrent = currentSongId == song.id
            val artworkUrl = remember(song.id, song.highResArtworkUrl, song.artworkUrl) {
                com.lofiq.core.common.ArtworkUtils.getHighResArtworkUrl(
                    song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                    song.id
                )
            }
            val imageRequest = remember(artworkUrl, carouselTargetPx, context) {
                coil.request.ImageRequest.Builder(context)
                    .data(artworkUrl.ifBlank { R.drawable.app_logo })
                    .size(carouselTargetPx, carouselTargetPx)
                    .precision(coil.size.Precision.INEXACT)
                    .crossfade(false)
                    .allowHardware(true)
                    .error(R.drawable.app_logo)
                    .fallback(R.drawable.app_logo)
                    .build()
            }
            val onCardClick = remember(song.id, onSongClick) { { onSongClick(song) } }
            val onCardLongClick = remember(song.id, contextMenuTrigger) {
                {
                    haptics.play(Haptic.Select)
                    contextMenuTrigger(song)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(carouselHeight)
                    .maskClip(cardShape)
                    .maskBorder(
                        if (isCurrent) activeCardBorder else defaultCardBorder,
                        shape = cardShape
                    )
                    .combinedClickable(
                        onClick = onCardClick,
                        onLongClick = onCardLongClick
                    )
            ) {
                // Full-bleed aspect-preserving artwork cropped & revealed smoothly by Material 3 maskClip
                AsyncImage(
                    model = imageRequest,
                    contentDescription = "${song.title} by ${song.artist}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                // Subtle bottom readability gradient clipped automatically by maskClip
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .fillMaxHeight(0.54f)
                        .background(carouselBottomGradient)
                )

                // Active track state badge aligned neatly within visible trailing mask edge
                if (isCurrent) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(top = 10.dp)
                            .layout { measurable, constraints ->
                                val mask = carouselItemInfo.maskRect
                                val rawMaskWidth = (mask.right - mask.left).coerceAtLeast(0f)
                                val padPx = 10.dp.roundToPx()
                                val placeable = measurable.measure(constraints.copy(minWidth = 0))
                                val totalW = constraints.maxWidth.coerceAtLeast(rawMaskWidth.toInt())
                                val x = (mask.right.toInt() - padPx - placeable.width).coerceAtLeast(mask.left.toInt() + padPx)
                                layout(totalW, placeable.height) {
                                    placeable.placeRelative(x, 0)
                                }
                            }
                            .graphicsLayer {
                                val visibleWidthPx = (carouselItemInfo.maskRect.right - carouselItemInfo.maskRect.left).coerceAtLeast(0f)
                                alpha = computeCarouselOverlayTextAlpha(
                                    visibleWidthPx = visibleWidthPx,
                                    hideThresholdPx = 58.dp.toPx(),
                                    fullThresholdPx = 92.dp.toPx()
                                )
                            }
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.56f))
                            .border(1.dp, AccentWhite.copy(alpha = 0.28f), CircleShape)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isPlaying) {
                            WaveformIndicator()
                        } else {
                            Text(
                                text = "❚❚",
                                color = AccentWhite,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Song title & artist pinned inside the current visible masked bounds with adaptive ellipsis
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(bottom = 12.dp)
                        .layout { measurable, constraints ->
                            val mask = carouselItemInfo.maskRect
                            val rawMaskWidth = (mask.right - mask.left).toInt().coerceAtLeast(0)
                            val totalW = constraints.maxWidth.coerceAtLeast(rawMaskWidth)
                            // Skip expensive Skia ParagraphLayout work on sliver cards while fully faded out (< 64dp)
                            if (rawMaskWidth < minVisibleTextWidthPx) {
                                return@layout layout(totalW, 0) {}
                            }
                            val horizontalPadPx = 12.dp.roundToPx()
                            val usableWidth = (rawMaskWidth - (horizontalPadPx * 2)).coerceAtLeast(0)
                            val placeable = measurable.measure(
                                constraints.copy(
                                    minWidth = 0,
                                    maxWidth = usableWidth
                                )
                            )
                            layout(totalW, placeable.height) {
                                placeable.placeRelative(mask.left.toInt() + horizontalPadPx, 0)
                            }
                        }
                        .graphicsLayer {
                            val visibleWidthPx = (carouselItemInfo.maskRect.right - carouselItemInfo.maskRect.left).coerceAtLeast(0f)
                            alpha = computeCarouselOverlayTextAlpha(
                                visibleWidthPx = visibleWidthPx,
                                hideThresholdPx = 68.dp.toPx(),
                                fullThresholdPx = 104.dp.toPx()
                            )
                        }
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = song.title,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                                color = AccentWhite,
                                fontSize = 13.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (song.artist.isNotBlank()) {
                            Text(
                                text = song.artist,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = AccentWhite.copy(alpha = 0.78f),
                                    fontSize = 11.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun HomeCompactGridShelf(
    shelf: HomeShelf,
    currentSongId: String?,
    isPlaying: Boolean,
    onSongClick: (Song) -> Unit,
    onShelfClick: (() -> Unit)? = null,
    onPlayAll: (() -> Unit)? = null,
    onLoadMore: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (shelf.songs.isEmpty()) return
    val contextMenuTrigger = LocalSongContextMenu.current
    val haptics = rememberHaptics()

    val isQuickOrRecent = shelf.id == "shelf_quick_picks" || shelf.id == "shelf_recently_played"
    // 4 items vertically stacked per column for compact 2-column grids cleanly
    val chunkSize = if (isQuickOrRecent || shelf.songs.size >= 8) 4 else 2

    val songChunks = remember(shelf.songs, chunkSize) {
        shelf.songs.chunked(chunkSize)
    }
    val rowListState = rememberLazyListState()
    HorizontalShelfPaginationEffect(
        rowListState = rowListState,
        shelf = shelf,
        itemCount = songChunks.size,
        onLoadMore = onLoadMore
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        ShelfHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onClick = onShelfClick,
            onPlayAll = if (isQuickOrRecent) onPlayAll else null
        )

        Spacer(modifier = Modifier.height(10.dp))

        LazyRow(
            state = rowListState,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(
                items = songChunks,
                key = { index, _ -> "${shelf.id}_col_$index" }
            ) { colIndex, chunk ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    chunk.forEachIndexed { itemIndex, song ->
                        val isCurrent = currentSongId == song.id
                        val rank = if (isQuickOrRecent) null else (colIndex * chunkSize + itemIndex + 1)
                        val onSongItemClick = remember(song.id, onSongClick) { { onSongClick(song) } }
                        val onSongItemLongClick = remember(song.id, contextMenuTrigger) {
                            {
                                haptics.play(Haptic.Select)
                                contextMenuTrigger(song)
                            }
                        }
                        CompactSongRowCard(
                            title = song.title,
                            subtitle = song.artist,
                            artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                            isPlaying = isPlaying && isCurrent,
                            isCurrent = isCurrent,
                            rank = rank,
                            onClick = onSongItemClick,
                            onLongClick = onSongItemLongClick
                        )
                    }
                }
            }
            shelfTrailingPaginationFooter(shelf = shelf, onLoadMore = onLoadMore, heightDp = 220)
        }
    }
}

@Composable
private fun HomeArtistShelf(
    shelf: HomeShelf,
    onArtistClick: (ArtistCardData) -> Unit,
    modifier: Modifier = Modifier
) {
    if (shelf.artists.isEmpty()) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        ShelfHeader(title = shelf.title, subtitle = shelf.subtitle)

        Spacer(modifier = Modifier.height(10.dp))

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(
                items = shelf.artists,
                key = { _, artist -> "${shelf.id}_${artist.id}" }
            ) { _, artist ->
                val onArtistItemClick = remember(artist.id, onArtistClick) { { onArtistClick(artist) } }
                ArtistCard(
                    name = artist.name,
                    subtitle = artist.subtitle,
                    artworkUrl = artist.artworkUrl,
                    onClick = onArtistItemClick
                )
            }
        }
    }
}

@Composable
private fun HomeFeaturedLargeShelf(
    shelf: HomeShelf,
    currentSongId: String?,
    isPlaying: Boolean,
    onSongClick: (Song) -> Unit,
    onShelfClick: (() -> Unit)? = null,
    onLoadMore: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (shelf.songs.isEmpty()) return
    val contextMenuTrigger = LocalSongContextMenu.current
    val haptics = rememberHaptics()
    val rowListState = rememberLazyListState()
    HorizontalShelfPaginationEffect(
        rowListState = rowListState,
        shelf = shelf,
        itemCount = shelf.songs.size,
        onLoadMore = onLoadMore
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 14.dp)
    ) {
        ShelfHeader(title = shelf.title, subtitle = shelf.subtitle, onClick = onShelfClick)

        Spacer(modifier = Modifier.height(12.dp))

        LazyRow(
            state = rowListState,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(
                items = shelf.songs,
                key = { index, song -> "${shelf.id}_large_${index}_${song.id}" }
            ) { _, song ->
                val isCurrent = currentSongId == song.id
                val onSongItemClick = remember(song.id, onSongClick) { { onSongClick(song) } }
                val onSongItemLongClick = remember(song.id, contextMenuTrigger) {
                    {
                        haptics.play(Haptic.Select)
                        contextMenuTrigger(song)
                    }
                }
                FeaturedLargeAlbumCard(
                    title = song.title,
                    subtitle = if (song.album.isNotBlank()) song.album else "Single • ${song.artist}",
                    artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                    isPlaying = isPlaying && isCurrent,
                    isCurrent = isCurrent,
                    onClick = onSongItemClick,
                    onLongClick = onSongItemLongClick
                )
            }
            shelfTrailingPaginationFooter(shelf = shelf, onLoadMore = onLoadMore, heightDp = 220)
        }
    }
}

/**
 * Layout B: Five-song vertical collection columns in a horizontally paged shelf,
 * ideal for ranked trending tracks, heavy rotation, and curated Top 5 clusters.
 */
@Composable
private fun HomeFiveSongShelf(
    shelf: HomeShelf,
    currentSongId: String?,
    isPlaying: Boolean,
    onSongClick: (Song) -> Unit,
    onShelfClick: (() -> Unit)? = null,
    onPlayAll: (() -> Unit)? = null,
    onLoadMore: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (shelf.songs.isEmpty()) return
    val contextMenuTrigger = LocalSongContextMenu.current
    val haptics = rememberHaptics()
    val isQuickPicks = shelf.id == "shelf_quick_picks"
    val songChunks = remember(shelf.songs) { shelf.songs.chunked(5) }
    val rowListState = rememberLazyListState()
    val snapFling = rememberSnapFlingBehavior(lazyListState = rowListState)
    HorizontalShelfPaginationEffect(
        rowListState = rowListState,
        shelf = shelf,
        itemCount = songChunks.size,
        onLoadMore = onLoadMore
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        ShelfHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onClick = onShelfClick,
            onPlayAll = onPlayAll
        )

        Spacer(modifier = Modifier.height(10.dp))

        val screenWidthDp = LocalConfiguration.current.screenWidthDp.dp
        val pageWidth = remember(isQuickPicks, screenWidthDp) {
            if (isQuickPicks) {
                (screenWidthDp - 48.dp).coerceIn(272.dp, 348.dp)
            } else {
                280.dp
            }
        }

        LazyRow(
            state = rowListState,
            flingBehavior = snapFling,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(
                items = songChunks,
                key = { colIndex, _ -> "${shelf.id}_five_col_$colIndex" }
            ) { colIndex, chunk ->
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    chunk.forEachIndexed { rowIndex, song ->
                        val isCurrent = currentSongId == song.id
                        val rank = if (isQuickPicks) null else (colIndex * 5 + rowIndex + 1)
                        val onSongItemClick = remember(song.id, onSongClick) { { onSongClick(song) } }
                        val onSongItemLongClick = remember(song.id, contextMenuTrigger) {
                            {
                                haptics.play(Haptic.Select)
                                contextMenuTrigger(song)
                            }
                        }
                        CompactSongRowCard(
                            title = song.title,
                            subtitle = song.artist,
                            artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                            isPlaying = isPlaying && isCurrent,
                            isCurrent = isCurrent,
                            rank = rank,
                            rowWidth = pageWidth,
                            onMoreClick = if (isQuickPicks) onSongItemLongClick else null,
                            onClick = onSongItemClick,
                            onLongClick = onSongItemLongClick
                        )
                    }
                }
            }
            shelfTrailingPaginationFooter(shelf = shelf, onLoadMore = onLoadMore, heightDp = 260)
        }
    }
}

/**
 * Layout F: Mixed spotlight card + paired companion tracks inside Liquid Glass containers.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HomeDiscoveryMixShelf(
    shelf: HomeShelf,
    currentSongId: String?,
    isPlaying: Boolean,
    onSongClick: (Song) -> Unit,
    onShelfClick: (() -> Unit)? = null,
    onPlayAll: (() -> Unit)? = null,
    onLoadMore: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    if (shelf.songs.isEmpty()) return
    val contextMenuTrigger = LocalSongContextMenu.current
    val haptics = rememberHaptics()
    val isLiquidGlass = isLiquidGlassActive()
    val clusters = remember(shelf.songs) { shelf.songs.chunked(4) }
    val cardBorder = remember(isLiquidGlass) {
        if (isLiquidGlass) LiquidGlassTokens.specularBorderStroke() else BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
    }
    val mixClusterShape = remember { RoundedCornerShape(18.dp) }
    val rowListState = rememberLazyListState()
    HorizontalShelfPaginationEffect(
        rowListState = rowListState,
        shelf = shelf,
        itemCount = clusters.size,
        onLoadMore = onLoadMore
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        ShelfHeader(
            title = shelf.title,
            subtitle = shelf.subtitle,
            onClick = onShelfClick,
            onPlayAll = onPlayAll
        )

        Spacer(modifier = Modifier.height(10.dp))

        LazyRow(
            state = rowListState,
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            itemsIndexed(
                items = clusters,
                key = { clusterIdx, _ -> "${shelf.id}_mix_cluster_$clusterIdx" }
            ) { _, cluster ->
                val lead = cluster.firstOrNull() ?: return@itemsIndexed
                val companions = cluster.drop(1)
                val isLeadCurrent = currentSongId == lead.id

                Surface(
                    shape = mixClusterShape,
                    color = if (isLiquidGlass) LiquidGlassTokens.CardGlassFill else Color.White.copy(alpha = 0.06f),
                    border = cardBorder,
                    modifier = Modifier.width(304.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Spotlight Header Track
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = { onSongClick(lead) },
                                    onLongClick = {
                                        haptics.play(Haptic.Select)
                                        contextMenuTrigger(lead)
                                    }
                                )
                                .padding(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            ArtworkImage(
                                artworkUrl = lead.highResArtworkUrl.ifEmpty { lead.artworkUrl },
                                size = 64.dp,
                                shape = RoundedCornerShape(12.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = lead.title,
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = if (isLeadCurrent) AccentWhite else TextPrimary,
                                        fontSize = 14.5.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = lead.artist,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = TextSecondary,
                                        fontSize = 12.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = if (isLeadCurrent && isPlaying) AccentWhite else Color.White.copy(alpha = 0.14f),
                                modifier = Modifier.size(34.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = "Play spotlight",
                                        tint = if (isLeadCurrent && isPlaying) BackgroundBlack else AccentWhite,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }

                        if (companions.isNotEmpty()) {
                            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                        }

                        companions.forEach { song ->
                            val isCurrent = currentSongId == song.id
                            val onCompanionClick = remember(song.id, onSongClick) { { onSongClick(song) } }
                            val onCompanionLongClick = remember(song.id, contextMenuTrigger) {
                                {
                                    haptics.play(Haptic.Select)
                                    contextMenuTrigger(song)
                                }
                            }
                            CompactSongRowCard(
                                title = song.title,
                                subtitle = song.artist,
                                artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl },
                                isPlaying = isPlaying && isCurrent,
                                isCurrent = isCurrent,
                                onClick = onCompanionClick,
                                onLongClick = onCompanionLongClick,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }
            }
            shelfTrailingPaginationFooter(shelf = shelf, onLoadMore = onLoadMore, heightDp = 240)
        }
    }
}

@Composable
private fun HomeShelfSkeleton(
    title: String,
    isArtist: Boolean = false,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = AccentWhite.copy(alpha = 0.4f),
                    letterSpacing = (-0.3).sp
                )
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            userScrollEnabled = false,
            modifier = Modifier.fillMaxWidth()
        ) {
            items(4) {
                if (isArtist) {
                    ArtistCardSkeleton()
                } else {
                    AlbumCardSkeleton()
                }
            }
        }
    }
}

/**
 * Lightweight fixed-height placeholder preserved for far-offscreen shelves whose song lists
 * were dehydrated from active UI RAM, keeping LazyColumn item indices and scroll offsets stable.
 */
@Composable
private fun HomeDehydratedShelfPlaceholder(
    shelf: HomeShelf,
    modifier: Modifier = Modifier
) {
    val contentHeight = when (shelf.layout) {
        ShelfLayout.FIVE_SONG_LIST -> 304.dp
        ShelfLayout.COMPACT_GRID -> 252.dp
        ShelfLayout.FEATURED_LARGE -> 276.dp
        ShelfLayout.DISCOVERY_MIX -> 278.dp
        else -> 196.dp
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp)
    ) {
        ShelfHeader(title = shelf.title, subtitle = shelf.subtitle)
        Spacer(modifier = Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(contentHeight)
        )
    }
}

@Composable
private fun HomeCategoryFilterRow(
    categories: List<String>,
    selectedCategory: String,
    onSelectCategory: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val isLiquidGlass = isLiquidGlassActive()

    LazyRow(
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth()
    ) {
        items(
            items = categories,
            key = { it }
        ) { category ->
            val isSelected = category == selectedCategory
            Surface(
                onClick = { onSelectCategory(category) },
                shape = RoundedCornerShape(20.dp),
                color = when {
                    isSelected -> AccentWhite
                    isLiquidGlass -> LiquidGlassTokens.PillGlassFill
                    else -> Color.White.copy(alpha = 0.08f)
                },
                border = when {
                    isSelected -> null
                    isLiquidGlass -> LiquidGlassTokens.specularBorderStroke()
                    else -> androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
                },
                modifier = Modifier.height(34.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 14.dp)
                ) {
                    Text(
                        text = category,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                            color = if (isSelected) BackgroundBlack else AccentWhite.copy(alpha = 0.85f),
                            fontSize = 13.sp
                        )
                    )
                }
            }
        }
    }
}

