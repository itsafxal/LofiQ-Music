package com.lofiq.playback.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import com.lofiq.playback.service.LofiQMediaSessionService
import java.io.File
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C 
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.lofiq.core.common.AudioRoutingManager
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.PlaybackHistoryDao
import com.lofiq.core.database.dao.QueueSnapshotDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.PlaybackHistoryEntity
import com.lofiq.core.database.entities.QueueSnapshotEntity
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.data.repository.toDomain
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.*
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.resolver.cache.ResolutionCache
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.manager.ResolverManager
import com.lofiq.resolver.prefetch.PrefetchManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

@UnstableApi
@Singleton
class PlaybackEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val playerSlotA: ExoPlayer,
    @com.lofiq.di.PlaybackModule.FadePlayer private val playerSlotB: ExoPlayer,
    val audioRoutingManager: AudioRoutingManager,
    private val resolverManager: ResolverManager,
    private val resolutionCache: ResolutionCache,
    private val prefetchManager: PrefetchManager,
    private val youTubeMetadataProvider: com.lofiq.resolver.providers.youtube.YouTubeMetadataProvider? = null,
    private val songDao: SongDao,
    private val favoriteDao: FavoriteDao,
    private val historyDao: PlaybackHistoryDao,
    private val queueSnapshotDao: QueueSnapshotDao,
    private val preferences: LofiQPreferences,
    private val networkQualityMonitor: com.lofiq.core.common.NetworkQualityMonitor,
    private val lyricsRepository: com.lofiq.data.lyrics.LyricsRepository? = null,
    private val dispatchers: DispatcherProvider,
    val audioFocusManager: PlaybackAudioFocusManager = PlaybackAudioFocusManager(context, dispatchers, PlaybackDiagnosticLogger(context)),
    val wakeLockManager: PlaybackWakeLockManager = PlaybackWakeLockManager(context, PlaybackDiagnosticLogger(context)),
    val screenStateMonitor: ScreenStateMonitor = ScreenStateMonitor(context, PlaybackDiagnosticLogger(context)),
    val diagnosticLogger: PlaybackDiagnosticLogger = PlaybackDiagnosticLogger(context),
    val audioEffectsController: com.lofiq.feature.equalizer.AudioEffectsController = com.lofiq.feature.equalizer.AudioEffectsController(context),
    private val queueRecommendationEngine: QueueRecommendationEngine? = null,
    private val databaseHealthTracker: com.lofiq.core.database.safety.DatabaseHealthTracker? = null
) {
    companion object {
        const val PRELOAD_TARGET_MS = 10_000L
        const val MIN_CROSSFADE_WINDOW_MS = 1_500L
        const val GAPLESS_CUT_THRESHOLD_MS = 70L
        const val AUTOPLAY_TARGET_UPCOMING = 12
        const val AUTOPLAY_REPLENISH_THRESHOLD = 4
        const val MAX_RETAINED_HISTORY_ITEMS = 30
        const val MAX_RETAINED_REPEAT_SONGS = 50
        const val MAX_SESSION_EXCLUDED_KEYS = 320
        const val MAX_PREFETCHED_ARTWORK_URLS = 256
        const val MAX_AUDIO_TRACK_RETRIES = 2

        /**
         * Determines when early background preloading should begin on the secondary player.
         * Standard tracks preload at ~10 seconds; shorter tracks scale proportionally so
         * preparation still completes ahead of the transition window.
         */
        fun computePreloadTriggerMs(durationMs: Long, effectiveCrossfadeMs: Long): Long {
            if (durationMs <= 0L || durationMs >= 28_000L) return PRELOAD_TARGET_MS
            val headroom = (durationMs - effectiveCrossfadeMs).coerceAtLeast(4_000L)
            return minOf(PRELOAD_TARGET_MS, maxOf(2_000L, headroom / 2L))
        }

        /**
         * Calculates the effective crossfade window in milliseconds, enforcing short-track
         * protection and clean 0ms return when crossfade is disabled (gapless-only mode).
         */
        fun computeEffectiveCrossfadeMs(crossfadeSeconds: Int, durationMs: Long): Long {
            if (crossfadeSeconds <= 0 || durationMs <= 0L || durationMs < 3_000L) return 0L
            val candidate = minOf(crossfadeSeconds * 1000L, durationMs / 2L)
            return if (candidate >= MIN_CROSSFADE_WINDOW_MS) candidate else 0L
        }

        /** Equal-power outgoing gain curve: cos(t * pi / 2). */
        fun equalPowerOutGain(t: Float): Float {
            val clamped = t.coerceIn(0f, 1f)
            return kotlin.math.cos(clamped * kotlin.math.PI / 2.0).toFloat()
        }

        /** Equal-power incoming gain curve: sin(t * pi / 2). */
        fun equalPowerInGain(t: Float): Float {
            val clamped = t.coerceIn(0f, 1f)
            return kotlin.math.sin(clamped * kotlin.math.PI / 2.0).toFloat()
        }
    }

    private enum class SecondarySlotState {
        IDLE,
        RESOLVING,
        PREPARING,
        READY,
        FAILED
    }

    @Serializable
    private data class QueueSessionItemMeta(
        val orderIndex: Int,
        val tier: String = QueueItemTier.CONTEXT_TRACK.name,
        val originalIndex: Int = orderIndex,
        val addedAtMs: Long = 0L
    )

    @Serializable
    private data class QueueSessionSnapshot(
        val schemaVersion: Int = 1,
        val sourceType: String = QueueSourceType.SINGLE_SONG.name,
        val seedArtistName: String? = null,
        val lockedLanguageName: String? = null,
        val lockedMoodName: String? = null,
        val isSpecialContentSession: Boolean = false,
        val playedCanonicalKeys: List<String> = emptyList(),
        val removedCanonicalKeys: List<String> = emptyList(),
        val itemMeta: List<QueueSessionItemMeta> = emptyList()
    )

    private val sessionJson = Json { ignoreUnknownKeys = true }

    private val effectiveQueueEngine: QueueRecommendationEngine by lazy {
        queueRecommendationEngine ?: QueueRecommendationEngine(
            youTubeMetadataProvider = youTubeMetadataProvider,
            jioSaavnClient = null,
            preferences = preferences
        )
    }

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "Unhandled playback coroutine error: ${throwable.message}", throwable)
    }
    private val engineScope = CoroutineScope(SupervisorJob() + dispatchers.main + exceptionHandler)
    private val commandMutex = Mutex()

    private val mediaAudioAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
        .build()

    // Dual-player slot state: active slot owns audible playback & audio focus;
    // secondary slot prepares & buffers the next track silently at volume 0 and position 0.
    private var isSlotAActive: Boolean = true
    val activePlayer: ExoPlayer
        get() = if (isSlotAActive) playerSlotA else playerSlotB
    val secondaryPlayer: ExoPlayer
        get() = if (isSlotAActive) playerSlotB else playerSlotA

    // Backward-compatible accessor always pointing to whichever slot is active.
    val exoPlayer: ExoPlayer
        get() = activePlayer

    private val _activePlayerFlow = MutableStateFlow(playerSlotA)
    val activePlayerFlow: StateFlow<ExoPlayer> = _activePlayerFlow.asStateFlow()

    private val _playerState = MutableStateFlow(LofiQPlayerState())
    val playerState: StateFlow<LofiQPlayerState> = _playerState.asStateFlow()

    private val _smartRecommendations = MutableStateFlow<List<Song>>(emptyList())
    val smartRecommendations: StateFlow<List<Song>> = _smartRecommendations.asStateFlow()

    private val _isSmartAutoplay = MutableStateFlow(true)
    val isSmartAutoplay: StateFlow<Boolean> = _isSmartAutoplay.asStateFlow()

    private val _currentVibe = MutableStateFlow<VibeClassification?>(null)
    val currentVibe: StateFlow<VibeClassification?> = _currentVibe.asStateFlow()

    private val _currentLyrics = MutableStateFlow<com.lofiq.data.lyrics.model.Lyrics?>(null)
    val currentLyrics: StateFlow<com.lofiq.data.lyrics.model.Lyrics?> = _currentLyrics.asStateFlow()

    private val _isLyricsLoading = MutableStateFlow(false)
    val isLyricsLoading: StateFlow<Boolean> = _isLyricsLoading.asStateFlow()

    private val _lyricsTimingOffsetMs = MutableStateFlow(0L)
    val lyricsTimingOffsetMs: StateFlow<Long> = _lyricsTimingOffsetMs.asStateFlow()

    private val _lyricsTranslationNotice = MutableStateFlow<String?>(null)
    val lyricsTranslationNotice: StateFlow<String?> = _lyricsTranslationNotice.asStateFlow()

    private val _isTranslatingLyrics = MutableStateFlow(false)
    val isTranslatingLyrics: StateFlow<Boolean> = _isTranslatingLyrics.asStateFlow()

    private var originalUnTranslatedLyrics: com.lofiq.data.lyrics.model.Lyrics? = null
    private var lyricsTranslationJob: Job? = null

    private val currentQueue = mutableListOf<QueueItem>()
    private var currentIndex = -1
    private var isExplicitQueue = false
    private var activeQueueSourceType: QueueSourceType = QueueSourceType.SINGLE_SONG
    private var activeSeedArtistName: String? = null
    private var sessionSeedSong: Song? = null
    private var lockedSessionLanguage: com.lofiq.feature.home.discovery.MusicLanguage? = null
    private var lockedSessionMood: QueueMood = QueueMood.NEUTRAL
    private var sessionIsSpecialContent: Boolean = false
    private var sessionRefillIteration: Int = 0
    private val recentPlayedSessionSongs = ArrayDeque<Song>()
    private val sessionPlayedCanonicalKeys = LinkedHashSet<String>()
    private val sessionRemovedCanonicalKeys = LinkedHashSet<String>()
    private val dislikedSessionSongIds = mutableSetOf<String>()
    private var unshuffledUpcomingItems: List<QueueItem>? = null
    private var activeRecommendationRequestKey: String? = null
    private val prefetchedArtworkUrls = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    private var positionJob: Job? = null
    private var lyricsJob: Job? = null
    private var playbackJob: Job? = null
    private var preloadJob: Job? = null
    private var volumeFadeJob: Job? = null
    private var recommendationsJob: Job? = null
    private var artworkJob: Job? = null
    private var prefetchArtworkJob: Job? = null
    private var debouncedPersistJob: Job? = null
    private val pendingNavigationSeq = java.util.concurrent.atomic.AtomicLong(0L)

    // Playback Intent & Transition State Invariants
    @Volatile
    private var playbackIntent: PlaybackIntent = PlaybackIntent.USER_PAUSED

    @Volatile
    private var isHandoverInProgress: Boolean = false

    @Volatile
    private var activePlaybackStartEpochMs: Long = 0L

    // Isolated, high-frequency progress flow (polled only by seekbars, preventing parent UI recomposition)
    private val _playbackProgress = MutableStateFlow(PlaybackProgress())
    val playbackProgress: StateFlow<PlaybackProgress> = _playbackProgress.asStateFlow()

    // Dedicated stable flows for UI observers (HomeScreen, MainScreen, AmbientAppAtmosphere)
    private val _currentSongFlow = MutableStateFlow<Song?>(null)
    val currentSongFlow: StateFlow<Song?> = _currentSongFlow.asStateFlow()

    private val _isPlayingFlow = MutableStateFlow<Boolean>(false)
    val isPlayingFlow: StateFlow<Boolean> = _isPlayingFlow.asStateFlow()

    private val _isBufferingFlow = MutableStateFlow<Boolean>(false)
    val isBufferingFlow: StateFlow<Boolean> = _isBufferingFlow.asStateFlow()

    private val _currentTrackIdFlow = MutableStateFlow<String?>(null)
    val currentTrackIdFlow: StateFlow<String?> = _currentTrackIdFlow.asStateFlow()

    private val _playbackSessionGeneration = MutableStateFlow(0L)
    val playbackSessionGeneration: StateFlow<Long> = _playbackSessionGeneration.asStateFlow()

    private val _isWaitingForNetworkFlow = MutableStateFlow(false)
    val isWaitingForNetworkFlow: StateFlow<Boolean> = _isWaitingForNetworkFlow.asStateFlow()

    private val _offlineActionPrompt = MutableStateFlow<OfflinePlaybackPrompt?>(null)
    val offlineActionPrompt: StateFlow<OfflinePlaybackPrompt?> = _offlineActionPrompt.asStateFlow()

    data class StreamTelemetryHint(
        val songId: String,
        val providerId: String,
        val requestedQuality: String,
        val deliveredBitrateKbps: Int,
        val codec: String,
        val sampleRateHz: Int,
        val isBitrateEstimated: Boolean
    )

    private val streamTelemetryBySongId = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, StreamTelemetryHint>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, StreamTelemetryHint>?): Boolean =
                size > 24
        }
    )

    fun getStreamTelemetryHint(songId: String): StreamTelemetryHint? = streamTelemetryBySongId[songId]
    fun currentMasterVolumeScale(): Float = masterVolumeScale
    fun isSlotAActiveNow(): Boolean = isSlotAActive

    private val _playbackErrorFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val playbackErrorFlow: SharedFlow<String> = _playbackErrorFlow.asSharedFlow()

    @Volatile
    private var pendingNetworkRecovery: PendingPlaybackRecovery? = null
    private var networkRecoveryJob: Job? = null
    private var offlineBufferingWatchdogJob: Job? = null
    private var lastObservedTransport: com.lofiq.core.common.NetworkTransportType =
        com.lofiq.core.common.NetworkTransportType.NONE

    val connectivityState: StateFlow<com.lofiq.core.common.ConnectivityState>
        get() = networkQualityMonitor.connectivityState

    fun isOnlineNow(): Boolean {
        val token = runCatching { networkQualityMonitor.connectivityToken() }.getOrDefault("")
        if (token.isEmpty()) return true
        return token == com.lofiq.core.common.NetworkConnectivityStatus.ONLINE.name ||
            token == com.lofiq.core.common.NetworkConnectivityStatus.RECONNECTED.name
    }

    fun refreshConnectivityState(): com.lofiq.core.common.ConnectivityState =
        networkQualityMonitor.refreshConnectivityState()

    fun acknowledgeReconnectedNotice() {
        runCatching { networkQualityMonitor.acknowledgeReconnectedNotice() }
    }

    fun getPlaybackIntent(): PlaybackIntent = playbackIntent
    fun isHandoverInProgress(): Boolean = isHandoverInProgress

    @Volatile
    private var pausedBySystemAudioFocus: Boolean = false

    private var activePlaybackId: String = ""
    private var consecutiveFailures = 0
    private var currentSongRetryCount = 0
    private var currentNetworkRetryAttempt = 0
    private var activePlaybackFailedProvider: String? = null
    @Volatile
    private var retryBaselinePositionMs: Long = -1L
    private var audioTrackRetryCount = 0
    private var crossfadeSeconds: Int = 8
    private var userWifiAudioQuality: AudioQuality = AudioQuality.AUTO
    private var userMobileAudioQuality: AudioQuality = AudioQuality.AUTO
    private var masterVolumeScale: Float = 1.0f

    private fun preferredQualityForActiveTransport(): AudioQuality {
        val transport = runCatching { networkQualityMonitor.getActiveTransport() }
            .getOrDefault(com.lofiq.core.common.NetworkTransportType.NONE)
        return when (transport) {
            com.lofiq.core.common.NetworkTransportType.MOBILE_DATA -> userMobileAudioQuality
            else -> userWifiAudioQuality
        }
    }

    // Early Preload & Transition Coordination State
    private var preloadEpoch: Long = 0L
    private var secondarySlotState: SecondarySlotState = SecondarySlotState.IDLE
    private var secondarySong: Song? = null
    private var secondarySongId: String? = null
    private var secondaryPreparedMediaItem: MediaItem? = null
    private var secondaryArtworkBytes: ByteArray? = null
    private var inFlightPreloadSongId: String? = null
    private val failedPreloadForTrackIds = mutableSetOf<String>()
    private var lastBufferingWaitLogSongId: String? = null
    private var isTransitioning: Boolean = false
    private var isTransitionPaused: Boolean = false
    private var transitionTargetSongId: String? = null
    private var currentCrossfadeT: Float = 0f

    fun getMasterVolumeScale(): Float = masterVolumeScale

    fun setMasterVolumeScale(scale: Float) {
        masterVolumeScale = scale.coerceIn(0f, 1f)
        if (isTransitioning) {
            activePlayer.volume = (equalPowerOutGain(currentCrossfadeT) * masterVolumeScale).coerceIn(0f, 1f)
            secondaryPlayer.volume = (equalPowerInGain(currentCrossfadeT) * masterVolumeScale).coerceIn(0f, 1f)
        } else {
            activePlayer.volume = masterVolumeScale
        }
    }

    private fun invalidateSecondaryPreload(reason: String) {
        preloadEpoch++
        preloadJob?.cancel()
        preloadJob = null
        inFlightPreloadSongId = null
        wakeLockManager.releasePreloadWakeLock()
        if (secondarySongId != null || secondarySlotState != SecondarySlotState.IDLE) {
            LofiQLogger.i(LofiQLogger.Category.PREFETCH, "[PRELOAD] Invalidating secondary preload ($reason)")
        }
        secondarySlotState = SecondarySlotState.IDLE
        secondarySong = null
        secondarySongId = null
        secondaryPreparedMediaItem = null
        secondaryArtworkBytes = null
        lastBufferingWaitLogSongId = null
        val secSlotIdx = if (isSlotAActive) 1 else 0
        runCatching { audioEffectsController.onSlotTrackChanged(secSlotIdx, null) }
        runCatching {
            val sec = secondaryPlayer
            sec.volume = 0f
            sec.playWhenReady = false
            if (sec.playbackState != Player.STATE_IDLE || sec.mediaItemCount > 0) {
                sec.stop()
                sec.clearMediaItems()
            }
        }
    }

    private fun stopStaleActiveMediaIfMismatched(expectedSongId: String?) {
        val active = activePlayer
        val loadedId = active.currentMediaItem?.mediaId
        if (expectedSongId != null && loadedId == expectedSongId) return
        if (active.playbackState != Player.STATE_IDLE || active.mediaItemCount > 0 || active.isPlaying || active.playWhenReady) {
            runCatching {
                active.playWhenReady = false
                active.pause()
                active.stop()
                active.clearMediaItems()
            }
        }
    }

    private fun cancelFadeAndRestoreVolume(clearPreload: Boolean = false) {
        val hadActiveFade = volumeFadeJob?.isActive == true || isTransitioning
        volumeFadeJob?.cancel()
        volumeFadeJob = null
        isTransitioning = false
        isTransitionPaused = false
        transitionTargetSongId = null
        currentCrossfadeT = 0f

        if (hadActiveFade || clearPreload) {
            invalidateSecondaryPreload(if (clearPreload) "clearPreload" else "cancelledTransition")
        }

        if (activePlayer.volume != masterVolumeScale) {
            activePlayer.volume = masterVolumeScale
        }
        _playerState.update { it.copy(isCrossfading = false) }
    }

    private fun validateSecondaryPreloadTarget() {
        val nextSong = getNextSong()
        val stalePreloaded = secondarySongId != null && secondarySongId != nextSong?.id
        val staleInFlight = inFlightPreloadSongId != null && inFlightPreloadSongId != nextSong?.id
        if (stalePreloaded || staleInFlight) {
            if (isTransitioning && transitionTargetSongId != nextSong?.id) {
                cancelFadeAndRestoreVolume(clearPreload = true)
            } else {
                invalidateSecondaryPreload("queueTargetChanged")
            }
        }
    }

    private fun maybePreloadAfterQueueChange() {
        validateSecondaryPreloadTarget()
        val active = activePlayer
        val nextSong = getNextSong() ?: return
        if (!active.isPlaying || isTransitioning) return
        val rawDur = active.duration.coerceAtLeast(0L)
        val effectiveDur = if (rawDur > 0L) rawDur else (currentSong?.durationMs ?: 0L)
        val effFade = computeEffectiveCrossfadeMs(crossfadeSeconds, effectiveDur)
        val triggerMs = computePreloadTriggerMs(effectiveDur, effFade)
        if (active.currentPosition >= triggerMs &&
            secondarySongId != nextSong.id &&
            inFlightPreloadSongId != nextSong.id &&
            !failedPreloadForTrackIds.contains(nextSong.id)
        ) {
            preloadNextTrack()
        }
    }

    var sessionHandoverCallback: ((newPlayer: ExoPlayer) -> Unit)? = null

    init {
        screenStateMonitor.startMonitoring()
        audioRoutingManager.registerPlayer(playerSlotA)
        audioRoutingManager.registerPlayer(playerSlotB)
        attachSlotListener(playerSlotA, isSlotA = true)
        attachSlotListener(playerSlotB, isSlotA = false)
        runCatching {
            audioEffectsController.setActiveSlot(isSlotA = isSlotAActive, sessionId = playerSlotA.audioSessionId)
        }
        observePreferences()
        startPositionTracker()
        restoreSavedPlaybackSessionIfAvailable()

        audioFocusManager.onPausePlayback = {
            diagnosticLogger.logAudioFocus("INTERRUPT_PAUSE", "Transient audio focus lost -> pausing playback")
            engineScope.launch {
                commandMutex.withLock {
                    if (playbackIntent == PlaybackIntent.PLAY) {
                        pausedBySystemAudioFocus = true
                        pauseLocked(
                            targetIntent = PlaybackIntent.AUDIO_FOCUS_LOSS_TRANSIENT,
                            reason = "Transient audio focus loss"
                        )
                    } else {
                        pausedBySystemAudioFocus = false
                    }
                }
            }
        }
        audioFocusManager.onPermanentPausePlayback = {
            diagnosticLogger.logAudioFocus("INTERRUPT_PERMANENT_PAUSE", "Permanent focus loss / noisy output -> pausing permanently")
            engineScope.launch {
                commandMutex.withLock {
                    pausedBySystemAudioFocus = false
                    if (playbackIntent != PlaybackIntent.USER_STOPPED) {
                        pauseLocked(
                            targetIntent = PlaybackIntent.USER_PAUSED,
                            reason = "Permanent audio focus loss or output became noisy"
                        )
                    }
                }
            }
        }
        audioFocusManager.onResumePlayback = {
            diagnosticLogger.logAudioFocus("INTERRUPT_RESUME", "Focus regained -> checking focus-paused intent")
            engineScope.launch {
                commandMutex.withLock {
                    val shouldResumeAfterFocusLoss = pausedBySystemAudioFocus &&
                        playbackIntent == PlaybackIntent.AUDIO_FOCUS_LOSS_TRANSIENT
                    pausedBySystemAudioFocus = false
                    if (shouldResumeAfterFocusLoss) {
                        playLocked(reason = "Audio focus regained after transient loss")
                    }
                }
            }
        }
        audioFocusManager.onDuckVolume = { scale ->
            diagnosticLogger.logAudioFocus("INTERRUPT_DUCK", "Duck scale=$scale")
            setMasterVolumeScale(scale)
        }
    }

    private fun restoreSavedPlaybackSessionIfAvailable() {
        engineScope.launch(dispatchers.io) {
            val explicitlyStopped = preferences.wasExplicitlyStopped.first()
            if (explicitlyStopped) {
                diagnosticLogger.logServiceLifecycle("SESSION_RESTORE_SKIPPED", "User explicitly stopped playback previously")
                return@launch
            }
            val (snapshotEntities, persistedEntities) = runCatching {
                queueSnapshotDao.getSnapshotItems() to queueSnapshotDao.getPersistedQueue()
            }.onFailure { error ->
                databaseHealthTracker?.reportFailure(error)
                LofiQLogger.w(LofiQLogger.Category.DATABASE, "Skipped cold-boot queue restore due to DB state: ${error.message}")
            }.getOrNull() ?: return@launch
            if (snapshotEntities.isEmpty()) return@launch
            if (persistedEntities.isEmpty()) return@launch

            val domainSongs = persistedEntities.map { it.toDomain() }
            val songMap = domainSongs.associateBy { it.id }

            val currentSnapshotItem = snapshotEntities.firstOrNull { it.isCurrent } ?: snapshotEntities.firstOrNull()
            val targetSong = currentSnapshotItem?.let { songMap[it.songId] } ?: domainSongs.first()
            val targetIndex = snapshotEntities.indexOfFirst { it.songId == targetSong.id }.coerceAtLeast(0)

            val lastPosMs = preferences.lastPlayedPositionMs.first()
            val rawSessionJson = runCatching { preferences.queueSessionMetadataJson.first() }.getOrNull()
            val sessionMeta = rawSessionJson?.let { raw ->
                runCatching { sessionJson.decodeFromString<QueueSessionSnapshot>(raw) }.getOrNull()
            }

            withContext(dispatchers.main) {
                commandMutex.withLock {
                    if (currentQueue.isNotEmpty() || _playerState.value.currentSong != null) {
                        return@withLock
                    }
                    val restoredSource = sessionMeta?.sourceType?.let { name ->
                        runCatching { QueueSourceType.valueOf(name) }.getOrNull()
                    } ?: QueueSourceType.SINGLE_SONG
                    activeQueueSourceType = restoredSource
                    activeSeedArtistName = sessionMeta?.seedArtistName
                    sessionSeedSong = targetSong
                    sessionRefillIteration = 0
                    val persistedLockedLang = sessionMeta?.lockedLanguageName?.let { langName ->
                        QueueAdmissionGate.parseStructuredLanguage(langName)
                    }
                    lockedSessionLanguage = persistedLockedLang
                        ?: QueueAdmissionGate.extractSongLanguageEvidence(targetSong).language
                    lockedSessionMood = sessionMeta?.lockedMoodName?.let { moodName ->
                        runCatching { QueueMood.valueOf(moodName) }.getOrNull()
                    } ?: QueueRecommendationPlanner.detectMood(targetSong)
                    sessionIsSpecialContent = sessionMeta?.isSpecialContentSession == true ||
                        (QueueAdmissionGate.isExplicitSpecialContentSeed(targetSong) &&
                            restoredSource !in setOf(
                                QueueSourceType.PLAYLIST,
                                QueueSourceType.ALBUM,
                                QueueSourceType.DOWNLOADS,
                                QueueSourceType.LOCAL_MUSIC
                            ))
                    sessionPlayedCanonicalKeys.clear()
                    recentPlayedSessionSongs.clear()
                    sessionMeta?.playedCanonicalKeys?.forEach { if (it.isNotBlank()) sessionPlayedCanonicalKeys.add(it) }
                    recordPlayedTrackCanonicalKey(targetSong)
                    sessionRemovedCanonicalKeys.clear()
                    sessionMeta?.removedCanonicalKeys?.forEach { if (it.isNotBlank()) sessionRemovedCanonicalKeys.add(it) }
                    isExplicitQueue = restoredSource in setOf(
                        QueueSourceType.ALBUM,
                        QueueSourceType.PLAYLIST,
                        QueueSourceType.LIKED_SONGS,
                        QueueSourceType.DOWNLOADS,
                        QueueSourceType.LOCAL_MUSIC
                    )

                    val metaByOrder = sessionMeta?.itemMeta?.associateBy { it.orderIndex }.orEmpty()
                    currentQueue.clear()
                    var adjustedTargetIndex = 0
                    snapshotEntities.forEachIndexed { idx, item ->
                        val s = songMap[item.songId]
                        if (s != null) {
                            val itemMeta = metaByOrder[item.orderIndex] ?: metaByOrder[idx]
                            val restoredTier = itemMeta?.tier?.let { tierName ->
                                runCatching { QueueItemTier.valueOf(tierName) }.getOrNull()
                            } ?: QueueItemTier.CONTEXT_TRACK
                            val isCurrentItem = idx == targetIndex || item.songId == targetSong.id && currentQueue.none { it.isCurrent }

                            // Revalidate persisted AUTOPLAY_RECOMMENDATION entries before admitting into restored queue
                            if (!isCurrentItem && restoredTier == QueueItemTier.AUTOPLAY_RECOMMENDATION) {
                                val decision = QueueAdmissionGate.evaluateCandidate(
                                    candidate = s,
                                    seedSong = targetSong,
                                    lockedLanguage = lockedSessionLanguage,
                                    lockedMood = lockedSessionMood,
                                    sourceType = restoredSource,
                                    dislikedSongIds = dislikedSessionSongIds,
                                    isSpecialContentSession = sessionIsSpecialContent,
                                    sourceLabel = "snapshot_restore"
                                )
                                if (!decision.admitted || (sessionIsSpecialContent && !isCurrentItem)) {
                                    return@forEachIndexed
                                }
                            }

                            if (isCurrentItem) {
                                adjustedTargetIndex = currentQueue.size
                            }
                            currentQueue.add(
                                QueueItem(
                                    id = java.util.UUID.randomUUID().toString(),
                                    song = s,
                                    originalIndex = itemMeta?.originalIndex ?: idx,
                                    isCurrent = isCurrentItem,
                                    tier = restoredTier,
                                    addedAtMs = itemMeta?.addedAtMs ?: 0L
                                )
                            )
                        }
                    }
                    currentIndex = adjustedTargetIndex.coerceIn(0, (currentQueue.size - 1).coerceAtLeast(0))
                    playbackIntent = PlaybackIntent.USER_PAUSED
                    _playbackSessionGeneration.update { it + 1L }
                    _currentSongFlow.value = targetSong
                    _currentTrackIdFlow.value = targetSong.id
                    _isPlayingFlow.value = false
                    _playbackProgress.value = PlaybackProgress(lastPosMs, targetSong.durationMs, 0L)

                    _playerState.update {
                        it.copy(
                            currentSong = targetSong,
                            durationMs = targetSong.durationMs,
                            currentPositionMs = lastPosMs,
                            queue = currentQueue.map { q -> q.song },
                            queueItems = currentQueue.toList(),
                            currentQueueIndex = currentIndex,
                            isPlaying = false,
                            isBuffering = false,
                            isReady = true,
                            activeProviderId = targetSong.providerId,
                            playbackIntent = PlaybackIntent.USER_PAUSED,
                            queueSourceType = activeQueueSourceType,
                            isSmartAutoplayEnabled = _isSmartAutoplay.value
                        )
                    }
                    diagnosticLogger.logServiceLifecycle(
                        "SESSION_RESTORED_PAUSED",
                        "song='${targetSong.title}' pos=${lastPosMs}ms queueSize=${currentQueue.size}"
                    )
                    // Cold-boot warm-up: resolve only the paused restored track URL quietly into ResolutionCache
                    // (strictly without auto-playing) so tapping Play is near-instant.
                    if (!com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, targetSong) &&
                        isOnlineNow()
                    ) {
                        val quality = networkQualityMonitor.getEffectiveQuality(preferredQualityForActiveTransport())
                        prefetchManager.prefetchNextTracks(listOf(targetSong), quality)
                    }
                    LofiQLogger.i(
                        LofiQLogger.Category.PLAYBACK,
                        "[RESTORE] Restored paused playback session for '${targetSong.title}' at ${lastPosMs}ms (queue=${currentQueue.size})"
                    )
                }
            }
        }
    }

    private fun attachSlotListener(slotPlayer: ExoPlayer, isSlotA: Boolean) {
        slotPlayer.addListener(object : Player.Listener {
            private fun isFromActiveSlot(): Boolean = isSlotA == isSlotAActive

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                diagnosticLogger.logPlayWhenReadyChange(
                    slot = if (isSlotA) "A" else "B",
                    playWhenReady = playWhenReady,
                    reason = reason,
                    isActive = isFromActiveSlot()
                )
                if (isFromActiveSlot()) {
                    val expectedSongId = currentSong?.id
                    val isCurrentItemLoaded = expectedSongId == null || slotPlayer.currentMediaItem?.mediaId == expectedSongId
                    if (isCurrentItemLoaded) {
                        _isPlayingFlow.value = slotPlayer.isPlaying && playWhenReady
                        if (!playWhenReady && playbackIntent == PlaybackIntent.PLAY && !isTransitioning && !isHandoverInProgress) {
                            diagnosticLogger.logTermination(
                                PlaybackDiagnosticLogger.CATEGORY_UNEXPECTED_PLAYWHENREADY_FALSE,
                                "Active player unexpectedly cleared playWhenReady while intent was PLAY (reason=$reason)",
                                expectedSongId ?: ""
                            )
                            // Preserve intended playback continuity
                            slotPlayer.playWhenReady = true
                            if (slotPlayer.playbackState == Player.STATE_READY) {
                                slotPlayer.play()
                            }
                        }
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                diagnosticLogger.logPlayerState(
                    slot = if (isSlotA) "A" else "B",
                    state = if (isFromActiveSlot()) "ACTIVE_IS_PLAYING" else "SECONDARY_IS_PLAYING",
                    isPlaying = isPlaying,
                    playWhenReady = slotPlayer.playWhenReady,
                    posMs = slotPlayer.currentPosition,
                    durMs = slotPlayer.duration,
                    reason = "onIsPlayingChanged"
                )
                if (isFromActiveSlot()) {
                    val expectedSongId = currentSong?.id
                    val isCurrentItemLoaded = expectedSongId == null || slotPlayer.currentMediaItem?.mediaId == expectedSongId
                    if (isCurrentItemLoaded) {
                        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[MEDIA3][id=$activePlaybackId][slot=${if (isSlotA) "A" else "B"}] IS_PLAYING=$isPlaying")
                        _isPlayingFlow.value = isPlaying
                        updateState()
                    }
                } else if (isPlaying && !isTransitioning && !isHandoverInProgress) {
                    // Safety invariant: secondary player must never output audio before transition begins
                    LofiQLogger.w(LofiQLogger.Category.PREFETCH, "[SECONDARY_PLAYER] Guard triggered: pausing premature secondary playback")
                    runCatching {
                        slotPlayer.volume = 0f
                        slotPlayer.playWhenReady = false
                        slotPlayer.pause()
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> "UNKNOWN"
                }

                diagnosticLogger.logPlayerState(
                    slot = if (isSlotA) "A" else "B",
                    state = stateName,
                    isPlaying = slotPlayer.isPlaying,
                    playWhenReady = slotPlayer.playWhenReady,
                    posMs = slotPlayer.currentPosition,
                    durMs = slotPlayer.duration,
                    reason = "onPlaybackStateChanged(isFromActive=${isFromActiveSlot()})"
                )

                if (!isFromActiveSlot()) {
                    if (isHandoverInProgress) return
                    // Secondary slot readiness tracking
                    if (secondarySongId != null) {
                        when (playbackState) {
                            Player.STATE_BUFFERING -> {
                                if (secondarySlotState != SecondarySlotState.READY) {
                                    secondarySlotState = SecondarySlotState.PREPARING
                                }
                                LofiQLogger.d(
                                    LofiQLogger.Category.PREFETCH,
                                    "[SECONDARY_PLAYER] Buffering incoming '${secondarySong?.title}' buffered=${slotPlayer.bufferedPosition}ms"
                                )
                            }
                            Player.STATE_READY -> {
                                secondarySlotState = SecondarySlotState.READY
                                wakeLockManager.releasePreloadWakeLock()
                                // Ensure incoming stays silent and paused at 0 until transition starts
                                if (!isTransitioning && !isHandoverInProgress) {
                                    slotPlayer.volume = 0f
                                    slotPlayer.playWhenReady = false
                                    if (slotPlayer.isPlaying) slotPlayer.pause()
                                    if (slotPlayer.currentPosition > 50L) slotPlayer.seekTo(0L)
                                }
                                LofiQLogger.i(
                                    LofiQLogger.Category.PREFETCH,
                                    "[SECONDARY_PLAYER] READY: '${secondarySong?.title}' buffered=${slotPlayer.bufferedPosition}ms pos=${slotPlayer.currentPosition}ms vol=0%"
                                )
                            }
                            Player.STATE_ENDED -> {
                                if (!isTransitioning && !isHandoverInProgress) {
                                    LofiQLogger.w(LofiQLogger.Category.PREFETCH, "[SECONDARY_PLAYER] Ended unexpectedly during preload for '${secondarySong?.title}'")
                                }
                            }
                            Player.STATE_IDLE -> Unit
                        }
                    }
                    return
                }

                // Active primary slot state handling
                LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[MEDIA3][id=$activePlaybackId][slot=${if (isSlotA) "A" else "B"}] STATE=$stateName")
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        _playerState.update { it.copy(isBuffering = true) }
                        offlineBufferingWatchdogJob?.cancel()
                        val stalledSong = currentSong
                        val stalledGen = _playbackSessionGeneration.value
                        if (stalledSong != null &&
                            playbackIntent == PlaybackIntent.PLAY &&
                            !com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, stalledSong) &&
                            !isOnlineNow()
                        ) {
                            offlineBufferingWatchdogJob = engineScope.launch {
                                kotlinx.coroutines.delay(2_200L)
                                commandMutex.withLock {
                                    val active = activePlayer
                                    if (playbackIntent == PlaybackIntent.PLAY &&
                                        _playbackSessionGeneration.value == stalledGen &&
                                        currentSong?.id == stalledSong.id &&
                                        active.playbackState == Player.STATE_BUFFERING &&
                                        !isOnlineNow()
                                    ) {
                                        val savedPos = active.currentPosition.coerceAtLeast(0L)
                                        LofiQLogger.w(
                                            LofiQLogger.Category.PLAYBACK,
                                            "[PLAYBACK_RECOVERY] Buffered stream stalled offline for '${stalledSong.title}' at ${savedPos}ms -> pausing into waiting-for-network"
                                        )
                                        active.pause()
                                        enterWaitingForNetworkLocked(
                                            song = stalledSong,
                                            resumePositionMs = savedPos,
                                            retryAttempt = 0,
                                            statusMessage = "Waiting for internet connection…"
                                        )
                                    }
                                }
                            }
                        }
                    }
                    Player.STATE_READY -> {
                        val expectedSongId = currentSong?.id
                        val isCurrentItemLoaded = expectedSongId == null || slotPlayer.currentMediaItem?.mediaId == expectedSongId
                        if (!isCurrentItemLoaded) {
                            return
                        }
                        if (activePlaybackStartEpochMs > 0L) {
                            val elapsedMs = (System.currentTimeMillis() - activePlaybackStartEpochMs).coerceAtLeast(0L)
                            activePlaybackStartEpochMs = 0L
                            LofiQLogger.i(
                                LofiQLogger.Category.PLAYBACK,
                                "[PLAYBACK][id=$activePlaybackId] PLAY_REQUEST_TO_READY duration=${elapsedMs}ms"
                            )
                        }
                        offlineBufferingWatchdogJob?.cancel()
                        offlineBufferingWatchdogJob = null
                        consecutiveFailures = 0
                        if (retryBaselinePositionMs < 0L) {
                            currentSongRetryCount = 0
                            currentNetworkRetryAttempt = 0
                            activePlaybackFailedProvider = null
                        }
                        wakeLockManager.releasePlaybackWakeLock()
                        if (playbackIntent == PlaybackIntent.PLAY && !slotPlayer.isPlaying && slotPlayer.playWhenReady) {
                            slotPlayer.play()
                        }
                        _isWaitingForNetworkFlow.value = false
                        _playerState.update {
                            it.copy(
                                isBuffering = false,
                                isReady = true,
                                isWaitingForNetwork = false,
                                errorMessage = null,
                                activeAudioSessionId = slotPlayer.audioSessionId
                            )
                        }
                    }
                    Player.STATE_ENDED -> {
                        _playerState.update { it.copy(isBuffering = true, isPlaying = true) }
                        handleTrackEnded()
                    }
                    Player.STATE_IDLE -> {
                        _playerState.update { it.copy(isBuffering = false) }
                    }
                }
                updateState()
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                val errorCodeName = error.errorCodeName
                val errorCode = error.errorCode
                val causeMsg = error.cause?.message ?: "Unknown cause"
                val errorDetails = error.message ?: "Unknown error"

                if (!isFromActiveSlot()) {
                    val failedTitle = secondarySong?.title ?: "unknown"
                    val failedId = secondarySongId
                    LofiQLogger.w(
                        LofiQLogger.Category.PLAYBACK,
                        "[PLAYBACK_RECOVERY] [SECONDARY_PLAYER] Incoming preload decode/network error for '$failedTitle' (code=$errorCode $errorCodeName). Active track remains uninterrupted."
                    )
                    if (failedId != null) {
                        failedPreloadForTrackIds.add(failedId)
                    }
                    if (isTransitioning) {
                        cancelFadeAndRestoreVolume(clearPreload = true)
                    } else {
                        invalidateSecondaryPreload("secondaryPlayerError:$errorCodeName")
                    }
                    return
                }

                LofiQLogger.e(
                    LofiQLogger.Category.PLAYBACK,
                    "[PLAYBACK_RECOVERY] [MEDIA3][id=$activePlaybackId] ERROR: code=$errorCode ($errorCodeName), msg=$errorDetails, cause=$causeMsg",
                    error
                )

                // 1. AudioTrack sink failure (Bluetooth connection / routing / codec renegotiation)
                if (errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                    errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED) {
                    val curPos = slotPlayer.currentPosition.coerceAtLeast(0L)
                    val expectedGen = _playbackSessionGeneration.value
                    val expectedReqId = activePlaybackId
                    engineScope.launch {
                        commandMutex.withLock {
                            if (isSlotA != isSlotAActive ||
                                _playbackSessionGeneration.value != expectedGen ||
                                activePlaybackId != expectedReqId
                            ) {
                                return@withLock
                            }
                            if (audioTrackRetryCount < MAX_AUDIO_TRACK_RETRIES) {
                                audioTrackRetryCount++
                                LofiQLogger.w(
                                    LofiQLogger.Category.PLAYBACK,
                                    "[PLAYBACK_RECOVERY] AudioTrack output error (attempt $audioTrackRetryCount/$MAX_AUDIO_TRACK_RETRIES). Re-preparing active player at ${curPos}ms."
                                )
                                audioRoutingManager.applyPreferredDeviceToPlayer(slotPlayer)
                                slotPlayer.prepare()
                                if (curPos > 0) {
                                    slotPlayer.seekTo(curPos)
                                }
                                // Never force-resume playback if user paused or stopped in the meantime
                                if (playbackIntent == PlaybackIntent.PLAY) {
                                    slotPlayer.playWhenReady = true
                                    slotPlayer.play()
                                } else {
                                    slotPlayer.playWhenReady = false
                                }
                            } else {
                                LofiQLogger.e(
                                    LofiQLogger.Category.PLAYBACK,
                                    "[PLAYBACK_RECOVERY] AudioTrack output recovery exhausted ($MAX_AUDIO_TRACK_RETRIES attempts)."
                                )
                                pauseLocked(
                                    targetIntent = PlaybackIntent.USER_PAUSED,
                                    reason = "AudioTrack recovery retries exhausted"
                                )
                                _playerState.update {
                                    it.copy(
                                        isBuffering = false,
                                        isPlaying = false,
                                        errorMessage = "Audio output interrupted. Tap Play to retry."
                                    )
                                }
                                _playbackErrorFlow.tryEmit("Audio output interrupted. Tap Play to retry.")
                            }
                        }
                    }
                    return
                }

                val current = currentSong
                if (current != null) {
                    engineScope.launch(dispatchers.io) {
                        resolutionCache.invalidate("${current.id}_${current.quality.name}")
                    }
                }

                if (current != null && (current.providerId == "local" || current.id.startsWith("content://") || current.sourceUrl.startsWith("content://"))) {
                    engineScope.launch {
                        commandMutex.withLock {
                            if (currentIndex < currentQueue.size - 1) {
                                currentIndex++
                                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[PLAYBACK_RECOVERY] Advancing to next local track after error on '${current.title}'")
                                startPlaybackInternal(currentQueue[currentIndex].song, retryCount = 0)
                            } else {
                                wakeLockManager.releasePlaybackWakeLock()
                                playbackIntent = PlaybackIntent.USER_PAUSED
                                _isPlayingFlow.value = false
                                _playerState.update {
                                    it.copy(
                                        isBuffering = false,
                                        isPlaying = false,
                                        isReady = false,
                                        playbackIntent = PlaybackIntent.USER_PAUSED,
                                        errorMessage = "Playback failed for local file '${current.title}'"
                                    )
                                }
                            }
                        }
                    }
                    return
                }

                // 2. First attempt fallback provider stream resolution when online BEFORE waiting for network
                // (e.g., GoogleVideo HTTP 403/410 CDN rejection switches cleanly to JioSaavn instead of looping).
                val isCurrentOfflinePlayable = current != null &&
                    com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, current)
                val isOnlineValidated = isOnlineNow()
                val savedPos = slotPlayer.currentPosition.coerceAtLeast(0L)
                val isStuckAtSameHttpRejectionPos = currentSongRetryCount >= 1 &&
                    isHttpRejectionError(error) &&
                    retryBaselinePositionMs >= 0L &&
                    savedPos <= retryBaselinePositionMs + 1_000L

                if (isOnlineValidated && currentSongRetryCount < 2 && current != null && !isStuckAtSameHttpRejectionPos) {
                    currentSongRetryCount++
                    activePlaybackFailedProvider = current.providerId.takeIf { it.isNotBlank() }
                        ?: _playerState.value.activeProviderId
                    LofiQLogger.w(
                        LofiQLogger.Category.PLAYBACK,
                        "[PLAYBACK_RECOVERY] Retrying same track '${current.title}' with fallback stream at ${savedPos}ms (attempt=${currentSongRetryCount + 1}, failedProvider=$activePlaybackFailedProvider)"
                    )
                    engineScope.launch(dispatchers.io) {
                        resolutionCache.invalidate("${current.id}_${current.quality.name}")
                    }
                    startPlaybackInternal(
                        song = current,
                        retryCount = currentSongRetryCount,
                        initialSeekMs = savedPos,
                        networkRetryAttempt = currentNetworkRetryAttempt
                    )
                    return
                }

                // 3. Classify network-induced interruption when offline or after stream retries are exhausted.
                // Note: If internet IS validated and stream retries already failed with HTTP 403/410/404/401,
                // do not enter "Connection unstable. Reconnecting..." (which caused an endless reconnect loop).
                val isExhaustedHttpStatusRejection = isOnlineValidated && isHttpRejectionError(error)
                val shouldWaitForNetwork = current != null &&
                    !isExhaustedHttpStatusRejection &&
                    PlaybackNetworkRecoveryPolicy.shouldEnterWaitingForNetwork(
                        isTrackPlayableOffline = isCurrentOfflinePlayable,
                        isOnlineValidated = isOnlineValidated,
                        playbackIntent = playbackIntent,
                        error = error
                    )
                val canEnterBoundedOnlineWait = !isOnlineValidated ||
                    com.lofiq.core.common.BoundedNetworkRetryPolicy.canRetry(currentNetworkRetryAttempt)

                if (!isExhaustedHttpStatusRejection &&
                    (shouldWaitForNetwork || !isOnlineValidated) &&
                    current != null &&
                    !isCurrentOfflinePlayable &&
                    canEnterBoundedOnlineWait
                ) {
                    val savedPos = slotPlayer.currentPosition.coerceAtLeast(0L)
                    LofiQLogger.w(
                        LofiQLogger.Category.PLAYBACK,
                        "[PLAYBACK_RECOVERY] Network interruption during '${current.title}' at ${savedPos}ms (online=$isOnlineValidated, netAttempt=$currentNetworkRetryAttempt) -> waiting for connection"
                    )
                    engineScope.launch {
                        commandMutex.withLock {
                            enterWaitingForNetworkLocked(
                                song = current,
                                resumePositionMs = savedPos,
                                retryAttempt = if (!isOnlineValidated) 0 else currentNetworkRetryAttempt,
                                statusMessage = if (!isOnlineValidated) {
                                    "Waiting for internet connection…"
                                } else {
                                    "Connection unstable. Reconnecting…"
                                }
                            )
                        }
                    }
                    return
                }

                // 3. If current track retries are exhausted, advance to next track cleanly (capped by consecutiveFailures)
                engineScope.launch {
                    commandMutex.withLock {
                        consecutiveFailures++
                        if (currentIndex < currentQueue.size - 1 && consecutiveFailures <= 3) {
                            currentIndex++
                            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[PLAYBACK_RECOVERY] Advancing to next track after player error on '${current?.title}' (failures=$consecutiveFailures)")
                            startPlaybackInternal(currentQueue[currentIndex].song, retryCount = 0)
                            checkAndReplenishQueue()
                        } else if (_isSmartAutoplay.value && consecutiveFailures <= 3) {
                            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[PLAYBACK_RECOVERY] Fetching infinite track after player error (failures=$consecutiveFailures)")
                            fetchAndPlayNextInfiniteTrack(retryCount = 0)
                        } else {
                            wakeLockManager.releasePlaybackWakeLock()
                            playbackIntent = PlaybackIntent.USER_PAUSED
                            _isPlayingFlow.value = false
                            _isWaitingForNetworkFlow.value = false
                            _playerState.update {
                                it.copy(
                                    isBuffering = false,
                                    isPlaying = false,
                                    isReady = false,
                                    isWaitingForNetwork = false,
                                    playbackIntent = PlaybackIntent.USER_PAUSED,
                                    errorMessage = "Playback failed ($errorCodeName): $causeMsg"
                                )
                            }
                        }
                    }
                }
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                val slotIdx = if (isSlotA) 0 else 1
                runCatching { audioEffectsController.onSlotAudioSessionChanged(slotIdx, audioSessionId) }
                if (isFromActiveSlot() && audioSessionId != 0) {
                    _playerState.update { it.copy(activeAudioSessionId = audioSessionId) }
                }
            }

            override fun onMetadata(metadata: androidx.media3.common.Metadata) {
                val slotIdx = if (isSlotA) 0 else 1
                runCatching { audioEffectsController.onSlotMetadataReceived(slotIdx, metadata) }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                val slotIdx = if (isSlotA) 0 else 1
                val audioTracks = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO }
                for (group in audioTracks) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSelected(i)) {
                            val format = group.getTrackFormat(i)
                            runCatching { audioEffectsController.onSlotMetadataReceived(slotIdx, format.metadata) }
                            if (isFromActiveSlot()) {
                                LofiQLogger.i(
                                    LofiQLogger.Category.PLAYBACK,
                                    "[MEDIA3][id=$activePlaybackId] TRACK_SELECTED: mime=${format.sampleMimeType}, bitrate=${format.bitrate}, sampleRate=${format.sampleRate}, channels=${format.channelCount}"
                                )
                            }
                        }
                    }
                }
            }
        })
    }

    private fun observePreferences() {
        engineScope.launch {
            preferences.repeatMode.collect { mode ->
                _playerState.update { it.copy(repeatMode = mode) }
                // Both dual-player slots operate with single-item REPEAT_MODE_OFF internally;
                // PlaybackEngine controls queue wrapping & Repeat ONE deterministically across handovers.
                playerSlotA.repeatMode = Player.REPEAT_MODE_OFF
                playerSlotB.repeatMode = Player.REPEAT_MODE_OFF
                when (mode) {
                    PlaybackRepeatMode.OFF, PlaybackRepeatMode.ALL -> {
                        validateSecondaryPreloadTarget()
                        if (activePlayer.isPlaying && activePlayer.currentPosition >= PRELOAD_TARGET_MS) {
                            preloadNextTrack()
                        }
                    }
                    PlaybackRepeatMode.ONE -> {
                        if (isTransitioning) {
                            cancelFadeAndRestoreVolume(clearPreload = true)
                        } else {
                            invalidateSecondaryPreload("repeatOneEnabled")
                        }
                    }
                }
            }
        }
        engineScope.launch {
            preferences.shuffleEnabled.collect { isShuffle ->
                _playerState.update { it.copy(isShuffleEnabled = isShuffle) }
            }
        }
        engineScope.launch {
            runCatching {
                preferences.smartAutoplayEnabled.collect { enabled ->
                    _isSmartAutoplay.value = enabled
                    _playerState.update { it.copy(isSmartAutoplayEnabled = enabled) }
                }
            }
        }
        engineScope.launch {
            preferences.crossfadeDurationSec.collect { sec ->
                val clamped = sec.coerceIn(0, 12)
                if (crossfadeSeconds != clamped) {
                    crossfadeSeconds = clamped
                    LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[CROSSFADE] Updated crossfade duration to ${clamped}s")
                }
            }
        }
        engineScope.launch {
            preferences.wifiAudioQuality.collect { quality ->
                val previous = userWifiAudioQuality
                userWifiAudioQuality = quality
                if (previous != quality) {
                    val activeTransport = runCatching { networkQualityMonitor.getActiveTransport() }
                        .getOrDefault(com.lofiq.core.common.NetworkTransportType.NONE)
                    if (activeTransport != com.lofiq.core.common.NetworkTransportType.MOBILE_DATA) {
                        failedPreloadForTrackIds.clear()
                        invalidateSecondaryPreload("wifiAudioQualityChanged:$quality")
                        if (currentSong != null && (activePlayer.isPlaying || activePlayer.playWhenReady)) {
                            handleDynamicQualityChange(quality)
                        }
                    }
                }
            }
        }
        engineScope.launch {
            preferences.mobileAudioQuality.collect { quality ->
                val previous = userMobileAudioQuality
                userMobileAudioQuality = quality
                if (previous != quality) {
                    val activeTransport = runCatching { networkQualityMonitor.getActiveTransport() }
                        .getOrDefault(com.lofiq.core.common.NetworkTransportType.NONE)
                    if (activeTransport == com.lofiq.core.common.NetworkTransportType.MOBILE_DATA) {
                        failedPreloadForTrackIds.clear()
                        invalidateSecondaryPreload("mobileAudioQualityChanged:$quality")
                        if (currentSong != null && (activePlayer.isPlaying || activePlayer.playWhenReady)) {
                            handleDynamicQualityChange(quality)
                        }
                    }
                }
            }
        }
        observeNetworkConnectivityRecovery()
    }

    private fun observeNetworkConnectivityRecovery() {
        val token = runCatching { networkQualityMonitor.connectivityToken() }.getOrDefault("")
        if (token.isEmpty()) return

        lastObservedTransport = runCatching { networkQualityMonitor.getActiveTransport() }
            .getOrDefault(com.lofiq.core.common.NetworkTransportType.NONE)

        engineScope.launch {
            networkQualityMonitor.connectivityState.collect { state ->
                if (!state.isOnlineAndValidated) {
                    // Never preemptively stop already buffered/playing audio on network loss;
                    // cancel any remote backoff timer until internet connectivity returns.
                    networkRecoveryJob?.cancel()
                    return@collect
                }

                // Clear pending offline action prompt and stale network error banners once online.
                _offlineActionPrompt.value = null
                if (PlaybackNetworkRecoveryPolicy.isNetworkRelatedErrorMessage(_playerState.value.errorMessage)) {
                    _playerState.update { it.copy(errorMessage = null) }
                }

                // Handle seamless transport switch (Wi-Fi <-> Mobile Data): keep current playing track uninterrupted;
                // only refresh upcoming preloaded stream at the active transport quality if needed.
                val previousTransport = lastObservedTransport
                lastObservedTransport = state.transport
                if (previousTransport != com.lofiq.core.common.NetworkTransportType.NONE &&
                    previousTransport != state.transport &&
                    activePlayer.isPlaying
                ) {
                    LofiQLogger.i(
                        LofiQLogger.Category.PLAYBACK,
                        "[NETWORK_SWITCH] Transport switched $previousTransport -> ${state.transport}; preserving active buffered stream & refreshing next preload"
                    )
                    failedPreloadForTrackIds.clear()
                    invalidateSecondaryPreload("transportSwitched:${state.transport}")
                    preloadNextTrack()
                }

                // Recover any stalled online stream automatically while preserving position & intent.
                retryPendingNetworkRecovery(forceImmediate = true)

                // Re-fetch missing lyrics if previous attempt occurred while offline
                val activeSong = currentSong
                val curLyrics = _currentLyrics.value
                if (activeSong != null &&
                    (curLyrics?.source == "Offline" ||
                        curLyrics?.status == com.lofiq.data.lyrics.model.LyricsLookupStatus.OFFLINE)
                ) {
                    fetchLyricsForSong(activeSong)
                }

                // Replenish queue smoothly once connectivity returns if Smart Autoplay is enabled
                if (activeSong != null && _isSmartAutoplay.value && !isLocalSessionOnly(activeSong)) {
                    engineScope.launch {
                        commandMutex.withLock {
                            checkAndReplenishQueueLocked()
                        }
                    }
                }
            }
        }
    }

    fun dismissOfflineActionPrompt() {
        _offlineActionPrompt.value = null
    }

    fun showOfflineFeaturePrompt(
        title: String = "No internet connection",
        message: String,
        onRetryOnline: (() -> Unit)? = null
    ) {
        _offlineActionPrompt.value = OfflinePlaybackPrompt(
            song = null,
            title = title,
            customMessage = message,
            retryCallback = onRetryOnline
        )
    }

    fun retryOfflineActionPrompt() {
        val prompt = _offlineActionPrompt.value ?: return
        val refreshed = runCatching { networkQualityMonitor.refreshConnectivityState() }.getOrNull()
        val isOnlineAfterRefresh = refreshed?.isOnlineAndValidated ?: isOnlineNow()
        val targetSong = prompt.song
        if (targetSong == null) {
            if (isOnlineAfterRefresh) {
                _offlineActionPrompt.value = null
                prompt.retryCallback?.invoke()
            }
            return
        }
        val playableNow = isOnlineAfterRefresh ||
            com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, targetSong)
        if (!playableNow) return

        _offlineActionPrompt.value = null
        val queue = prompt.pendingQueue
        if (!queue.isNullOrEmpty()) {
            playQueue(queue, prompt.pendingStartIndex)
        } else {
            playSong(targetSong)
        }
    }

    fun retryPendingNetworkRecovery(forceImmediate: Boolean = true) {
        engineScope.launch {
            commandMutex.withLock {
                val pending = pendingNetworkRecovery ?: return@withLock
                val isOnlineValidated = isOnlineNow()
                val shouldRecover = PlaybackNetworkRecoveryPolicy.shouldAutoRecover(
                    pending = pending,
                    currentIntent = playbackIntent,
                    currentSongId = currentSong?.id,
                    currentSessionGeneration = _playbackSessionGeneration.value,
                    isOnlineValidated = isOnlineValidated,
                    isCurrentlyPlaying = activePlayer.isPlaying
                )
                if (!shouldRecover) {
                    return@withLock
                }

                if (!forceImmediate && pending.retryAttempt > 0) {
                    return@withLock
                }

                val nextNetworkAttempt = pending.retryAttempt + 1
                networkRecoveryJob?.cancel()
                pendingNetworkRecovery = null
                _isWaitingForNetworkFlow.value = false
                LofiQLogger.i(
                    LofiQLogger.Category.PLAYBACK,
                    "[PLAYBACK_RECOVERY] Restoring '${pending.song.title}' from ${pending.resumePositionMs}ms on validated internet (netAttempt=$nextNetworkAttempt)"
                )
                engineScope.launch(dispatchers.io) {
                    resolutionCache.invalidate("${pending.song.id}_${pending.song.quality.name}")
                }
                startPlaybackInternal(
                    song = pending.song,
                    retryCount = currentSongRetryCount,
                    initialSeekMs = pending.resumePositionMs,
                    networkRetryAttempt = nextNetworkAttempt
                )
            }
        }
    }

    private fun enterWaitingForNetworkLocked(
        song: Song,
        resumePositionMs: Long,
        retryAttempt: Int,
        statusMessage: String = "Waiting for internet connection…"
    ) {
        if (playbackIntent != PlaybackIntent.PLAY) return
        val nextAttempt = retryAttempt.coerceAtLeast(0)
        pendingNetworkRecovery = PendingPlaybackRecovery(
            song = song,
            resumePositionMs = resumePositionMs.coerceAtLeast(0L),
            sessionGeneration = _playbackSessionGeneration.value,
            retryAttempt = nextAttempt
        )
        _isWaitingForNetworkFlow.value = true
        _isPlayingFlow.value = false
        wakeLockManager.releasePlaybackWakeLock()

        _playerState.update {
            it.copy(
                currentSong = song,
                isPlaying = false,
                isBuffering = false,
                isReady = false,
                isWaitingForNetwork = true,
                currentPositionMs = resumePositionMs.coerceAtLeast(0L),
                playbackIntent = PlaybackIntent.PLAY,
                errorMessage = statusMessage
            )
        }

        networkRecoveryJob?.cancel()
        // If OS still reports validated connectivity (transient CDN failure), schedule one bounded backoff retry;
        // if offline/unvalidated, wait silently for ConnectivityManager restoration callback (zero polling loops).
        if (isOnlineNow() &&
            com.lofiq.core.common.BoundedNetworkRetryPolicy.canRetry(nextAttempt)
        ) {
            networkRecoveryJob = engineScope.launch {
                com.lofiq.core.common.BoundedNetworkRetryPolicy.awaitBackoff(nextAttempt)
                retryPendingNetworkRecovery(forceImmediate = true)
            }
        }
    }

    private fun clearPendingNetworkRecoveryLocked() {
        offlineBufferingWatchdogJob?.cancel()
        offlineBufferingWatchdogJob = null
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        pendingNetworkRecovery = null
        _isWaitingForNetworkFlow.value = false
    }

    private fun handleDynamicQualityChange(newQuality: AudioQuality) {
        val song = currentSong ?: return
        val isLocalDeviceTrack = song.providerId == "local" ||
                song.id.startsWith("content://") ||
                song.id.startsWith("file://") ||
                song.sourceUrl.startsWith("content://") ||
                song.sourceUrl.startsWith("file://")
        if (isLocalDeviceTrack) return

        val currentPos = activePlayer.currentPosition.coerceAtLeast(0L)
        val expectedGen = _playbackSessionGeneration.value
        val targetSongId = song.id
        val effectiveQuality = networkQualityMonitor.getEffectiveQuality(newQuality)

        LofiQLogger.i(
            LofiQLogger.Category.PLAYBACK,
            "[QUALITY_SWITCH] Switching active playback stream to $newQuality (effective=$effectiveQuality) at ${currentPos}ms"
        )

        cancelFadeAndRestoreVolume(clearPreload = true)

        engineScope.launch {
            try {
                val (mediaItem, provider) = resolveMediaItemForSong(
                    song = song,
                    qualityOverride = effectiveQuality
                )
                commandMutex.withLock {
                    if (!isActive ||
                        _playbackSessionGeneration.value != expectedGen ||
                        currentSong?.id != targetSongId ||
                        playbackIntent == PlaybackIntent.USER_STOPPED
                    ) {
                        return@withLock
                    }
                    val active = activePlayer
                    val shouldResume = playbackIntent == PlaybackIntent.PLAY
                    audioRoutingManager.applyPreferredDeviceToPlayer(active)
                    active.setMediaItem(mediaItem, currentPos)
                    active.prepare()
                    active.volume = masterVolumeScale
                    active.playWhenReady = shouldResume
                    if (shouldResume) {
                        active.play()
                    } else {
                        active.pause()
                    }
                    _isPlayingFlow.value = active.isPlaying && shouldResume
                    _playerState.update {
                        it.copy(
                            currentPositionMs = currentPos,
                            activeProviderId = provider,
                            activeAudioSessionId = active.audioSessionId,
                            isPlaying = active.isPlaying && shouldResume
                        )
                    }
                }
                if (currentPos >= PRELOAD_TARGET_MS && playbackIntent == PlaybackIntent.PLAY) {
                    preloadNextTrack()
                }
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[QUALITY_SWITCH] Failed to reload stream in new quality: ${e.message}")
            }
        }
    }

    private fun startPositionTracker() {
        positionJob?.cancel()
        positionJob = engineScope.launch {
            var lastPrefetchedTrackId: String? = null
            var hasPrefetchedUpcomingForCurrentTrack = false
            var hasPrefetchedNearEndForCurrentTrack = false

            while (isActive) {
                var trackerDelay = 200L
                runCatching {
                    val active = activePlayer
                    val current = currentSong
                    val isCurrentInPlayer = current != null && active.currentMediaItem?.mediaId == current.id
                    if (active.isPlaying && isCurrentInPlayer) {
                        val pos = active.currentPosition.coerceAtLeast(0L)
                        val rawExoDur = active.duration.coerceAtLeast(0L)
                        val songDur = currentSong?.durationMs ?: 0L
                        val effectiveDur = when {
                            rawExoDur > 0L -> rawExoDur
                            songDur > 0L -> songDur
                            else -> 0L
                        }
                        val buffered = active.bufferedPosition.coerceAtLeast(0L)

                        // 1. Isolated high-frequency playback progress (used exclusively by seekbar, time labels & lyrics)
                        _playbackProgress.value = PlaybackProgress(pos, effectiveDur, buffered)

                        // 2. Coarse, low-frequency update for monolithic playerState to prevent whole-screen recomposition churn
                        val currentSt = _playerState.value
                        val shouldUpdateState = (effectiveDur > 0 && effectiveDur != currentSt.durationMs) ||
                            (active.audioSessionId != 0 && active.audioSessionId != currentSt.activeAudioSessionId) ||
                            (Math.abs(pos - currentSt.currentPositionMs) >= 5000L)

                        if (shouldUpdateState) {
                            _playerState.update {
                                it.copy(
                                    currentPositionMs = pos,
                                    durationMs = if (effectiveDur > 0) effectiveDur else it.durationMs,
                                    bufferedPositionMs = buffered,
                                    activeAudioSessionId = if (active.audioSessionId != 0) active.audioSessionId else it.activeAudioSessionId
                                )
                            }
                        }

                        val effectiveCrossfadeMs = computeEffectiveCrossfadeMs(crossfadeSeconds, effectiveDur)
                        val preloadTriggerMs = computePreloadTriggerMs(effectiveDur, effectiveCrossfadeMs)

                        // Reset error-recovery counters ONLY after active playback genuinely advances 5s+ past failure point
                        val baselinePos = retryBaselinePositionMs
                        if (baselinePos >= 0L && pos >= baselinePos + 5_000L) {
                            retryBaselinePositionMs = -1L
                            currentSongRetryCount = 0
                            currentNetworkRetryAttempt = 0
                            activePlaybackFailedProvider = null
                        }

                        // Reset per-track prefetch flags upon track change
                        val curTrackId = currentSong?.id
                        if (lastPrefetchedTrackId != curTrackId) {
                            lastPrefetchedTrackId = curTrackId
                            hasPrefetchedUpcomingForCurrentTrack = false
                            hasPrefetchedNearEndForCurrentTrack = false
                        }

                        // Stage 1: Early Preloading at ~10 seconds into active playback (both Crossfade & Gapless-Only)
                        if (!isTransitioning && pos >= preloadTriggerMs) {
                            val nextSong = getNextSong()
                            if (nextSong != null &&
                                secondarySongId != nextSong.id &&
                                inFlightPreloadSongId != nextSong.id &&
                                !failedPreloadForTrackIds.contains(nextSong.id)
                            ) {
                                LofiQLogger.i(
                                    LofiQLogger.Category.PREFETCH,
                                    "[PRELOAD] Reached ${pos}ms (trigger=${preloadTriggerMs}ms) -> preparing next track '${nextSong.title}' asynchronously on secondary slot"
                                )
                                preloadNextTrack()
                            }
                        }

                        // Stage 2: Initial upcoming prefetch & queue replenish at 10s (EXACTLY ONCE per track)
                        if (pos >= PRELOAD_TARGET_MS && !hasPrefetchedUpcomingForCurrentTrack) {
                            hasPrefetchedUpcomingForCurrentTrack = true
                            triggerUpcomingPrefetch()
                            checkAndReplenishQueue()
                        }

                        // Stage 3: Secondary prefetch check as track approaches end (<45s remaining, EXACTLY ONCE per track)
                        if (effectiveDur > 0L && (effectiveDur - pos) <= 45_000L && !hasPrefetchedNearEndForCurrentTrack) {
                            hasPrefetchedNearEndForCurrentTrack = true
                            triggerUpcomingPrefetch()
                            checkAndReplenishQueue()
                        }

                        // Stage 2: Crossfade or Gapless Zero-Overlap Transition Window
                        if (!isTransitioning && effectiveDur > 0L && pos >= 2_000L) {
                            val remainingMs = (effectiveDur - pos).coerceAtLeast(0L)
                            val nextSong = getNextSong()
                            val isNextPrepared = nextSong != null &&
                                secondarySongId == nextSong.id &&
                                (secondaryPlayer.playbackState == Player.STATE_READY || secondarySlotState == SecondarySlotState.READY)

                            if (effectiveCrossfadeMs > 0L) {
                                // High-precision polling as we approach the crossfade start boundary
                                if (remainingMs in (effectiveCrossfadeMs - 400L)..(effectiveCrossfadeMs + 2_500L)) {
                                    trackerDelay = 40L
                                }

                                if (remainingMs <= effectiveCrossfadeMs && nextSong != null) {
                                    if (isNextPrepared) {
                                        startDualPlayerCrossfade(
                                            fadeDurationMs = effectiveCrossfadeMs,
                                            targetSong = nextSong
                                        )
                                    } else {
                                        // Secondary player is still resolving or buffering; keep Song A uninterrupted
                                        if (lastBufferingWaitLogSongId != nextSong.id) {
                                            lastBufferingWaitLogSongId = nextSong.id
                                            LofiQLogger.w(
                                                LofiQLogger.Category.PLAYBACK,
                                                "[CROSSFADE] Waiting for incoming '${nextSong.title}' buffer readiness (state=$secondarySlotState, rem=${remainingMs}ms) without interrupting '${currentSong?.title}'"
                                            )
                                        }
                                        if (secondarySongId != nextSong.id && inFlightPreloadSongId != nextSong.id && !failedPreloadForTrackIds.contains(nextSong.id)) {
                                            preloadNextTrack()
                                        }
                                    }
                                }
                            } else {
                                // Crossfade == 0: True Gapless Zero-Overlap Playback
                                if (remainingMs <= 1_000L) {
                                    trackerDelay = 35L
                                }
                                if (remainingMs <= GAPLESS_CUT_THRESHOLD_MS && isNextPrepared && nextSong != null) {
                                    triggerGaplessZeroOverlapCut(nextSong)
                                }
                            }
                        }

                        if (!isTransitioning && active.volume != masterVolumeScale) {
                            active.volume = masterVolumeScale
                        }
                    }
                }
                delay(trackerDelay)
            }
        }
    }

    private fun startDualPlayerCrossfade(fadeDurationMs: Long, targetSong: Song) {
        if (isTransitioning || playbackIntent != PlaybackIntent.PLAY) return
        val outgoing = activePlayer
        val incoming = secondaryPlayer
        if (secondarySongId != targetSong.id || incoming.mediaItemCount == 0 || incoming.playbackState != Player.STATE_READY) {
            return
        }

        val fadeSessionGen = _playbackSessionGeneration.value
        isTransitioning = true
        isTransitionPaused = false
        transitionTargetSongId = targetSong.id
        currentCrossfadeT = 0f
        _playerState.update { it.copy(isCrossfading = true) }

        // Acquire transition WakeLock so CPU does not sleep during screen-off crossfade overlap
        wakeLockManager.acquireTransitionWakeLock(fadeDurationMs + 10_000L)

        val outgoingTitle = currentSong?.title ?: "Unknown"
        diagnosticLogger.logCrossfade(
            event = "START",
            outTrack = outgoingTitle,
            inTrack = targetSong.title,
            details = "fade=${fadeDurationMs}ms, outSlot=${if (isSlotAActive) "A" else "B"}, inSlot=${if (isSlotAActive) "B" else "A"}"
        )
        LofiQLogger.i(
            LofiQLogger.Category.PLAYBACK,
            "[CROSSFADE] Starting equal-power dual-player overlap: out='$outgoingTitle' (slot=${if (isSlotAActive) "A" else "B"}, pos=${outgoing.currentPosition}ms) -> in='${targetSong.title}' (slot=${if (isSlotAActive) "B" else "A"}, buffered=${incoming.bufferedPosition}ms, fade=${fadeDurationMs}ms)"
        )

        volumeFadeJob?.cancel()
        volumeFadeJob = engineScope.launch {
            try {
                // Keep output routing synchronized on incoming player slot prior to audible ramp
                audioRoutingManager.applyPreferredDeviceToPlayer(incoming)

                // Start incoming player silently from position 0 while leaving outgoing untouched
                if (incoming.currentPosition > 50L) {
                    incoming.seekTo(0L)
                }
                incoming.volume = 0.0f
                incoming.playWhenReady = true
                incoming.play()

                val tickMs = 40L
                var elapsedMs = 0L
                var acceleratedFade = false

                while (isActive && elapsedMs < fadeDurationMs) {
                    delay(tickMs)
                    if (_playbackSessionGeneration.value != fadeSessionGen || playbackIntent == PlaybackIntent.USER_STOPPED) {
                        wakeLockManager.releaseTransitionWakeLock()
                        return@launch
                    }

                    // Respect pause/resume smoothly mid-crossfade (never advance or hand over while paused)
                    if (isTransitionPaused || playbackIntent != PlaybackIntent.PLAY || (!outgoing.isPlaying && !incoming.isPlaying && !outgoing.playWhenReady)) {
                        continue
                    }

                    // If outgoing reached natural end slightly before fade finished, finish incoming ramp smoothly over ~120ms
                    if (!acceleratedFade && (outgoing.playbackState == Player.STATE_ENDED || outgoing.playbackState == Player.STATE_IDLE)) {
                        acceleratedFade = true
                        elapsedMs = maxOf(elapsedMs, fadeDurationMs - 120L)
                    } else {
                        elapsedMs += tickMs
                    }

                    val t = (elapsedMs.toFloat() / fadeDurationMs.toFloat()).coerceIn(0.0f, 1.0f)
                    currentCrossfadeT = t

                    if (elapsedMs % 1000L < tickMs) {
                        diagnosticLogger.logCrossfade(
                            event = "PROGRESS",
                            outTrack = outgoingTitle,
                            inTrack = targetSong.title,
                            progressPercent = (t * 100).toInt()
                        )
                    }

                    val outVol = (equalPowerOutGain(t) * masterVolumeScale).coerceIn(0f, 1f)
                    val inVol = (equalPowerInGain(t) * masterVolumeScale).coerceIn(0f, 1f)

                    if (outgoing.playbackState != Player.STATE_IDLE) {
                        outgoing.volume = outVol
                    }
                    incoming.volume = inVol
                }

                // Wait safely if paused right at completion boundary before atomic handover
                while (isActive && (isTransitionPaused || playbackIntent != PlaybackIntent.PLAY)) {
                    if (_playbackSessionGeneration.value != fadeSessionGen || playbackIntent == PlaybackIntent.USER_STOPPED) {
                        wakeLockManager.releaseTransitionWakeLock()
                        return@launch
                    }
                    delay(80L)
                }

                if (_playbackSessionGeneration.value != fadeSessionGen || playbackIntent != PlaybackIntent.PLAY) {
                    wakeLockManager.releaseTransitionWakeLock()
                    return@launch
                }

                // Ensure incoming is genuinely playing before handover
                if (!incoming.isPlaying && incoming.playbackState == Player.STATE_READY) {
                    incoming.playWhenReady = true
                    incoming.play()
                }
                incoming.volume = masterVolumeScale
                outgoing.volume = 0f

                diagnosticLogger.logCrossfade("RAMP_100", outgoingTitle, targetSong.title)
                LofiQLogger.i(
                    LofiQLogger.Category.PLAYBACK,
                    "[CROSSFADE] Volume ramp reached 100% for '${targetSong.title}' -> performing atomic handover"
                )
                performPlayerHandover(expectedIncomingSong = targetSong, isGapless = false, expectedSessionGen = fadeSessionGen)
            } catch (e: CancellationException) {
                wakeLockManager.releaseTransitionWakeLock()
                throw e
            } catch (e: Exception) {
                diagnosticLogger.logError("CROSSFADE_ERROR", "Transition error: ${e.message}", e)
                LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[PLAYBACK_RECOVERY] [CROSSFADE] Transition error: ${e.message}", e)
                wakeLockManager.releaseTransitionWakeLock()
                cancelFadeAndRestoreVolume(clearPreload = false)
            }
        }
    }

    private fun triggerGaplessZeroOverlapCut(targetSong: Song) {
        if (isTransitioning || playbackIntent != PlaybackIntent.PLAY) return
        val incoming = secondaryPlayer
        if (secondarySongId != targetSong.id || incoming.mediaItemCount == 0 || incoming.playbackState != Player.STATE_READY) {
            return
        }

        val fadeSessionGen = _playbackSessionGeneration.value
        isTransitioning = true
        transitionTargetSongId = targetSong.id
        wakeLockManager.acquireTransitionWakeLock(15_000L)
        diagnosticLogger.logCrossfade("GAPLESS_START", currentSong?.title ?: "Unknown", targetSong.title)
        LofiQLogger.i(
            LofiQLogger.Category.PLAYBACK,
            "[GAPLESS] Zero-overlap handover triggered: '${currentSong?.title}' -> '${targetSong.title}' (buffered=${incoming.bufferedPosition}ms)"
        )

        volumeFadeJob?.cancel()
        volumeFadeJob = engineScope.launch {
            commandMutex.withLock {
                if (!isActive ||
                    _playbackSessionGeneration.value != fadeSessionGen ||
                    playbackIntent != PlaybackIntent.PLAY ||
                    secondarySongId != targetSong.id ||
                    secondaryPlayer.mediaItemCount == 0 ||
                    secondaryPlayer.playbackState != Player.STATE_READY
                ) {
                    wakeLockManager.releaseTransitionWakeLock()
                    cancelFadeAndRestoreVolume(clearPreload = false)
                    return@withLock
                }
                val targetIncoming = secondaryPlayer
                audioRoutingManager.applyPreferredDeviceToPlayer(targetIncoming)
                if (targetIncoming.currentPosition > 50L) {
                    targetIncoming.seekTo(0L)
                }
                targetIncoming.volume = masterVolumeScale
                targetIncoming.playWhenReady = true
                targetIncoming.play()
                performPlayerHandoverLocked(expectedIncomingSong = targetSong, isGapless = true)
            }
        }
    }

    private suspend fun performPlayerHandover(
        expectedIncomingSong: Song,
        isGapless: Boolean,
        expectedSessionGen: Long? = null
    ) {
        commandMutex.withLock {
            if (expectedSessionGen != null && _playbackSessionGeneration.value != expectedSessionGen) {
                LofiQLogger.i(
                    LofiQLogger.Category.PLAYBACK,
                    "[PLAYER_HANDOVER] Ignored stale handover for '${expectedIncomingSong.title}' (expectedGen=$expectedSessionGen, curGen=${_playbackSessionGeneration.value})"
                )
                wakeLockManager.releaseTransitionWakeLock()
                return@withLock
            }
            if (playbackIntent != PlaybackIntent.PLAY && !isGapless) {
                LofiQLogger.i(
                    LofiQLogger.Category.PLAYBACK,
                    "[PLAYER_HANDOVER] Deferred handover because playbackIntent=$playbackIntent"
                )
                wakeLockManager.releaseTransitionWakeLock()
                return@withLock
            }
            performPlayerHandoverLocked(expectedIncomingSong, isGapless)
        }
    }

    private suspend fun performPlayerHandoverLocked(expectedIncomingSong: Song, isGapless: Boolean) {
        val oldPrimary = activePlayer
        val newPrimary = secondaryPlayer

        if (secondarySongId != expectedIncomingSong.id || newPrimary.mediaItemCount == 0) {
            diagnosticLogger.logTermination(
                PlaybackDiagnosticLogger.CATEGORY_HANDOVER_FAILURE,
                "Handover aborted: incoming mismatch for '${expectedIncomingSong.title}'",
                expectedIncomingSong.id
            )
            diagnosticLogger.logHandover("ABORTED", if (isSlotAActive) "B" else "A", expectedIncomingSong.title, "incoming mismatch")
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[PLAYBACK_RECOVERY] [PLAYER_HANDOVER] Handover aborted: incoming mismatch for '${expectedIncomingSong.title}'")
            cancelFadeAndRestoreVolume(clearPreload = true)
            wakeLockManager.releaseTransitionWakeLock()
            return
        }

        isHandoverInProgress = true
        try {
            val incomingArtwork = secondaryArtworkBytes
            val incomingMediaItem = secondaryPreparedMediaItem

            diagnosticLogger.logHandover(
                "START",
                promotedSlot = if (isSlotAActive) "B" else "A",
                incomingTrack = expectedIncomingSong.title,
                details = "isGapless=$isGapless"
            )

            // 1. Atomic slot promotion FIRST so slot listeners treat newPrimary as ACTIVE immediately
            isSlotAActive = !isSlotAActive
            _activePlayerFlow.value = newPrimary

            // 2. Synchronously promote incoming player to MediaSession BEFORE stopping outgoing player!
            // This guarantees MediaSession & MediaSessionService never see a stopped/idle session player, preventing
            // stopForeground(false) from ever dropping the service to background during screen-off handover.
            sessionHandoverCallback?.invoke(newPrimary)
            runCatching { audioEffectsController.setActiveSlot(isSlotA = isSlotAActive, sessionId = newPrimary.audioSessionId) }
            diagnosticLogger.logHandover(
                "SESSION_PLAYER_PROMOTED",
                promotedSlot = if (isSlotAActive) "A" else "B",
                incomingTrack = expectedIncomingSong.title,
                details = "activePlaybackId=$activePlaybackId"
            )

            // 3. Ensure AudioFocus is continuously held by LofiQ at the application level
            audioFocusManager.ensureAudioFocus()

            // 4. Preserve user-selected output routing and audible state on incoming primary player
            audioRoutingManager.applyPreferredDeviceToPlayer(newPrimary)
            newPrimary.volume = masterVolumeScale
            val shouldPlay = (playbackIntent == PlaybackIntent.PLAY)
            newPrimary.playWhenReady = shouldPlay
            if (shouldPlay && !newPrimary.isPlaying && newPrimary.playbackState == Player.STATE_READY) {
                newPrimary.play()
            }

            // 5. Silence and release old primary media resources so it becomes clean secondary slot.
            // Because mediaSession was already synchronously re-bound to newPrimary,
            // this cleanup cannot affect MediaSession or foreground service status!
            runCatching {
                oldPrimary.volume = 0f
                oldPrimary.playWhenReady = false
                oldPrimary.pause()
                oldPrimary.stop()
                oldPrimary.clearMediaItems()
            }
            diagnosticLogger.logHandover("OLD_PRIMARY_CLEANED", if (isSlotAActive) "A" else "B", expectedIncomingSong.title)

            // 6. Update queue pointer & track metadata (preserve bounded listening history; never wipe played tracks immediately)
            val previousSong = currentSong
            recordPlayedTrackCanonicalKey(previousSong)
            val targetIdx = findTargetIndexForSong(expectedIncomingSong.id)
            val updatedSong: Song
            if (targetIdx != -1) {
                currentIndex = targetIdx
                trimHistoryWindowIfNeededLocked()
                updatedSong = currentQueue[currentIndex].song
            } else {
                updatedSong = expectedIncomingSong
            }
            recordPlayedTrackCanonicalKey(updatedSong)

            activePlaybackId = java.util.UUID.randomUUID().toString().take(8)
            _playbackSessionGeneration.update { it + 1L }
            currentSongRetryCount = 0
            audioTrackRetryCount = 0
            consecutiveFailures = 0

            // 7. Reset secondary & transition state for the next cycle
            preloadEpoch++
            preloadJob?.cancel()
            preloadJob = null
            inFlightPreloadSongId = null
            secondarySlotState = SecondarySlotState.IDLE
            secondarySong = null
            secondarySongId = null
            secondaryPreparedMediaItem = null
            secondaryArtworkBytes = null
            failedPreloadForTrackIds.clear()
            lastBufferingWaitLogSongId = null
            isTransitioning = false
            isTransitionPaused = false
            transitionTargetSongId = null
            currentCrossfadeT = 0f

            // 8. Apply cached artwork onto MediaSession playlistMetadata if ready
            if (incomingArtwork != null && incomingMediaItem != null) {
                runCatching {
                    val updatedMeta = incomingMediaItem.mediaMetadata.buildUpon()
                        .setArtworkData(incomingArtwork, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        .build()
                    newPrimary.playlistMetadata = updatedMeta
                }
            }

            val actualPosMs = newPrimary.currentPosition.coerceAtLeast(0L)
            val actualDurMs = if (newPrimary.duration > 0L) newPrimary.duration else updatedSong.durationMs
            val sessionId = newPrimary.audioSessionId

            _currentSongFlow.value = updatedSong
            _currentTrackIdFlow.value = updatedSong.id
            _isPlayingFlow.value = shouldPlay
            _playbackProgress.value = PlaybackProgress(actualPosMs, actualDurMs, newPrimary.bufferedPosition)

            _playerState.update {
                it.copy(
                    currentSong = updatedSong,
                    activeProviderId = updatedSong.providerId,
                    isPlaying = shouldPlay,
                    isBuffering = newPrimary.playbackState == Player.STATE_BUFFERING,
                    isReady = newPrimary.playbackState == Player.STATE_READY,
                    isCrossfading = false,
                    errorMessage = null,
                    currentPositionMs = actualPosMs,
                    durationMs = actualDurMs,
                    queue = currentQueue.map { it.song },
                    queueItems = currentQueue.mapIndexed { idx, it -> it.copy(originalIndex = idx, isCurrent = idx == currentIndex) },
                    currentQueueIndex = currentIndex,
                    activeAudioSessionId = sessionId,
                    playbackIntent = playbackIntent,
                    queueSourceType = activeQueueSourceType,
                    isSmartAutoplayEnabled = _isSmartAutoplay.value
                )
            }
            updateState()
            wakeLockManager.releaseTransitionWakeLock()
            diagnosticLogger.logHandover("COMPLETE", if (isSlotAActive) "A" else "B", updatedSong.title)

            LofiQLogger.i(
                LofiQLogger.Category.PLAYBACK,
                "[PLAYER_HANDOVER] ${if (isGapless) "GAPLESS" else "CROSSFADE"} handover complete -> activeSlot=${if (isSlotAActive) "A" else "B"}, track='${updatedSong.title}', pos=${actualPosMs}ms, sessionId=$sessionId"
            )

            fetchLyricsForSong(updatedSong)
            engineScope.launch(dispatchers.io) {
                runCatching {
                    songDao.incrementPlayCount(updatedSong.id)
                    historyDao.recordHistory(
                        PlaybackHistoryEntity(
                            songId = updatedSong.id,
                            playedAt = System.currentTimeMillis(),
                            durationPlayedSeconds = 0
                        )
                    )
                    persistQueue()
                    databaseHealthTracker?.reportHealthy()
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    databaseHealthTracker?.reportFailure(error)
                }
            }
            refreshOrReplenishAfterTrackStartLocked(updatedSong)
        } finally {
            isHandoverInProgress = false
        }
    }

    private fun findTargetIndexForSong(songId: String): Int {
        if (currentIndex in 0 until currentQueue.size - 1 && currentQueue[currentIndex + 1].song.id == songId) {
            return currentIndex + 1
        }
        if (_playerState.value.repeatMode == PlaybackRepeatMode.ALL && currentQueue.isNotEmpty() && currentQueue[0].song.id == songId) {
            return 0
        }
        return currentQueue.indexOfFirst { it.song.id == songId }
    }

    fun playSong(
        song: Song,
        sourceType: QueueSourceType = QueueSourceType.SINGLE_SONG
    ) {
        val navSeq = pendingNavigationSeq.incrementAndGet()
        playbackJob?.cancel()
        prefetchManager.cancelAll()
        engineScope.launch {
            commandMutex.withLock {
                if (navSeq != pendingNavigationSeq.get()) return@withLock
                val isPlayableOffline = com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, song)
                if (!isPlayableOffline && !isOnlineNow()) {
                    LofiQLogger.i(
                        LofiQLogger.Category.PLAYBACK,
                        "[OFFLINE_GUARD] Blocked online track '${song.title}' while offline; preserving active session"
                    )
                    _offlineActionPrompt.value = OfflinePlaybackPrompt(song = song)
                    return@withLock
                }

                clearPendingNetworkRecoveryLocked()
                _offlineActionPrompt.value = null
                playbackIntent = PlaybackIntent.PLAY
                _playbackSessionGeneration.update { it + 1L }
                diagnosticLogger.logPlaybackIntent(PlaybackIntent.PLAY, "User called playSong('${song.title}', source=$sourceType)")
                consecutiveFailures = 0

                if (currentSong?.id == song.id &&
                    !isTransitioning &&
                    activePlayer.currentMediaItem?.mediaId == song.id &&
                    activePlayer.playbackState != Player.STATE_IDLE &&
                    activePlayer.playbackState != Player.STATE_ENDED
                ) {
                    activePlayer.volume = masterVolumeScale
                    activePlayer.playWhenReady = true
                    activePlayer.play()
                    _currentSongFlow.value = song
                    _currentTrackIdFlow.value = song.id
                    _isPlayingFlow.value = true
                    _playerState.update { it.copy(isPlaying = true, isBuffering = false, playbackIntent = PlaybackIntent.PLAY) }
                    updateState()
                    return@withLock
                }

                resetSessionTrackingLocked(
                    sourceType = sourceType,
                    seedArtistName = null,
                    seedSong = song
                )
                cancelFadeAndRestoreVolume(clearPreload = true)
                failedPreloadForTrackIds.clear()
                currentQueue.clear()
                currentQueue.add(
                    QueueItem(
                        id = "${song.id}_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(6)}",
                        song = song,
                        originalIndex = 0,
                        isCurrent = true,
                        tier = QueueItemTier.CONTEXT_TRACK,
                        addedAtMs = System.currentTimeMillis()
                    )
                )
                currentIndex = 0
                recordPlayedTrackCanonicalKey(song)
                startPlaybackInternal(song)
                schedulePersistQueueAsync()
            }
        }
    }

    fun playQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        sourceType: QueueSourceType = QueueSourceType.PLAYLIST,
        seedArtistName: String? = null
    ) {
        if (songs.isEmpty()) return
        val navSeq = pendingNavigationSeq.incrementAndGet()
        playbackJob?.cancel()
        prefetchManager.cancelAll()
        engineScope.launch {
            commandMutex.withLock {
                if (navSeq != pendingNavigationSeq.get()) return@withLock
                val targetIndex = startIndex.coerceIn(0, songs.size - 1)
                val targetSong = songs[targetIndex]
                val isTargetOfflinePlayable = com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, targetSong)
                if (!isTargetOfflinePlayable && !isOnlineNow()) {
                    LofiQLogger.i(
                        LofiQLogger.Category.PLAYBACK,
                        "[OFFLINE_GUARD] Blocked queued online track '${targetSong.title}' while offline; preserving active session"
                    )
                    _offlineActionPrompt.value = OfflinePlaybackPrompt(
                        song = targetSong,
                        pendingQueue = songs,
                        pendingStartIndex = targetIndex
                    )
                    return@withLock
                }

                clearPendingNetworkRecoveryLocked()
                _offlineActionPrompt.value = null
                playbackIntent = PlaybackIntent.PLAY
                _playbackSessionGeneration.update { it + 1L }
                diagnosticLogger.logPlaybackIntent(
                    PlaybackIntent.PLAY,
                    "User called playQueue(size=${songs.size}, startIndex=$startIndex, source=$sourceType)"
                )
                consecutiveFailures = 0

                if (currentSong?.id == targetSong.id &&
                    !isTransitioning &&
                    activePlayer.currentMediaItem?.mediaId == targetSong.id &&
                    currentQueue.size == songs.size &&
                    currentQueue.indices.all { idx -> currentQueue[idx].song.id == songs[idx].id } &&
                    activePlayer.playbackState != Player.STATE_IDLE &&
                    activePlayer.playbackState != Player.STATE_ENDED
                ) {
                    activePlayer.volume = masterVolumeScale
                    activePlayer.playWhenReady = true
                    activePlayer.play()
                    _currentSongFlow.value = targetSong
                    _currentTrackIdFlow.value = targetSong.id
                    _isPlayingFlow.value = true
                    _playerState.update { it.copy(isPlaying = true, isBuffering = false, playbackIntent = PlaybackIntent.PLAY) }
                    updateState()
                    return@withLock
                }

                val effectiveSource = if (songs.size == 1 && sourceType == QueueSourceType.PLAYLIST) {
                    QueueSourceType.SINGLE_SONG
                } else {
                    sourceType
                }
                resetSessionTrackingLocked(
                    sourceType = effectiveSource,
                    seedArtistName = seedArtistName,
                    seedSong = targetSong,
                    collectionContextSongs = songs
                )
                cancelFadeAndRestoreVolume(clearPreload = true)
                failedPreloadForTrackIds.clear()
                currentQueue.clear()
                val now = System.currentTimeMillis()
                currentQueue.addAll(songs.mapIndexed { idx, s ->
                    QueueItem(
                        id = "${s.id}_${now}_${idx}_${java.util.UUID.randomUUID().toString().take(6)}",
                        song = s,
                        originalIndex = idx,
                        isCurrent = idx == targetIndex,
                        tier = QueueItemTier.CONTEXT_TRACK,
                        addedAtMs = now
                    )
                })
                currentIndex = targetIndex
                recordPlayedTrackCanonicalKey(targetSong)
                startPlaybackInternal(currentQueue[currentIndex].song)
                schedulePersistQueueAsync()
            }
        }
    }

    fun retryCurrentTrack() {
        engineScope.launch {
            commandMutex.withLock {
                val target = currentSong ?: currentQueue.getOrNull(currentIndex)?.song ?: return@withLock
                startPlaybackInternal(target, retryCount = 0, allowAutoSkipOnFailure = false)
            }
        }
    }

    fun playQueueItem(targetIndex: Int) {
        val navSeq = pendingNavigationSeq.incrementAndGet()
        playbackJob?.cancel()
        prefetchManager.cancelAll()
        engineScope.launch {
            commandMutex.withLock {
                if (targetIndex !in currentQueue.indices) return@withLock
                val isLatestTap = navSeq == pendingNavigationSeq.get()
                val targetSong = currentQueue[targetIndex].song
                val isTargetOfflinePlayable = com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, targetSong)
                if (!isTargetOfflinePlayable && !isOnlineNow()) {
                    _offlineActionPrompt.value = OfflinePlaybackPrompt(song = targetSong)
                    return@withLock
                }
                clearPendingNetworkRecoveryLocked()
                _offlineActionPrompt.value = null
                playbackIntent = PlaybackIntent.PLAY
                _playbackSessionGeneration.update { it + 1L }
                diagnosticLogger.logPlaybackIntent(PlaybackIntent.PLAY, "User called playQueueItem($targetIndex)")
                consecutiveFailures = 0
                cancelFadeAndRestoreVolume(clearPreload = true)
                failedPreloadForTrackIds.clear()

                // Preserve listening history cleanly without destructive queue wiping
                currentIndex = targetIndex
                trimHistoryWindowIfNeededLocked()
                val resolvedCurrent = currentQueue[currentIndex].song
                _currentSongFlow.value = resolvedCurrent
                _currentTrackIdFlow.value = resolvedCurrent.id
                if (isLatestTap) {
                    recordPlayedTrackCanonicalKey(resolvedCurrent)
                    startPlaybackInternal(resolvedCurrent)
                    updateState()
                    schedulePersistQueueAsync()
                } else {
                    updateState()
                }
            }
        }
    }

    suspend fun restoreAndPlayLastTrack(): Boolean = withContext(dispatchers.io) {
        try {
            val persisted = queueSnapshotDao.getPersistedQueue()
            if (persisted.isNotEmpty()) {
                val domainSongs = persisted.map { it.toDomain() }
                withContext(dispatchers.main) {
                    playQueue(domainSongs, startIndex = 0, sourceType = activeQueueSourceType)
                }
                true
            } else {
                false
            }
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[PLAYBACK] Could not restore saved queue: ${e.message}")
            false
        }
    }

    suspend fun getSavedQueueOrEmpty(): List<Song> = withContext(dispatchers.io) {
        try {
            queueSnapshotDao.getPersistedQueue().map { it.toDomain() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addToQueue(song: Song) {
        engineScope.launch {
            commandMutex.withLock {
                val now = System.currentTimeMillis()
                val newItem = QueueItem(
                    id = "${song.id}_${now}_${java.util.UUID.randomUUID().toString().take(6)}",
                    song = song,
                    originalIndex = currentQueue.size,
                    isCurrent = false,
                    tier = QueueItemTier.MANUAL_ADDED,
                    addedAtMs = now
                )
                // Insert after existing manual/context items and BEFORE trailing autoplay suggestions
                val searchStart = (currentIndex + 1).coerceAtLeast(0)
                val lastManualOrContextIdx = if (searchStart < currentQueue.size) {
                    (searchStart until currentQueue.size).lastOrNull { idx ->
                        currentQueue[idx].tier != QueueItemTier.AUTOPLAY_RECOMMENDATION
                    }
                } else null
                val insertPos = (lastManualOrContextIdx?.plus(1) ?: searchStart).coerceIn(0, currentQueue.size)
                currentQueue.add(insertPos, newItem)
                unshuffledUpcomingItems = unshuffledUpcomingItems?.toMutableList()?.apply { add(newItem) }
                updateState()
                triggerUpcomingPrefetch()
                maybePreloadAfterQueueChange()
                persistQueue()
            }
        }
    }

    fun enqueuePriorityNext(fromIndex: Int) {
        engineScope.launch {
            commandMutex.withLock {
                if (fromIndex !in currentQueue.indices || fromIndex <= currentIndex) return@withLock
                val item = currentQueue.removeAt(fromIndex).copy(
                    tier = QueueItemTier.MANUAL_PLAY_NEXT,
                    addedAtMs = System.currentTimeMillis()
                )
                val targetPos = (currentIndex + 1).coerceIn(0, currentQueue.size)
                currentQueue.add(targetPos, item)
                unshuffledUpcomingItems = unshuffledUpcomingItems?.filterNot { it.id == item.id }?.let { listOf(item) + it }
                updateState()
                triggerUpcomingPrefetch()
                maybePreloadAfterQueueChange()
                persistQueue()
            }
        }
    }

    fun playNextInQueue(song: Song) {
        engineScope.launch {
            commandMutex.withLock {
                val insertPos = if (currentIndex in currentQueue.indices) {
                    currentIndex + 1
                } else if (currentQueue.isEmpty()) {
                    0
                } else {
                    currentQueue.size
                }
                val now = System.currentTimeMillis()
                val newItem = QueueItem(
                    id = "${song.id}_${now}_${java.util.UUID.randomUUID().toString().take(6)}",
                    song = song,
                    originalIndex = insertPos,
                    isCurrent = false,
                    tier = QueueItemTier.MANUAL_PLAY_NEXT,
                    addedAtMs = now
                )
                currentQueue.add(insertPos, newItem)
                unshuffledUpcomingItems = unshuffledUpcomingItems?.let { listOf(newItem) + it }
                updateState()
                triggerUpcomingPrefetch()
                maybePreloadAfterQueueChange()
                persistQueue()
            }
        }
    }

    fun togglePlayPause() {
        engineScope.launch {
            commandMutex.withLock {
                val active = activePlayer
                val secondary = secondaryPlayer
                val isResolvingPlayback = playbackJob?.isActive == true && playbackIntent == PlaybackIntent.PLAY
                val shouldPause = active.isPlaying ||
                    isResolvingPlayback ||
                    (active.playWhenReady && active.playbackState != Player.STATE_IDLE && active.playbackState != Player.STATE_ENDED) ||
                    (isTransitioning && !isTransitionPaused && (secondary.isPlaying || secondary.playWhenReady))
                if (shouldPause) {
                    pauseLocked(
                        targetIntent = PlaybackIntent.USER_PAUSED,
                        reason = "User requested pause toggle"
                    )
                } else {
                    playLocked(reason = "User requested play toggle")
                }
            }
        }
    }

    fun play() {
        engineScope.launch {
            commandMutex.withLock {
                playLocked(reason = "User called play()")
            }
        }
    }

    fun pause() {
        engineScope.launch {
            commandMutex.withLock {
                pauseLocked(
                    targetIntent = PlaybackIntent.USER_PAUSED,
                    reason = "User called pause()"
                )
            }
        }
    }

    private fun playLocked(reason: String) {
        pausedBySystemAudioFocus = false
        playbackIntent = PlaybackIntent.PLAY
        clearPendingNetworkRecoveryLocked()
        diagnosticLogger.logPlaybackIntent(PlaybackIntent.PLAY, reason)
        engineScope.launch(dispatchers.io) {
            preferences.setExplicitlyStopped(false)
        }
        audioFocusManager.requestAudioFocus()
        val active = activePlayer
        val secondary = secondaryPlayer
        val song = currentSong
        val isSameMediaLoaded = song != null && active.currentMediaItem?.mediaId == song.id
        if ((active.playbackState == Player.STATE_IDLE || active.playbackState == Player.STATE_ENDED || active.mediaItemCount == 0 || !isSameMediaLoaded) && song != null) {
            _playbackSessionGeneration.update { it + 1L }
            val resumePosMs = if (active.playbackState == Player.STATE_ENDED) {
                0L
            } else {
                _playerState.value.currentPositionMs.takeIf { _playerState.value.currentSong?.id == song.id } ?: 0L
            }
            startPlaybackInternal(song, initialSeekMs = resumePosMs)
        } else {
            LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$activePlaybackId] PLAY_REQUESTED ($reason)")
            isTransitionPaused = false
            if (!isTransitioning) {
                active.volume = masterVolumeScale
            }
            active.playWhenReady = true
            active.play()
            if (isTransitioning && secondary.mediaItemCount > 0 &&
                (secondary.playbackState == Player.STATE_READY || secondary.playbackState == Player.STATE_BUFFERING)
            ) {
                runCatching {
                    secondary.playWhenReady = true
                    secondary.play()
                }
            }
            _isPlayingFlow.value = active.isPlaying
        }
        updateState()
    }

    private suspend fun pauseLocked(targetIntent: PlaybackIntent, reason: String) {
        if (targetIntent == PlaybackIntent.USER_PAUSED || targetIntent == PlaybackIntent.USER_STOPPED) {
            pausedBySystemAudioFocus = false
        }
        clearPendingNetworkRecoveryLocked()
        playbackIntent = targetIntent
        diagnosticLogger.logPlaybackIntent(targetIntent, reason)
        val active = activePlayer
        val secondary = secondaryPlayer
        val curSong = currentSong
        val pos = active.currentPosition.coerceAtLeast(0L)
        val dur = active.duration.coerceAtLeast(0L)
        if (targetIntent == PlaybackIntent.USER_PAUSED) {
            diagnosticLogger.logTermination(
                PlaybackDiagnosticLogger.CATEGORY_USER_PAUSE,
                reason,
                curSong?.id, pos, dur
            )
        }
        if (curSong != null) {
            preferences.saveLastPlayback(curSong.id, pos)
        }
        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$activePlaybackId] PAUSE_REQUESTED ($reason)")
        if (playbackJob?.isActive == true && (active.mediaItemCount == 0 || active.playbackState == Player.STATE_IDLE)) {
            playbackJob?.cancel()
            playbackJob = null
        }
        if (isTransitioning) {
            isTransitionPaused = true
            runCatching { if (secondary.isPlaying || secondary.playWhenReady) secondary.pause() }
        }
        active.pause()
        _isPlayingFlow.value = false
        if (targetIntent != PlaybackIntent.AUDIO_FOCUS_LOSS_TRANSIENT) {
            audioFocusManager.abandonAudioFocus()
        }
        wakeLockManager.releaseAll()
        updateState()
    }

    fun stop() {
        engineScope.launch {
            commandMutex.withLock {
                stopLocked(reason = "User called stop()")
            }
        }
    }

    /**
     * Stops playback for a MiniPlayer swipe-to-dismiss gesture only if [expectedGeneration]
     * still matches the active playback session generation, preventing a delayed dismissal
     * callback from cancelling a newly selected track.
     */
    fun stopIfSessionMatches(expectedGeneration: Long) {
        engineScope.launch {
            commandMutex.withLock {
                if (_playbackSessionGeneration.value != expectedGeneration) {
                    LofiQLogger.i(
                        LofiQLogger.Category.PLAYBACK,
                        "[PLAYBACK] Ignoring stale MiniPlayer dismiss (expectedGen=$expectedGeneration, currentGen=${_playbackSessionGeneration.value})"
                    )
                    return@withLock
                }
                stopLocked(reason = "MiniPlayer swipe-to-dismiss (gen=$expectedGeneration)")
            }
        }
    }

    private fun stopLocked(reason: String) {
        pausedBySystemAudioFocus = false
        clearPendingNetworkRecoveryLocked()
        _offlineActionPrompt.value = null
        playbackIntent = PlaybackIntent.USER_STOPPED
        diagnosticLogger.logPlaybackIntent(PlaybackIntent.USER_STOPPED, reason)
        val curSong = currentSong
        val pos = activePlayer.currentPosition.coerceAtLeast(0L)
        val dur = activePlayer.duration.coerceAtLeast(0L)
        diagnosticLogger.logTermination(
            PlaybackDiagnosticLogger.CATEGORY_USER_STOP,
            "Explicit user stop requested ($reason)",
            curSong?.id, pos, dur
        )
        engineScope.launch(dispatchers.io) {
            preferences.setExplicitlyStopped(true)
            queueSnapshotDao.clearQueue()
            runCatching { preferences.saveQueueSessionMetadata(null) }
        }
        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$activePlaybackId] STOP_REQUESTED ($reason)")
        cancelFadeAndRestoreVolume(clearPreload = true)
        pendingNavigationSeq.incrementAndGet()
        debouncedPersistJob?.cancel()
        debouncedPersistJob = null
        playbackJob?.cancel()
        playbackJob = null
        lyricsJob?.cancel()
        lyricsJob = null
        lyricsTranslationJob?.cancel()
        lyricsTranslationJob = null
        recommendationsJob?.cancel()
        recommendationsJob = null
        artworkJob?.cancel()
        artworkJob = null
        prefetchArtworkJob?.cancel()
        prefetchArtworkJob = null
        _currentLyrics.value = null
        originalUnTranslatedLyrics = null
        _isLyricsLoading.value = false
        _isTranslatingLyrics.value = false
        _lyricsTimingOffsetMs.value = 0L
        _lyricsTranslationNotice.value = null
        activeRecommendationRequestKey = null
        isReplenishingQueue = false
        failedPreloadForTrackIds.clear()
        wakeLockManager.releaseAll()
        audioFocusManager.abandonAudioFocus()
        currentQueue.clear()
        currentIndex = -1
        sessionPlayedCanonicalKeys.clear()
        sessionRemovedCanonicalKeys.clear()
        dislikedSessionSongIds.clear()
        synchronized(prefetchedArtworkUrls) {
            prefetchedArtworkUrls.clear()
        }
        unshuffledUpcomingItems = null
        sessionSeedSong = null
        activeSeedArtistName = null
        activeQueueSourceType = QueueSourceType.SINGLE_SONG
        _smartRecommendations.value = emptyList()
        _playbackSessionGeneration.update { it + 1L }
        _currentSongFlow.value = null
        _currentTrackIdFlow.value = null
        _isPlayingFlow.value = false
        _playbackProgress.value = PlaybackProgress()
        _playerState.value = LofiQPlayerState(
            playbackIntent = PlaybackIntent.USER_STOPPED,
            isSmartAutoplayEnabled = _isSmartAutoplay.value
        )
        runCatching {
            playerSlotA.playWhenReady = false
            playerSlotA.stop()
            playerSlotA.clearMediaItems()
        }
        runCatching {
            playerSlotB.playWhenReady = false
            playerSlotB.stop()
            playerSlotB.clearMediaItems()
        }
    }

    fun next() {
        val navSeq = pendingNavigationSeq.incrementAndGet()
        playbackJob?.cancel()
        prefetchManager.cancelAll()
        engineScope.launch {
            commandMutex.withLock {
                if (currentQueue.isEmpty()) return@withLock
                val isLatestTap = navSeq == pendingNavigationSeq.get()
                pausedBySystemAudioFocus = false
                clearPendingNetworkRecoveryLocked()
                playbackIntent = PlaybackIntent.PLAY
                _playbackSessionGeneration.update { it + 1L }
                diagnosticLogger.logPlaybackIntent(PlaybackIntent.PLAY, "User called next()")
                consecutiveFailures = 0
                audioTrackRetryCount = 0

                if (pruneInvalidUpcomingAutoplayItemsLocked()) {
                    updateState()
                    if (isLatestTap) schedulePersistQueueAsync()
                }
                val nextSong = getNextSong()
                val sec = secondaryPlayer
                if (isLatestTap &&
                    nextSong != null &&
                    secondarySongId == nextSong.id &&
                    sec.mediaItemCount > 0 &&
                    sec.playbackState == Player.STATE_READY
                ) {
                    LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[GAPLESS] Manual skip promoting prepared secondary track: '${nextSong.title}'")
                    val wasAlreadyFadingSame = isTransitioning && transitionTargetSongId == nextSong.id
                    volumeFadeJob?.cancel()
                    volumeFadeJob = null
                    isTransitioning = false
                    isTransitionPaused = false
                    if (!wasAlreadyFadingSame && sec.currentPosition > 50L) {
                        sec.seekTo(0L)
                    }
                    performPlayerHandoverLocked(expectedIncomingSong = nextSong, isGapless = true)
                    return@withLock
                }

                cancelFadeAndRestoreVolume(clearPreload = true)
                failedPreloadForTrackIds.clear()

                if (currentIndex < currentQueue.size - 1) {
                    val isOnline = isOnlineNow()
                    val candidateIndex = if (isOnline) {
                        currentIndex + 1
                    } else {
                        ((currentIndex + 1) until currentQueue.size).firstOrNull { idx ->
                            com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, currentQueue[idx].song)
                        }
                    }
                    if (candidateIndex != null) {
                        if (isLatestTap) recordPlayedTrackCanonicalKey(currentSong)
                        currentIndex = candidateIndex
                        trimHistoryWindowIfNeededLocked()
                        val nextCurrent = currentQueue[currentIndex].song
                        _currentSongFlow.value = nextCurrent
                        _currentTrackIdFlow.value = nextCurrent.id
                        if (isLatestTap) {
                            recordPlayedTrackCanonicalKey(nextCurrent)
                            startPlaybackInternal(nextCurrent)
                            schedulePersistQueueAsync()
                        } else {
                            LofiQLogger.d(LofiQLogger.Category.PLAYBACK, "[FAST_SKIP] Advanced index=$currentIndex ('${nextCurrent.title}'), skipping superseded stream resolution")
                            updateState()
                        }
                    } else {
                        _offlineActionPrompt.value = OfflinePlaybackPrompt(song = currentQueue[currentIndex + 1].song)
                    }
                } else if (_playerState.value.repeatMode == PlaybackRepeatMode.ALL) {
                    val isOnline = isOnlineNow()
                    val candidateIndex = if (isOnline) {
                        0
                    } else {
                        currentQueue.indices.firstOrNull { idx ->
                            com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, currentQueue[idx].song)
                        }
                    }
                    if (candidateIndex != null) {
                        currentIndex = candidateIndex
                        val wrapSong = currentQueue[currentIndex].song
                        _currentSongFlow.value = wrapSong
                        _currentTrackIdFlow.value = wrapSong.id
                        if (isLatestTap) {
                            startPlaybackInternal(wrapSong)
                            schedulePersistQueueAsync()
                        } else {
                            updateState()
                        }
                    } else {
                        _offlineActionPrompt.value = OfflinePlaybackPrompt(song = currentQueue[0].song)
                    }
                } else {
                    if (isLocalSessionOnly() || !isOnlineNow() || !_isSmartAutoplay.value) {
                        playbackIntent = PlaybackIntent.USER_PAUSED
                        _isPlayingFlow.value = false
                        _playerState.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                playbackIntent = PlaybackIntent.USER_PAUSED
                            )
                        }
                        updateState()
                    } else if (isLatestTap) {
                        fetchAndPlayNextInfiniteTrack()
                    }
                }
            }
        }
    }

    fun previous() {
        val navSeq = pendingNavigationSeq.incrementAndGet()
        playbackJob?.cancel()
        prefetchManager.cancelAll()
        engineScope.launch {
            commandMutex.withLock {
                if (currentQueue.isEmpty()) return@withLock
                val isLatestTap = navSeq == pendingNavigationSeq.get()
                pausedBySystemAudioFocus = false
                clearPendingNetworkRecoveryLocked()
                playbackIntent = PlaybackIntent.PLAY
                _playbackSessionGeneration.update { it + 1L }
                diagnosticLogger.logPlaybackIntent(PlaybackIntent.PLAY, "User called previous()")
                consecutiveFailures = 0
                audioTrackRetryCount = 0
                audioFocusManager.requestAudioFocus()
                val active = activePlayer
                cancelFadeAndRestoreVolume(clearPreload = true)
                failedPreloadForTrackIds.clear()
                if (active.currentPosition > 3000L && isLatestTap) {
                    active.seekTo(0L)
                    active.playWhenReady = true
                    active.play()
                } else if (currentIndex > 0) {
                    currentIndex--
                    val prevSong = currentQueue[currentIndex].song
                    _currentSongFlow.value = prevSong
                    _currentTrackIdFlow.value = prevSong.id
                    if (isLatestTap) {
                        startPlaybackInternal(prevSong)
                        schedulePersistQueueAsync()
                    }
                } else if (_playerState.value.repeatMode == PlaybackRepeatMode.ALL) {
                    currentIndex = currentQueue.size - 1
                    val prevSong = currentQueue[currentIndex].song
                    _currentSongFlow.value = prevSong
                    _currentTrackIdFlow.value = prevSong.id
                    if (isLatestTap) {
                        startPlaybackInternal(prevSong)
                        schedulePersistQueueAsync()
                    }
                } else if (isLatestTap) {
                    active.seekTo(0L)
                    active.playWhenReady = true
                    active.play()
                }
                updateState()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        engineScope.launch {
            commandMutex.withLock {
                if (isTransitioning) {
                    cancelFadeAndRestoreVolume(clearPreload = true)
                }
                val current = currentSong
                val active = activePlayer
                if (current != null && active.currentMediaItem?.mediaId != current.id) {
                    LofiQLogger.w(
                        LofiQLogger.Category.PLAYBACK,
                        "[PLAYBACK][id=$activePlaybackId] Ignoring player seek because loaded media (${active.currentMediaItem?.mediaId}) != currentSong (${current.id})"
                    )
                    _playerState.update { it.copy(currentPositionMs = positionMs) }
                    _playbackProgress.update { it.copy(positionMs = positionMs) }
                    return@withLock
                }
                LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$activePlaybackId] SEEK_REQUESTED to ${positionMs}ms")
                active.seekTo(positionMs)
                _playerState.update { it.copy(currentPositionMs = positionMs) }
                _playbackProgress.update { it.copy(positionMs = positionMs) }
            }
        }
    }

    fun toggleRepeat() {
        engineScope.launch {
            val nextMode = when (_playerState.value.repeatMode) {
                PlaybackRepeatMode.OFF -> PlaybackRepeatMode.ALL
                PlaybackRepeatMode.ALL -> PlaybackRepeatMode.ONE
                PlaybackRepeatMode.ONE -> PlaybackRepeatMode.OFF
            }
            _playerState.update { it.copy(repeatMode = nextMode) }
            preferences.setRepeatMode(nextMode)
        }
    }

    fun toggleShuffle() {
        engineScope.launch {
            commandMutex.withLock {
                val nextShuffle = !_playerState.value.isShuffleEnabled
                _playerState.update { it.copy(isShuffleEnabled = nextShuffle) }
                if (currentQueue.size > 2 && currentIndex in 0 until currentQueue.size - 1) {
                    val keepPrefix = currentQueue.subList(0, currentIndex + 1).toList()
                    val upcoming = currentQueue.subList(currentIndex + 1, currentQueue.size).toList()
                    if (nextShuffle) {
                        unshuffledUpcomingItems = upcoming
                        val lockedManualNext = upcoming.takeWhile { it.tier == QueueItemTier.MANUAL_PLAY_NEXT }
                        val shufflePool = upcoming.drop(lockedManualNext.size).toMutableList()
                        shufflePool.shuffle()
                        currentQueue.clear()
                        currentQueue.addAll(keepPrefix)
                        currentQueue.addAll(lockedManualNext)
                        currentQueue.addAll(shufflePool)
                    } else {
                        val baseline = unshuffledUpcomingItems
                        if (baseline != null) {
                            val orderById = baseline.withIndex().associate { (i, item) -> item.id to i }
                            val lockedManualNext = upcoming.takeWhile { it.tier == QueueItemTier.MANUAL_PLAY_NEXT }
                            val restoredPool = upcoming.drop(lockedManualNext.size).sortedBy { item ->
                                orderById[item.id] ?: Int.MAX_VALUE
                            }
                            currentQueue.clear()
                            currentQueue.addAll(keepPrefix)
                            currentQueue.addAll(lockedManualNext)
                            currentQueue.addAll(restoredPool)
                        }
                        unshuffledUpcomingItems = null
                    }
                    maybePreloadAfterQueueChange()
                    persistQueue()
                    updateState()
                } else if (!nextShuffle) {
                    unshuffledUpcomingItems = null
                }
                preferences.setShuffleEnabled(nextShuffle)
            }
        }
    }

    fun setSmartAutoplay(enabled: Boolean) {
        engineScope.launch {
            commandMutex.withLock {
                _isSmartAutoplay.value = enabled
                _playerState.update { it.copy(isSmartAutoplayEnabled = enabled) }
                runCatching { preferences.setSmartAutoplayEnabled(enabled) }

                if (!enabled) {
                    recommendationsJob?.cancel()
                    recommendationsJob = null
                    activeRecommendationRequestKey = null
                    isReplenishingQueue = false
                    if (currentIndex in currentQueue.indices && currentIndex < currentQueue.size - 1) {
                        val head = currentQueue.subList(0, currentIndex + 1).toList()
                        val remainingUpcoming = currentQueue.subList(currentIndex + 1, currentQueue.size)
                            .filter { it.tier != QueueItemTier.AUTOPLAY_RECOMMENDATION }
                        currentQueue.clear()
                        currentQueue.addAll(head)
                        currentQueue.addAll(remainingUpcoming)
                        unshuffledUpcomingItems = unshuffledUpcomingItems
                            ?.filter { it.tier != QueueItemTier.AUTOPLAY_RECOMMENDATION }
                    }
                    validateSecondaryPreloadTarget()
                    updateState()
                    persistQueue()
                } else {
                    val seed = currentSong ?: currentQueue.lastOrNull()?.song
                    if (seed != null && !isLocalSessionOnly(seed) && isOnlineNow()) {
                        checkAndReplenishQueueLocked()
                    }
                    updateState()
                }
            }
        }
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        engineScope.launch {
            commandMutex.withLock {
                if (fromIndex in currentQueue.indices && toIndex in currentQueue.indices && fromIndex != toIndex) {
                    val item = currentQueue.removeAt(fromIndex)
                    currentQueue.add(toIndex, item)
                    if (currentIndex == fromIndex) {
                        currentIndex = toIndex
                    } else if (fromIndex < currentIndex && toIndex >= currentIndex) {
                        currentIndex--
                    } else if (fromIndex > currentIndex && toIndex <= currentIndex) {
                        currentIndex++
                    }
                    updateState()
                    triggerUpcomingPrefetch()
                    maybePreloadAfterQueueChange()
                    persistQueue()
                }
            }
        }
    }

    fun reorderUpcomingQueueItems(newUpcomingItems: List<QueueItem>) {
        engineScope.launch {
            commandMutex.withLock {
                if (currentIndex in currentQueue.indices) {
                    val current = currentQueue[currentIndex]
                    val history = if (currentIndex > 0) currentQueue.subList(0, currentIndex) else emptyList()
                    val newFullQueue = ArrayList<QueueItem>(history.size + 1 + newUpcomingItems.size).apply {
                        addAll(history)
                        add(current)
                        addAll(newUpcomingItems)
                    }
                    currentQueue.clear()
                    currentQueue.addAll(newFullQueue)
                    unshuffledUpcomingItems = null
                    updateState()
                    triggerUpcomingPrefetch()
                    maybePreloadAfterQueueChange()
                    persistQueue()
                } else if (currentQueue.isEmpty()) {
                    currentQueue.addAll(newUpcomingItems)
                    currentIndex = 0
                    updateState()
                    persistQueue()
                }
            }
        }
    }

    fun reorderUpcomingQueue(newUpcomingList: List<Song>) {
        reorderUpcomingQueueItems(newUpcomingList.mapIndexed { idx, s ->
            QueueItem(
                id = "${s.id}_${System.currentTimeMillis()}_$idx",
                song = s,
                originalIndex = idx
            )
        })
    }

    fun clearUpcomingQueue() {
        engineScope.launch {
            commandMutex.withLock {
                if (currentIndex in currentQueue.indices) {
                    if (currentIndex < currentQueue.size - 1) {
                        currentQueue.subList(currentIndex + 1, currentQueue.size).forEach { removed ->
                            val key = ArtistIdentityNormalizer.canonicalTrackIdentity(removed.song)
                            addExcludedCanonicalKeyLocked(key)
                        }
                    }
                    val current = currentQueue[currentIndex]
                    val history = if (currentIndex > 0) currentQueue.subList(0, currentIndex).toList() else emptyList()
                    currentQueue.clear()
                    currentQueue.addAll(history)
                    currentQueue.add(current)
                    currentIndex = history.size
                    unshuffledUpcomingItems = null
                    if (isTransitioning) {
                        cancelFadeAndRestoreVolume(clearPreload = true)
                    } else {
                        invalidateSecondaryPreload("clearUpcomingQueue")
                    }
                    updateState()
                    persistQueue()
                }
            }
        }
    }

    fun removeQueueItem(index: Int) {
        engineScope.launch {
            commandMutex.withLock {
                if (index in currentQueue.indices) {
                    val removed = currentQueue.removeAt(index)
                    unshuffledUpcomingItems = unshuffledUpcomingItems?.filterNot { it.id == removed.id }
                    QueueRecommendationPlanner.equivalentTrackKeys(removed.song).forEach { removedKey ->
                        addExcludedCanonicalKeyLocked(removedKey)
                    }
                    if (index < currentIndex) {
                        currentIndex--
                        validateSecondaryPreloadTarget()
                    } else if (index == currentIndex) {
                        cancelFadeAndRestoreVolume(clearPreload = true)
                        failedPreloadForTrackIds.clear()
                        if (currentIndex < currentQueue.size) {
                            val nextCur = currentQueue[currentIndex].song
                            recordPlayedTrackCanonicalKey(nextCur)
                            startPlaybackInternal(nextCur)
                            refreshOrReplenishAfterTrackStartLocked(nextCur)
                        } else if (currentQueue.isNotEmpty()) {
                            currentIndex = 0
                            val nextCur = currentQueue[0].song
                            recordPlayedTrackCanonicalKey(nextCur)
                            startPlaybackInternal(nextCur)
                            refreshOrReplenishAfterTrackStartLocked(nextCur)
                        } else {
                            stopLocked(reason = "Removed last remaining queue item")
                            return@withLock
                        }
                    } else {
                        maybePreloadAfterQueueChange()
                    }
                    updateState()
                    triggerUpcomingPrefetch()
                    persistQueue()
                }
            }
        }
    }

    fun markSongDisliked(song: Song, skipIfCurrent: Boolean = false) {
        engineScope.launch {
            commandMutex.withLock {
                dislikedSessionSongIds.add(song.id)
                dislikedSessionSongIds.add(song.id.removePrefix("yt_"))
                while (dislikedSessionSongIds.size > MAX_SESSION_EXCLUDED_KEYS) {
                    val oldest = dislikedSessionSongIds.firstOrNull() ?: break
                    dislikedSessionSongIds.remove(oldest)
                }
                val canonical = ArtistIdentityNormalizer.canonicalTrackIdentity(song)
                addExcludedCanonicalKeyLocked(canonical)
                _smartRecommendations.update { recs ->
                    recs.filterNot {
                        it.id == song.id || ArtistIdentityNormalizer.canonicalTrackIdentity(it) == canonical
                    }
                }
                if (currentIndex in currentQueue.indices && currentIndex < currentQueue.size - 1) {
                    val head = currentQueue.subList(0, currentIndex + 1).toList()
                    val filteredUpcoming = currentQueue.subList(currentIndex + 1, currentQueue.size)
                        .filterNot {
                            it.song.id == song.id || ArtistIdentityNormalizer.canonicalTrackIdentity(it.song) == canonical
                        }
                    currentQueue.clear()
                    currentQueue.addAll(head)
                    currentQueue.addAll(filteredUpcoming)
                    validateSecondaryPreloadTarget()
                    updateState()
                    persistQueue()
                }
                if (skipIfCurrent && currentSong?.id == song.id && playbackIntent == PlaybackIntent.PLAY) {
                    if (currentIndex < currentQueue.size - 1) {
                        currentIndex++
                        startPlaybackInternal(currentQueue[currentIndex].song)
                        refreshOrReplenishAfterTrackStartLocked(currentQueue[currentIndex].song)
                    } else if (_isSmartAutoplay.value && isOnlineNow() && !isLocalSessionOnly()) {
                        fetchAndPlayNextInfiniteTrack()
                    }
                }
            }
        }
    }

    private fun resetSessionTrackingLocked(
        sourceType: QueueSourceType,
        seedArtistName: String?,
        seedSong: Song,
        collectionContextSongs: List<Song> = emptyList()
    ) {
        recommendationsJob?.cancel()
        recommendationsJob = null
        activeRecommendationRequestKey = null
        isReplenishingQueue = false
        unshuffledUpcomingItems = null
        activeQueueSourceType = sourceType
        activeSeedArtistName = seedArtistName?.takeIf { it.isNotBlank() }
        sessionSeedSong = seedSong
        sessionRefillIteration = 0
        sessionIsSpecialContent = QueueAdmissionGate.isExplicitSpecialContentSeed(seedSong) &&
            sourceType !in setOf(
                QueueSourceType.PLAYLIST,
                QueueSourceType.ALBUM,
                QueueSourceType.DOWNLOADS,
                QueueSourceType.LOCAL_MUSIC
            )

        val directLang = QueueAdmissionGate.extractSongLanguageEvidence(seedSong).language
        val collectionLang = if (directLang == null && collectionContextSongs.isNotEmpty()) {
            collectionContextSongs
                .mapNotNull { QueueAdmissionGate.extractSongLanguageEvidence(it).language }
                .groupingBy { it }
                .eachCount()
                .maxByOrNull { it.value }
                ?.key
        } else null
        lockedSessionLanguage = directLang ?: collectionLang
        lockedSessionMood = QueueRecommendationPlanner.detectMood(seedSong)

        recentPlayedSessionSongs.clear()
        sessionPlayedCanonicalKeys.clear()
        sessionRemovedCanonicalKeys.clear()
        isExplicitQueue = sourceType in setOf(
            QueueSourceType.ALBUM,
            QueueSourceType.PLAYLIST,
            QueueSourceType.LIKED_SONGS,
            QueueSourceType.DOWNLOADS,
            QueueSourceType.LOCAL_MUSIC
        )
        effectiveQueueEngine.clearSessionContinuationCache()
    }

    private fun getAnchorSeedSongLocked(): Song? =
        sessionSeedSong ?: currentSong ?: currentQueue.lastOrNull()?.song

    private fun isUpcomingAutoplayItemEligibleLocked(item: QueueItem): Boolean {
        if (item.tier != QueueItemTier.AUTOPLAY_RECOMMENDATION) return true
        val anchorSeed = getAnchorSeedSongLocked() ?: item.song
        val decision = QueueAdmissionGate.evaluateCandidate(
            candidate = item.song,
            seedSong = anchorSeed,
            lockedLanguage = lockedSessionLanguage,
            lockedMood = lockedSessionMood,
            sourceType = activeQueueSourceType,
            dislikedSongIds = dislikedSessionSongIds,
            isSpecialContentSession = sessionIsSpecialContent,
            sourceLabel = "pre_playback_guard"
        )
        return decision.admitted
    }

    private fun pruneInvalidUpcomingAutoplayItemsLocked(): Boolean {
        if (currentIndex < 0 || currentIndex >= currentQueue.size - 1) return false
        var changed = false
        var idx = currentIndex + 1
        while (idx < currentQueue.size) {
            val item = currentQueue[idx]
            if (item.tier == QueueItemTier.AUTOPLAY_RECOMMENDATION && !isUpcomingAutoplayItemEligibleLocked(item)) {
                currentQueue.removeAt(idx)
                QueueRecommendationPlanner.equivalentTrackKeys(item.song).forEach { key ->
                    addExcludedCanonicalKeyLocked(key)
                }
                changed = true
            } else {
                idx++
            }
        }
        return changed
    }

    private fun recordPlayedTrackCanonicalKey(song: Song?, appendToSongWindow: Boolean = true) {
        if (song == null) return
        if (appendToSongWindow) {
            recentPlayedSessionSongs.removeAll { it.id == song.id }
            recentPlayedSessionSongs.addLast(song)
            while (recentPlayedSessionSongs.size > MAX_RETAINED_REPEAT_SONGS) {
                recentPlayedSessionSongs.removeFirst()
            }
        }
        val keys = QueueRecommendationPlanner.equivalentTrackKeys(song)
        keys.forEach { key ->
            if (key.isNotBlank()) {
                sessionPlayedCanonicalKeys.remove(key)
                sessionPlayedCanonicalKeys.add(key)
            }
        }
        while (sessionPlayedCanonicalKeys.size > MAX_SESSION_EXCLUDED_KEYS) {
            val oldest = sessionPlayedCanonicalKeys.firstOrNull() ?: break
            sessionPlayedCanonicalKeys.remove(oldest)
        }
    }

    private fun trimHistoryWindowIfNeededLocked() {
        if (currentIndex <= MAX_RETAINED_HISTORY_ITEMS) return
        val dropCount = currentIndex - MAX_RETAINED_HISTORY_ITEMS
        repeat(dropCount) {
            if (currentQueue.isNotEmpty()) {
                val dropped = currentQueue.removeAt(0)
                recordPlayedTrackCanonicalKey(dropped.song, appendToSongWindow = false)
            }
        }
        currentIndex = (currentIndex - dropCount).coerceAtLeast(0)
    }

    private fun isLocalSessionOnly(song: Song? = currentSong): Boolean {
        if (activeQueueSourceType == QueueSourceType.LOCAL_MUSIC ||
            activeQueueSourceType == QueueSourceType.DOWNLOADS
        ) {
            return true
        }
        val target = song ?: return false
        return target.providerId == "local" ||
            target.providerId == "local_download" ||
            target.id.startsWith("content://") ||
            target.id.startsWith("file://")
    }

    private fun shouldAutoAppendNowLocked(): Boolean {
        if (!_isSmartAutoplay.value || sessionIsSpecialContent) return false
        if (!isOnlineNow() || isLocalSessionOnly()) return false
        val upcomingCount = if (currentIndex in currentQueue.indices) {
            (currentQueue.size - 1 - currentIndex).coerceAtLeast(0)
        } else {
            0
        }
        val isCollectionSource = activeQueueSourceType in setOf(
            QueueSourceType.ALBUM,
            QueueSourceType.PLAYLIST,
            QueueSourceType.LIKED_SONGS
        )
        if (isCollectionSource && _playerState.value.repeatMode == PlaybackRepeatMode.ALL) {
            return false
        }
        return if (activeQueueSourceType in setOf(
                QueueSourceType.SINGLE_SONG,
                QueueSourceType.SEARCH_RESULT,
                QueueSourceType.ARTIST_RADIO,
                QueueSourceType.HOME_SHELF,
                QueueSourceType.SONG_RADIO,
                QueueSourceType.RECENTLY_PLAYED
            )
        ) {
            upcomingCount < AUTOPLAY_TARGET_UPCOMING
        } else {
            upcomingCount <= AUTOPLAY_REPLENISH_THRESHOLD
        }
    }

    private var isReplenishingQueue = false

    private fun checkAndReplenishQueue() {
        engineScope.launch {
            commandMutex.withLock {
                checkAndReplenishQueueLocked()
            }
        }
    }

    private fun checkAndReplenishQueueLocked() {
        val anchorSeed = getAnchorSeedSongLocked() ?: return
        if (sessionIsSpecialContent || isLocalSessionOnly(anchorSeed) || !isOnlineNow() || !_isSmartAutoplay.value) return
        val upcomingCount = if (currentIndex in currentQueue.indices) {
            (currentQueue.size - 1 - currentIndex).coerceAtLeast(0)
        } else 0
        if (upcomingCount <= AUTOPLAY_REPLENISH_THRESHOLD || shouldAutoAppendNowLocked()) {
            refreshOrReplenishAfterTrackStartLocked(anchorSeed, forceAppendCheck = true)
        }
    }

    private fun refreshOrReplenishAfterTrackStartLocked(
        song: Song,
        forceAppendCheck: Boolean = false
    ) {
        val anchorSeed = getAnchorSeedSongLocked() ?: song
        if (sessionIsSpecialContent || isLocalSessionOnly(anchorSeed) || !isOnlineNow()) return
        val shouldAppend = _isSmartAutoplay.value && (forceAppendCheck || shouldAutoAppendNowLocked())
        val upcomingCount = if (currentIndex in currentQueue.indices) {
            (currentQueue.size - 1 - currentIndex).coerceAtLeast(0)
        } else 0
        val expectedGen = _playbackSessionGeneration.value
        val requestKey = "${expectedGen}_${anchorSeed.id}_${upcomingCount}_$shouldAppend"
        if (recommendationsJob?.isActive == true && activeRecommendationRequestKey == requestKey) {
            return
        }
        fetchSmartRecommendations(song = anchorSeed, autoAppend = shouldAppend, targetCount = AUTOPLAY_TARGET_UPCOMING)
    }

    private suspend fun loadBoundedFavoriteSnapshot(): List<Song> {
        return runCatching {
            favoriteDao.observeFavoriteSongs().firstOrNull()?.take(25)?.map { it.toDomain() } ?: emptyList()
        }.getOrDefault(emptyList())
    }

    private suspend fun fetchAndPlayNextInfiniteTrack(retryCount: Int = 0) {
        if (!_isSmartAutoplay.value || sessionIsSpecialContent || isLocalSessionOnly() || !isOnlineNow()) {
            playbackIntent = PlaybackIntent.USER_PAUSED
            _isPlayingFlow.value = false
            wakeLockManager.releasePlaybackWakeLock()
            _playerState.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    playbackIntent = PlaybackIntent.USER_PAUSED
                )
            }
            updateState()
            return
        }

        val expectedGen = _playbackSessionGeneration.value
        val seedSong = getAnchorSeedSongLocked() ?: return
        val sourceSnapshot = activeQueueSourceType
        val artistSnapshot = activeSeedArtistName
        val lockedLangSnapshot = lockedSessionLanguage
        val lockedMoodSnapshot = lockedSessionMood
        val specialSnapshot = sessionIsSpecialContent
        val refillIter = sessionRefillIteration++
        val upcomingSnapshot = if (currentIndex in currentQueue.indices) {
            currentQueue.subList(currentIndex + 1, currentQueue.size).map { it.song }
        } else emptyList()
        val historySnapshot = (recentPlayedSessionSongs.toList() + if (currentIndex in currentQueue.indices) {
            currentQueue.subList(0, (currentIndex + 1).coerceAtMost(currentQueue.size)).map { it.song }
        } else emptyList()).distinctBy { it.id }
        val excludedSnapshot = (sessionPlayedCanonicalKeys + sessionRemovedCanonicalKeys).toSet()
        val dislikedSnapshot = dislikedSessionSongIds.toSet()

        val result = withContext(dispatchers.io) {
            val favoriteSnapshot = loadBoundedFavoriteSnapshot()
            val execCtx = QueueSessionExecutionContext(
                lockedLanguage = lockedLangSnapshot,
                lockedMood = lockedMoodSnapshot,
                isSpecialContentSession = specialSnapshot,
                refillIteration = refillIter,
                favoriteSongs = favoriteSnapshot
            )
            withContext(execCtx) {
                runCatching {
                    effectiveQueueEngine.fetchNextRecommendedTracks(
                        seedSong = seedSong,
                        sourceType = sourceSnapshot,
                        seedArtistName = artistSnapshot,
                        existingUpcomingSongs = upcomingSnapshot,
                        recentlyPlayedSongs = historySnapshot,
                        excludedCanonicalKeys = excludedSnapshot,
                        dislikedSongIds = dislikedSnapshot,
                        limit = AUTOPLAY_TARGET_UPCOMING
                    )
                }.getOrNull()
            }
        }

        if (expectedGen != _playbackSessionGeneration.value ||
            playbackIntent == PlaybackIntent.USER_STOPPED ||
            !_isSmartAutoplay.value ||
            sessionIsSpecialContent ||
            isLocalSessionOnly(currentSong)
        ) {
            return
        }

        var sessionLockChanged = false
        if (result != null) {
            if (lockedSessionLanguage == null && result.anchorLanguage != null) {
                lockedSessionLanguage = result.anchorLanguage
                sessionLockChanged = true
            }
            if (lockedSessionMood == QueueMood.NEUTRAL && result.anchorMood != QueueMood.NEUTRAL) {
                lockedSessionMood = result.anchorMood
                sessionLockChanged = true
            }
            _currentVibe.value = QueueRecommendationEngine.toVibeClassification(
                lockedSessionLanguage ?: result.anchorLanguage,
                if (lockedSessionMood != QueueMood.NEUTRAL) lockedSessionMood else result.anchorMood
            )
            _smartRecommendations.value = result.rankedPreviewPool
        }

        val liveBlockedIds = HashSet<String>().apply {
            currentSong?.let {
                add(it.id)
                add(it.id.removePrefix("yt_"))
            }
            currentQueue.forEach {
                add(it.song.id)
                add(it.song.id.removePrefix("yt_"))
            }
        }
        val liveBlockedCanonical = HashSet<String>().apply {
            addAll(sessionPlayedCanonicalKeys)
            addAll(sessionRemovedCanonicalKeys)
            currentQueue.forEach { addAll(QueueRecommendationPlanner.equivalentTrackKeys(it.song)) }
        }
        val effectiveLockedLang = lockedSessionLanguage ?: result?.anchorLanguage
        val effectiveLockedMood = if (lockedSessionMood != QueueMood.NEUTRAL) {
            lockedSessionMood
        } else {
            result?.anchorMood ?: QueueMood.NEUTRAL
        }

        val candidates = result?.selectedForQueue?.filter { candidate ->
            val decision = QueueAdmissionGate.evaluateCandidate(
                candidate = candidate,
                seedSong = seedSong,
                lockedLanguage = effectiveLockedLang,
                lockedMood = effectiveLockedMood,
                sourceType = sourceSnapshot,
                blockedIds = liveBlockedIds,
                blockedCanonicalKeys = liveBlockedCanonical,
                dislikedSongIds = dislikedSessionSongIds,
                isSpecialContentSession = sessionIsSpecialContent,
                sessionGenerationMatches = (expectedGen == _playbackSessionGeneration.value),
                sourceLabel = "playback_infinite"
            )
            if (decision.admitted) {
                liveBlockedIds.add(candidate.id)
                liveBlockedIds.add(candidate.id.removePrefix("yt_"))
                liveBlockedCanonical.addAll(QueueRecommendationPlanner.equivalentTrackKeys(candidate))
            }
            decision.admitted
        }.orEmpty()

        if (candidates.isNotEmpty()) {
            val now = System.currentTimeMillis()
            currentQueue.addAll(candidates.mapIndexed { idx, s ->
                QueueItem(
                    id = "${s.id}_${now}_${idx}_${java.util.UUID.randomUUID().toString().take(6)}",
                    song = s,
                    originalIndex = currentQueue.size + idx,
                    isCurrent = false,
                    tier = QueueItemTier.AUTOPLAY_RECOMMENDATION,
                    addedAtMs = now
                )
            })
            currentIndex++
            trimHistoryWindowIfNeededLocked()
            val nextTrack = currentQueue[currentIndex].song
            recordPlayedTrackCanonicalKey(nextTrack)
            startPlayback(nextTrack, retryCount)
            triggerUpcomingPrefetch()
            persistQueue()
        } else if (currentQueue.isNotEmpty() && _playerState.value.repeatMode == PlaybackRepeatMode.ALL) {
            if (sessionLockChanged) persistQueue()
            currentIndex = 0
            startPlayback(currentQueue[0].song, retryCount)
        } else {
            if (sessionLockChanged) persistQueue()
            playbackIntent = PlaybackIntent.USER_PAUSED
            _isPlayingFlow.value = false
            wakeLockManager.releasePlaybackWakeLock()
            _playerState.update {
                it.copy(
                    isPlaying = false,
                    isBuffering = false,
                    playbackIntent = PlaybackIntent.USER_PAUSED
                )
            }
            updateState()
        }
    }

    private fun fetchSmartRecommendations(
        song: Song,
        autoAppend: Boolean = false,
        targetCount: Int = AUTOPLAY_TARGET_UPCOMING
    ) {
        val anchorSeed = getAnchorSeedSongLocked() ?: song
        if (sessionIsSpecialContent || isLocalSessionOnly(anchorSeed) || !isOnlineNow()) return
        val expectedGen = _playbackSessionGeneration.value
        val upcomingCountAtDispatch = if (currentIndex in currentQueue.indices) {
            (currentQueue.size - 1 - currentIndex).coerceAtLeast(0)
        } else 0
        val requestKey = "${expectedGen}_${anchorSeed.id}_${upcomingCountAtDispatch}_$autoAppend"
        if (recommendationsJob?.isActive == true && activeRecommendationRequestKey == requestKey) {
            return
        }

        val upcomingSnapshot = if (currentIndex in currentQueue.indices) {
            currentQueue.subList(currentIndex + 1, currentQueue.size).map { it.song }
        } else emptyList()
        val historySnapshot = (recentPlayedSessionSongs.toList() + if (currentIndex in currentQueue.indices) {
            currentQueue.subList(0, (currentIndex + 1).coerceAtMost(currentQueue.size)).map { it.song }
        } else emptyList()).distinctBy { it.id }
        val sourceSnapshot = activeQueueSourceType
        val artistSnapshot = activeSeedArtistName
        val lockedLangSnapshot = lockedSessionLanguage
        val lockedMoodSnapshot = lockedSessionMood
        val specialSnapshot = sessionIsSpecialContent
        val refillIter = if (autoAppend) sessionRefillIteration++ else sessionRefillIteration
        val excludedSnapshot = (sessionPlayedCanonicalKeys + sessionRemovedCanonicalKeys).toSet()
        val dislikedSnapshot = dislikedSessionSongIds.toSet()

        recommendationsJob?.cancel()
        activeRecommendationRequestKey = requestKey
        isReplenishingQueue = true

        recommendationsJob = engineScope.launch(dispatchers.io) {
            try {
                val favoriteSnapshot = loadBoundedFavoriteSnapshot()
                val execCtx = QueueSessionExecutionContext(
                    lockedLanguage = lockedLangSnapshot,
                    lockedMood = lockedMoodSnapshot,
                    isSpecialContentSession = specialSnapshot,
                    refillIteration = refillIter,
                    favoriteSongs = favoriteSnapshot
                )
                val result = withContext(execCtx) {
                    effectiveQueueEngine.fetchNextRecommendedTracks(
                        seedSong = anchorSeed,
                        sourceType = sourceSnapshot,
                        seedArtistName = artistSnapshot,
                        existingUpcomingSongs = upcomingSnapshot,
                        recentlyPlayedSongs = historySnapshot,
                        excludedCanonicalKeys = excludedSnapshot,
                        dislikedSongIds = dislikedSnapshot,
                        limit = targetCount.coerceAtLeast(AUTOPLAY_TARGET_UPCOMING)
                    )
                }

                commandMutex.withLock {
                    if (!isActive ||
                        expectedGen != _playbackSessionGeneration.value ||
                        playbackIntent == PlaybackIntent.USER_STOPPED ||
                        sessionIsSpecialContent ||
                        isLocalSessionOnly(currentSong)
                    ) {
                        return@withLock
                    }

                    var sessionLockChanged = false
                    if (lockedSessionLanguage == null && result.anchorLanguage != null) {
                        lockedSessionLanguage = result.anchorLanguage
                        sessionLockChanged = true
                    }
                    if (lockedSessionMood == QueueMood.NEUTRAL && result.anchorMood != QueueMood.NEUTRAL) {
                        lockedSessionMood = result.anchorMood
                        sessionLockChanged = true
                    }

                    _currentVibe.value = QueueRecommendationEngine.toVibeClassification(
                        lockedSessionLanguage ?: result.anchorLanguage,
                        if (lockedSessionMood != QueueMood.NEUTRAL) lockedSessionMood else result.anchorMood
                    )
                    _smartRecommendations.value = result.rankedPreviewPool

                    var queuePersistedInRefill = false
                    if (autoAppend && _isSmartAutoplay.value && shouldAutoAppendNowLocked()) {
                        val upcomingCount = if (currentIndex in currentQueue.indices) {
                            (currentQueue.size - 1 - currentIndex).coerceAtLeast(0)
                        } else 0
                        val needed = (targetCount - upcomingCount).coerceAtLeast(0)
                        if (needed > 0) {
                            val liveBlockedIds = HashSet<String>().apply {
                                currentSong?.let {
                                    add(it.id)
                                    add(it.id.removePrefix("yt_"))
                                }
                                currentQueue.forEach {
                                    add(it.song.id)
                                    add(it.song.id.removePrefix("yt_"))
                                }
                            }
                            val liveBlockedCanonical = HashSet<String>().apply {
                                addAll(sessionPlayedCanonicalKeys)
                                addAll(sessionRemovedCanonicalKeys)
                                currentQueue.forEach { addAll(QueueRecommendationPlanner.equivalentTrackKeys(it.song)) }
                            }
                            val effectiveLockedLang = lockedSessionLanguage ?: result.anchorLanguage
                            val effectiveLockedMood = if (lockedSessionMood != QueueMood.NEUTRAL) {
                                lockedSessionMood
                            } else {
                                result.anchorMood
                            }

                            val toAdd = result.selectedForQueue.filter { candidate ->
                                val decision = QueueAdmissionGate.evaluateCandidate(
                                    candidate = candidate,
                                    seedSong = anchorSeed,
                                    lockedLanguage = effectiveLockedLang,
                                    lockedMood = effectiveLockedMood,
                                    sourceType = sourceSnapshot,
                                    blockedIds = liveBlockedIds,
                                    blockedCanonicalKeys = liveBlockedCanonical,
                                    dislikedSongIds = dislikedSessionSongIds,
                                    isSpecialContentSession = sessionIsSpecialContent,
                                    sessionGenerationMatches = (expectedGen == _playbackSessionGeneration.value),
                                    sourceLabel = "playback_append"
                                )
                                if (decision.admitted) {
                                    liveBlockedIds.add(candidate.id)
                                    liveBlockedIds.add(candidate.id.removePrefix("yt_"))
                                    liveBlockedCanonical.addAll(QueueRecommendationPlanner.equivalentTrackKeys(candidate))
                                }
                                decision.admitted
                            }.take(needed)

                            if (toAdd.isNotEmpty()) {
                                val now = System.currentTimeMillis()
                                currentQueue.addAll(toAdd.mapIndexed { idx, s ->
                                    QueueItem(
                                        id = "${s.id}_${now}_${idx}_${java.util.UUID.randomUUID().toString().take(6)}",
                                        song = s,
                                        originalIndex = currentQueue.size + idx,
                                        isCurrent = false,
                                        tier = QueueItemTier.AUTOPLAY_RECOMMENDATION,
                                        addedAtMs = now
                                    )
                                })
                                updateState()
                                triggerUpcomingPrefetch()
                                persistQueue()
                                queuePersistedInRefill = true
                                LofiQLogger.d(
                                    LofiQLogger.Category.PLAYBACK,
                                    "[QUEUE_ENGINE] Appended +${toAdd.size} contextual tracks for '${anchorSeed.title}' " +
                                        "(source=$sourceSnapshot lockedLang=$effectiveLockedLang)"
                                )
                            }
                        }
                    }
                    // Persist newly resolved lockedSessionLanguage / lockedSessionMood even when refill yields 0 eligible tracks
                    if (sessionLockChanged && !queuePersistedInRefill) {
                        persistQueue()
                    }
                }
                if (expectedGen == _playbackSessionGeneration.value && _isSmartAutoplay.value) {
                    withContext(dispatchers.main) {
                        if (expectedGen == _playbackSessionGeneration.value) {
                            maybePreloadAfterQueueChange()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "Smart queue fetch failed: ${e.message}")
            } finally {
                isReplenishingQueue = false
            }
        }
    }

    private fun clearLyricsForTrackChange() {
        lyricsJob?.cancel()
        lyricsTranslationJob?.cancel()
        originalUnTranslatedLyrics = null
        _currentLyrics.value = null
        _isLyricsLoading.value = lyricsRepository != null
        _isTranslatingLyrics.value = false
        _lyricsTranslationNotice.value = null
    }

    private fun fetchLyricsForSong(song: Song) {
        lyricsJob?.cancel()
        lyricsTranslationJob?.cancel()
        originalUnTranslatedLyrics = null
        _isTranslatingLyrics.value = false
        _lyricsTranslationNotice.value = null
        if (lyricsRepository == null) {
            _currentLyrics.value = null
            _isLyricsLoading.value = false
            _lyricsTimingOffsetMs.value = 0L
            return
        }
        val requestedSongId = song.id
        val canonicalKey = com.lofiq.data.lyrics.matcher.LyricsIdentityMatcher.canonicalRecordingKey(song)
        lyricsJob = engineScope.launch(dispatchers.io) {
            _isLyricsLoading.value = true
            _currentLyrics.value = null
            delay(140L) // Coalesce rapid skip bursts before querying remote lyrics providers
            val savedOffset = runCatching { preferences.getLyricsTimingOffsetMs(canonicalKey) }.getOrDefault(0L)
            if (currentSong?.id == requestedSongId) {
                _lyricsTimingOffsetMs.value = savedOffset
            }
            try {
                val lyrics = lyricsRepository.getLyrics(song)
                if (currentSong?.id == requestedSongId) {
                    originalUnTranslatedLyrics = lyrics
                    _currentLyrics.value = lyrics
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "Lyrics fetch error: ${e.message}")
            } finally {
                if (currentSong?.id == requestedSongId || currentSong == null) {
                    _isLyricsLoading.value = false
                }
            }
        }
    }

    fun refreshLyrics() {
        val song = currentSong ?: return
        lyricsRepository?.invalidateSongCache(song)
        fetchLyricsForSong(song)
    }

    fun adjustLyricsTimingOffset(deltaMs: Long) {
        val song = currentSong ?: return
        val canonicalKey = com.lofiq.data.lyrics.matcher.LyricsIdentityMatcher.canonicalRecordingKey(song)
        val next = (_lyricsTimingOffsetMs.value + deltaMs).coerceIn(-5_000L, 5_000L)
        _lyricsTimingOffsetMs.value = next
        engineScope.launch(dispatchers.io) {
            runCatching { preferences.setLyricsTimingOffsetMs(canonicalKey, next) }
        }
    }

    fun resetLyricsTimingOffset() {
        val song = currentSong ?: return
        val canonicalKey = com.lofiq.data.lyrics.matcher.LyricsIdentityMatcher.canonicalRecordingKey(song)
        _lyricsTimingOffsetMs.value = 0L
        engineScope.launch(dispatchers.io) {
            runCatching { preferences.setLyricsTimingOffsetMs(canonicalKey, 0L) }
        }
    }

    fun translateCurrentLyrics(targetLanguageTag: String) {
        val repo = lyricsRepository ?: return
        val song = currentSong ?: return
        val baseLyrics = originalUnTranslatedLyrics ?: _currentLyrics.value ?: return
        if (baseLyrics.lines.isEmpty()) return
        val targetSongId = song.id
        lyricsTranslationJob?.cancel()
        lyricsTranslationJob = engineScope.launch(dispatchers.io) {
            _isTranslatingLyrics.value = true
            _lyricsTranslationNotice.value = null
            try {
                runCatching { preferences.setLyricsTranslationLanguage(targetLanguageTag) }
                when (val outcome = repo.translateLyrics(baseLyrics, targetLanguageTag)) {
                    is com.lofiq.data.lyrics.translation.LyricsTranslationOutcome.Success -> {
                        if (currentSong?.id == targetSongId) {
                            _currentLyrics.value = outcome.translatedLyrics
                        }
                    }
                    is com.lofiq.data.lyrics.translation.LyricsTranslationOutcome.SameLanguage -> {
                        if (currentSong?.id == targetSongId) {
                            _lyricsTranslationNotice.value = "Lyrics are already in the selected language."
                        }
                    }
                    is com.lofiq.data.lyrics.translation.LyricsTranslationOutcome.Unavailable -> {
                        if (currentSong?.id == targetSongId) {
                            _lyricsTranslationNotice.value = outcome.reason
                        }
                    }
                }
            } finally {
                _isTranslatingLyrics.value = false
            }
        }
    }

    fun clearLyricsTranslation() {
        lyricsTranslationJob?.cancel()
        _isTranslatingLyrics.value = false
        _lyricsTranslationNotice.value = null
        originalUnTranslatedLyrics?.let { _currentLyrics.value = it }
    }

    private fun addExcludedCanonicalKeyLocked(key: String) {
        if (key.isBlank()) return
        sessionRemovedCanonicalKeys.add(key)
        while (sessionRemovedCanonicalKeys.size > MAX_SESSION_EXCLUDED_KEYS) {
            val first = sessionRemovedCanonicalKeys.firstOrNull() ?: break
            sessionRemovedCanonicalKeys.remove(first)
        }
    }

    private fun markArtworkPrefetched(artworkUrl: String): Boolean {
        if (artworkUrl.isBlank()) return false
        synchronized(prefetchedArtworkUrls) {
            if (!prefetchedArtworkUrls.add(artworkUrl)) return false
            while (prefetchedArtworkUrls.size > MAX_PREFETCHED_ARTWORK_URLS) {
                val oldest = prefetchedArtworkUrls.firstOrNull() ?: break
                prefetchedArtworkUrls.remove(oldest)
            }
            return true
        }
    }

    private fun triggerUpcomingPrefetch() {
        if (currentIndex < 0 || currentIndex >= currentQueue.size) return
        val upcoming = currentQueue.drop(currentIndex + 1).take(3).map { it.song }.filter {
            it.providerId != "local" && it.providerId != "local_download" && !it.id.startsWith("content://")
        }
        if (upcoming.isNotEmpty()) {
            val isMetered = runCatching { networkQualityMonitor.connectivityState.value.isMetered }.getOrDefault(false)
            val quality = networkQualityMonitor.getEffectiveQuality(preferredQualityForActiveTransport())
            prefetchManager.prefetchNextTracks(upcoming, quality)

            // Warm up Coil image cache only on unmetered connections with bounded deduplication
            if (!isMetered) {
                prefetchArtworkJob?.cancel()
                prefetchArtworkJob = engineScope.launch(dispatchers.io) {
                    delay(180L)
                    for (nextSong in upcoming) {
                        val artworkUrl = nextSong.highResArtworkUrl.ifEmpty { nextSong.artworkUrl }
                        if (markArtworkPrefetched(artworkUrl)) {
                            runCatching {
                                val req = coil.request.ImageRequest.Builder(context)
                                    .data(artworkUrl)
                                    .size(400, 400)
                                    .allowHardware(true)
                                    .build()
                                coil.Coil.imageLoader(context).enqueue(req)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun getNextSong(): Song? {
        if (currentQueue.isEmpty()) return null
        if (_playerState.value.repeatMode == PlaybackRepeatMode.ONE) return null
        if (currentIndex < currentQueue.size - 1) {
            return currentQueue[currentIndex + 1].song
        }
        if (_playerState.value.repeatMode == PlaybackRepeatMode.ALL) {
            return currentQueue.firstOrNull()?.song
        }
        return null
    }

    private suspend fun resolveMediaItemForSong(
        song: Song,
        reqId: String = java.util.UUID.randomUUID().toString().take(8),
        retryCount: Int = 0,
        qualityOverride: AudioQuality? = null
    ): Pair<MediaItem, String> = withContext(dispatchers.io) {
        val isLocalDeviceTrack = song.providerId == "local" ||
                song.id.startsWith("content://") ||
                song.id.startsWith("file://") ||
                song.sourceUrl.startsWith("content://") ||
                song.sourceUrl.startsWith("file://") ||
                (song.providerId != "local_download" && song.sourceUrl.isNotBlank() && File(song.sourceUrl).exists())

        val lofiqDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "LofiQ")
        val cleanTitle = song.title.replace(Regex("""[\\/:*?"<>|]"""), "_").replace(Regex("""\s+"""), " ").trim()
        val cleanArtist = song.artist.replace(Regex("""[\\/:*?"<>|]"""), "_").replace(Regex("""\s+"""), " ").trim()
        val downloadDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "downloads")
        val legacyDownloadDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads")
        val safeSongId = song.id.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")

        val resolvedLocalDownloadFile = com.lofiq.data.download.AudioContainerIntegrityValidator.SUPPORTED_EXTENSIONS
            .firstNotNullOfOrNull { ext ->
                listOf(
                    File(lofiqDir, "$cleanTitle - $cleanArtist.$ext"),
                    File(lofiqDir, "$safeSongId.$ext"),
                    File(downloadDir, "$cleanTitle - $cleanArtist.$ext"),
                    File(downloadDir, "$safeSongId.$ext"),
                    File(legacyDownloadDir, "$safeSongId.$ext")
                ).firstOrNull { candidate ->
                    candidate.exists() &&
                        candidate.isFile &&
                        candidate.length() > com.lofiq.data.download.AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES
                }
            }

        val directSourceFile = song.sourceUrl
            .takeIf { it.isNotBlank() && !it.startsWith("content://") && !it.startsWith("file://") && !it.startsWith("http") }
            ?.let(::File)
            ?.takeIf { it.exists() && it.isFile && it.length() > com.lofiq.data.download.AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES }

        val isOfflineDownload = song.providerId == "local_download" ||
                song.sourceUrl.startsWith("content://") ||
                directSourceFile != null ||
                resolvedLocalDownloadFile != null

        val playUri: Uri
        val streamMimeType: String?
        val resolvedProvider: String

        if (isLocalDeviceTrack) {
            LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$reqId] Resolving LOCAL DEVICE track: '${song.title}'")
            val candidateUri = when {
                song.id.startsWith("content://") -> song.id
                song.sourceUrl.startsWith("content://") -> song.sourceUrl
                song.sourceUrl.startsWith("file://") -> song.sourceUrl
                song.id.startsWith("file://") -> song.id
                song.sourceUrl.isNotBlank() && File(song.sourceUrl).exists() -> Uri.fromFile(File(song.sourceUrl)).toString()
                else -> song.sourceUrl.ifBlank { song.id }
            }
            playUri = if (candidateUri.startsWith("content://") || candidateUri.startsWith("file://")) {
                Uri.parse(candidateUri)
            } else {
                Uri.fromFile(File(candidateUri))
            }
            streamMimeType = null
            resolvedProvider = "local"
        } else if (isOfflineDownload) {
            playUri = when {
                song.sourceUrl.startsWith("content://") || song.sourceUrl.startsWith("file://") -> {
                    Uri.parse(song.sourceUrl)
                }
                directSourceFile != null -> {
                    Uri.fromFile(directSourceFile)
                }
                resolvedLocalDownloadFile != null -> {
                    Uri.fromFile(resolvedLocalDownloadFile)
                }
                else -> {
                    Uri.fromFile(File(lofiqDir, "$cleanTitle - $cleanArtist.m4a"))
                }
            }
            LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$reqId] Resolving OFFLINE DOWNLOAD track: '${song.title}' uri=$playUri")
            streamMimeType = com.lofiq.data.download.AudioContainerIntegrityValidator.mimeTypeForPathOrUri(playUri.toString())
            resolvedProvider = "local_download"
        } else {
            LofiQLogger.i(LofiQLogger.Category.RESOLVER, "[RESOLVER][id=$reqId] Resolving stream for '${song.title}' [id: ${song.id}]")
            val cleanArtistName = song.artist
                .replace(Regex("""\d{1,2}:\d{2}(:\d{2})?$"""), "")
                .replace(Regex("""(?i)\(Original Motion Picture Soundtrack\)|\[Original Motion Picture Soundtrack\]"""), "")
                .replace(Regex("""(?i)\(From ".*?"\)|\(From '.*?'\)"""), "")
                .trim()
                .ifBlank { song.artist }

            val effectiveQuality = qualityOverride ?: networkQualityMonitor.getEffectiveQuality(preferredQualityForActiveTransport())
            if (retryCount > 0) {
                resolutionCache.invalidate("${song.id}_${effectiveQuality.name}")
            }
            val failedProvider = activePlaybackFailedProvider
            val resolvedHint = when {
                retryCount > 0 -> when {
                    failedProvider == "youtube" ||
                        song.providerId == "youtube" ||
                        com.lofiq.resolver.core.TrackIdentityMatcher.extractYouTubeVideoId(song.id) != null -> "jiosaavn"
                    failedProvider == "jiosaavn" || song.providerId == "jiosaavn" -> "youtube"
                    else -> "jiosaavn"
                }
                song.providerId == "jiosaavn" || song.providerId == "youtube" -> song.providerId
                com.lofiq.resolver.core.TrackIdentityMatcher.extractYouTubeVideoId(song.id) != null -> "youtube"
                else -> null
            }
            val forcePoToken = retryCount > 0 && (
                failedProvider == "youtube" ||
                    song.providerId == "youtube" ||
                    com.lofiq.resolver.core.TrackIdentityMatcher.extractYouTubeVideoId(song.id) != null
                )
            val request = ResolveRequest(
                songId = song.id,
                songTitle = song.title,
                artistName = cleanArtistName,
                albumName = song.album,
                durationSeconds = song.durationSeconds,
                preferredQuality = effectiveQuality,
                providerHint = resolvedHint,
                language = song.language,
                forceYouTubePoToken = forcePoToken,
                failedProviderId = failedProvider
            )
            val resolution = resolverManager.resolve(request)
            streamTelemetryBySongId[song.id] = StreamTelemetryHint(
                songId = song.id,
                providerId = resolution.providerId,
                requestedQuality = effectiveQuality.name,
                deliveredBitrateKbps = resolution.bitrateKbps,
                codec = resolution.codec,
                sampleRateHz = resolution.sampleRate,
                isBitrateEstimated = resolution.providerId == "jiosaavn" || resolution.providerId == "direct_http"
            )
            LofiQLogger.i(
                LofiQLogger.Category.RESOLVER,
                "[RESOLVER][id=$reqId] SUCCESS: mimeType=${resolution.mimeType}, bitrate=${resolution.bitrateKbps}kbps, provider=${resolution.providerId}"
            )
            playUri = Uri.parse(resolution.streamUrl)
            streamMimeType = when {
                resolution.mimeType.contains("webm", ignoreCase = true) -> androidx.media3.common.MimeTypes.AUDIO_WEBM
                resolution.mimeType.contains("ogg", ignoreCase = true) || resolution.mimeType.contains("opus", ignoreCase = true) -> androidx.media3.common.MimeTypes.AUDIO_OGG
                else -> null
            }
            resolvedProvider = resolution.providerId
        }

        val artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl }
        val metadataBuilder = MediaMetadata.Builder()
            .setTitle(song.title)
            .setDisplayTitle(song.title)
            .setArtist(song.artist)
            .setSubtitle(song.artist)
            .setDescription(song.album)
            .setAlbumTitle(song.album)
            .setAlbumArtist(song.artist)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .setIsPlayable(true)

        if (artworkUrl.isNotEmpty()) {
            metadataBuilder.setArtworkUri(Uri.parse(artworkUrl))
        }
        val mediaMetadata = metadataBuilder.build()

        val mediaItemBuilder = MediaItem.Builder()
            .setMediaId(song.id)
            .setUri(playUri)
            .setMediaMetadata(mediaMetadata)

        if (streamMimeType != null) {
            mediaItemBuilder.setMimeType(streamMimeType)
        }

        Pair(mediaItemBuilder.build(), resolvedProvider)
    }

    private fun preloadNextTrack() {
        val nextItem = currentQueue.getOrNull(currentIndex + 1)
        if (nextItem != null &&
            nextItem.tier == QueueItemTier.AUTOPLAY_RECOMMENDATION &&
            !isUpcomingAutoplayItemEligibleLocked(nextItem)
        ) {
            engineScope.launch {
                commandMutex.withLock {
                    if (pruneInvalidUpcomingAutoplayItemsLocked()) {
                        updateState()
                        persistQueue()
                        checkAndReplenishQueueLocked()
                    }
                }
            }
            return
        }
        val nextSong = getNextSong() ?: return
        if (isTransitioning || failedPreloadForTrackIds.contains(nextSong.id)) {
            return
        }
        val isNextOfflinePlayable = com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, nextSong)
        if (!isNextOfflinePlayable && !isOnlineNow()) {
            return
        }
        if (secondarySongId == nextSong.id &&
            (secondarySlotState == SecondarySlotState.READY || secondarySlotState == SecondarySlotState.PREPARING)
        ) {
            return
        }
        if (inFlightPreloadSongId == nextSong.id) {
            return
        }

        val expectedSessionGen = _playbackSessionGeneration.value
        preloadJob?.cancel()
        val targetEpoch = ++preloadEpoch
        inFlightPreloadSongId = nextSong.id
        secondarySlotState = SecondarySlotState.RESOLVING
        secondarySong = nextSong
        secondarySongId = nextSong.id
        secondaryPreparedMediaItem = null
        secondaryArtworkBytes = null

        // Acquire preload WakeLock so background network resolution doesn't get suspended by kernel CPU sleep
        wakeLockManager.acquirePreloadWakeLock(timeoutMs = 25_000L)
        diagnosticLogger.logPreload("START", nextSong.title, nextSong.id, targetEpoch)

        preloadJob = engineScope.launch(dispatchers.io) {
            try {
                LofiQLogger.i(
                    LofiQLogger.Category.PREFETCH,
                    "[PRELOAD] Resolving next track '${nextSong.title}' [id=${nextSong.id}] for secondary slot (epoch=$targetEpoch)"
                )
                val (mediaItem, resolvedProvider) = resolveMediaItemForSong(
                    song = nextSong,
                    reqId = "pre-${nextSong.id.take(6)}"
                )

                var cachedBytes: ByteArray? = null
                val artworkUrl = com.lofiq.core.common.ArtworkUtils.getOptimalArtwork(nextSong)
                if (artworkUrl.isNotBlank()) {
                    runCatching {
                        val loader = coil.Coil.imageLoader(context)
                        val req = coil.request.ImageRequest.Builder(context)
                            .data(artworkUrl)
                            .size(500, 500)
                            .allowHardware(false)
                            .build()
                        val result = loader.execute(req)
                        val bitmap = (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                        if (bitmap != null) {
                            val stream = java.io.ByteArrayOutputStream()
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, stream)
                            cachedBytes = stream.toByteArray()
                        }
                    }
                }

                withContext(dispatchers.main) {
                    commandMutex.withLock {
                        if (!isActive ||
                            expectedSessionGen != _playbackSessionGeneration.value ||
                            targetEpoch != preloadEpoch ||
                            isTransitioning ||
                            playbackIntent == PlaybackIntent.USER_STOPPED ||
                            getNextSong()?.id != nextSong.id
                        ) {
                            wakeLockManager.releasePreloadWakeLock()
                            return@withLock
                        }
                        val nextSongIndex = findTargetIndexForSong(nextSong.id)
                        if (nextSongIndex in currentQueue.indices && currentQueue[nextSongIndex].song.id == nextSong.id) {
                            currentQueue[nextSongIndex] = currentQueue[nextSongIndex].copy(
                                song = currentQueue[nextSongIndex].song.copy(providerId = resolvedProvider)
                            )
                        }

                        val sec = secondaryPlayer
                        secondaryArtworkBytes = cachedBytes
                        secondaryPreparedMediaItem = mediaItem
                        secondarySlotState = SecondarySlotState.PREPARING
                        inFlightPreloadSongId = null

                        // Strict silent secondary preparation: volume=0%, paused at pos 0, never request audio focus
                        val secSlotIdx = if (isSlotAActive) 1 else 0
                        runCatching { audioEffectsController.onSlotTrackChanged(secSlotIdx, null) }
                        audioRoutingManager.applyPreferredDeviceToPlayer(sec)
                        sec.volume = 0f
                        sec.playWhenReady = false
                        sec.setAudioAttributes(mediaAudioAttributes, false)
                        sec.repeatMode = Player.REPEAT_MODE_OFF
                        sec.setMediaItem(mediaItem, /* startPositionMs = */ 0L)
                        sec.prepare()
                        if (sec.playbackState == Player.STATE_READY) {
                            secondarySlotState = SecondarySlotState.READY
                            wakeLockManager.releasePreloadWakeLock()
                        }
                        diagnosticLogger.logPreload(
                            if (secondarySlotState == SecondarySlotState.READY) "READY" else "PREPARING",
                            nextSong.title,
                            nextSong.id,
                            targetEpoch,
                            "state=$secondarySlotState"
                        )
                        LofiQLogger.i(
                            LofiQLogger.Category.PREFETCH,
                            "[SECONDARY_PLAYER] Loaded '${nextSong.title}' into slot ${if (isSlotAActive) "B" else "A"} (state=$secondarySlotState, vol=0%, playWhenReady=false)"
                        )
                    }
                }
            } catch (e: CancellationException) {
                wakeLockManager.releasePreloadWakeLock()
                throw e
            } catch (e: Exception) {
                wakeLockManager.releasePreloadWakeLock()
                diagnosticLogger.logPreload("FAILED", nextSong.title, nextSong.id, targetEpoch, e.message ?: "unknown")
                withContext(dispatchers.main) {
                    commandMutex.withLock {
                        if (targetEpoch == preloadEpoch) {
                            failedPreloadForTrackIds.add(nextSong.id)
                            invalidateSecondaryPreload("preloadFailed:${e.message}")
                        }
                    }
                }
                LofiQLogger.w(
                    LofiQLogger.Category.PLAYBACK,
                    "[PLAYBACK_RECOVERY] [PRELOAD] Isolated failure preloading '${nextSong.title}': ${e.message}. Active track undisturbed."
                )
            }
        }
    }

    private fun startPlayback(
        song: Song,
        retryCount: Int = 0,
        allowAutoSkipOnFailure: Boolean = false
    ) {
        startPlaybackInternal(song, retryCount, allowAutoSkipOnFailure = allowAutoSkipOnFailure)
    }

    private fun startPlaybackInternal(
        song: Song,
        retryCount: Int = 0,
        initialSeekMs: Long = 0L,
        allowAutoSkipOnFailure: Boolean = false,
        networkRetryAttempt: Int = 0
    ) {
        clearPendingNetworkRecoveryLocked()
        pausedBySystemAudioFocus = false
        audioTrackRetryCount = 0
        currentSongRetryCount = retryCount
        currentNetworkRetryAttempt = networkRetryAttempt
        if (retryCount == 0 && networkRetryAttempt == 0) {
            activePlaybackFailedProvider = null
            retryBaselinePositionMs = -1L
        } else {
            retryBaselinePositionMs = initialSeekMs.coerceAtLeast(0L)
        }
        playbackIntent = PlaybackIntent.PLAY
        val reqId = java.util.UUID.randomUUID().toString().take(8)
        activePlaybackId = reqId
        val expectedSessionGen = _playbackSessionGeneration.value
        diagnosticLogger.logPlaybackIntent(PlaybackIntent.PLAY, "startPlaybackInternal('${song.title}')")
        // Cancel in-flight auxiliary network work on track transitions so active track
        // stream resolution & ExoPlayer buffering never compete for sockets/CPU during skips.
        cancelFadeAndRestoreVolume(clearPreload = true)
        playbackJob?.cancel()
        prefetchManager.cancelAll()
        prefetchArtworkJob?.cancel()
        artworkJob?.cancel()
        recommendationsJob?.cancel()
        lyricsJob?.cancel()
        failedPreloadForTrackIds.clear()
        wakeLockManager.acquirePlaybackWakeLock(timeoutMs = 25_000L)
        engineScope.launch(dispatchers.io) {
            preferences.setExplicitlyStopped(false)
        }
        playbackJob = engineScope.launch {
            loadAndPlaySong(
                song = song,
                retryCount = retryCount,
                initialSeekMs = initialSeekMs,
                allowAutoSkipOnFailure = allowAutoSkipOnFailure,
                networkRetryAttempt = networkRetryAttempt,
                reqId = reqId,
                expectedSessionGen = expectedSessionGen
            )
        }
    }

    private suspend fun loadAndPlaySong(
        song: Song,
        retryCount: Int = 0,
        initialSeekMs: Long = 0L,
        allowAutoSkipOnFailure: Boolean = false,
        networkRetryAttempt: Int = 0,
        reqId: String = java.util.UUID.randomUUID().toString().take(8),
        expectedSessionGen: Long = _playbackSessionGeneration.value
    ) {
        activePlaybackId = reqId
        activePlaybackStartEpochMs = System.currentTimeMillis()

        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$reqId] PLAY_REQUEST for '${song.title}' [id: ${song.id}] (attempt=${retryCount + 1})")

        _currentSongFlow.value = song
        _currentTrackIdFlow.value = song.id
        _isPlayingFlow.value = true
        _isBufferingFlow.value = true
        _playbackProgress.value = PlaybackProgress(initialSeekMs, song.durationMs, 0L)

        val isLocalDeviceTrack = song.providerId == "local" ||
                song.id.startsWith("content://") ||
                song.id.startsWith("file://") ||
                song.sourceUrl.startsWith("content://") ||
                song.sourceUrl.startsWith("file://") ||
                (song.providerId != "local_download" && song.sourceUrl.isNotBlank() && File(song.sourceUrl).exists())

        clearLyricsForTrackChange()

        _playerState.update {
            it.copy(
                currentSong = song,
                activeProviderId = song.providerId,
                isBuffering = true,
                isPlaying = true,
                isCrossfading = false,
                isWaitingForNetwork = false,
                errorMessage = null,
                currentPositionMs = initialSeekMs,
                durationMs = song.durationMs,
                playbackIntent = PlaybackIntent.PLAY
            )
        }
        updateState()

        try {
            // Stop and clear any previous track before async resolution so old audio can never
            // keep playing or desync UI progress/seekbar if the new track fails or stalls.
            withContext(dispatchers.main) {
                if (activePlaybackId == reqId && _playbackSessionGeneration.value == expectedSessionGen) {
                    stopStaleActiveMediaIfMismatched(expectedSongId = song.id)
                }
            }
            val (mediaItem, activeProvider) = resolveMediaItemForSong(song, reqId, retryCount)
            var staleOrPaused = false
            commandMutex.withLock {
                if (activePlaybackId != reqId ||
                    _playbackSessionGeneration.value != expectedSessionGen ||
                    !currentCoroutineContext().isActive ||
                    playbackIntent != PlaybackIntent.PLAY
                ) {
                    staleOrPaused = true
                    wakeLockManager.releasePlaybackWakeLock()
                    updateState()
                    return@withLock
                }

                if (currentIndex in currentQueue.indices && currentQueue[currentIndex].song.id == song.id) {
                    currentQueue[currentIndex] = currentQueue[currentIndex].copy(
                        song = currentQueue[currentIndex].song.copy(providerId = activeProvider)
                    )
                }

                _playerState.update {
                    it.copy(
                        activeProviderId = activeProvider,
                        currentSong = (it.currentSong ?: song).takeIf { cur -> cur.id == song.id }?.copy(providerId = activeProvider)
                            ?: it.currentSong
                    )
                }

                withContext(dispatchers.main) {
                    if (!isActive ||
                        activePlaybackId != reqId ||
                        _playbackSessionGeneration.value != expectedSessionGen ||
                        playbackIntent != PlaybackIntent.PLAY
                    ) {
                        staleOrPaused = true
                        wakeLockManager.releasePlaybackWakeLock()
                        return@withContext
                    }
                    audioFocusManager.requestAudioFocus()
                    runCatching {
                        val serviceIntent = Intent(context, LofiQMediaSessionService::class.java)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(serviceIntent)
                        } else {
                            context.startService(serviceIntent)
                        }
                    }
                    val active = activePlayer
                    val activeSlotIdx = if (isSlotAActive) 0 else 1
                    runCatching {
                        audioEffectsController.onSlotTrackChanged(activeSlotIdx, null)
                        audioEffectsController.setActiveSlot(isSlotAActive, active.audioSessionId)
                    }
                    diagnosticLogger.logPlayerState(
                        slot = if (isSlotAActive) "A" else "B",
                        state = "PREPARE_AND_PLAY",
                        isPlaying = true,
                        playWhenReady = true,
                        posMs = initialSeekMs,
                        durMs = song.durationMs,
                        reason = "startPlaybackInternal:reqId=$reqId"
                    )
                    LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[MEDIA3][id=$reqId][slot=${if (isSlotAActive) "A" else "B"}] PREPARE & PLAY at ${initialSeekMs}ms")
                    audioRoutingManager.applyPreferredDeviceToPlayer(active)
                    active.volume = masterVolumeScale
                    active.setAudioAttributes(mediaAudioAttributes, false)
                    active.repeatMode = Player.REPEAT_MODE_OFF
                    active.playWhenReady = true
                    if (initialSeekMs > 0L) {
                        active.setMediaItem(mediaItem, initialSeekMs)
                    } else {
                        active.setMediaItem(mediaItem, /* resetPosition = */ true)
                    }
                    active.prepare()
                    active.play()
                }
            }
            if (staleOrPaused) {
                return
            }
            // Persist history on engineScope once playback commits so rapid skips do not cancel recording.
            engineScope.launch(dispatchers.io) {
                runCatching {
                    val lofiqDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "LofiQ")
                    val cleanTitle = song.title.replace(Regex("""[\\/:*?"<>|]"""), "_").replace(Regex("""\s+"""), " ").trim()
                    val cleanArtist = song.artist.replace(Regex("""[\\/:*?"<>|]"""), "_").replace(Regex("""\s+"""), " ").trim()
                    val downloadDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads")
                    val safeSongId = song.id.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")
                    val exts = com.lofiq.data.download.AudioContainerIntegrityValidator.SUPPORTED_EXTENSIONS
                    val lofiqFile = exts.firstNotNullOfOrNull { ext ->
                        File(lofiqDir, "$cleanTitle - $cleanArtist.$ext").takeIf { it.exists() && it.length() > 10_000L }
                    } ?: File(lofiqDir, "$cleanTitle - $cleanArtist.mp3")
                    val downloadFile = exts.firstNotNullOfOrNull { ext ->
                        File(downloadDir, "$safeSongId.$ext").takeIf { it.exists() && it.length() > 10_000L }
                    } ?: File(downloadDir, "$safeSongId.mp3")

                    val existing = songDao.getById(song.id)
                    val isOfflineDownload = song.providerId == "local_download" ||
                            existing?.providerId == "local_download" ||
                            (song.sourceUrl.isNotBlank() && (song.sourceUrl.startsWith("content://") || (File(song.sourceUrl).exists() && File(song.sourceUrl).length() > 10_000L))) ||
                            (lofiqFile.exists() && lofiqFile.length() > 10_000L) ||
                            (downloadFile.exists() && downloadFile.length() > 10_000L)

                    val effectiveProviderId = if (isOfflineDownload) "local_download" else song.providerId
                    val effectiveSourceUrl = when {
                        isOfflineDownload && lofiqFile.exists() && lofiqFile.length() > 10_000L -> lofiqFile.absolutePath
                        isOfflineDownload && downloadFile.exists() && downloadFile.length() > 10_000L -> downloadFile.absolutePath
                        isOfflineDownload && existing?.sourceUrl?.isNotBlank() == true -> existing.sourceUrl
                        isOfflineDownload && song.sourceUrl.isNotBlank() -> song.sourceUrl
                        isOfflineDownload || isLocalDeviceTrack -> (song.sourceUrl.ifBlank { mediaItem.localConfiguration?.uri.toString() })
                        else -> mediaItem.localConfiguration?.uri.toString()
                    }

                    songDao.insertOrUpdate(
                        SongEntity(
                            id = song.id,
                            title = song.title,
                            artist = song.artist,
                            album = song.album,
                            durationSeconds = song.durationSeconds,
                            artworkUrl = song.artworkUrl.ifBlank { existing?.artworkUrl.orEmpty() },
                            highResArtworkUrl = song.highResArtworkUrl.ifBlank { existing?.highResArtworkUrl.orEmpty() },
                            sourceUrl = effectiveSourceUrl,
                            providerId = effectiveProviderId,
                            quality = song.quality.name,
                            addedAt = existing?.addedAt ?: System.currentTimeMillis()
                        )
                    )
                    songDao.incrementPlayCount(song.id)
                    historyDao.recordHistory(
                        PlaybackHistoryEntity(
                            songId = song.id,
                            playedAt = System.currentTimeMillis(),
                            durationPlayedSeconds = 0
                        )
                    )
                    databaseHealthTracker?.reportHealthy()
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    // Keep active audio streaming uninterrupted if local database persistence fails
                    databaseHealthTracker?.reportFailure(error)
                }
            }
            // Start auxiliary jobs ONLY after active track MediaItem is handed to ExoPlayer,
            // preventing socket/bandwidth contention during initial stream resolution & rapid skips.
            fetchLyricsForSong(song)
            if (activePlaybackId == reqId && _playbackSessionGeneration.value == expectedSessionGen) {
                commandMutex.withLock {
                    if (activePlaybackId == reqId &&
                        _playbackSessionGeneration.value == expectedSessionGen &&
                        playbackIntent == PlaybackIntent.PLAY
                    ) {
                        refreshOrReplenishAfterTrackStartLocked(song)
                        if (!isLocalDeviceTrack && isOnlineNow()) {
                            triggerUpcomingPrefetch()
                        }
                    }
                }
            }

            val artworkUrl = song.highResArtworkUrl.ifEmpty { song.artworkUrl }
            if (artworkUrl.isNotEmpty()) {
                artworkJob?.cancel()
                artworkJob = engineScope.launch(dispatchers.io) {
                    delay(120L)
                    runCatching {
                        val loader = coil.Coil.imageLoader(context)
                        val req = coil.request.ImageRequest.Builder(context)
                            .data(artworkUrl)
                            .size(384, 384)
                            .precision(coil.size.Precision.INEXACT)
                            .allowHardware(false)
                            .build()
                        val result = loader.execute(req)
                        val bitmap = (result.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
                        if (bitmap != null && activePlaybackId == reqId) {
                            val stream = java.io.ByteArrayOutputStream()
                            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, stream)
                            val bytes = stream.toByteArray()
                            withContext(dispatchers.main) {
                                runCatching {
                                    val active = activePlayer
                                    if (activePlaybackId == reqId && active.mediaItemCount > 0 && active.currentMediaItem?.mediaId == song.id) {
                                        val updatedMetadata = mediaItem.mediaMetadata.buildUpon()
                                            .setArtworkData(bytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                                            .build()
                                        active.playlistMetadata = updatedMetadata
                                    }
                                }
                            }
                        }
                    }
                }
            }

            consecutiveFailures = 0

        } catch (e: CancellationException) {
            wakeLockManager.releasePlaybackWakeLock()
            LofiQLogger.d(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$reqId] Playback job cancelled for '${song.title}'")
            throw e
        } catch (e: Exception) {
            wakeLockManager.releasePlaybackWakeLock()
            var nextAutoSkipCandidate: Song? = null
            var nextAutoSkipReqId: String? = null
            var shouldFetchInfinite = false
            var shouldReturnEarly = false

            commandMutex.withLock {
                if (activePlaybackId != reqId || _playbackSessionGeneration.value != expectedSessionGen) {
                    LofiQLogger.d(
                        LofiQLogger.Category.PLAYBACK,
                        "[PLAYBACK][id=$reqId] Ignoring stale playback error for '${song.title}' (activeReq=$activePlaybackId)"
                    )
                    shouldReturnEarly = true
                    return@withLock
                }

                diagnosticLogger.logTermination(
                    PlaybackDiagnosticLogger.CATEGORY_STREAM_ERROR,
                    "Playback failed for '${song.title}': ${e.message}",
                    song.id
                )
                LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[PLAYBACK][id=$reqId] FAILED: ${e.message}", e)
                consecutiveFailures++

                engineScope.launch(dispatchers.io) {
                    resolutionCache.invalidate("${song.id}_${song.quality.name}")
                }

                val isOfflinePlayable = com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, song)
                val isOnlineValidated = isOnlineNow()
                val canEnterBoundedOnlineWait = !isOnlineValidated ||
                    com.lofiq.core.common.BoundedNetworkRetryPolicy.canRetry(networkRetryAttempt)
                if (canEnterBoundedOnlineWait &&
                    PlaybackNetworkRecoveryPolicy.shouldEnterWaitingForNetwork(
                        isTrackPlayableOffline = isOfflinePlayable,
                        isOnlineValidated = isOnlineValidated,
                        playbackIntent = playbackIntent,
                        error = e
                    )
                ) {
                    LofiQLogger.w(
                        LofiQLogger.Category.PLAYBACK,
                        "[PLAYBACK_RECOVERY] Entering waiting-for-network state for '${song.title}' at ${initialSeekMs}ms (netAttempt=$networkRetryAttempt)"
                    )
                    enterWaitingForNetworkLocked(
                        song = song,
                        resumePositionMs = initialSeekMs.coerceAtLeast(activePlayer.currentPosition.coerceAtLeast(0L)),
                        retryAttempt = if (!isOnlineValidated) 0 else networkRetryAttempt,
                        statusMessage = if (isOnlineValidated) "Connection unstable. Reconnecting…" else "Waiting for internet connection…"
                    )
                    updateState()
                    shouldReturnEarly = true
                    return@withLock
                }

                // Never silently skip to another song on explicit user track selection or after pause/stop;
                // only auto-advance during active background multi-track queue progression if allowed.
                if (playbackIntent == PlaybackIntent.PLAY &&
                    allowAutoSkipOnFailure &&
                    retryCount < 3 &&
                    currentIndex < currentQueue.size - 1
                ) {
                    LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[AUTO-SKIP] Skipping unplayable track '${song.title}' to next track")
                    currentIndex++
                    trimHistoryWindowIfNeededLocked()
                    val nextCandidate = currentQueue[currentIndex].song
                    recordPlayedTrackCanonicalKey(nextCandidate)
                    refreshOrReplenishAfterTrackStartLocked(nextCandidate)
                    nextAutoSkipCandidate = nextCandidate
                    val newReqId = java.util.UUID.randomUUID().toString().take(8)
                    activePlaybackId = newReqId
                    nextAutoSkipReqId = newReqId
                    return@withLock
                } else if (playbackIntent == PlaybackIntent.PLAY &&
                    allowAutoSkipOnFailure &&
                    retryCount < 3 &&
                    _isSmartAutoplay.value &&
                    isOnlineValidated &&
                    !isLocalSessionOnly(song)
                ) {
                    LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[AUTO-SKIP] Skipping unplayable track '${song.title}' to infinite track")
                    shouldFetchInfinite = true
                    return@withLock
                }

                val friendlyError = classifyPlaybackErrorMessage(e, isOnlineValidated)
                if (playbackIntent != PlaybackIntent.USER_STOPPED) {
                    playbackIntent = PlaybackIntent.USER_PAUSED
                }
                _isPlayingFlow.value = false
                _isWaitingForNetworkFlow.value = false
                _playbackProgress.value = PlaybackProgress(0L, song.durationMs, 0L)
                _playerState.update {
                    it.copy(
                        isBuffering = false,
                        isPlaying = false,
                        isReady = false,
                        isWaitingForNetwork = false,
                        currentPositionMs = 0L,
                        playbackIntent = playbackIntent,
                        errorMessage = friendlyError
                    )
                }
                if (isOnlineValidated && !com.lofiq.core.common.NetworkErrorClassifier.isLikelyNetworkFailure(e)) {
                    _playbackErrorFlow.tryEmit(friendlyError)
                } else if (isOnlineValidated) {
                    _playbackErrorFlow.tryEmit(friendlyError)
                }
            }

            if (shouldReturnEarly) return
            if (nextAutoSkipCandidate == null && !shouldFetchInfinite) {
                withContext(dispatchers.main) {
                    if (activePlaybackId == reqId && _playbackSessionGeneration.value == expectedSessionGen) {
                        stopStaleActiveMediaIfMismatched(expectedSongId = null)
                    }
                }
            }
            if (nextAutoSkipCandidate != null && nextAutoSkipReqId != null) {
                loadAndPlaySong(
                    song = nextAutoSkipCandidate!!,
                    retryCount = retryCount + 1,
                    allowAutoSkipOnFailure = true,
                    reqId = nextAutoSkipReqId!!,
                    expectedSessionGen = expectedSessionGen
                )
                return
            }
            if (shouldFetchInfinite) {
                fetchAndPlayNextInfiniteTrack(retryCount + 1)
                return
            }
        }
        updateState()
    }

    private fun handleTrackEnded() {
        engineScope.launch {
            commandMutex.withLock {
                if (isTransitioning) {
                    // Crossfade coroutine finishes and hands over smoothly; avoid double advance
                    return@withLock
                }
                val active = activePlayer
                val pos = active.currentPosition.coerceAtLeast(0L)
                val curSong = currentSong
                val expectedDur = maxOf(curSong?.durationMs ?: 0L, (curSong?.durationSeconds ?: 0L) * 1000L, active.duration.coerceAtLeast(0L))
                val isPrematureEnd = expectedDur > 30_000L && (pos < 20_000L || (pos < expectedDur - 15_000L && pos < (expectedDur * 0.85f).toLong()))

                if (isPrematureEnd && curSong != null && currentSongRetryCount < 2) {
                    currentSongRetryCount++
                    diagnosticLogger.logTermination(
                        PlaybackDiagnosticLogger.CATEGORY_PREMATURE_EOF,
                        "Premature EOF detected at ${pos}ms for '${curSong.title}' (expected ${expectedDur}ms, attempt $currentSongRetryCount/2)",
                        curSong.id, pos, expectedDur
                    )
                    if (!com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, curSong) &&
                        !isOnlineNow()
                    ) {
                        LofiQLogger.w(
                            LofiQLogger.Category.PLAYBACK,
                            "[PLAYBACK_RECOVERY] Premature EOF offline at ${pos}ms for '${curSong.title}' -> entering waiting-for-network state"
                        )
                        enterWaitingForNetworkLocked(curSong, resumePositionMs = pos, retryAttempt = 0)
                        return@withLock
                    }
                    LofiQLogger.w(
                        LofiQLogger.Category.PLAYBACK,
                        "[PLAYBACK_RECOVERY] Premature EOF detected at ${pos}ms for '${curSong.title}' (expected ${expectedDur}ms). Invalidation & recovery at current pos (attempt $currentSongRetryCount/2)."
                    )
                    wakeLockManager.acquirePlaybackWakeLock(25_000L)
                    resolutionCache.invalidate("${curSong.id}_${curSong.quality.name}")
                    startPlaybackInternal(curSong, retryCount = 0, initialSeekMs = pos)
                    return@withLock
                }

                LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[TRACK_ENDED] Finished current track [index=$currentIndex / size=${currentQueue.size}] at ${pos}ms")
                if (_playerState.value.repeatMode == PlaybackRepeatMode.ONE) {
                    active.seekTo(0L)
                    active.volume = masterVolumeScale
                    active.playWhenReady = true
                    active.prepare()
                    active.play()
                    return@withLock
                }

                if (pruneInvalidUpcomingAutoplayItemsLocked()) {
                    updateState()
                    persistQueue()
                }
                val nextSong = getNextSong()
                val sec = secondaryPlayer
                if (nextSong != null &&
                    secondarySongId == nextSong.id &&
                    sec.mediaItemCount > 0 &&
                    sec.playbackState == Player.STATE_READY
                ) {
                    LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[GAPLESS] Track ended -> immediate gapless handover to preloaded '${nextSong.title}'")
                    if (sec.currentPosition > 50L) {
                        sec.seekTo(0L)
                    }
                    performPlayerHandoverLocked(expectedIncomingSong = nextSong, isGapless = true)
                    return@withLock
                }

                if (currentIndex < currentQueue.size - 1) {
                    val isOnline = isOnlineNow()
                    if (!isOnline) {
                        val nextOfflineIdx = ((currentIndex + 1) until currentQueue.size).firstOrNull { idx ->
                            com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, currentQueue[idx].song)
                        }
                        if (nextOfflineIdx != null) {
                            recordPlayedTrackCanonicalKey(curSong)
                            currentIndex = nextOfflineIdx
                            trimHistoryWindowIfNeededLocked()
                            val nextLocal = currentQueue[currentIndex].song
                            recordPlayedTrackCanonicalKey(nextLocal)
                            startPlaybackInternal(nextLocal, allowAutoSkipOnFailure = true)
                            persistQueue()
                        } else {
                            val waitingSong = currentQueue[currentIndex + 1].song
                            currentIndex++
                            enterWaitingForNetworkLocked(waitingSong, resumePositionMs = 0L, retryAttempt = 0)
                        }
                    } else {
                        recordPlayedTrackCanonicalKey(curSong)
                        currentIndex++
                        trimHistoryWindowIfNeededLocked()
                        val upcoming = currentQueue[currentIndex].song
                        recordPlayedTrackCanonicalKey(upcoming)
                        startPlaybackInternal(upcoming, allowAutoSkipOnFailure = true)
                        refreshOrReplenishAfterTrackStartLocked(upcoming)
                        persistQueue()
                    }
                } else if (_playerState.value.repeatMode == PlaybackRepeatMode.ALL && currentQueue.isNotEmpty()) {
                    val isOnline = isOnlineNow()
                    val targetIdx = if (isOnline) {
                        0
                    } else {
                        currentQueue.indices.firstOrNull { idx ->
                            com.lofiq.core.common.OfflinePlayabilityChecker.isSongPlayableOffline(context, currentQueue[idx].song)
                        }
                    }
                    if (targetIdx != null) {
                        currentIndex = targetIdx
                        val wrapSong = currentQueue[targetIdx].song
                        startPlaybackInternal(wrapSong, allowAutoSkipOnFailure = true)
                        persistQueue()
                    } else {
                        currentIndex = 0
                        enterWaitingForNetworkLocked(currentQueue[0].song, resumePositionMs = 0L, retryAttempt = 0)
                    }
                } else {
                    if (isLocalSessionOnly(curSong) || !isOnlineNow() || !_isSmartAutoplay.value) {
                        playbackIntent = PlaybackIntent.USER_PAUSED
                        _isPlayingFlow.value = false
                        wakeLockManager.releasePlaybackWakeLock()
                        _playerState.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                playbackIntent = PlaybackIntent.USER_PAUSED
                            )
                        }
                    } else {
                        fetchAndPlayNextInfiniteTrack()
                    }
                }
            }
        }
    }

    private fun updateState() {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            updateStateDirect()
        } else {
            engineScope.launch(dispatchers.main) {
                updateStateDirect()
            }
        }
    }

    private fun updateStateDirect() {
        val active = activePlayer
        val current = if (currentIndex in currentQueue.indices) currentQueue[currentIndex].song else null
        val isCurrentInPlayer = current != null && active.currentMediaItem?.mediaId == current.id
        val isExoPlaying = isCurrentInPlayer && active.isPlaying
        val isResolvingPlayback = playbackJob?.isActive == true && playbackIntent == PlaybackIntent.PLAY
        val isBuffering = (isCurrentInPlayer && active.playbackState == Player.STATE_BUFFERING) || isResolvingPlayback
        val isReady = isCurrentInPlayer && active.playbackState == Player.STATE_READY
        val pos = if (isCurrentInPlayer) active.currentPosition.coerceAtLeast(0L) else 0L
        val dur = if (isCurrentInPlayer && active.duration > 0) active.duration else current?.durationMs ?: 0L
        val sessionId = active.audioSessionId

        val effectivePlaying = if (isResolvingPlayback) true else isExoPlaying
        val waitingRecovery = pendingNetworkRecovery
        val isWaiting = waitingRecovery != null && playbackIntent == PlaybackIntent.PLAY
        _isPlayingFlow.value = effectivePlaying
        _isWaitingForNetworkFlow.value = isWaiting

        _playerState.update {
            val resolvedPos = if (isWaiting) {
                waitingRecovery?.resumePositionMs ?: it.currentPositionMs
            } else {
                pos
            }
            it.copy(
                currentSong = current ?: it.currentSong,
                isPlaying = effectivePlaying,
                isBuffering = isBuffering,
                isReady = isReady,
                isCrossfading = isTransitioning,
                isWaitingForNetwork = isWaiting,
                currentPositionMs = resolvedPos,
                durationMs = if (dur > 0) dur else current?.durationMs ?: it.durationMs,
                queue = currentQueue.map { it.song },
                queueItems = currentQueue.mapIndexed { idx, it -> it.copy(originalIndex = idx, isCurrent = idx == currentIndex) },
                currentQueueIndex = currentIndex,
                activeAudioSessionId = if (sessionId != 0) sessionId else it.activeAudioSessionId,
                playbackIntent = playbackIntent,
                queueSourceType = activeQueueSourceType,
                isSmartAutoplayEnabled = _isSmartAutoplay.value
            )
        }
        _isBufferingFlow.value = com.lofiq.ui.components.isPlaybackActivelyBuffering(
            isPlayerBuffering = _playerState.value.isBuffering,
            playbackIntent = playbackIntent,
            isWaitingForNetwork = _isWaitingForNetworkFlow.value,
            hasPlaybackError = !_playerState.value.errorMessage.isNullOrBlank()
        )
        runCatching {
            com.lofiq.widget.MusicWidgetManager.updateAllWidgets(context)
        }
    }

    private fun schedulePersistQueueAsync() {
        debouncedPersistJob?.cancel()
        debouncedPersistJob = engineScope.launch {
            delay(140L)
            persistQueue()
        }
    }

    internal fun classifyPlaybackErrorMessage(e: Throwable, isOnlineValidated: Boolean): String {
        if (!isOnlineValidated) {
            return "No internet connection — you're offline. Downloaded and local music remain available."
        }
        val raw = e.message.orEmpty().lowercase()
        if (e is com.lofiq.resolver.core.ResolverException.Timeout) {
            return "Playback timed out while resolving stream. Tap Retry."
        }
        if (raw.contains("403") || raw.contains("expire")) {
            return "Stream link expired. Tap Retry to refresh."
        }
        if (e is com.lofiq.resolver.core.ResolverException.NetworkError ||
            e is java.io.IOException ||
            com.lofiq.core.common.NetworkErrorClassifier.isLikelyNetworkFailure(e)
        ) {
            return "Network connection failed while loading stream. Tap Retry."
        }
        return when (e) {
            is com.lofiq.resolver.core.ResolverException.AllProvidersFailed,
            is com.lofiq.resolver.core.ResolverException.SourceUnavailable,
            is com.lofiq.resolver.core.ResolverException.ProviderNotFound ->
                "This song is currently unavailable."
            else -> when {
                raw.contains("permission") || raw.contains("eacces") ->
                    "Storage permission needed to access this local audio file."
                raw.contains("enoent") || raw.contains("file not found") ->
                    "Audio file is missing from device storage."
                raw.contains("codec") || raw.contains("unsupported") ->
                    "Audio format is unsupported for this track."
                else -> e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Unable to play this track. Tap Retry."
            }
        }
    }

    private suspend fun persistQueue() {
        val queueCopy = currentQueue.toList()
        val idxCopy = currentIndex
        val sourceCopy = activeQueueSourceType
        val artistCopy = activeSeedArtistName
        val lockedLangCopy = lockedSessionLanguage?.name
        val lockedMoodCopy = lockedSessionMood.name
        val specialCopy = sessionIsSpecialContent
        val playedCopy = sessionPlayedCanonicalKeys.toList()
        val removedCopy = sessionRemovedCanonicalKeys.toList()

        withContext(dispatchers.io) {
            val snapshot = queueCopy.mapIndexed { index, item ->
                QueueSnapshotEntity(
                    songId = item.song.id,
                    orderIndex = index,
                    isCurrent = index == idxCopy
                )
            }
            runCatching {
                queueSnapshotDao.replaceQueue(snapshot)
                databaseHealthTracker?.reportHealthy()
            }.onFailure { error ->
                if (error is CancellationException) throw error
                databaseHealthTracker?.reportFailure(error)
            }
            val meta = QueueSessionSnapshot(
                schemaVersion = 2,
                sourceType = sourceCopy.name,
                seedArtistName = artistCopy,
                lockedLanguageName = lockedLangCopy,
                lockedMoodName = lockedMoodCopy,
                isSpecialContentSession = specialCopy,
                playedCanonicalKeys = playedCopy,
                removedCanonicalKeys = removedCopy,
                itemMeta = queueCopy.mapIndexed { index, item ->
                    QueueSessionItemMeta(
                        orderIndex = index,
                        tier = item.tier.name,
                        originalIndex = item.originalIndex,
                        addedAtMs = item.addedAtMs
                    )
                }
            )
            runCatching {
                preferences.saveQueueSessionMetadata(sessionJson.encodeToString(meta))
            }
        }
    }

    fun hasActivePlaybackSession(): Boolean {
        val state = _playerState.value
        if (state.isPlaying || state.isBuffering || state.isCrossfading) return true
        if (isTransitioning) return true
        if (pendingNetworkRecovery != null && playbackIntent == PlaybackIntent.PLAY) return true
        if (playbackJob?.isActive == true && playbackIntent == PlaybackIntent.PLAY) return true
        val active = activePlayer
        if (active.playWhenReady && active.playbackState != Player.STATE_IDLE && active.playbackState != Player.STATE_ENDED) {
            return true
        }
        return false
    }

    val currentSong: Song?
        get() = if (currentIndex in currentQueue.indices) currentQueue[currentIndex].song else null

    fun release() {
        sessionHandoverCallback = null
        offlineBufferingWatchdogJob?.cancel()
        networkRecoveryJob?.cancel()
        screenStateMonitor.stopMonitoring()
        audioFocusManager.abandonAudioFocus()
        audioRoutingManager.release()
        networkQualityMonitor.release()
        runCatching { audioEffectsController.release() }
        wakeLockManager.releaseAll()
        positionJob?.cancel()
        debouncedPersistJob?.cancel()
        playbackJob?.cancel()
        preloadJob?.cancel()
        recommendationsJob?.cancel()
        volumeFadeJob?.cancel()
        lyricsJob?.cancel()
        lyricsTranslationJob?.cancel()
        artworkJob?.cancel()
        prefetchArtworkJob?.cancel()
        synchronized(prefetchedArtworkUrls) {
            prefetchedArtworkUrls.clear()
        }
        engineScope.cancel()
    }

    private fun isHttpRejectionError(error: androidx.media3.common.PlaybackException): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                if (cur.responseCode in listOf(401, 403, 404, 410)) return true
            }
            val msg = cur.message?.lowercase().orEmpty()
            if (msg.contains("response code: 403") ||
                msg.contains("response code: 410") ||
                msg.contains("response code: 404") ||
                msg.contains("http 403")
            ) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }
}
