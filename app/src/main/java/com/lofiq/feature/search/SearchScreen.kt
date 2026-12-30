package com.lofiq.feature.search

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.OfflinePin
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lofiq.core.common.ArtworkUtils
import com.lofiq.core.model.Album
import com.lofiq.core.model.Artist
import com.lofiq.core.model.Playlist
import com.lofiq.core.model.RecentSearchItem
import com.lofiq.core.model.SearchFilterCategory
import com.lofiq.core.model.SearchTopResult
import com.lofiq.core.model.Song
import com.lofiq.ui.components.ArtistAvatar
import com.lofiq.ui.components.ArtworkImage
import com.lofiq.ui.components.CollectionDetailScreen
import com.lofiq.ui.components.LocalSongContextMenu
import com.lofiq.ui.components.SongRow
import com.lofiq.ui.components.WaveformIndicator
import com.lofiq.ui.components.glass.*
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.navigation.LocalAdaptiveNavController
import com.lofiq.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.Locale

@Composable
fun SearchScreen(
    initialQuery: String? = null,
    onSongPlay: (() -> Unit)? = null,
    viewModel: SearchViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val haptics = rememberHaptics()
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val recentSearches by viewModel.recentSearches.collectAsStateWithLifecycle()
    val detailState by viewModel.detailState.collectAsStateWithLifecycle()
    val currentSong by viewModel.playbackEngine.currentSongFlow.collectAsStateWithLifecycle()
    val isPlaying by viewModel.playbackEngine.isPlayingFlow.collectAsStateWithLifecycle()
    val isLiquidGlass = isLiquidGlassActive()
    val isPerfMode = LocalPerformanceModeEnabled.current
    val brandColor = LocalBrandColor.current
    val isTvDevice = LocalIsTvDevice.current
    val bottomScrollPadding = if (isTvDevice) 28.dp else if (currentSong != null) 220.dp else 155.dp

    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val adaptiveNav = LocalAdaptiveNavController.current
    val searchFocusSignal = adaptiveNav?.searchFocusSignal ?: 0
    var lastSearchFocusSignal by remember { mutableIntStateOf(searchFocusSignal) }
    var voiceStatusMessage by remember { mutableStateOf<String?>(null) }

    val voiceSearchAvailable = remember(context) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        runCatching { intent.resolveActivity(context.packageManager) != null }.getOrDefault(false)
    }

    val voiceLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val recognized = matches?.firstOrNull()?.trim()
            if (!recognized.isNullOrBlank()) {
                voiceStatusMessage = null
                viewModel.applyVoiceSearchQuery(recognized, autoSubmit = true)
            } else {
                voiceStatusMessage = "Couldn't catch that. Try speaking or typing your search."
            }
        }
    }

    BackHandler(enabled = detailState != null) {
        viewModel.closeDetailCollection()
    }

    if (detailState != null) {
        val detail = detailState!!
        CollectionDetailScreen(
            title = detail.title,
            subtitle = if (detail.isLoading && detail.tracks.isEmpty()) "${detail.subtitle} • Loading..." else detail.subtitle,
            typeLabel = detail.typeLabel,
            artworkUrl = detail.artworkUrl,
            tracks = detail.tracks,
            isPlaying = isPlaying,
            currentSongId = currentSong?.id,
            onBack = { viewModel.closeDetailCollection() },
            onPlaySong = { song, queue ->
                haptics.play(Haptic.Select)
                viewModel.playDetailSong(song, queue)
                onSongPlay?.invoke()
            },
            onPlayAll = {
                if (detail.tracks.isNotEmpty()) {
                    haptics.play(Haptic.Select)
                    viewModel.playDetailSong(detail.tracks.first(), detail.tracks)
                    onSongPlay?.invoke()
                }
            },
            onShuffle = {
                if (detail.tracks.isNotEmpty()) {
                    haptics.play(Haptic.Select)
                    val shuffled = detail.tracks.shuffled()
                    viewModel.playDetailSong(shuffled.first(), shuffled)
                    onSongPlay?.invoke()
                }
            },
            isLoading = detail.isLoading,
            errorMessage = detail.errorMessage,
            onRetry = { viewModel.retryDetailCollection() },
            modifier = modifier
        )
        return
    }

    LaunchedEffect(Unit) {
        viewModel.ensureNetworkObserverStarted()
    }

    LaunchedEffect(searchFocusSignal) {
        if (searchFocusSignal > lastSearchFocusSignal) {
            lastSearchFocusSignal = searchFocusSignal
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    LaunchedEffect(Unit) {
        if (!isTvDevice && initialQuery.isNullOrBlank()) {
            delay(280L)
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    LaunchedEffect(initialQuery) {
        if (!initialQuery.isNullOrBlank() && searchQuery != initialQuery) {
            viewModel.onQueryChange(initialQuery)
        }
    }

    LaunchedEffect(voiceStatusMessage) {
        if (voiceStatusMessage != null) {
            delay(3200L)
            voiceStatusMessage = null
        }
    }

    val hasAnyResults = uiState.topResult != null ||
        uiState.topMatchEntity != null ||
        uiState.searchResults.isNotEmpty() ||
        uiState.albums.isNotEmpty() ||
        uiState.artists.isNotEmpty() ||
        uiState.playlists.isNotEmpty()

    val bufferingInteractionReporter = com.lofiq.ui.components.LocalBufferingInteractionReporter.current

    Box(
        modifier = modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Screen Header
            val festiveTheme = com.lofiq.core.theme.LocalFestiveTheme.current
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Search",
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        color = AccentWhite
                    )
                )
                com.lofiq.ui.components.FestiveHeaderPill(festiveTheme = festiveTheme)
            }

            // Search Text Field (Liquid Glass Input) with Optional User-Initiated Voice Search
            GlassInput(
                value = searchQuery,
                onValueChange = {
                    voiceStatusMessage = null
                    bufferingInteractionReporter("search_typing")
                    viewModel.onQueryChange(it)
                },
                placeholder = "Songs, artists, albums, playlists...",
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = "Search",
                        tint = TextSecondary
                    )
                },
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = {
                                bufferingInteractionReporter("search_clear")
                                viewModel.clearQuery()
                            }) {
                                Icon(
                                    imageVector = Icons.Rounded.Clear,
                                    contentDescription = "Clear",
                                    tint = TextSecondary
                                )
                            }
                        }
                        if (voiceSearchAvailable) {
                            IconButton(
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(
                                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                            RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                                        )
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak a song, artist, or album")
                                    }
                                    runCatching { voiceLauncher.launch(intent) }.onFailure {
                                        voiceStatusMessage = "Voice search unavailable on this device."
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Mic,
                                    contentDescription = "Voice search",
                                    tint = if (searchQuery.isBlank()) AccentWhite else TextSecondary
                                )
                            }
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        if (searchQuery.isNotBlank()) {
                            haptics.play(Haptic.Select)
                            focusManager.clearFocus()
                            keyboardController?.hide()
                            viewModel.submitQuery(searchQuery)
                        }
                    }
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .focusRequester(focusRequester)
            )

            if (!voiceStatusMessage.isNullOrBlank()) {
                Text(
                    text = voiceStatusMessage!!,
                    style = MaterialTheme.typography.bodySmall.copy(color = BrandTangerine, fontSize = 12.sp),
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
                )
            }

            // Multi-Entity Filter Chips + Query Suggestions (Visible while searching)
            if (searchQuery.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(SearchFilterCategory.entries, key = { it.name }) { category ->
                        val selected = uiState.selectedCategory == category
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .semantics(mergeDescendants = true) {
                                    role = Role.Tab
                                    this.selected = selected
                                }
                                .background(
                                    when {
                                        selected -> brandColor.copy(alpha = 0.28f)
                                        isLiquidGlass -> LiquidGlassTokens.PillGlassFill
                                        else -> SurfaceElevated
                                    }
                                )
                                .border(
                                    width = if (selected) 1.dp else 0.75.dp,
                                    color = if (selected) brandColor.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(20.dp)
                                )
                                .clickable {
                                    haptics.play(Haptic.Select)
                                    viewModel.setCategory(category)
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = category.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) AccentWhite else TextSecondary
                                )
                            )
                        }
                    }
                }
            }

            // Fast Query Suggestion Chips
            if (searchQuery.isNotBlank() && uiState.querySuggestions.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(uiState.querySuggestions, key = { it }) { suggestion ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (isLiquidGlass) LiquidGlassTokens.PillGlassFill else LiquidGlassTokens.ClassicCard)
                                .border(
                                    if (isLiquidGlass) LiquidGlassTokens.specularBorderStroke(0.20f)
                                    else androidx.compose.foundation.BorderStroke(0.75.dp, Color.White.copy(alpha = 0.12f)),
                                    RoundedCornerShape(20.dp)
                                )
                                .clickable {
                                    haptics.play(Haptic.Tap)
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                    viewModel.submitQuery(suggestion)
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = TextSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = suggestion,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = AccentWhite
                                )
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Main Content Area: Search History vs Search Results
            if (searchQuery.isBlank()) {
                RecentSearchesSection(
                    recentSearches = recentSearches,
                    currentSongId = currentSong?.id,
                    isPlaying = isPlaying,
                    isLiquidGlass = isLiquidGlass,
                    isPerfMode = isPerfMode,
                    bottomScrollPadding = bottomScrollPadding,
                    onSongClick = { songEntry ->
                        haptics.play(Haptic.Select)
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        viewModel.playRecentSong(songEntry)
                        onSongPlay?.invoke()
                    },
                    onQueryClick = { queryEntry ->
                        haptics.play(Haptic.Select)
                        focusManager.clearFocus()
                        keyboardController?.hide()
                        viewModel.submitQuery(queryEntry.query)
                    },
                    onRemoveItem = { item ->
                        haptics.play(Haptic.Tap)
                        viewModel.removeHistoryItem(item)
                    },
                    onClearAll = {
                        haptics.play(Haptic.Tap)
                        viewModel.clearAllHistory()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
            } else if (uiState.isSearching && !hasAnyResults) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = AccentWhite)
                }
            } else if (!uiState.isSearching && !hasAnyResults) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (uiState.isOfflineMode) {
                        GlassSurface(
                            preset = GlassPreset.DARK,
                            shape = RoundedCornerShape(22.dp),
                            borderAlpha = 0.28f,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.WifiOff,
                                    contentDescription = null,
                                    tint = BrandTangerine,
                                    modifier = Modifier.size(32.dp)
                                )
                                Text(
                                    text = "You're offline",
                                    style = MaterialTheme.typography.titleMedium.copy(
                                        color = AccentWhite,
                                        fontWeight = FontWeight.Bold
                                    )
                                )
                                Text(
                                    text = "No offline matches for '$searchQuery'. Connect to Wi-Fi or mobile data to search online.",
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = TextSecondary,
                                        lineHeight = 18.sp
                                    ),
                                    textAlign = TextAlign.Center
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(top = 4.dp)
                                ) {
                                    GlassButton(
                                        onClick = {
                                            haptics.play(Haptic.Tap)
                                            viewModel.playbackEngine.refreshConnectivityState()
                                            viewModel.refresh()
                                        },
                                        isPrimary = true,
                                        accentColor = BrandTangerine,
                                        modifier = Modifier.height(42.dp)
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color.White)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Try Again", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                    GlassButton(
                                        onClick = {
                                            haptics.play(Haptic.Tap)
                                            com.lofiq.core.common.NetworkConnectivityUiHelper.openInternetSettings(context)
                                        },
                                        modifier = Modifier.height(42.dp)
                                    ) {
                                        Icon(Icons.Rounded.Settings, contentDescription = null, modifier = Modifier.size(16.dp), tint = AccentWhite)
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("Internet", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = AccentWhite)
                                    }
                                }
                            }
                        }
                    } else {
                        Text(
                            text = uiState.errorMessage ?: "No results found for '$searchQuery'",
                            style = MaterialTheme.typography.bodyLarge.copy(color = TextSecondary),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                val pullToRefreshState = rememberPullToRefreshState()
                PullToRefreshBox(
                    isRefreshing = uiState.isRefreshing,
                    onRefresh = {
                        haptics.play(Haptic.Select)
                        viewModel.refresh()
                    },
                    state = pullToRefreshState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    indicator = {
                        PullToRefreshDefaults.Indicator(
                            state = pullToRefreshState,
                            isRefreshing = uiState.isRefreshing,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 8.dp),
                            containerColor = SurfaceElevated,
                            color = brandColor
                        )
                    }
                ) {
                    val resultsListState = rememberLazyListState()
                    LaunchedEffect(resultsListState, adaptiveNav) {
                        snapshotFlow {
                            resultsListState.firstVisibleItemIndex == 0 && resultsListState.firstVisibleItemScrollOffset <= 12
                        }
                            .distinctUntilChanged()
                            .collect { atTop ->
                                if (atTop) adaptiveNav?.onReachedPrimaryTop()
                            }
                    }

                    // Automatic pagination trigger when near the end of Songs results
                    LaunchedEffect(resultsListState, uiState.canLoadMoreSongs, uiState.selectedCategory) {
                        snapshotFlow {
                            val layout = resultsListState.layoutInfo
                            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
                            val total = layout.totalItemsCount
                            total >= 5 && lastVisible >= total - 3
                        }
                            .distinctUntilChanged()
                            .collect { nearEnd ->
                                if (nearEnd && uiState.canLoadMoreSongs &&
                                    (uiState.selectedCategory == SearchFilterCategory.ALL || uiState.selectedCategory == SearchFilterCategory.SONGS)
                                ) {
                                    viewModel.loadMoreSongs()
                                }
                            }
                    }

                    LazyColumn(
                        state = resultsListState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = bottomScrollPadding)
                    ) {
                        if (uiState.isShowingOfflineResults) {
                            item(key = "offline_search_notice") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.WifiOff,
                                        contentDescription = null,
                                        tint = BrandTangerine,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Offline mode: showing saved Downloads, Local Music & Library matches",
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = AccentWhite.copy(alpha = 0.85f),
                                            fontSize = 12.sp
                                        ),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        if (!uiState.didYouMeanQuery.isNullOrBlank()) {
                            item(key = "did_you_mean") {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 20.dp, vertical = 6.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(brandColor.copy(alpha = 0.14f))
                                        .border(0.75.dp, brandColor.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                                        .clickable {
                                            haptics.play(Haptic.Select)
                                            viewModel.submitQuery(uiState.didYouMeanQuery!!)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Did you mean: ",
                                        style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary, fontSize = 12.5.sp)
                                    )
                                    Text(
                                        text = uiState.didYouMeanQuery!!,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = AccentWhite,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.5.sp
                                        )
                                    )
                                }
                            }
                        }

                        // Top Result Card (+ Desktop-style Popular Matches split row on Android TV)
                        val topEntity = uiState.topMatchEntity ?: uiState.topResult?.let { SearchTopResult.SongMatch(it) }
                        val tvHeroSongs = if (isTvDevice && uiState.selectedCategory == SearchFilterCategory.ALL && topEntity != null) {
                            uiState.searchResults.take(4)
                        } else {
                            emptyList()
                        }
                        if (topEntity != null && uiState.selectedCategory == SearchFilterCategory.ALL) {
                            val renderTopResultEntity: @Composable () -> Unit = {
                                when (topEntity) {
                                    is SearchTopResult.SongMatch -> {
                                        val isCurrentTop = currentSong?.id == topEntity.song.id
                                        BestMatchCard(
                                            song = topEntity.song,
                                            isPlaying = isPlaying,
                                            isCurrent = isCurrentTop,
                                            isLiquidGlass = isLiquidGlass,
                                            onPlayClick = {
                                                haptics.play(Haptic.Select)
                                                viewModel.playSong(topEntity.song)
                                                onSongPlay?.invoke()
                                            }
                                        )
                                    }
                                    is SearchTopResult.ArtistMatch -> {
                                        TopArtistResultCard(
                                            artist = topEntity.artist,
                                            isLiquidGlass = isLiquidGlass,
                                            onClick = {
                                                haptics.play(Haptic.Select)
                                                viewModel.openArtist(topEntity.artist)
                                            }
                                        )
                                    }
                                    is SearchTopResult.AlbumMatch -> {
                                        TopAlbumResultCard(
                                            album = topEntity.album,
                                            isLiquidGlass = isLiquidGlass,
                                            onClick = {
                                                haptics.play(Haptic.Select)
                                                viewModel.openAlbum(topEntity.album)
                                            }
                                        )
                                    }
                                    is SearchTopResult.PlaylistMatch -> {
                                        TopPlaylistResultCard(
                                            playlist = topEntity.playlist,
                                            isLiquidGlass = isLiquidGlass,
                                            onClick = {
                                                haptics.play(Haptic.Select)
                                                viewModel.openPlaylist(topEntity.playlist)
                                            }
                                        )
                                    }
                                }
                            }

                            if (isTvDevice && tvHeroSongs.isNotEmpty()) {
                                item(key = "tv_desktop_search_hero_row") {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 20.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Column(modifier = Modifier.weight(0.42f)) {
                                            Text(
                                                text = "Top Result",
                                                style = MaterialTheme.typography.titleSmall.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    color = TextSecondary,
                                                    fontSize = 13.5.sp
                                                ),
                                                modifier = Modifier.padding(bottom = 8.dp)
                                            )
                                            renderTopResultEntity()
                                        }

                                        Column(modifier = Modifier.weight(0.58f)) {
                                            Text(
                                                text = "Popular Matches",
                                                style = MaterialTheme.typography.titleSmall.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    color = TextSecondary,
                                                    fontSize = 13.5.sp
                                                ),
                                                modifier = Modifier.padding(bottom = 8.dp)
                                            )
                                            tvHeroSongs.forEach { song ->
                                                SongRow(
                                                    song = song,
                                                    isPlaying = isPlaying,
                                                    isCurrent = currentSong?.id == song.id,
                                                    onClick = {
                                                        haptics.play(Haptic.Select)
                                                        viewModel.playSong(song)
                                                        onSongPlay?.invoke()
                                                    },
                                                    onFavoriteClick = { viewModel.toggleFavorite(song) }
                                                )
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(14.dp))
                                }
                            } else {
                            item(key = "top_result_header") {
                                Text(
                                    text = "Top Result",
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = TextSecondary,
                                        fontSize = 13.5.sp
                                    ),
                                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp)
                                )
                            }

                            item(key = "top_result_card") {
                                renderTopResultEntity()
                                Spacer(modifier = Modifier.height(14.dp))
                            }
                            }
                        }

                        // Artists Section (in ALL as compact row, or ARTISTS as full list)
                        if (uiState.artists.isNotEmpty() &&
                            (uiState.selectedCategory == SearchFilterCategory.ALL || uiState.selectedCategory == SearchFilterCategory.ARTISTS)
                        ) {
                            item(key = "artists_header") {
                                SearchSectionHeader(
                                    title = "Artists",
                                    showSeeAll = uiState.selectedCategory == SearchFilterCategory.ALL && uiState.artists.size > 2,
                                    onSeeAll = { viewModel.setCategory(SearchFilterCategory.ARTISTS) }
                                )
                            }
                            if (uiState.selectedCategory == SearchFilterCategory.ALL) {
                                item(key = "artists_row") {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.padding(bottom = 12.dp)
                                    ) {
                                        items(uiState.artists, key = { it.id }) { artist ->
                                            SearchArtistCard(
                                                artist = artist,
                                                isLiquidGlass = isLiquidGlass,
                                                onClick = {
                                                    haptics.play(Haptic.Select)
                                                    viewModel.openArtist(artist)
                                                }
                                            )
                                        }
                                    }
                                }
                            } else {
                                items(uiState.artists, key = { "art_list_${it.id}" }) { artist ->
                                    SearchArtistListRow(
                                        artist = artist,
                                        onClick = {
                                            haptics.play(Haptic.Select)
                                            viewModel.openArtist(artist)
                                        }
                                    )
                                }
                            }
                        }

                        // Albums Section
                        if (uiState.albums.isNotEmpty() &&
                            (uiState.selectedCategory == SearchFilterCategory.ALL || uiState.selectedCategory == SearchFilterCategory.ALBUMS)
                        ) {
                            item(key = "albums_header") {
                                SearchSectionHeader(
                                    title = "Albums",
                                    showSeeAll = uiState.selectedCategory == SearchFilterCategory.ALL && uiState.albums.size > 2,
                                    onSeeAll = { viewModel.setCategory(SearchFilterCategory.ALBUMS) }
                                )
                            }
                            if (uiState.selectedCategory == SearchFilterCategory.ALL) {
                                item(key = "albums_row") {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.padding(bottom = 12.dp)
                                    ) {
                                        items(uiState.albums, key = { it.id }) { album ->
                                            SearchAlbumCard(
                                                album = album,
                                                isLiquidGlass = isLiquidGlass,
                                                onClick = {
                                                    haptics.play(Haptic.Select)
                                                    viewModel.openAlbum(album)
                                                }
                                            )
                                        }
                                    }
                                }
                            } else {
                                items(uiState.albums, key = { "alb_list_${it.id}" }) { album ->
                                    SearchAlbumListRow(
                                        album = album,
                                        onClick = {
                                            haptics.play(Haptic.Select)
                                            viewModel.openAlbum(album)
                                        }
                                    )
                                }
                            }
                        }

                        // Playlists Section
                        if (uiState.playlists.isNotEmpty() &&
                            (uiState.selectedCategory == SearchFilterCategory.ALL || uiState.selectedCategory == SearchFilterCategory.PLAYLISTS)
                        ) {
                            item(key = "playlists_header") {
                                SearchSectionHeader(
                                    title = "Playlists",
                                    showSeeAll = uiState.selectedCategory == SearchFilterCategory.ALL && uiState.playlists.size > 2,
                                    onSeeAll = { viewModel.setCategory(SearchFilterCategory.PLAYLISTS) }
                                )
                            }
                            if (uiState.selectedCategory == SearchFilterCategory.ALL) {
                                item(key = "playlists_row") {
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 16.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        modifier = Modifier.padding(bottom = 12.dp)
                                    ) {
                                        items(uiState.playlists, key = { it.id }) { playlist ->
                                            SearchPlaylistCard(
                                                playlist = playlist,
                                                isLiquidGlass = isLiquidGlass,
                                                onClick = {
                                                    haptics.play(Haptic.Select)
                                                    viewModel.openPlaylist(playlist)
                                                }
                                            )
                                        }
                                    }
                                }
                            } else {
                                items(uiState.playlists, key = { "pl_list_${it.id}" }) { playlist ->
                                    SearchPlaylistListRow(
                                        playlist = playlist,
                                        onClick = {
                                            haptics.play(Haptic.Select)
                                            viewModel.openPlaylist(playlist)
                                        }
                                    )
                                }
                            }
                        }

                        // Songs Section
                        val visibleSongs = when {
                            uiState.selectedCategory == SearchFilterCategory.SONGS -> {
                                listOfNotNull(uiState.topResult) + uiState.searchResults
                            }
                            tvHeroSongs.isNotEmpty() -> {
                                uiState.searchResults.drop(tvHeroSongs.size)
                            }
                            else -> {
                                uiState.searchResults
                            }
                        }

                        if (visibleSongs.isNotEmpty() &&
                            (uiState.selectedCategory == SearchFilterCategory.ALL || uiState.selectedCategory == SearchFilterCategory.SONGS)
                        ) {
                            item(key = "songs_header") {
                                Text(
                                    text = if (tvHeroSongs.isNotEmpty()) "More Songs" else "Songs",
                                    style = MaterialTheme.typography.titleSmall.copy(
                                        fontWeight = FontWeight.Bold,
                                        color = TextSecondary,
                                        fontSize = 13.5.sp
                                    ),
                                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 6.dp)
                                )
                            }

                            itemsIndexed(visibleSongs, key = { index, song -> "search_${index}_${song.id}" }) { _, song ->
                                val isCurrent = currentSong?.id == song.id
                                val isOfflinePlayable = !uiState.isShowingOfflineResults || (song.id in uiState.offlinePlayableIds)
                                Column {
                                    SongRow(
                                        song = song,
                                        isPlaying = isPlaying,
                                        isCurrent = isCurrent,
                                        onClick = {
                                            haptics.play(Haptic.Select)
                                            viewModel.playSong(song)
                                            onSongPlay?.invoke()
                                        },
                                        onFavoriteClick = { viewModel.toggleFavorite(song) }
                                    )
                                    if (uiState.isShowingOfflineResults) {
                                        Row(
                                            modifier = Modifier.padding(start = 78.dp, bottom = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (isOfflinePlayable) Icons.Rounded.OfflinePin else Icons.Rounded.WifiOff,
                                                contentDescription = null,
                                                tint = if (isOfflinePlayable) Color(0xFF34D399) else BrandTangerine,
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Text(
                                                text = if (isOfflinePlayable) "Available offline" else "Cached metadata • Requires internet",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontSize = 10.5.sp,
                                                    color = if (isOfflinePlayable) Color(0xFF34D399) else BrandTangerine
                                                )
                                            )
                                        }
                                    }
                                }
                            }

                            if (uiState.isLoadingMore || uiState.canLoadMoreSongs) {
                                item(key = "load_more_footer") {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 14.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (uiState.isLoadingMore) {
                                            CircularProgressIndicator(
                                                color = AccentWhite,
                                                modifier = Modifier.size(24.dp),
                                                strokeWidth = 2.dp
                                            )
                                        } else {
                                            TextButton(onClick = { viewModel.loadMoreSongs() }) {
                                                Text("Load more songs", color = AccentWhite, fontSize = 13.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchSectionHeader(
    title: String,
    showSeeAll: Boolean,
    onSeeAll: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.Bold,
                color = TextSecondary,
                fontSize = 13.5.sp
            )
        )
        if (showSeeAll) {
            Text(
                text = "See all",
                style = MaterialTheme.typography.labelMedium.copy(
                    color = LocalBrandColor.current,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.5.sp
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onSeeAll)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun TopArtistResultCard(
    artist: Artist,
    isLiquidGlass: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (isLiquidGlass) LiquidGlassTokens.CardGlassFill else SurfaceElevated)
            .then(
                if (isLiquidGlass) Modifier.border(LiquidGlassTokens.specularBorderStroke(), RoundedCornerShape(18.dp)) else Modifier
            )
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtistAvatar(name = artist.name, artworkUrl = artist.imageUrl, size = 72.dp)
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "ARTIST",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = AccentWhite,
                    letterSpacing = 0.8.sp
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(AccentWhite.copy(alpha = 0.12f))
                    .padding(horizontal = 7.dp, vertical = 2.5.dp)
            )
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = artist.name,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AccentWhite),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = artist.description.ifBlank { "Artist" },
                style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary, fontSize = 12.5.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TopAlbumResultCard(
    album: Album,
    isLiquidGlass: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (isLiquidGlass) LiquidGlassTokens.CardGlassFill else SurfaceElevated)
            .then(
                if (isLiquidGlass) Modifier.border(LiquidGlassTokens.specularBorderStroke(), RoundedCornerShape(18.dp)) else Modifier
            )
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkImage(artworkUrl = album.artworkUrl, size = 72.dp, shape = RoundedCornerShape(12.dp))
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "ALBUM",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = AccentWhite,
                    letterSpacing = 0.8.sp
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(AccentWhite.copy(alpha = 0.12f))
                    .padding(horizontal = 7.dp, vertical = 2.5.dp)
            )
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = album.title,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AccentWhite),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = buildString {
                    append(album.artist.ifBlank { "Album" })
                    if (album.year.isNotBlank()) append(" • ${album.year}")
                },
                style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary, fontSize = 12.5.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TopPlaylistResultCard(
    playlist: Playlist,
    isLiquidGlass: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (isLiquidGlass) LiquidGlassTokens.CardGlassFill else SurfaceElevated)
            .then(
                if (isLiquidGlass) Modifier.border(LiquidGlassTokens.specularBorderStroke(), RoundedCornerShape(18.dp)) else Modifier
            )
            .clickable(onClick = onClick)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkImage(artworkUrl = playlist.artworkUrl, size = 72.dp, shape = RoundedCornerShape(12.dp))
        Spacer(modifier = Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "PLAYLIST",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = AccentWhite,
                    letterSpacing = 0.8.sp
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
                    .background(AccentWhite.copy(alpha = 0.12f))
                    .padding(horizontal = 7.dp, vertical = 2.5.dp)
            )
            Spacer(modifier = Modifier.height(5.dp))
            Text(
                text = playlist.name,
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AccentWhite),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = playlist.description.ifBlank { "Playlist" },
                style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary, fontSize = 12.5.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchArtistCard(artist: Artist, isLiquidGlass: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(104.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (isLiquidGlass) Color.White.copy(alpha = 0.05f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ArtistAvatar(name = artist.name, artworkUrl = artist.imageUrl, size = 82.dp)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = artist.name,
            style = MaterialTheme.typography.bodySmall.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SearchArtistListRow(artist: Artist, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtistAvatar(name = artist.name, artworkUrl = artist.imageUrl, size = 50.dp)
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(artist.name, style = MaterialTheme.typography.bodyLarge.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(artist.description.ifBlank { "Artist" }, style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SearchAlbumCard(album: Album, isLiquidGlass: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(126.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isLiquidGlass) Color.White.copy(alpha = 0.06f) else SurfaceElevated.copy(alpha = 0.6f))
            .clickable(onClick = onClick)
            .padding(8.dp)
    ) {
        ArtworkImage(artworkUrl = album.artworkUrl, size = 110.dp, shape = RoundedCornerShape(10.dp))
        Spacer(modifier = Modifier.height(7.dp))
        Text(album.title, style = MaterialTheme.typography.bodySmall.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(album.artist.ifBlank { album.year.ifBlank { "Album" } }, style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary, fontSize = 11.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SearchAlbumListRow(album: Album, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkImage(artworkUrl = album.artworkUrl, size = 50.dp, shape = RoundedCornerShape(10.dp))
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(album.title, style = MaterialTheme.typography.bodyLarge.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                text = listOfNotNull(album.artist.takeIf { it.isNotBlank() }, album.year.takeIf { it.isNotBlank() }).joinToString(" • ").ifBlank { "Album" },
                style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SearchPlaylistCard(playlist: Playlist, isLiquidGlass: Boolean, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(126.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (isLiquidGlass) Color.White.copy(alpha = 0.06f) else SurfaceElevated.copy(alpha = 0.6f))
            .clickable(onClick = onClick)
            .padding(8.dp)
    ) {
        ArtworkImage(artworkUrl = playlist.artworkUrl, size = 110.dp, shape = RoundedCornerShape(10.dp))
        Spacer(modifier = Modifier.height(7.dp))
        Text(playlist.name, style = MaterialTheme.typography.bodySmall.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(playlist.description.ifBlank { "Playlist" }, style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary, fontSize = 11.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SearchPlaylistListRow(playlist: Playlist, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ArtworkImage(artworkUrl = playlist.artworkUrl, size = 50.dp, shape = RoundedCornerShape(10.dp))
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(playlist.name, style = MaterialTheme.typography.bodyLarge.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(playlist.description.ifBlank { "Playlist" }, style = MaterialTheme.typography.bodySmall.copy(color = TextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RecentSearchesSection(
    recentSearches: List<RecentSearchItem>,
    currentSongId: String?,
    isPlaying: Boolean,
    isLiquidGlass: Boolean,
    isPerfMode: Boolean,
    bottomScrollPadding: androidx.compose.ui.unit.Dp,
    onSongClick: (RecentSearchItem.SongEntry) -> Unit,
    onQueryClick: (RecentSearchItem.QueryEntry) -> Unit,
    onRemoveItem: (RecentSearchItem) -> Unit,
    onClearAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedContent(
        targetState = recentSearches.isNotEmpty(),
        transitionSpec = {
            if (isPerfMode) {
                fadeIn(tween(100)) togetherWith fadeOut(tween(100))
            } else {
                fadeIn(tween(200)) togetherWith fadeOut(tween(160))
            }
        },
        label = "recentSearchesStateTransition",
        modifier = modifier
    ) { hasHistory ->
        if (hasHistory) {
            val recentListState = rememberLazyListState()
            val adaptiveNav = LocalAdaptiveNavController.current
            LaunchedEffect(recentListState, adaptiveNav) {
                snapshotFlow {
                    recentListState.firstVisibleItemIndex == 0 && recentListState.firstVisibleItemScrollOffset <= 12
                }
                    .distinctUntilChanged()
                    .collect { atTop ->
                        if (atTop) adaptiveNav?.onReachedPrimaryTop()
                    }
            }

            LazyColumn(
                state = recentListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 4.dp, bottom = bottomScrollPadding)
            ) {
                item(key = "recent_searches_header", contentType = "header") {
                    RecentSearchesHeader(
                        isLiquidGlass = isLiquidGlass,
                        onClearAll = onClearAll
                    )
                }

                items(
                    items = recentSearches,
                    key = { it.historyKey },
                    contentType = { item ->
                        when (item) {
                            is RecentSearchItem.SongEntry -> "recent_song"
                            is RecentSearchItem.QueryEntry -> "recent_query"
                        }
                    }
                ) { item ->
                    val itemModifier = if (isPerfMode) {
                        Modifier
                    } else {
                        Modifier.animateItem(
                            fadeInSpec = tween(180),
                            placementSpec = spring(
                                dampingRatio = Spring.DampingRatioNoBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            ),
                            fadeOutSpec = tween(150)
                        )
                    }

                    when (item) {
                        is RecentSearchItem.SongEntry -> {
                            RecentSongSearchRow(
                                song = item.song,
                                isCurrent = currentSongId == item.song.id,
                                isPlaying = isPlaying,
                                isLiquidGlass = isLiquidGlass,
                                onClick = { onSongClick(item) },
                                onRemove = { onRemoveItem(item) },
                                modifier = itemModifier
                            )
                        }

                        is RecentSearchItem.QueryEntry -> {
                            RecentQuerySearchRow(
                                query = item.query,
                                isLiquidGlass = isLiquidGlass,
                                onClick = { onQueryClick(item) },
                                onRemove = { onRemoveItem(item) },
                                modifier = itemModifier
                            )
                        }
                    }
                }
            }
        } else {
            RecentSearchesEmptyState(
                isLiquidGlass = isLiquidGlass,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun RecentSearchesHeader(
    isLiquidGlass: Boolean,
    onClearAll: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 16.dp, top = 2.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Recent Searches",
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.SemiBold,
                color = AccentWhite.copy(alpha = 0.92f),
                fontSize = 14.sp,
                letterSpacing = 0.2.sp
            )
        )

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(
                    if (isLiquidGlass) Color.White.copy(alpha = 0.06f)
                    else Color.White.copy(alpha = 0.05f)
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = ripple(),
                    onClick = onClearAll
                )
                .padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Clear all",
                style = MaterialTheme.typography.labelMedium.copy(
                    color = TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentSongSearchRow(
    song: Song,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isLiquidGlass: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val contextMenuTrigger = LocalSongContextMenu.current
    val haptics = rememberHaptics()
    val interactionSource = remember { MutableInteractionSource() }
    val artworkUrl = remember(song.id, song.artworkUrl, song.highResArtworkUrl) {
        ArtworkUtils.getOptimalArtwork(song)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (isCurrent) {
                    if (isLiquidGlass) Color.White.copy(alpha = 0.11f) else Color.White.copy(alpha = 0.08f)
                } else {
                    Color.Transparent
                }
            )
            .combinedClickable(
                interactionSource = interactionSource,
                indication = ripple(),
                onClick = onClick,
                onLongClick = {
                    haptics.play(Haptic.Select)
                    contextMenuTrigger(song)
                }
            )
            .padding(start = 8.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .then(
                    if (isLiquidGlass) {
                        Modifier.border(
                            width = 0.75.dp,
                            color = Color.White.copy(alpha = if (isCurrent) 0.30f else 0.14f),
                            shape = RoundedCornerShape(10.dp)
                        )
                    } else Modifier
                )
        ) {
            ArtworkImage(
                artworkUrl = artworkUrl,
                contentDescription = song.title,
                size = 48.dp,
                shape = RoundedCornerShape(10.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    color = AccentWhite,
                    fontSize = 14.5.sp,
                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = song.artist.ifBlank { "Unknown Artist" },
                style = MaterialTheme.typography.bodySmall.copy(
                    color = if (isCurrent) AccentWhite.copy(alpha = 0.78f) else TextSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Normal
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (isCurrent && isPlaying) {
            WaveformIndicator(modifier = Modifier.padding(horizontal = 6.dp))
        }

        RecentHistoryRemoveButton(
            contentDescription = "Remove ${song.title} from recent searches",
            onClick = onRemove
        )
    }
}

@Composable
private fun RecentQuerySearchRow(
    query: String,
    isLiquidGlass: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(),
                onClick = onClick
            )
            .padding(start = 8.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(if (isLiquidGlass) LiquidGlassTokens.PillGlassFill else SurfaceElevated)
                    .then(
                        if (isLiquidGlass) {
                            Modifier.border(LiquidGlassTokens.specularBorderStroke(0.18f), CircleShape)
                        } else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = "Search history",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        Spacer(modifier = Modifier.width(14.dp))

        Text(
            text = query,
            style = MaterialTheme.typography.bodyLarge.copy(
                color = AccentWhite,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        RecentHistoryRemoveButton(
            contentDescription = "Remove $query from recent searches",
            onClick = onRemove
        )
    }
}

@Composable
private fun RecentHistoryRemoveButton(
    contentDescription: String,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }

    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(bounded = true),
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = contentDescription,
            tint = TextTertiary,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun RecentSearchesEmptyState(
    isLiquidGlass: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(if (isLiquidGlass) LiquidGlassTokens.PillGlassFill else SurfaceElevated)
                    .then(
                        if (isLiquidGlass) {
                            Modifier.border(LiquidGlassTokens.specularBorderStroke(0.22f), CircleShape)
                        } else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(24.dp)
                )
            }

            Text(
                text = "No recent searches",
                style = MaterialTheme.typography.titleSmall.copy(
                    color = TextSecondary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                ),
                textAlign = TextAlign.Center
            )

            Text(
                text = "Explore millions of songs & artists to build your recent history",
                style = MaterialTheme.typography.bodySmall.copy(
                    color = TextTertiary,
                    fontSize = 12.5.sp
                ),
                textAlign = TextAlign.Center
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BestMatchCard(
    song: Song,
    isPlaying: Boolean,
    isCurrent: Boolean,
    isLiquidGlass: Boolean,
    onPlayClick: () -> Unit
) {
    val contextMenuTrigger = LocalSongContextMenu.current
    val haptics = rememberHaptics()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (isLiquidGlass) LiquidGlassTokens.CardGlassFill else SurfaceElevated)
            .then(
                if (isLiquidGlass) {
                    Modifier.border(
                        LiquidGlassTokens.specularBorderStroke(),
                        RoundedCornerShape(18.dp)
                    )
                } else Modifier
            )
            .combinedClickable(
                onClick = onPlayClick,
                onLongClick = {
                    haptics.play(Haptic.Select)
                    contextMenuTrigger(song)
                }
            )
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Artwork
            ArtworkImage(
                artworkUrl = ArtworkUtils.getOptimalArtwork(song),
                size = 72.dp,
                shape = RoundedCornerShape(12.dp)
            )

            Spacer(modifier = Modifier.width(16.dp))

            // Details
            Column(
                modifier = Modifier.weight(1f)
            ) {
                // Best match tag
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(AccentWhite.copy(alpha = 0.12f))
                        .padding(horizontal = 7.dp, vertical = 2.5.dp)
                ) {
                    Text(
                        text = "BEST MATCH",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            color = AccentWhite,
                            letterSpacing = 0.8.sp
                        )
                    )
                }

                Spacer(modifier = Modifier.height(5.dp))

                Text(
                    text = song.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = AccentWhite
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(3.dp))

                Text(
                    text = "${song.artist} • Song",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        color = TextSecondary
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(10.dp))

            // Play / Waveform Button
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(if (isCurrent) AccentWhite else AccentWhite.copy(alpha = 0.15f))
                    .clickable(onClick = onPlayClick),
                contentAlignment = Alignment.Center
            ) {
                if (isCurrent && isPlaying) {
                    Icon(
                        imageVector = Icons.Rounded.Pause,
                        contentDescription = "Pause",
                        tint = if (isCurrent) SurfaceBlack else AccentWhite,
                        modifier = Modifier.size(24.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "Play",
                        tint = if (isCurrent) SurfaceBlack else AccentWhite,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}
