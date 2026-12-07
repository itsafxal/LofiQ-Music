package com.lofiq.feature.onboarding

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lofiq.auth.AuthRepository
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.data.artist.ArtistImageProvider
import com.lofiq.data.model.ArtistCardData
import com.lofiq.data.repository.HomeFeedCacheManager
import com.lofiq.data.repository.LibraryRepository
import com.lofiq.data.spotify.SpotifyAuthRepository
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.OnboardingCatalog
import com.lofiq.feature.home.discovery.TasteSignalInput
import com.lofiq.feature.home.discovery.UserTasteProfiler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

enum class OnboardingGateState {
    CHECKING,
    SHOW_ONBOARDING,
    COMPLETED
}

@Immutable
data class MusicOnboardingUiState(
    val gateState: OnboardingGateState = OnboardingGateState.CHECKING,
    val step: Int = 0,
    val selectedLanguages: List<MusicLanguage> = emptyList(),
    val selectedArtists: List<String> = emptyList(),
    val suggestedArtists: List<ArtistCardData> = emptyList(),
    val activeArtistLanguageFilter: MusicLanguage? = null,
    val currentArtistPage: Int = 0,
    val canLoadMoreArtists: Boolean = true,
    val isLoadingMoreArtists: Boolean = false,
    val artistSearchQuery: String = "",
    val isLoadingArtists: Boolean = false,
    val artistError: String? = null,
    val isOffline: Boolean = false,
    val isSaving: Boolean = false
) {
    val distinctLanguageCount: Int
        get() = selectedLanguages.distinct().size

    val canProceedFromLanguages: Boolean
        get() = distinctLanguageCount >= MusicOnboardingViewModel.MIN_REQUIRED_LANGUAGES
}

@HiltViewModel
class MusicOnboardingViewModel @Inject constructor(
    private val preferences: LofiQPreferences,
    private val artistImageProvider: ArtistImageProvider,
    private val homeFeedCacheManager: HomeFeedCacheManager,
    private val libraryRepository: LibraryRepository,
    private val authRepository: AuthRepository,
    private val spotifyAuthRepository: SpotifyAuthRepository,
    private val networkQualityMonitor: NetworkQualityMonitor
) : ViewModel() {

    companion object {
        const val MIN_REQUIRED_LANGUAGES = 3
    }

    private val _uiState = MutableStateFlow(MusicOnboardingUiState())
    val uiState: StateFlow<MusicOnboardingUiState> = _uiState.asStateFlow()

    private val portraitSemaphore = Semaphore(3)
    private var artistLoadJob: Job? = null
    private var searchJob: Job? = null

    init {
        evaluateStartupOnboardingGate()
        observeConnectivity()
    }

    private fun observeConnectivity() {
        viewModelScope.launch {
            networkQualityMonitor.connectivityState.collect { state ->
                val offline = !state.isOnlineAndValidated
                _uiState.update { it.copy(isOffline = offline) }
                if (!offline && _uiState.value.step == 1 && _uiState.value.suggestedArtists.isEmpty()) {
                    loadSuggestedArtists(_uiState.value.selectedLanguages, _uiState.value.artistSearchQuery)
                }
            }
        }
    }

    private fun evaluateStartupOnboardingGate() {
        viewModelScope.launch {
            val completedFlag = runCatching { preferences.onboardingCompletedRaw.first() }.getOrNull()
            val savedLangs = runCatching { preferences.preferredMusicLanguages.first() }.getOrDefault(emptyList())
                .mapNotNull { MusicLanguage.fromDisplayName(it) }
                .distinct()
            val savedArtists = runCatching { preferences.preferredMusicArtists.first() }.getOrDefault(emptyList())
                .map { ArtistIdentityNormalizer.canonicalDisplayName(it) }
                .filter { it.isNotBlank() }
                .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }

            // User already completed onboarding AND satisfies the mandatory >= 3 language rule
            if (completedFlag == true && savedLangs.size >= MIN_REQUIRED_LANGUAGES) {
                _uiState.update {
                    it.copy(
                        selectedLanguages = savedLangs,
                        selectedArtists = savedArtists,
                        gateState = OnboardingGateState.COMPLETED
                    )
                }
                return@launch
            }

            // Inspect existing local library/history/account state without deleting or modifying any data
            val history = runCatching { libraryRepository.observeHistory().first() }.getOrDefault(emptyList())
            val favorites = runCatching { libraryRepository.observeFavorites().first() }.getOrDefault(emptyList())
            val downloads = runCatching { libraryRepository.observeDownloads().first() }.getOrDefault(emptyList())
            val playlists = runCatching { libraryRepository.getAllPlaylistSongsSync(3) }.getOrDefault(emptyList())
            val ytLoggedIn = runCatching { authRepository.userAccount.first().isLoggedIn }.getOrDefault(false)
            val spLoggedIn = runCatching { spotifyAuthRepository.spotifyAccount.first().isLoggedIn }.getOrDefault(false)

            val hasExistingData = history.isNotEmpty() || favorites.isNotEmpty() ||
                downloads.isNotEmpty() || playlists.isNotEmpty() || ytLoggedIn || spLoggedIn

            if (hasExistingData) {
                val inferredProfile = UserTasteProfiler.buildProfile(
                    TasteSignalInput(
                        history = history,
                        favorites = favorites,
                        playlistSongs = playlists,
                        downloads = downloads
                    )
                )
                val inferredLangs = inferredProfile.languageProfile.significantLanguages(0.14)
                val inferredArtists = inferredProfile.topArtists.take(5)
                    .map { ArtistIdentityNormalizer.canonicalDisplayName(it.displayName) }
                    .filter { it.isNotBlank() }

                val isLegacyUpgradeWithoutFlag = completedFlag == null
                val preselectedLangs = if (isLegacyUpgradeWithoutFlag) {
                    savedLangs.ifEmpty { inferredLangs }.distinct()
                } else {
                    savedLangs
                }
                val preselectedArtists = if (isLegacyUpgradeWithoutFlag) {
                    savedArtists.ifEmpty { inferredArtists }.distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }
                } else {
                    savedArtists
                }

                // Legacy updating user with rich multi-language history (>= 3 languages) can bootstrap cleanly
                if (isLegacyUpgradeWithoutFlag && preselectedLangs.size >= MIN_REQUIRED_LANGUAGES) {
                    val scope = activeAccountScope()
                    preferences.bootstrapExistingUserIfNeeded(
                        inferredLanguages = preselectedLangs.map { it.displayName },
                        inferredArtists = preselectedArtists,
                        accountScope = scope
                    )
                    _uiState.update {
                        it.copy(
                            selectedLanguages = preselectedLangs,
                            selectedArtists = preselectedArtists,
                            gateState = OnboardingGateState.COMPLETED
                        )
                    }
                    return@launch
                }

                // Existing/skipped user with fewer than 3 languages must complete language selection while keeping prior selections/data
                _uiState.update {
                    it.copy(
                        step = 0,
                        selectedLanguages = preselectedLangs,
                        selectedArtists = preselectedArtists,
                        gateState = OnboardingGateState.SHOW_ONBOARDING
                    )
                }
            } else {
                // Fresh install or previously skipped without >= 3 languages
                _uiState.update {
                    it.copy(
                        step = 0,
                        selectedLanguages = savedLangs,
                        selectedArtists = savedArtists,
                        gateState = OnboardingGateState.SHOW_ONBOARDING
                    )
                }
            }
        }
    }

    fun loadSavedPreferencesIntoEditor() {
        viewModelScope.launch {
            val savedLangs = runCatching { preferences.preferredMusicLanguages.first() }.getOrDefault(emptyList())
                .mapNotNull { MusicLanguage.fromDisplayName(it) }
                .distinct()
            val savedArtists = runCatching { preferences.preferredMusicArtists.first() }.getOrDefault(emptyList())
                .map { ArtistIdentityNormalizer.canonicalDisplayName(it) }
                .filter { it.isNotBlank() }
                .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }

            _uiState.update {
                it.copy(
                    step = 0,
                    selectedLanguages = savedLangs,
                    selectedArtists = savedArtists
                )
            }
            loadSuggestedArtists(savedLangs, _uiState.value.artistSearchQuery)
        }
    }

    fun toggleLanguage(language: MusicLanguage) {
        _uiState.update { state ->
            val updated = if (state.selectedLanguages.contains(language)) {
                state.selectedLanguages - language
            } else {
                state.selectedLanguages + language
            }
            state.copy(selectedLanguages = updated)
        }
    }

    fun toggleArtist(rawArtistName: String) {
        val canonical = ArtistIdentityNormalizer.canonicalDisplayName(rawArtistName)
        val targetKey = ArtistIdentityNormalizer.canonicalKey(canonical)
        if (targetKey.isBlank()) return
        _uiState.update { state ->
            val exists = state.selectedArtists.any { ArtistIdentityNormalizer.canonicalKey(it) == targetKey }
            val updated = if (exists) {
                state.selectedArtists.filterNot { ArtistIdentityNormalizer.canonicalKey(it) == targetKey }
            } else {
                state.selectedArtists + canonical
            }
            state.copy(selectedArtists = updated)
        }
    }

    fun updateArtistSearch(query: String) {
        _uiState.update { it.copy(artistSearchQuery = query) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            delay(280L)
            loadSuggestedArtists(_uiState.value.selectedLanguages, query)
        }
    }

    fun goToNextStep(requireMinimumLanguages: Boolean = true) {
        if (requireMinimumLanguages && !_uiState.value.canProceedFromLanguages) {
            return
        }
        val selectedLangs = _uiState.value.selectedLanguages
        val activeFilter = _uiState.value.activeArtistLanguageFilter?.takeIf { it in selectedLangs }
        _uiState.update { it.copy(step = 1, activeArtistLanguageFilter = activeFilter, currentArtistPage = 0) }
        loadSuggestedArtists(selectedLangs, _uiState.value.artistSearchQuery, languageFilter = activeFilter, page = 0, append = false)
    }

    fun goToPreviousStep() {
        _uiState.update { it.copy(step = 0) }
    }

    fun selectArtistLanguageFilter(language: MusicLanguage?) {
        val selectedLangs = _uiState.value.selectedLanguages
        val normalized = language?.takeIf { it in selectedLangs }
        if (_uiState.value.activeArtistLanguageFilter == normalized) return
        _uiState.update {
            it.copy(
                activeArtistLanguageFilter = normalized,
                currentArtistPage = 0,
                canLoadMoreArtists = true
            )
        }
        loadSuggestedArtists(
            languages = selectedLangs,
            searchQuery = _uiState.value.artistSearchQuery,
            languageFilter = normalized,
            page = 0,
            append = false
        )
    }

    fun loadMoreArtists() {
        val state = _uiState.value
        if (state.isLoadingArtists || state.isLoadingMoreArtists || !state.canLoadMoreArtists || state.artistSearchQuery.isNotBlank()) {
            return
        }
        val nextPage = state.currentArtistPage + 1
        loadSuggestedArtists(
            languages = state.selectedLanguages,
            searchQuery = "",
            languageFilter = state.activeArtistLanguageFilter,
            page = nextPage,
            append = true
        )
    }

    fun loadSuggestedArtists(
        languages: List<MusicLanguage> = _uiState.value.selectedLanguages,
        searchQuery: String = _uiState.value.artistSearchQuery,
        languageFilter: MusicLanguage? = _uiState.value.activeArtistLanguageFilter,
        page: Int = 0,
        append: Boolean = false
    ) {
        artistLoadJob?.cancel()
        artistLoadJob = viewModelScope.launch(Dispatchers.IO) {
            _uiState.update {
                it.copy(
                    isLoadingArtists = !append,
                    isLoadingMoreArtists = append,
                    artistError = null
                )
            }
            val trimmed = searchQuery.trim()
            val targetLangs = if (languageFilter != null && languages.contains(languageFilter)) {
                listOf(languageFilter)
            } else {
                languages.ifEmpty {
                    listOf(MusicLanguage.MALAYALAM, MusicLanguage.TAMIL, MusicLanguage.HINDI, MusicLanguage.ENGLISH)
                }
            }
            val catalogCandidates = OnboardingCatalog.suggestedArtistsForLanguages(targetLangs, limit = 30)
            val queryLower = trimmed.lowercase()

            val targetNames = buildList {
                // Keep already-selected artists pinned & preserved across filter switches when not filtering by search
                if (trimmed.isBlank() && !append) {
                    _uiState.value.selectedArtists.forEach { add(it) }
                    catalogCandidates.forEach { add(it) }
                } else if (trimmed.isNotBlank()) {
                    catalogCandidates.filter { it.lowercase().contains(queryLower) }.forEach { add(it) }
                    if (trimmed.length >= 2) {
                        add(ArtistIdentityNormalizer.canonicalDisplayName(trimmed))
                    }
                }
            }.distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }.take(28)

            val isOnline = networkQualityMonitor.isOnlineNow()
            if (!isOnline) {
                val offlineCards = targetNames.map { name ->
                    val key = ArtistIdentityNormalizer.canonicalKey(name)
                    ArtistCardData(
                        id = "artist_$key",
                        name = name,
                        subtitle = "Artist",
                        artworkUrl = ""
                    )
                }
                _uiState.update { state ->
                    val merged = if (append) {
                        (state.suggestedArtists + offlineCards).distinctBy { ArtistIdentityNormalizer.canonicalKey(it.name) }
                    } else {
                        offlineCards
                    }
                    state.copy(
                        suggestedArtists = merged,
                        isLoadingArtists = false,
                        isLoadingMoreArtists = false,
                        canLoadMoreArtists = false,
                        isOffline = true,
                        artistError = if (trimmed.isNotBlank() && merged.isEmpty()) "You're offline. Artist search results need internet access, or pick from suggested artists." else null
                    )
                }
                return@launch
            }

            try {
                // 1. Query dynamic provider-backed artist catalog / live artist search across target languages
                val dynamicCards = if (trimmed.isNotBlank()) {
                    artistImageProvider.searchArtistsDynamic(trimmed, targetLangs, limit = 20)
                } else {
                    val perLangLists = coroutineScope {
                        val perLangLimit = if (targetLangs.size == 1) 18 else (18 / targetLangs.size.coerceAtLeast(1)).coerceAtLeast(6)
                        targetLangs.take(4).map { lang ->
                            async { artistImageProvider.discoverDynamicArtistsForLanguage(lang, page = page, limit = perLangLimit) }
                        }.awaitAll()
                    }
                    // When "All" is active across multiple languages, interleave round-robin so every visible row mixes selected languages
                    buildList {
                        val maxSize = perLangLists.maxOfOrNull { it.size } ?: 0
                        for (idx in 0 until maxSize) {
                            for (list in perLangLists) {
                                if (idx < list.size) add(list[idx])
                            }
                        }
                    }
                }

                // Merge selected artists (unfiltered browse page 0), dynamic provider results, and catalog fallback seeds
                val combinedPool = LinkedHashMap<String, ArtistCardData>()
                if (trimmed.isBlank() && !append) {
                    _uiState.value.selectedArtists.forEach { sel ->
                        val canonical = ArtistIdentityNormalizer.canonicalDisplayName(sel)
                        val key = ArtistIdentityNormalizer.canonicalKey(canonical)
                        if (key.isNotBlank()) {
                            combinedPool[key] = ArtistCardData(id = "artist_$key", name = canonical, subtitle = "Selected Artist", artworkUrl = "")
                        }
                    }
                }
                dynamicCards.forEach { card ->
                    val key = ArtistIdentityNormalizer.canonicalKey(card.name)
                    if (key.isNotBlank()) {
                        val existing = combinedPool[key]
                        if (existing == null || (existing.artworkUrl.isBlank() && card.artworkUrl.isNotBlank())) {
                            combinedPool[key] = card
                        }
                    }
                }
                if (!append) {
                    targetNames.forEach { name ->
                        val key = ArtistIdentityNormalizer.canonicalKey(name)
                        if (key.isNotBlank() && !combinedPool.containsKey(key)) {
                            combinedPool[key] = ArtistCardData(id = "artist_$key", name = name, subtitle = "Artist", artworkUrl = "")
                        }
                    }
                }

                // Resolve portraits concurrently ONLY for entries without an already-verified portrait URL
                val cards = coroutineScope {
                    combinedPool.values.take(30).map { candidate ->
                        async {
                            if (candidate.artworkUrl.isNotBlank() &&
                                !ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl(candidate.artworkUrl)
                            ) {
                                candidate
                            } else {
                                portraitSemaphore.withPermit {
                                    val resolved = artistImageProvider.resolveArtistProfile(candidate.name)
                                    candidate.copy(
                                        id = resolved.canonicalId.ifBlank { candidate.id },
                                        name = resolved.displayName.ifBlank { candidate.name },
                                        artworkUrl = resolved.portraitUrl
                                    )
                                }
                            }
                        }
                    }.awaitAll()
                }.distinctBy { ArtistIdentityNormalizer.canonicalKey(it.name) }

                _uiState.update { state ->
                    val merged = if (append) {
                        (state.suggestedArtists + cards).distinctBy { ArtistIdentityNormalizer.canonicalKey(it.name) }
                    } else {
                        cards
                    }
                    val newlyAddedCount = if (append) (merged.size - state.suggestedArtists.size) else merged.size
                    state.copy(
                        suggestedArtists = merged,
                        currentArtistPage = if (append) page else 0,
                        canLoadMoreArtists = trimmed.isBlank() && page < 5 && (dynamicCards.isNotEmpty() || (!append && merged.isNotEmpty())) && (!append || newlyAddedCount > 0),
                        isLoadingArtists = false,
                        isLoadingMoreArtists = false,
                        artistError = if (merged.isEmpty()) "No matching artists found." else null
                    )
                }
            } catch (e: Exception) {
                val fallback = targetNames.map { name ->
                    ArtistCardData(
                        id = "artist_${ArtistIdentityNormalizer.canonicalKey(name)}",
                        name = name,
                        subtitle = "Artist",
                        artworkUrl = ""
                    )
                }
                _uiState.update { state ->
                    val merged = if (append) state.suggestedArtists else fallback
                    state.copy(
                        suggestedArtists = merged,
                        isLoadingArtists = false,
                        isLoadingMoreArtists = false,
                        canLoadMoreArtists = false,
                        artistError = "Unable to refresh artist portraits right now. You can still select artists and continue."
                    )
                }
            }
        }
    }

    fun saveAndComplete(
        onCompleted: (List<MusicLanguage>, List<String>) -> Unit
    ) {
        viewModelScope.launch {
            val state = _uiState.value
            val validLanguages = state.selectedLanguages.distinct()
            if (validLanguages.size < MIN_REQUIRED_LANGUAGES) {
                return@launch
            }
            _uiState.update { it.copy(isSaving = true) }
            val scope = activeAccountScope()
            preferences.saveMusicOnboardingPreferences(
                languages = validLanguages.map { it.displayName },
                artists = state.selectedArtists,
                completed = true,
                accountScope = scope
            )
            homeFeedCacheManager.invalidatePersonalizedRecommendations()
            onCompleted(validLanguages, state.selectedArtists)
            _uiState.update {
                it.copy(
                    isSaving = false,
                    gateState = OnboardingGateState.COMPLETED
                )
            }
        }
    }

    /**
     * Step-2-only skip action: persists the mandatory >= 3 languages selected on Step 1 without
     * requiring artist choices and transitions immediately to HomeScreen.
     */
    fun skipArtistsAndComplete(onCompleted: (List<MusicLanguage>, List<String>) -> Unit) {
        viewModelScope.launch {
            val state = _uiState.value
            val validLanguages = state.selectedLanguages.distinct()
            if (validLanguages.size < MIN_REQUIRED_LANGUAGES) {
                return@launch
            }
            _uiState.update { it.copy(isSaving = true) }
            val scope = activeAccountScope()
            preferences.saveMusicOnboardingPreferences(
                languages = validLanguages.map { it.displayName },
                artists = emptyList(),
                completed = true,
                accountScope = scope
            )
            homeFeedCacheManager.invalidatePersonalizedRecommendations()
            onCompleted(validLanguages, emptyList())
            _uiState.update {
                it.copy(
                    selectedArtists = emptyList(),
                    isSaving = false,
                    gateState = OnboardingGateState.COMPLETED
                )
            }
        }
    }

    private suspend fun activeAccountScope(): String {
        val yt = runCatching { authRepository.userAccount.first() }.getOrNull()
        if (yt?.isLoggedIn == true) {
            return "yt_${ArtistIdentityNormalizer.canonicalKey((yt.email ?: "").ifBlank { yt.name }).ifBlank { "user" }}"
        }
        val sp = runCatching { spotifyAuthRepository.spotifyAccount.first() }.getOrNull()
        if (sp?.isLoggedIn == true) {
            return "sp_${ArtistIdentityNormalizer.canonicalKey(sp.name).ifBlank { "user" }}"
        }
        return "guest"
    }
}
