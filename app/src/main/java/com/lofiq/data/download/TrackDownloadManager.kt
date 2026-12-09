package com.lofiq.data.download

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.VisibleForTesting
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.core.common.NetworkQualityMonitor
import com.lofiq.core.common.NetworkTransportType
import com.lofiq.core.common.OfflinePlayabilityChecker
import com.lofiq.core.database.dao.FavoriteDao
import com.lofiq.core.database.dao.SongDao
import com.lofiq.core.database.entities.SongEntity
import com.lofiq.core.datastore.LofiQPreferences
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import com.lofiq.core.security.SafeFilePathValidator
import com.lofiq.data.repository.toDomain
import com.lofiq.data.repository.toEntity
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.manager.ResolverManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

enum class DownloadState {
    IDLE,
    QUEUED,
    RESOLVING,
    DOWNLOADING,
    PAUSED,
    WAITING_FOR_NETWORK,
    WAITING_FOR_WIFI,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class TrackDownloadInfo(
    val songId: String,
    val state: DownloadState = DownloadState.IDLE,
    val progress: Float = 0f, // 0.0f to 1.0f
    val localFilePath: String? = null,
    val errorMessage: String? = null,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = -1L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val isIndeterminate: Boolean = false,
    val targetQuality: AudioQuality = AudioQuality.HIGH,
    val deliveredContainerExt: String? = null,
    val deliveredBitrateKbps: Int = 0
)

data class DownloadStorageStats(
    val count: Int = 0,
    val totalBytes: Long = 0L,
    val activeOrQueuedCount: Int = 0,
    val partialBytes: Long = 0L
)

data class BulkDownloadResult(
    val totalRequested: Int = 0,
    val enqueuedCount: Int = 0,
    val alreadyDownloadedCount: Int = 0,
    val skippedActiveOrLocalCount: Int = 0,
    val insufficientSpace: Boolean = false
)

@Singleton
class TrackDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val resolverManager: ResolverManager,
    private val songDao: SongDao,
    private val favoriteDao: FavoriteDao,
    private val okHttpClient: OkHttpClient,
    private val dispatchers: DispatcherProvider,
    private val networkQualityMonitor: NetworkQualityMonitor,
    val notificationHelper: DownloadNotificationHelper = DownloadNotificationHelper(context),
    private val databaseHealthTracker: com.lofiq.core.database.safety.DatabaseHealthTracker? = null,
    private val preferences: LofiQPreferences? = null
) {
    companion object {
        const val MAX_CONCURRENT_DOWNLOADS: Int = 2
        const val MAX_TRANSIENT_RETRIES: Int = 3
        const val MAX_URL_REFRESH_ATTEMPTS: Int = 2
        private const val PROGRESS_PERSIST_INTERVAL_MS: Long = 750L
    }

    private enum class ControlAction {
        PAUSE,
        CANCEL
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io)
    private val _downloads = MutableStateFlow<Map<String, TrackDownloadInfo>>(emptyMap())
    val downloads: StateFlow<Map<String, TrackDownloadInfo>> = _downloads.asStateFlow()

    private val _storageStats = MutableStateFlow(DownloadStorageStats())
    val storageStats: StateFlow<DownloadStorageStats> = _storageStats.asStateFlow()

    private val reconcileMutex = Mutex()
    private val deletedTombstones = ConcurrentHashMap<String, Long>()
    private val tombstoneLock = Any()

    private val downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    private val mp3TranscodeMutex = Mutex()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeHttpCalls = ConcurrentHashMap<String, okhttp3.Call>()
    private val activeJobTokens = ConcurrentHashMap<String, Long>()
    private val jobTokenGenerator = AtomicLong(0L)
    private val songExecutionMutexes = ConcurrentHashMap<String, Mutex>()
    private val controlActions = ConcurrentHashMap<String, ControlAction>()
    private val lastProgressPersistTimes = ConcurrentHashMap<String, Long>()

    @Volatile
    private var metaDirectory: File = File(context.filesDir, "downloads_meta")

    @Volatile
    private var persistenceStore: DownloadPersistenceStore = DownloadPersistenceStore(
        metaDir = metaDirectory,
        partialDir = File(context.filesDir, "partial_downloads")
    )

    @Volatile
    private var transferEngine: HttpRangeTransferEngine = HttpRangeTransferEngine(okHttpClient = okHttpClient)

    @Volatile
    private var workManagerSchedulingEnabled: Boolean = true

    @Volatile
    private var mediaExtractorValidationEnabled: Boolean = true

    @Volatile
    private var mp3ConversionEnabled: Boolean = true

    @Volatile
    internal var mp3Transcoder: (
        sourceFile: File,
        targetMp3File: File,
        targetBitrateKbps: Int,
        isCancelled: () -> Boolean,
        onProgress: (Float) -> Unit
    ) -> Mp3AudioTranscoder.TranscodeResult = { src, dst, brate, cancelled, progress ->
        Mp3AudioTranscoder.transcodeToMp3(
            sourceFile = src,
            targetMp3File = dst,
            targetBitrateKbps = brate,
            isCancelled = cancelled,
            onProgress = progress
        )
    }

    @VisibleForTesting
    internal fun configureForTest(
        metaDir: File,
        partialDir: File,
        allowLoopbackHttp: Boolean = true,
        chunkSizeBytes: Long = HttpRangeTransferEngine.DEFAULT_CHUNK_SIZE_BYTES,
        enableWorkManagerScheduling: Boolean = false,
        enableMediaExtractorCheck: Boolean = false,
        enableMp3Conversion: Boolean = enableMediaExtractorCheck
    ) {
        metaDirectory = metaDir
        persistenceStore = DownloadPersistenceStore(metaDir = metaDir, partialDir = partialDir)
        transferEngine = HttpRangeTransferEngine(
            okHttpClient = okHttpClient,
            chunkSizeBytes = chunkSizeBytes,
            allowLoopbackHttpForTest = allowLoopbackHttp
        )
        workManagerSchedulingEnabled = enableWorkManagerScheduling
        mediaExtractorValidationEnabled = enableMediaExtractorCheck
        mp3ConversionEnabled = enableMp3Conversion
        loadTombstones()
        restoreRecoveredQueueState()
    }

    init {
        ensureLofiQDirectoryExists()
        loadTombstones()
        restoreRecoveredQueueState()
        reconcileDownloads()
        observeConnectivityAndPolicyChanges()
        observeDatabaseDownloads()
    }

    private fun restoreRecoveredQueueState() {
        val recovered = persistenceStore.loadAndRecover()
        if (recovered.isEmpty()) return

        val restoredInfos = mutableMapOf<String, TrackDownloadInfo>()
        for ((songId, record) in recovered) {
            val recoveredState = runCatching { DownloadState.valueOf(record.stateName) }.getOrDefault(DownloadState.FAILED)
            if (recoveredState != DownloadState.COMPLETED && recoveredState != DownloadState.CANCELLED) {
                restoredInfos[songId] = record.toTrackDownloadInfo(recoveredState)
            }
        }
        if (restoredInfos.isNotEmpty()) {
            _downloads.update { current -> restoredInfos + current }
            scope.launch {
                if (readAutoResumeEnabled() && recovered.values.any { it.stateName == DownloadState.QUEUED.name }) {
                    scheduleQueueDrain()
                }
            }
        }
    }

    private fun observeDatabaseDownloads() {
        scope.launch {
            songDao.observeDownloads()
                .catch { error ->
                    if (error is CancellationException) throw error
                    databaseHealthTracker?.reportFailure(error)
                    emit(emptyList())
                }
                .collect { downloadedEntities ->
                    databaseHealthTracker?.reportHealthy()
                    val activeDbIds = downloadedEntities.mapTo(HashSet()) { it.id }
                    _downloads.update { current ->
                        val updated = current.toMutableMap()
                        // Prune stale COMPLETED UI entries whose DB row was deleted
                        updated.entries.removeAll { (id, info) ->
                            info.state == DownloadState.COMPLETED && !activeDbIds.contains(id)
                        }
                        for (entity in downloadedEntities) {
                            val existingState = updated[entity.id]?.state
                            if (existingState != null && existingState != DownloadState.IDLE && existingState != DownloadState.COMPLETED && existingState != DownloadState.FAILED) {
                                continue
                            }
                            val resolvedPath = resolveExistingEntityPath(entity)
                            if (resolvedPath != null) {
                                updated[entity.id] = TrackDownloadInfo(
                                    songId = entity.id,
                                    state = DownloadState.COMPLETED,
                                    progress = 1f,
                                    localFilePath = resolvedPath,
                                    targetQuality = AudioQuality.fromString(entity.quality),
                                    deliveredContainerExt = AudioContainerIntegrityValidator
                                        .inferContainerFromMimeOrCodec(
                                            AudioContainerIntegrityValidator.mimeTypeForPathOrUri(resolvedPath),
                                            null
                                        )?.extension ?: File(resolvedPath).extension.takeIf { it.isNotBlank() }
                                )
                            }
                        }
                        updated
                    }
                    _storageStats.value = computeStorageStatsFromEntities(downloadedEntities)
                }
        }
    }

    private fun tombstoneFile(): File {
        if (!metaDirectory.exists()) runCatching { metaDirectory.mkdirs() }
        return File(metaDirectory, "deleted_tombstones_v1.json")
    }

    private fun loadTombstones() {
        synchronized(tombstoneLock) {
            deletedTombstones.clear()
            val file = tombstoneFile()
            if (!file.isFile) return
            val cutoff = System.currentTimeMillis() - 30L * 24L * 60L * 60L * 1000L
            runCatching {
                val obj = org.json.JSONObject(file.readText())
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val ts = obj.optLong(key, 0L)
                    if (ts >= cutoff) {
                        deletedTombstones[key] = ts
                    }
                }
            }
        }
    }

    private fun persistTombstonesLocked() {
        runCatching {
            val cutoff = System.currentTimeMillis() - 30L * 24L * 60L * 60L * 1000L
            val obj = org.json.JSONObject()
            deletedTombstones.entries.removeAll { it.value < cutoff }
            deletedTombstones.forEach { (k, v) -> obj.put(k, v) }
            val dst = tombstoneFile()
            val tmp = File(dst.parentFile, "${dst.name}.tmp")
            tmp.writeText(obj.toString())
            if (!tmp.renameTo(dst)) {
                dst.writeText(obj.toString())
                tmp.delete()
            }
        }
    }

    private fun buildTombstoneKeys(
        songId: String,
        title: String? = null,
        artist: String? = null,
        sourceUrl: String? = null,
        fileName: String? = null
    ): List<String> = buildList {
        if (songId.isNotBlank()) {
            add("id:${songId.lowercase()}")
            add("safe:${songId.replace(Regex("""[^a-zA-Z0-9_-]"""), "_").lowercase()}")
        }
        if (!title.isNullOrBlank()) {
            val cleanT = sanitizeFileName(title).lowercase()
            val cleanA = sanitizeFileName(artist.orEmpty()).lowercase()
            if (cleanT.isNotBlank()) {
                add("ta:$cleanT||$cleanA")
                add("title:$cleanT")
            }
        }
        if (!sourceUrl.isNullOrBlank()) {
            add("url:$sourceUrl")
            if (!sourceUrl.startsWith("content://")) {
                add("fname:${File(sourceUrl).name.lowercase()}")
            }
        }
        if (!fileName.isNullOrBlank()) {
            add("fname:${fileName.lowercase()}")
        }
    }

    private fun recordDeletedTombstone(
        songId: String,
        title: String? = null,
        artist: String? = null,
        sourceUrl: String? = null,
        fileName: String? = null
    ) {
        val now = System.currentTimeMillis()
        synchronized(tombstoneLock) {
            buildTombstoneKeys(songId, title, artist, sourceUrl, fileName).forEach { key ->
                deletedTombstones[key] = now
            }
            persistTombstonesLocked()
        }
    }

    private fun clearDeletedTombstone(song: Song) {
        synchronized(tombstoneLock) {
            var changed = false
            buildTombstoneKeys(song.id, song.title, song.artist, song.sourceUrl).forEach { key ->
                if (deletedTombstones.remove(key) != null) changed = true
            }
            AudioContainerIntegrityValidator.SUPPORTED_EXTENSIONS.forEach { ext ->
                val displayName = buildDisplayFileName(song.title, song.artist, song.id, ext).lowercase()
                if (deletedTombstones.remove("fname:$displayName") != null) changed = true
            }
            if (changed) persistTombstonesLocked()
        }
    }

    private fun isFileTombstoned(file: File): Boolean {
        val fnameKey = "fname:${file.name.lowercase()}"
        if (deletedTombstones.containsKey(fnameKey)) return true
        val stem = file.nameWithoutExtension
        val safeKey = "safe:${stem.lowercase()}"
        if (deletedTombstones.containsKey(safeKey)) return true
        val idKey = "id:${stem.lowercase()}"
        if (deletedTombstones.containsKey(idKey)) return true
        val stableId = "id:dl_${file.name.replace(Regex("""[^a-zA-Z0-9_-]"""), "_").lowercase()}"
        if (deletedTombstones.containsKey(stableId)) return true
        if (stem.contains(" - ")) {
            val parts = stem.split(" - ", limit = 2)
            val t = sanitizeFileName(parts[0]).lowercase()
            val a = sanitizeFileName(parts[1]).lowercase()
            if (deletedTombstones.containsKey("ta:$t||$a")) return true
        }
        return false
    }

    private fun resolveExistingEntityPath(entity: SongEntity): String? {
        if (entity.sourceUrl.isNotBlank()) {
            if (entity.sourceUrl.startsWith("content://")) {
                if (com.lofiq.core.common.NetworkConnectivityUiHelper.isReadableLocalUriOrFile(context, entity.sourceUrl)) {
                    return entity.sourceUrl
                }
            } else {
                val direct = File(entity.sourceUrl)
                if (direct.exists() && direct.isFile && direct.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) {
                    return direct.absolutePath
                }
            }
        }
        val found = findAnyExistingDownloadFile(entity.id, entity.title, entity.artist)
        if (found != null) return found.absolutePath
        for (ext in listOf("mp3", "m4a")) {
            val mediaUri = findMediaStoreUri(buildDisplayFileName(entity.title, entity.artist, entity.id, ext))
            if (mediaUri != null) return mediaUri.toString()
        }
        return null
    }

    private fun observeConnectivityAndPolicyChanges() {
        scope.launch {
            networkQualityMonitor.connectivityState.collect { state ->
                val online = state.isOnlineAndValidated ||
                    state.status == NetworkConnectivityStatus.ONLINE ||
                    state.status == NetworkConnectivityStatus.RECONNECTED
                val onWifi = state.transport == NetworkTransportType.WIFI
                val wifiOnly = readWifiOnlySetting()
                val autoResume = readAutoResumeEnabled()

                if (!online) return@collect

                if (wifiOnly && !onWifi) {
                    // Enforce Wi-Fi Only on active/queued non-paused tasks when shifting to Cellular
                    for ((songId, record) in persistenceStore.getAll()) {
                        if (!record.userPaused &&
                            (record.stateName == DownloadState.DOWNLOADING.name ||
                                record.stateName == DownloadState.QUEUED.name ||
                                record.stateName == DownloadState.WAITING_FOR_NETWORK.name)
                        ) {
                            controlActions[songId] = ControlAction.PAUSE
                            val waitingRec = record.copy(
                                stateName = DownloadState.WAITING_FOR_WIFI.name,
                                wifiOnlyDeferred = true,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            persistenceStore.upsert(waitingRec)
                            _downloads.update {
                                it + (songId to waitingRec.toTrackDownloadInfo(DownloadState.WAITING_FOR_WIFI, "Waiting for Wi-Fi…"))
                            }
                        }
                    }
                    return@collect
                }

                if (autoResume) {
                    val waitingIds = persistenceStore.getAll().values
                        .filter {
                            !it.userPaused && (
                                it.stateName == DownloadState.WAITING_FOR_NETWORK.name ||
                                    (it.stateName == DownloadState.WAITING_FOR_WIFI.name && (!wifiOnly || onWifi))
                                )
                        }
                        .map { it.song.id }
                    if (waitingIds.isNotEmpty()) {
                        for (songId in waitingIds) {
                            val rec = persistenceStore.get(songId) ?: continue
                            val queuedRec = rec.copy(
                                stateName = DownloadState.QUEUED.name,
                                wifiOnlyDeferred = false,
                                errorMessage = null,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            persistenceStore.upsert(queuedRec)
                            _downloads.update { it + (songId to queuedRec.toTrackDownloadInfo(DownloadState.QUEUED)) }
                        }
                        scheduleQueueDrain()
                    }
                }
            }
        }
    }

    private fun isOnlineNow(): Boolean {
        val state = runCatching { networkQualityMonitor.connectivityState.value }.getOrNull()
        if (state != null) {
            return state.isOnlineAndValidated ||
                state.status == NetworkConnectivityStatus.ONLINE ||
                state.status == NetworkConnectivityStatus.RECONNECTED
        }
        val token = runCatching { networkQualityMonitor.connectivityToken() }.getOrDefault("")
        if (token.isEmpty()) return true
        return token == NetworkConnectivityStatus.ONLINE.name || token == NetworkConnectivityStatus.RECONNECTED.name
    }

    private fun isWifiNow(): Boolean {
        val transport = runCatching { networkQualityMonitor.getActiveTransport() }.getOrDefault(NetworkTransportType.WIFI)
        return transport == NetworkTransportType.WIFI
    }

    private suspend fun readPreferredQuality(): AudioQuality {
        return runCatching { preferences?.downloadQuality?.firstOrNull() }.getOrNull() ?: AudioQuality.HIGH
    }

    private suspend fun readWifiOnlySetting(): Boolean {
        return runCatching { preferences?.downloadWifiOnly?.firstOrNull() }.getOrNull() ?: false
    }

    private suspend fun readSafTreeUriSetting(): String? {
        return runCatching { preferences?.downloadSafTreeUri?.firstOrNull() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private suspend fun readAutoResumeEnabled(): Boolean {
        return runCatching { preferences?.downloadAutoResume?.firstOrNull() }.getOrNull() ?: true
    }

    /**
     * Ensures the Music/LofiQ public directory exists in device shared storage.
     */
    fun ensureLofiQDirectoryExists(): File {
        val musicDir = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC)
        }.getOrNull() ?: File(context.filesDir, "Music")
        val lofiqDir = File(musicDir, "LofiQ")
        try {
            if (!lofiqDir.exists()) {
                lofiqDir.mkdirs()
            }
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Cannot create Music/LofiQ folder: ${e.message}")
        }
        return lofiqDir
    }

    fun getPublicLofiQDir(): File = ensureLofiQDirectoryExists()

    fun getPartialDownloadsDir(): File {
        val dir = File(context.filesDir, "partial_downloads")
        if (!dir.exists()) runCatching { dir.mkdirs() }
        return dir
    }

    fun sanitizeFileName(name: String): String {
        return name.replace(Regex("""[\\/:*?"<>|]"""), "_")
            .replace("..", "_")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimStart('.')
    }

    internal fun getManagedDownloadRoots(): List<File> {
        val publicDir = runCatching { getPublicLofiQDir() }.getOrNull()
        val privateDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "downloads")
        val legacyDir = File(context.filesDir, "downloads")
        val partialDir = getPartialDownloadsDir()
        return listOfNotNull(publicDir, privateDir, legacyDir, partialDir, context.cacheDir)
    }

    fun buildDisplayFileName(
        title: String,
        artist: String,
        fallbackId: String,
        extension: String = "m4a"
    ): String {
        val cleanTitle = sanitizeFileName(title).ifBlank { "Track_$fallbackId" }
        val cleanArtist = sanitizeFileName(artist).ifBlank { "Unknown Artist" }
        val ext = extension.trim().lowercase().trimStart('.').ifBlank { "m4a" }
        return "$cleanTitle - $cleanArtist.$ext"
    }

    fun getPublicFileForSong(
        songId: String,
        title: String? = null,
        artist: String? = null,
        extension: String = "m4a"
    ): File {
        val dir = getPublicLofiQDir()
        val ext = extension.trim().lowercase().trimStart('.').ifBlank { "m4a" }
        val fileName = if (!title.isNullOrBlank()) {
            buildDisplayFileName(title, artist ?: "", songId, ext)
        } else {
            "${songId.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")}.$ext"
        }
        return File(dir, fileName)
    }

    fun getPrivateDownloadFile(
        songId: String,
        title: String? = null,
        artist: String? = null,
        extension: String = "m4a"
    ): File {
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "downloads")
        val ext = extension.trim().lowercase().trimStart('.').ifBlank { "m4a" }
        val fileName = if (!title.isNullOrBlank()) {
            buildDisplayFileName(title, artist ?: "", songId, ext)
        } else {
            "${songId.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")}.$ext"
        }
        return File(dir, fileName)
    }

    private fun getLegacyDownloadFile(songId: String, extension: String = "m4a"): File {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads")
        return File(dir, "${songId.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")}.$extension")
    }

    private fun findAnyExistingDownloadFile(songId: String, title: String? = null, artist: String? = null): File? {
        for (ext in AudioContainerIntegrityValidator.SUPPORTED_EXTENSIONS) {
            val pub = getPublicFileForSong(songId, title, artist, ext)
            if (pub.exists() && pub.isFile && pub.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) {
                return pub
            }
            val priv = getPrivateDownloadFile(songId, title, artist, ext)
            if (priv.exists() && priv.isFile && priv.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) {
                return priv
            }
            val leg = getLegacyDownloadFile(songId, ext)
            if (leg.exists() && leg.isFile && leg.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) {
                return leg
            }
        }
        return null
    }

    fun getDownloadedFile(songId: String, title: String? = null, artist: String? = null): File? {
        val info = _downloads.value[songId]
        if (info?.localFilePath != null && !info.localFilePath.startsWith("content://")) {
            val f = File(info.localFilePath)
            if (f.exists() && f.isFile && f.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) return f
        }
        return findAnyExistingDownloadFile(songId, title, artist)
    }

    fun getDownloadInfo(songId: String): TrackDownloadInfo {
        return _downloads.value[songId] ?: TrackDownloadInfo(songId)
    }

    fun getPersistedSongSnapshot(songId: String): Song? {
        return persistenceStore.get(songId)?.song
    }

    fun isDownloaded(song: Song): Boolean {
        val info = _downloads.value[song.id]
        if (info?.state == DownloadState.COMPLETED && info.localFilePath != null) {
            if (info.localFilePath.startsWith("content://")) {
                if (SafDownloadStorage.documentExists(context, info.localFilePath)) return true
            } else {
                val f = File(info.localFilePath)
                if (f.exists() && f.isFile && f.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) return true
            }
        }
        val file = getDownloadedFile(song.id, song.title, song.artist)
        if (file != null) return true
        if (song.sourceUrl.isNotBlank()) {
            if (song.sourceUrl.startsWith("content://") && SafDownloadStorage.documentExists(context, song.sourceUrl)) {
                return true
            }
            val src = File(song.sourceUrl)
            if (src.exists() && src.isFile && src.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) return true
        }
        return false
    }

    fun isDownloaded(songId: String): Boolean {
        val info = _downloads.value[songId]
        if (info?.state == DownloadState.COMPLETED && info.localFilePath != null) {
            if (info.localFilePath.startsWith("content://")) {
                if (SafDownloadStorage.documentExists(context, info.localFilePath)) return true
            } else {
                val f = File(info.localFilePath)
                if (f.exists() && f.isFile && f.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) return true
            }
        }
        return getDownloadedFile(songId) != null
    }

    fun activeAndQueuedCount(): Int {
        return persistenceStore.getAll().values.count { rec ->
            !rec.userPaused && rec.stateName in setOf(
                DownloadState.QUEUED.name,
                DownloadState.RESOLVING.name,
                DownloadState.DOWNLOADING.name,
                DownloadState.VERIFYING.name
            )
        }
    }

    fun hasActiveDownloads(): Boolean = activeAndQueuedCount() > 0

    internal fun hasUnscheduledQueuedDownloads(): Boolean {
        return persistenceStore.getAll().values.any { rec ->
            !rec.userPaused &&
                rec.stateName == DownloadState.QUEUED.name &&
                activeJobs[rec.song.id]?.isActive != true
        }
    }

    /**
     * Enqueues a song for reliable persistent download.
     * Prevents duplicate concurrent tasks for the same track ID.
     */
    fun downloadSong(song: Song, saveToPublicStorage: Boolean = true) {
        val songId = song.id
        clearDeletedTombstone(song)
        if (isDownloaded(song)) {
            persistenceStore.remove(songId)
            val existingFile = getDownloadedFile(song.id, song.title, song.artist)
            val resolvedPath = existingFile?.absolutePath ?: _downloads.value[songId]?.localFilePath ?: song.sourceUrl
            _downloads.update {
                it + (songId to TrackDownloadInfo(songId, DownloadState.COMPLETED, 1f, resolvedPath))
            }
            return
        }

        val currentJob = activeJobs[songId]
        val existingRecord = persistenceStore.get(songId)
        if (currentJob?.isActive == true && existingRecord != null && !existingRecord.userPaused) {
            // Duplicate download prevention
            return
        }

        controlActions.remove(songId)
        scope.launch {
            val preferredQuality = readPreferredQuality()
            val wifiOnly = readWifiOnlySetting()
            val safTreeUri = readSafTreeUriSetting()

            val partialFileName = existingRecord?.partialFileName ?: DownloadRecoveryPolicy.partialFileNameForSong(songId)
            val partialFile = persistenceStore.partialFileFor(songId, partialFileName)
            val existingPartBytes = if (partialFile.exists() && partialFile.isFile) partialFile.length().coerceAtLeast(0L) else 0L

            val initialState = when {
                !isOnlineNow() -> DownloadState.WAITING_FOR_NETWORK
                wifiOnly && !isWifiNow() -> DownloadState.WAITING_FOR_WIFI
                else -> DownloadState.QUEUED
            }

            val record = (existingRecord ?: PersistedDownloadRecord(
                song = song.copy(lyrics = null), // Keep persistence compact
                stateName = initialState.name,
                saveToPublicStorage = saveToPublicStorage,
                safTreeUri = safTreeUri,
                requestedQuality = preferredQuality.name,
                partialFileName = partialFileName
            )).copy(
                song = song.copy(lyrics = null),
                stateName = initialState.name,
                saveToPublicStorage = saveToPublicStorage,
                safTreeUri = safTreeUri,
                requestedQuality = preferredQuality.name,
                bytesWritten = existingPartBytes,
                userPaused = false,
                wifiOnlyDeferred = initialState == DownloadState.WAITING_FOR_WIFI,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            persistenceStore.upsert(record)
            _downloads.update {
                val msg = when (initialState) {
                    DownloadState.WAITING_FOR_NETWORK -> "Waiting for internet…"
                    DownloadState.WAITING_FOR_WIFI -> "Waiting for Wi-Fi…"
                    else -> null
                }
                it + (songId to record.toTrackDownloadInfo(initialState, msg))
            }

            if (initialState == DownloadState.QUEUED) {
                scheduleQueueDrain()
            }
        }
    }

    /**
     * Batch-enqueues an entire collection (playlist, album, or liked songs) cleanly on IO:
     * - Deduplicates tracks and preserves playlist order.
     * - Skips already-downloaded or purely local-device songs without re-downloading.
     * - Persists all records in a single atomic write and launches ONE bounded WorkManager queue drain
     *   (at most [MAX_CONCURRENT_DOWNLOADS] concurrent transfers to keep UI and device responsive).
     */
    fun downloadSongs(
        songs: List<Song>,
        saveToPublicStorage: Boolean = true,
        onResult: ((BulkDownloadResult) -> Unit)? = null
    ) {
        val distinctSongs = songs.distinctBy { it.id }
        if (distinctSongs.isEmpty()) {
            onResult?.invoke(BulkDownloadResult())
            return
        }

        scope.launch(dispatchers.io) {
            val preferredQuality = readPreferredQuality()
            val wifiOnly = readWifiOnlySetting()
            val safTreeUri = readSafTreeUriSetting()
            val online = isOnlineNow()
            val onWifi = isWifiNow()

            if (!SafDownloadStorage.hasSufficientFreeSpace(getPartialDownloadsDir(), 8L * 1024L * 1024L)) {
                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Bulk enqueue aborted: insufficient free storage space")
                onResult?.invoke(
                    BulkDownloadResult(
                        totalRequested = distinctSongs.size,
                        insufficientSpace = true
                    )
                )
                return@launch
            }

            val initialState = when {
                !online -> DownloadState.WAITING_FOR_NETWORK
                wifiOnly && !onWifi -> DownloadState.WAITING_FOR_WIFI
                else -> DownloadState.QUEUED
            }
            val statusMessage = when (initialState) {
                DownloadState.WAITING_FOR_NETWORK -> "Waiting for internet…"
                DownloadState.WAITING_FOR_WIFI -> "Waiting for Wi-Fi…"
                else -> null
            }

            val recordsToPersist = mutableListOf<PersistedDownloadRecord>()
            val completedUpdates = mutableMapOf<String, TrackDownloadInfo>()
            val queuedUpdates = mutableMapOf<String, TrackDownloadInfo>()
            var alreadyDownloaded = 0
            var skippedActiveOrLocal = 0
            val baseNow = System.currentTimeMillis()

            distinctSongs.forEachIndexed { index, song ->
                val songId = song.id
                if (songId.isBlank() || song.providerId == "local") {
                    skippedActiveOrLocal++
                    return@forEachIndexed
                }

                clearDeletedTombstone(song)
                if (isDownloaded(song)) {
                    alreadyDownloaded++
                    val existingFile = getDownloadedFile(song.id, song.title, song.artist)
                    val resolvedPath = existingFile?.absolutePath ?: _downloads.value[songId]?.localFilePath ?: song.sourceUrl
                    completedUpdates[songId] = TrackDownloadInfo(songId, DownloadState.COMPLETED, 1f, resolvedPath)
                    return@forEachIndexed
                }

                val currentJob = activeJobs[songId]
                val existingRecord = persistenceStore.get(songId)
                if (currentJob?.isActive == true && existingRecord != null && !existingRecord.userPaused) {
                    skippedActiveOrLocal++
                    return@forEachIndexed
                }

                controlActions.remove(songId)
                val partialFileName = existingRecord?.partialFileName ?: DownloadRecoveryPolicy.partialFileNameForSong(songId)
                val partialFile = persistenceStore.partialFileFor(songId, partialFileName)
                val existingPartBytes = if (partialFile.exists() && partialFile.isFile) partialFile.length().coerceAtLeast(0L) else 0L

                val record = (existingRecord ?: PersistedDownloadRecord(
                    song = song.copy(lyrics = null),
                    stateName = initialState.name,
                    saveToPublicStorage = saveToPublicStorage,
                    safTreeUri = safTreeUri,
                    requestedQuality = preferredQuality.name,
                    partialFileName = partialFileName
                )).copy(
                    song = song.copy(lyrics = null),
                    stateName = initialState.name,
                    saveToPublicStorage = saveToPublicStorage,
                    safTreeUri = safTreeUri,
                    requestedQuality = preferredQuality.name,
                    bytesWritten = existingPartBytes,
                    userPaused = false,
                    wifiOnlyDeferred = initialState == DownloadState.WAITING_FOR_WIFI,
                    errorMessage = null,
                    updatedAtMs = baseNow + index
                )
                recordsToPersist.add(record)
                queuedUpdates[songId] = record.toTrackDownloadInfo(initialState, statusMessage)
            }

            if (recordsToPersist.isNotEmpty()) {
                persistenceStore.upsertAll(recordsToPersist)
            }
            if (completedUpdates.isNotEmpty() || queuedUpdates.isNotEmpty()) {
                _downloads.update { current ->
                    current + completedUpdates + queuedUpdates
                }
            }
            if (recordsToPersist.isNotEmpty() && initialState == DownloadState.QUEUED) {
                scheduleQueueDrain()
            }

            LofiQLogger.i(
                LofiQLogger.Category.PLAYBACK,
                "[DOWNLOAD_BATCH] Requested=${distinctSongs.size}, enqueued=${recordsToPersist.size}, alreadyDownloaded=$alreadyDownloaded, skipped=$skippedActiveOrLocal (state=${initialState.name})"
            )
            onResult?.invoke(
                BulkDownloadResult(
                    totalRequested = distinctSongs.size,
                    enqueuedCount = recordsToPersist.size,
                    alreadyDownloadedCount = alreadyDownloaded,
                    skippedActiveOrLocalCount = skippedActiveOrLocal
                )
            )
        }
    }

    /**
     * Pauses all active or queued downloads belonging to [songIds] cleanly in a single persistence batch.
     */
    fun pauseBatchDownloads(songIds: Collection<String>) {
        if (songIds.isEmpty()) return
        val targetIds = songIds.toSet()
        scope.launch(dispatchers.io) {
            val pausedRecords = mutableListOf<PersistedDownloadRecord>()
            val infoUpdates = mutableMapOf<String, TrackDownloadInfo>()
            val now = System.currentTimeMillis()

            for (songId in targetIds) {
                val record = persistenceStore.get(songId) ?: continue
                if (record.stateName !in setOf(
                        DownloadState.QUEUED.name,
                        DownloadState.RESOLVING.name,
                        DownloadState.DOWNLOADING.name,
                        DownloadState.VERIFYING.name,
                        DownloadState.WAITING_FOR_WIFI.name,
                        DownloadState.WAITING_FOR_NETWORK.name
                    )
                ) {
                    continue
                }
                controlActions[songId] = ControlAction.PAUSE
                activeJobTokens[songId] = -1L
                activeHttpCalls.remove(songId)?.cancel()
                activeJobs.remove(songId)?.cancel()
                notificationHelper.cancelNotification(songId)

                val partFile = persistenceStore.partialFileFor(songId, record.partialFileName)
                val partBytes = if (partFile.exists() && partFile.isFile) partFile.length().coerceAtLeast(0L) else record.bytesWritten
                val paused = record.copy(
                    stateName = DownloadState.PAUSED.name,
                    bytesWritten = partBytes,
                    userPaused = true,
                    wifiOnlyDeferred = false,
                    errorMessage = null,
                    updatedAtMs = now
                )
                pausedRecords.add(paused)
                infoUpdates[songId] = paused.toTrackDownloadInfo(DownloadState.PAUSED, "Paused")
            }

            if (pausedRecords.isNotEmpty()) {
                persistenceStore.upsertAll(pausedRecords)
            }
            if (infoUpdates.isNotEmpty()) {
                _downloads.update { it + infoUpdates }
            }
        }
    }

    /**
     * Cancels all non-completed downloads belonging to [songIds] and removes their temporary `.part` files cleanly.
     */
    fun cancelBatchDownloads(songIds: Collection<String>) {
        if (songIds.isEmpty()) return
        val targetIds = songIds.toSet()
        scope.launch(dispatchers.io) {
            val removedIds = mutableListOf<String>()
            val idleUpdates = mutableMapOf<String, TrackDownloadInfo>()

            for (songId in targetIds) {
                val record = persistenceStore.get(songId)
                val curState = _downloads.value[songId]?.state
                if (curState == DownloadState.COMPLETED && record == null) continue

                controlActions[songId] = ControlAction.CANCEL
                activeJobTokens[songId] = -2L
                activeHttpCalls.remove(songId)?.cancel()
                val priorJob = activeJobs.remove(songId)
                priorJob?.cancel()
                if (priorJob != null) {
                    runCatching { priorJob.join() }
                }

                val partialName = record?.partialFileName ?: DownloadRecoveryPolicy.partialFileNameForSong(songId)
                val partFile = persistenceStore.partialFileFor(songId, partialName)
                if (partFile.exists()) runCatching { partFile.delete() }
                val legacyCachePart = File(context.cacheDir, DownloadRecoveryPolicy.partialFileNameForSong(songId))
                if (legacyCachePart.exists()) runCatching { legacyCachePart.delete() }

                notificationHelper.cancelNotification(songId)
                if (record != null) removedIds.add(songId)
                if (curState != null && curState != DownloadState.COMPLETED) {
                    idleUpdates[songId] = TrackDownloadInfo(songId, DownloadState.IDLE)
                }
                cleanupSongTrackingMaps(songId)
            }

            if (removedIds.isNotEmpty()) {
                persistenceStore.removeAll(removedIds)
            }
            if (idleUpdates.isNotEmpty()) {
                _downloads.update { it + idleUpdates }
            }
        }
    }

    /**
     * Pauses an active or queued download immediately while keeping the `.part` file intact for later HTTP Range resume.
     */
    fun pauseDownload(songId: String) {
        controlActions[songId] = ControlAction.PAUSE
        activeJobTokens[songId] = -1L // Immediately supersede any in-flight job even if resumed quickly afterwards
        activeHttpCalls.remove(songId)?.cancel()
        activeJobs[songId]?.cancel()
        activeJobs.remove(songId)
        notificationHelper.cancelNotification(songId)

        val record = persistenceStore.get(songId)
        if (record != null) {
            val partFile = persistenceStore.partialFileFor(songId, record.partialFileName)
            val partBytes = if (partFile.exists() && partFile.isFile) partFile.length().coerceAtLeast(0L) else record.bytesWritten
            val pausedRecord = record.copy(
                stateName = DownloadState.PAUSED.name,
                bytesWritten = partBytes,
                userPaused = true,
                wifiOnlyDeferred = false,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            persistenceStore.upsert(pausedRecord)
            _downloads.update { it + (songId to pausedRecord.toTrackDownloadInfo(DownloadState.PAUSED, "Paused")) }
        } else {
            _downloads.update { cur ->
                val prev = cur[songId] ?: return@update cur
                cur + (songId to prev.copy(state = DownloadState.PAUSED, speedBytesPerSec = 0L, etaSeconds = -1L, errorMessage = "Paused"))
            }
        }
    }

    /**
     * Resumes a paused, failed, or deferred download from its preserved partial offset.
     */
    fun resumeDownload(songId: String) {
        controlActions.remove(songId)
        scope.launch {
            val record = persistenceStore.get(songId)
            if (record == null) {
                val dbSong = songDao.getById(songId)?.toDomain()
                if (dbSong != null) {
                    downloadSong(dbSong)
                }
                return@launch
            }
            val wifiOnly = readWifiOnlySetting()
            val nextState = when {
                !isOnlineNow() -> DownloadState.WAITING_FOR_NETWORK
                wifiOnly && !isWifiNow() -> DownloadState.WAITING_FOR_WIFI
                else -> DownloadState.QUEUED
            }
            val partFile = persistenceStore.partialFileFor(songId, record.partialFileName)
            val partBytes = if (partFile.exists() && partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
            val resumed = record.copy(
                stateName = nextState.name,
                bytesWritten = partBytes,
                userPaused = false,
                wifiOnlyDeferred = nextState == DownloadState.WAITING_FOR_WIFI,
                errorMessage = null,
                updatedAtMs = System.currentTimeMillis()
            )
            persistenceStore.upsert(resumed)
            _downloads.update { it + (songId to resumed.toTrackDownloadInfo(nextState)) }
            if (nextState == DownloadState.QUEUED) {
                scheduleQueueDrain()
            }
        }
    }

    fun retryDownload(songId: String) {
        resumeDownload(songId)
    }

    /**
     * Cancels a queued, active, or paused download and securely removes partial temporary files.
     */
    fun cancelDownload(songId: String) {
        controlActions[songId] = ControlAction.CANCEL
        activeJobTokens[songId] = -2L
        activeHttpCalls.remove(songId)?.cancel()
        val priorJob = activeJobs.remove(songId)
        priorJob?.cancel()
        val record = persistenceStore.get(songId)
        val partialName = record?.partialFileName ?: DownloadRecoveryPolicy.partialFileNameForSong(songId)
        val cleanPartialAndStore: () -> Unit = {
            val partFile = persistenceStore.partialFileFor(songId, partialName)
            if (partFile.exists()) runCatching { partFile.delete() }
            val legacyCachePart = File(context.cacheDir, DownloadRecoveryPolicy.partialFileNameForSong(songId))
            if (legacyCachePart.exists()) runCatching { legacyCachePart.delete() }
            persistenceStore.remove(songId)
        }
        cleanPartialAndStore()
        notificationHelper.cancelNotification(songId)
        _downloads.update { it + (songId to TrackDownloadInfo(songId, DownloadState.IDLE)) }
        if (priorJob != null) {
            scope.launch {
                runCatching { priorJob.join() }
                val mutex = songExecutionMutexes[songId]
                if (mutex != null) {
                    mutex.withLock { cleanPartialAndStore() }
                } else {
                    cleanPartialAndStore()
                }
                cleanupSongTrackingMaps(songId)
            }
        } else {
            cleanupSongTrackingMaps(songId)
        }
    }

    private fun cleanupSongTrackingMaps(songId: String) {
        activeHttpCalls.remove(songId)
        lastProgressPersistTimes.remove(songId)
        if (activeJobs[songId]?.isActive != true && persistenceStore.get(songId) == null) {
            controlActions.remove(songId)
            activeJobTokens.remove(songId)
            val mutex = songExecutionMutexes[songId]
            if (mutex != null && !mutex.isLocked) {
                songExecutionMutexes.remove(songId, mutex)
            }
        }
    }

    private fun scheduleQueueDrain() {
        if (workManagerSchedulingEnabled) {
            TrackDownloadWorker.enqueueDrain(context)
        }
        scope.launch {
            drainQueueFromWorker()
        }
    }

    /**
     * Executes all `QUEUED` downloads bounded by `Semaphore(MAX_CONCURRENT_DOWNLOADS)` (2).
     * Invoked both directly and from [TrackDownloadWorker] foreground dataSync service.
     */
    suspend fun drainQueueFromWorker() = withContext(dispatchers.io) {
        val queuedRecords = persistenceStore.getAll().values
            .filter { !it.userPaused && it.stateName == DownloadState.QUEUED.name }
            .sortedBy { it.updatedAtMs }

        if (queuedRecords.isEmpty()) return@withContext

        val launchedJobs = mutableListOf<Job>()
        for (record in queuedRecords) {
            val songId = record.song.id
            if (activeJobs[songId]?.isActive == true) continue
            val myToken = jobTokenGenerator.incrementAndGet()
            activeJobTokens[songId] = myToken
            val songMutex = songExecutionMutexes.computeIfAbsent(songId) { Mutex() }
            val job = scope.launch {
                try {
                    songMutex.withLock {
                        if (activeJobTokens[songId] != myToken) return@withLock
                        downloadSemaphore.withPermit {
                            executeSingleDownload(songId, myToken)
                        }
                    }
                } finally {
                    activeJobs.remove(songId)
                    cleanupSongTrackingMaps(songId)
                }
            }
            activeJobs[songId] = job
            launchedJobs.add(job)
        }
        launchedJobs.forEach { runCatching { it.join() } }
    }

    private suspend fun executeSingleDownload(songId: String, jobToken: Long) {
        var record = persistenceStore.get(songId) ?: return
        if (controlActions[songId] == ControlAction.CANCEL || activeJobTokens[songId] != jobToken) return
        if (controlActions[songId] == ControlAction.PAUSE || record.userPaused) {
            val paused = record.copy(stateName = DownloadState.PAUSED.name, userPaused = true, updatedAtMs = System.currentTimeMillis())
            persistenceStore.upsert(paused)
            _downloads.update { it + (songId to paused.toTrackDownloadInfo(DownloadState.PAUSED, "Paused")) }
            return
        }

        val wifiOnly = readWifiOnlySetting()
        if (!isOnlineNow()) {
            val waiting = record.copy(stateName = DownloadState.WAITING_FOR_NETWORK.name, updatedAtMs = System.currentTimeMillis())
            persistenceStore.upsert(waiting)
            _downloads.update { it + (songId to waiting.toTrackDownloadInfo(DownloadState.WAITING_FOR_NETWORK, "Waiting for internet…")) }
            return
        }
        if (wifiOnly && !isWifiNow()) {
            val waiting = record.copy(stateName = DownloadState.WAITING_FOR_WIFI.name, wifiOnlyDeferred = true, updatedAtMs = System.currentTimeMillis())
            persistenceStore.upsert(waiting)
            _downloads.update { it + (songId to waiting.toTrackDownloadInfo(DownloadState.WAITING_FOR_WIFI, "Waiting for Wi-Fi…")) }
            return
        }

        val configuredSafUri = record.safTreeUri ?: readSafTreeUriSetting()
        if (!configuredSafUri.isNullOrBlank()) {
            val safDescriptor = SafDownloadStorage.inspectSafFolder(context, configuredSafUri)
            if (safDescriptor.status != SafDownloadStorage.SafFolderStatus.WRITABLE) {
                val msg = "Download folder ${safDescriptor.displayLabel.lowercase()}. Check Storage settings."
                markFailed(record, msg)
                return
            }
        }

        val preferredQuality = runCatching { AudioQuality.valueOf(record.requestedQuality) }.getOrDefault(AudioQuality.HIGH)
        val partialFile = persistenceStore.partialFileFor(songId, record.partialFileName)

        // Pre-flight space check for at least conservative 8 MB prior to knowing Content-Length
        if (!SafDownloadStorage.hasSufficientFreeSpace(getPartialDownloadsDir(), 8L * 1024L * 1024L)) {
            markFailed(record, "Insufficient storage space on device.")
            return
        }

        var urlRefreshAttempts = 0
        var transientAttempt = 0
        var currentResolution: ResolutionResult? = null

        try {
            while (true) {
                if (controlActions[songId] == ControlAction.CANCEL) {
                    cleanupCancelledPart(songId, partialFile)
                    return
                }
                if (controlActions[songId] == ControlAction.PAUSE || activeJobTokens[songId] != jobToken) {
                    if (activeJobTokens[songId] == -1L || controlActions[songId] == ControlAction.PAUSE) {
                        persistPausedState(songId, partialFile, record)
                    }
                    return
                }

                // Resolve URL if missing, expired, or refreshed after 401/403/410
                val existingUrl = record.streamUrl?.takeIf { it.isNotBlank() }
                val urlExpired = record.streamExpiryEpochMs > 0L && System.currentTimeMillis() >= record.streamExpiryEpochMs - 30_000L
                val activeResolution = if (existingUrl != null && !urlExpired && currentResolution == null) {
                    ResolutionResult(
                        songId = record.song.id,
                        streamUrl = existingUrl,
                        mimeType = AudioContainerIntegrityValidator.mimeFor(
                            AudioContainerIntegrityValidator.inferContainerFromMimeOrCodec(null, record.deliveredCodec)
                        ),
                        bitrateKbps = record.deliveredBitrateKbps ?: preferredQuality.bitrateKbps,
                        quality = preferredQuality,
                        providerId = record.song.providerId,
                        codec = record.deliveredCodec ?: "aac",
                        expiryEpochMs = record.streamExpiryEpochMs
                    )
                } else {
                    if (currentResolution == null) {
                        val resolvingRec = record.copy(stateName = DownloadState.RESOLVING.name, updatedAtMs = System.currentTimeMillis())
                        persistenceStore.upsert(resolvingRec)
                        record = resolvingRec
                        _downloads.update { it + (songId to resolvingRec.toTrackDownloadInfo(DownloadState.RESOLVING)) }
                        notificationHelper.updateProgress(record.song, 0.05f, force = true, indeterminate = true, statusLabel = "Preparing")

                        val resolved = resolverManager.resolve(
                            ResolveRequest(
                                songId = record.song.id,
                                songTitle = record.song.title,
                                artistName = record.song.artist,
                                albumName = record.song.album,
                                durationSeconds = record.song.durationSeconds,
                                preferredQuality = preferredQuality,
                                providerHint = record.song.providerId.takeIf { it.isNotBlank() && it != "local_download" }
                            )
                        )
                        if (!transferEngine.isTrustedDownloadUrl(resolved.streamUrl)) {
                            markFailed(record, "Invalid or insecure resolved audio stream.")
                            return
                        }

                        val newContainer = AudioContainerIntegrityValidator.inferContainerFromMimeOrCodec(resolved.mimeType, resolved.codec)
                        val partialLen = if (partialFile.exists()) partialFile.length() else 0L
                        val repChanged = partialLen > 0L && !DownloadRecoveryPolicy.isRepresentationCompatible(
                            previousCodec = record.deliveredCodec,
                            newCodec = resolved.codec,
                            previousContainer = record.deliveredContainer,
                            newContainer = newContainer?.extension,
                            previousBitrateKbps = record.deliveredBitrateKbps,
                            newBitrateKbps = resolved.bitrateKbps,
                            previousExpectedBytes = record.expectedTotalBytes,
                            newExpectedBytes = -1L
                        )
                        if (repChanged && partialFile.exists()) {
                            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Stream representation changed on refresh for $songId; restarting clean partial")
                            runCatching { partialFile.delete() }
                        }

                        record = record.copy(
                            streamUrl = resolved.streamUrl,
                            streamHeaders = resolved.headers,
                            streamExpiryEpochMs = resolved.expiryEpochMs,
                            deliveredQuality = resolved.quality.name,
                            deliveredCodec = resolved.codec,
                            deliveredContainer = newContainer?.extension,
                            deliveredBitrateKbps = resolved.bitrateKbps,
                            bytesWritten = if (repChanged) 0L else partialLen,
                            expectedTotalBytes = if (repChanged) -1L else record.expectedTotalBytes,
                            eTag = if (repChanged) null else record.eTag,
                            lastModified = if (repChanged) null else record.lastModified,
                            acceptRangesSupported = if (repChanged) null else record.acceptRangesSupported,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        persistenceStore.upsert(record)
                        resolved
                    } else {
                        currentResolution
                    }
                }

                // Transition to DOWNLOADING
                val downloadingRec = record.copy(stateName = DownloadState.DOWNLOADING.name, errorMessage = null, updatedAtMs = System.currentTimeMillis())
                persistenceStore.upsert(downloadingRec)
                record = downloadingRec
                _downloads.update { it + (songId to downloadingRec.toTrackDownloadInfo(DownloadState.DOWNLOADING)) }

                val transferResult = transferEngine.transferToPartialFile(
                    url = activeResolution.streamUrl,
                    headers = record.streamHeaders.ifEmpty { activeResolution.headers },
                    partialFile = partialFile,
                    initialExpectedTotalBytes = record.expectedTotalBytes,
                    initialETag = record.eTag,
                    initialLastModified = record.lastModified,
                    initialAcceptRanges = record.acceptRangesSupported,
                    isPauseRequested = { controlActions[songId] == ControlAction.PAUSE },
                    isCancelRequested = { controlActions[songId] == ControlAction.CANCEL },
                    isSuperseded = { activeJobTokens[songId] != jobToken },
                    onCallCreated = { call -> activeHttpCalls[songId] = call },
                    onMetadataObserved = { bytesWritten, totalBytes, eTag, lastMod, acceptRanges ->
                        if (totalBytes > 0L && !SafDownloadStorage.hasSufficientFreeSpace(getPartialDownloadsDir(), totalBytes - bytesWritten)) {
                            controlActions[songId] = ControlAction.CANCEL
                        }
                        val updatedMeta = record.copy(
                            bytesWritten = bytesWritten,
                            expectedTotalBytes = totalBytes,
                            eTag = eTag,
                            lastModified = lastMod,
                            acceptRangesSupported = acceptRanges,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        record = updatedMeta
                        persistenceStore.upsert(updatedMeta)
                    },
                    onProgress = { tp ->
                        val ratio = if (tp.totalBytes > 0L) {
                            (tp.downloadedBytes.toFloat() / tp.totalBytes.toFloat()).coerceIn(0f, 0.94f)
                        } else {
                            0.45f
                        }
                        _downloads.update { currentMap ->
                            currentMap + (songId to TrackDownloadInfo(
                                songId = songId,
                                state = DownloadState.DOWNLOADING,
                                progress = ratio,
                                bytesDownloaded = tp.downloadedBytes,
                                totalBytes = tp.totalBytes,
                                speedBytesPerSec = tp.speedBytesPerSec,
                                etaSeconds = tp.etaSeconds,
                                isIndeterminate = tp.isIndeterminate,
                                targetQuality = preferredQuality,
                                deliveredContainerExt = record.deliveredContainer,
                                deliveredBitrateKbps = record.deliveredBitrateKbps ?: 0
                            ))
                        }
                        notificationHelper.updateProgress(
                            song = record.song,
                            progress = ratio,
                            indeterminate = tp.isIndeterminate
                        )
                        val now = System.currentTimeMillis()
                        val lastPersist = lastProgressPersistTimes[songId] ?: 0L
                        if (now - lastPersist >= PROGRESS_PERSIST_INTERVAL_MS) {
                            lastProgressPersistTimes[songId] = now
                            record = record.copy(bytesWritten = tp.downloadedBytes, expectedTotalBytes = tp.totalBytes, updatedAtMs = now)
                            persistenceStore.upsert(record)
                        }
                    }
                )

                when (transferResult) {
                    is HttpRangeTransferEngine.TransferResult.Cancelled -> {
                        cleanupCancelledPart(songId, partialFile)
                        return
                    }
                    is HttpRangeTransferEngine.TransferResult.Paused -> {
                        if (activeJobTokens[songId] == jobToken || controlActions[songId] == ControlAction.PAUSE || activeJobTokens[songId] == -1L) {
                            persistPausedState(
                                songId = songId,
                                partialFile = partialFile,
                                baseRecord = record.copy(
                                    expectedTotalBytes = transferResult.expectedTotalBytes,
                                    eTag = transferResult.eTag,
                                    lastModified = transferResult.lastModified,
                                    acceptRangesSupported = transferResult.acceptRangesSupported
                                )
                            )
                        }
                        return
                    }
                    is HttpRangeTransferEngine.TransferResult.ExpiredOrAuthRequired -> {
                        if (urlRefreshAttempts < MAX_URL_REFRESH_ATTEMPTS) {
                            urlRefreshAttempts++
                            runCatching { resolverManager.invalidateCache(record.song.id, preferredQuality) }
                            currentResolution = null
                            val representationMismatch = transferResult.httpCode == 206 || transferResult.httpCode == 416
                            if (representationMismatch && partialFile.exists()) {
                                runCatching { partialFile.delete() }
                            }
                            record = record.copy(
                                streamUrl = null,
                                streamExpiryEpochMs = 0L,
                                streamHeaders = emptyMap(),
                                bytesWritten = if (representationMismatch) 0L else record.bytesWritten,
                                expectedTotalBytes = if (representationMismatch) -1L else record.expectedTotalBytes,
                                eTag = if (representationMismatch) null else record.eTag,
                                lastModified = if (representationMismatch) null else record.lastModified,
                                acceptRangesSupported = if (representationMismatch) null else record.acceptRangesSupported
                            )
                            persistenceStore.upsert(record)
                            delay(250L)
                            continue
                        }
                        markFailed(record, transferResult.message)
                        return
                    }
                    is HttpRangeTransferEngine.TransferResult.RateLimited -> {
                        if (transientAttempt < MAX_TRANSIENT_RETRIES) {
                            transientAttempt++
                            delay(transferResult.retryAfterMs.coerceIn(500L, 15_000L))
                            continue
                        }
                        markFailed(record, "Rate limited by provider (${transferResult.httpCode}). Retry shortly.")
                        return
                    }
                    is HttpRangeTransferEngine.TransferResult.PermanentError -> {
                        markFailed(record, transferResult.message)
                        return
                    }
                    is HttpRangeTransferEngine.TransferResult.NetworkOrIoError -> {
                        val onWifi = isWifiNow()
                        val online = isOnlineNow()
                        if (!online || (readWifiOnlySetting() && !onWifi)) {
                            val deferState = if (online && readWifiOnlySetting()) DownloadState.WAITING_FOR_WIFI else DownloadState.WAITING_FOR_NETWORK
                            val deferred = record.copy(
                                stateName = deferState.name,
                                bytesWritten = transferResult.bytesWritten,
                                expectedTotalBytes = transferResult.expectedTotalBytes,
                                eTag = transferResult.eTag,
                                lastModified = transferResult.lastModified,
                                acceptRangesSupported = transferResult.acceptRangesSupported,
                                wifiOnlyDeferred = deferState == DownloadState.WAITING_FOR_WIFI,
                                updatedAtMs = System.currentTimeMillis()
                            )
                            persistenceStore.upsert(deferred)
                            _downloads.update {
                                it + (songId to deferred.toTrackDownloadInfo(
                                    deferState,
                                    if (deferState == DownloadState.WAITING_FOR_WIFI) "Waiting for Wi-Fi…" else "Waiting for internet…"
                                ))
                            }
                            notificationHelper.cancelNotification(songId)
                            return
                        }
                        if (transientAttempt < MAX_TRANSIENT_RETRIES) {
                            transientAttempt++
                            delay(1_500L * transientAttempt)
                            continue
                        }
                        markFailed(record, "Network interrupted (${transferResult.error.message ?: "I/O error"}). Tap Retry to resume.")
                        return
                    }
                    is HttpRangeTransferEngine.TransferResult.Completed -> {
                        finalizeVerifiedDownload(
                            songId = songId,
                            record = record,
                            partialFile = partialFile,
                            completedTransfer = transferResult,
                            resolution = activeResolution,
                            preferredQuality = preferredQuality
                        )
                        return
                    }
                }
            }
        } catch (ce: CancellationException) {
            if (controlActions[songId] == ControlAction.CANCEL) {
                cleanupCancelledPart(songId, partialFile)
            } else if (controlActions[songId] == ControlAction.PAUSE) {
                persistPausedState(songId, partialFile, record)
            }
            throw ce
        } catch (e: Exception) {
            LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Execution failed for '${record.song.title}': ${e.message}", e)
            val msg = e.message ?: "Download failed"
            if (DownloadRecoveryPolicy.shouldWaitForNetwork(isOnlineNow(), e, transientAttempt)) {
                val waiting = record.copy(stateName = DownloadState.WAITING_FOR_NETWORK.name, updatedAtMs = System.currentTimeMillis())
                persistenceStore.upsert(waiting)
                _downloads.update { it + (songId to waiting.toTrackDownloadInfo(DownloadState.WAITING_FOR_NETWORK, "Waiting for internet…")) }
                notificationHelper.cancelNotification(songId)
            } else {
                markFailed(record, msg)
            }
        } finally {
            activeHttpCalls.remove(songId)
            lastProgressPersistTimes.remove(songId)
        }
    }

    private suspend fun finalizeVerifiedDownload(
        songId: String,
        record: PersistedDownloadRecord,
        partialFile: File,
        completedTransfer: HttpRangeTransferEngine.TransferResult.Completed,
        resolution: ResolutionResult,
        preferredQuality: AudioQuality
    ) {
        val verifying = record.copy(stateName = DownloadState.VERIFYING.name, updatedAtMs = System.currentTimeMillis())
        persistenceStore.upsert(verifying)
        _downloads.update { it + (songId to verifying.toTrackDownloadInfo(DownloadState.VERIFYING).copy(progress = 0.94f)) }

        val hintedContainer = AudioContainerIntegrityValidator.inferContainerFromMimeOrCodec(
            mimeType = completedTransfer.detectedMimeType ?: resolution.mimeType,
            codec = resolution.codec
        )

        val integrity = if (mediaExtractorValidationEnabled) {
            AudioContainerIntegrityValidator.verifyFile(
                file = partialFile,
                expectedBytes = completedTransfer.expectedTotalBytes,
                expectedContainer = hintedContainer
            )
        } else {
            AudioContainerIntegrityValidator.verifyFile(
                file = partialFile,
                expectedBytes = completedTransfer.expectedTotalBytes,
                expectedContainer = hintedContainer,
                trackPresenceVerifier = { true }
            )
        }

        if (!integrity.isValid) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Integrity check failed for $songId (${integrity.failureReason}): ${integrity.message}")
            runCatching { partialFile.delete() }
            markFailed(record.copy(bytesWritten = 0L, expectedTotalBytes = -1L, eTag = null), integrity.message.ifBlank { "Corrupted or invalid audio file rejected" })
            return
        }

        val sourceContainer = integrity.container ?: hintedContainer ?: AudioContainerIntegrityValidator.AudioContainer.M4A
        var workingFile = partialFile
        var stagedMp3File: File? = null
        var finalContainer = sourceContainer
        var finalBytes = integrity.actualBytes
        var finalBitrateKbps = resolution.bitrateKbps

        if (mp3ConversionEnabled && sourceContainer != AudioContainerIntegrityValidator.AudioContainer.MP3) {
            val targetMp3Bitrate = Mp3AudioTranscoder.resolveTargetMp3BitrateKbps(
                preferredQuality = preferredQuality,
                sourceBitrateKbps = resolution.bitrateKbps
            )
            notificationHelper.updateProgress(
                song = record.song,
                progress = 0.95f,
                force = true,
                indeterminate = true,
                statusLabel = "Converting to MP3"
            )
            _downloads.update {
                it + (songId to record.toTrackDownloadInfo(DownloadState.VERIFYING, "Converting to MP3").copy(
                    progress = 0.95f,
                    deliveredContainerExt = AudioContainerIntegrityValidator.AudioContainer.MP3.extension,
                    deliveredBitrateKbps = targetMp3Bitrate
                ))
            }

            val mp3Out = File(partialFile.parentFile ?: getPartialDownloadsDir(), "${partialFile.nameWithoutExtension}_final.mp3")
            stagedMp3File = mp3Out
            var lastTranscodeUiEmitMs = 0L
            val transcodeResult = mp3TranscodeMutex.withLock {
                if (controlActions[songId] == ControlAction.CANCEL || activeJobTokens[songId] == -2L) {
                    Mp3AudioTranscoder.TranscodeResult(false, errorMessage = "Cancelled")
                } else {
                    mp3Transcoder(
                        partialFile,
                        mp3Out,
                        targetMp3Bitrate,
                        { controlActions[songId] == ControlAction.CANCEL || activeJobTokens[songId] == -2L },
                        { ratio ->
                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastTranscodeUiEmitMs >= 300L || ratio >= 0.99f) {
                                lastTranscodeUiEmitMs = nowMs
                                val mapped = (0.94f + ratio.coerceIn(0f, 1f) * 0.03f).coerceIn(0.94f, 0.97f)
                                _downloads.update { current ->
                                    val prev = current[songId] ?: return@update current
                                    current + (songId to prev.copy(progress = mapped))
                                }
                            }
                        }
                    )
                }
            }

            if (controlActions[songId] == ControlAction.CANCEL || activeJobTokens[songId] == -2L) {
                runCatching { mp3Out.delete() }
                cleanupCancelledPart(songId, partialFile)
                return
            }

            if (!transcodeResult.success || transcodeResult.outputFile == null) {
                runCatching { mp3Out.delete() }
                runCatching { partialFile.delete() }
                markFailed(
                    record.copy(bytesWritten = 0L, expectedTotalBytes = -1L, eTag = null),
                    transcodeResult.errorMessage ?: "Unable to convert track to MP3 format"
                )
                return
            }

            val mp3Check = if (mediaExtractorValidationEnabled) {
                AudioContainerIntegrityValidator.verifyFile(
                    file = transcodeResult.outputFile,
                    expectedBytes = -1L,
                    expectedContainer = AudioContainerIntegrityValidator.AudioContainer.MP3
                )
            } else {
                AudioContainerIntegrityValidator.verifyFile(
                    file = transcodeResult.outputFile,
                    expectedBytes = -1L,
                    expectedContainer = AudioContainerIntegrityValidator.AudioContainer.MP3,
                    trackPresenceVerifier = { true }
                )
            }
            if (!mp3Check.isValid || mp3Check.container != AudioContainerIntegrityValidator.AudioContainer.MP3) {
                runCatching { mp3Out.delete() }
                runCatching { partialFile.delete() }
                markFailed(
                    record.copy(bytesWritten = 0L, expectedTotalBytes = -1L, eTag = null),
                    mp3Check.message.ifBlank { "Converted MP3 file failed verification" }
                )
                return
            }

            runCatching { partialFile.delete() }
            workingFile = transcodeResult.outputFile
            finalContainer = AudioContainerIntegrityValidator.AudioContainer.MP3
            finalBytes = mp3Check.actualBytes
            finalBitrateKbps = transcodeResult.bitrateKbps.takeIf { it > 0 } ?: targetMp3Bitrate
        }

        val finalExt = finalContainer.extension
        val finalMime = finalContainer.mimeType

        // Embed artwork & metadata into temp file BEFORE atomic commit to SAF/MediaStore.
        // Note: AudioTagEmbedder safely tags M4A/MP3 (preserving ReplayGain TXXX) and cleanly skips WebM/Ogg/FLAC.
        val artworkBytes = downloadArtworkBytes(record.song.highResArtworkUrl.ifBlank { record.song.artworkUrl })
        runCatching {
            AudioTagEmbedder.embedMetadata(
                audioFile = workingFile,
                title = record.song.title,
                artist = record.song.artist,
                album = record.song.album,
                rawArtworkBytes = artworkBytes
            )
        }
        val committedFileLength = workingFile.length().takeIf { it > 0L } ?: finalBytes

        _downloads.update {
            it + (songId to TrackDownloadInfo(
                songId = songId,
                state = DownloadState.VERIFYING,
                progress = 0.98f,
                bytesDownloaded = committedFileLength,
                totalBytes = committedFileLength,
                targetQuality = preferredQuality,
                deliveredContainerExt = finalExt,
                deliveredBitrateKbps = finalBitrateKbps
            ))
        }

        val finalUriOrPath = commitVerifiedTempFile(
            song = record.song,
            tempAudioFile = workingFile,
            extension = finalExt,
            mimeType = finalMime,
            saveToPublicStorage = record.saveToPublicStorage,
            safTreeUri = record.safTreeUri ?: readSafTreeUriSetting()
        )

        if (finalUriOrPath.isNullOrBlank()) {
            if (stagedMp3File != null && stagedMp3File.exists()) runCatching { stagedMp3File.delete() }
            markFailed(record, "Unable to save verified file to selected storage.")
            return
        }

        if (controlActions[songId] == ControlAction.CANCEL || activeJobTokens[songId] == -2L) {
            if (partialFile.exists()) runCatching { partialFile.delete() }
            if (stagedMp3File != null && stagedMp3File.exists()) runCatching { stagedMp3File.delete() }
            persistenceStore.remove(songId)
            return
        }

        val existingEntity = songDao.getById(songId)
        val offlineEntity = record.song.copy(
            sourceUrl = finalUriOrPath,
            providerId = "local_download",
            quality = resolution.quality.takeIf { it != AudioQuality.AUTO } ?: preferredQuality,
            addedAt = existingEntity?.addedAt ?: System.currentTimeMillis()
        ).toEntity()
        songDao.insertOrUpdate(offlineEntity)

        if (partialFile.exists()) runCatching { partialFile.delete() }
        if (stagedMp3File != null && stagedMp3File.exists()) runCatching { stagedMp3File.delete() }
        val completedRecord = record.copy(
            stateName = DownloadState.COMPLETED.name,
            bytesWritten = committedFileLength,
            expectedTotalBytes = committedFileLength,
            deliveredContainer = finalExt,
            deliveredBitrateKbps = finalBitrateKbps,
            destinationPath = finalUriOrPath,
            streamHeaders = emptyMap(),
            errorMessage = null,
            updatedAtMs = System.currentTimeMillis()
        )
        persistenceStore.upsert(completedRecord)
        // Completed tracks live cleanly in Room + filesystem; prune transient queue entry after saving history state
        persistenceStore.remove(songId)

        notificationHelper.cancelNotification(songId)
        val completedInfo = TrackDownloadInfo(
            songId = songId,
            state = DownloadState.COMPLETED,
            progress = 1f,
            localFilePath = finalUriOrPath,
            bytesDownloaded = committedFileLength,
            totalBytes = committedFileLength,
            targetQuality = preferredQuality,
            deliveredContainerExt = finalExt,
            deliveredBitrateKbps = finalBitrateKbps
        )
        _downloads.update { it + (songId to completedInfo) }
        val updatedEntities = runCatching { songDao.getDownloadsSync() }.getOrDefault(emptyList())
        _storageStats.value = computeStorageStatsFromEntities(updatedEntities)
        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Completed '${record.song.title}' ($finalExt, ${finalBitrateKbps}kbps) -> $finalUriOrPath")
    }

    private fun commitVerifiedTempFile(
        song: Song,
        tempAudioFile: File,
        extension: String,
        mimeType: String,
        saveToPublicStorage: Boolean,
        safTreeUri: String?
    ): String? {
        val displayFileName = buildDisplayFileName(song.title, song.artist, song.id, extension)

        // 1. User-selected SAF folder takes priority if configured
        if (!safTreeUri.isNullOrBlank()) {
            val safDocUri = SafDownloadStorage.commitFileToSafTree(
                context = context,
                treeUriString = safTreeUri,
                displayFileName = displayFileName,
                mimeType = mimeType,
                sourceTempFile = tempAudioFile
            )
            if (safDocUri != null) {
                return safDocUri.toString()
            }
            // Do not silently write elsewhere when a custom SAF folder fails permission/access!
            return null
        }

        // 2. Public MediaStore / Music/LofiQ (zero deprecated MediaStore.DATA queries)
        if (saveToPublicStorage) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    val values = ContentValues().apply {
                        put(MediaStore.Audio.Media.DISPLAY_NAME, displayFileName)
                        put(MediaStore.Audio.Media.MIME_TYPE, mimeType)
                        put(MediaStore.Audio.Media.TITLE, song.title.ifBlank { displayFileName })
                        put(MediaStore.Audio.Media.ARTIST, song.artist.ifBlank { "Unknown Artist" })
                        put(MediaStore.Audio.Media.ALBUM, song.album.ifBlank { "LofiQ Downloads" })
                        put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/LofiQ")
                        put(MediaStore.Audio.Media.IS_MUSIC, 1)
                        put(MediaStore.Audio.Media.IS_PENDING, 1)
                    }
                    val resolver = context.contentResolver
                    val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
                    if (uri != null) {
                        val written = runCatching {
                            resolver.openOutputStream(uri)?.use { out ->
                                tempAudioFile.inputStream().use { inp -> inp.copyTo(out) }
                                out.flush()
                            }
                            values.clear()
                            values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                            resolver.update(uri, values, null, null)
                            true
                        }.getOrElse {
                            runCatching { resolver.delete(uri, null, null) }
                            false
                        }
                        if (written) {
                            return uri.toString()
                        }
                    }
                } catch (e: Exception) {
                    LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] MediaStore Q+ commit failed, checking app-private fallback: ${e.message}")
                }
            } else {
                // Legacy API 26-28 direct file move into Music/LofiQ
                val publicFile = getPublicFileForSong(song.id, song.title, song.artist, extension)
                publicFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
                val staged = File(publicFile.parentFile, "${publicFile.name}.stage")
                val copied = runCatching {
                    tempAudioFile.inputStream().use { inp ->
                        FileOutputStream(staged).use { out ->
                            inp.copyTo(out)
                            out.fd.sync()
                        }
                    }
                    if (publicFile.exists()) publicFile.delete()
                    staged.renameTo(publicFile) || staged.copyTo(publicFile, overwrite = true).let { staged.delete(); true }
                }.getOrDefault(false)
                if (staged.exists()) runCatching { staged.delete() }
                if (copied && publicFile.exists() && publicFile.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) {
                    runCatching {
                        MediaScannerConnection.scanFile(context, arrayOf(publicFile.absolutePath), arrayOf(mimeType), null)
                    }
                    return publicFile.absolutePath
                }
            }
        }

        // 3. App-private scoped storage fallback (no broad external permission required)
        val privateFile = getPrivateDownloadFile(song.id, song.title, song.artist, extension)
        privateFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val stagedPrivate = File(privateFile.parentFile, "${privateFile.name}.stage")
        val copiedPrivate = runCatching {
            tempAudioFile.inputStream().use { inp ->
                FileOutputStream(stagedPrivate).use { out ->
                    inp.copyTo(out)
                    out.fd.sync()
                }
            }
            if (privateFile.exists()) privateFile.delete()
            stagedPrivate.renameTo(privateFile) || stagedPrivate.copyTo(privateFile, overwrite = true).let { stagedPrivate.delete(); true }
        }.getOrDefault(false)
        if (stagedPrivate.exists()) runCatching { stagedPrivate.delete() }
        return if (copiedPrivate && privateFile.exists() && privateFile.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) {
            privateFile.absolutePath
        } else null
    }

    private fun downloadArtworkBytes(artworkUrl: String): ByteArray? {
        if (artworkUrl.isBlank() || (!artworkUrl.startsWith("http://") && !artworkUrl.startsWith("https://"))) {
            return null
        }
        return runCatching {
            val req = Request.Builder().url(artworkUrl).build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val body = resp.body ?: return@use null
                val len = body.contentLength()
                if (len > 2_500_000L) return@use null
                body.bytes().takeIf { it.size <= 2_500_000 }
            }
        }.getOrNull()
    }

    private fun persistPausedState(songId: String, partialFile: File, baseRecord: PersistedDownloadRecord) {
        val partBytes = if (partialFile.exists() && partialFile.isFile) partialFile.length().coerceAtLeast(0L) else baseRecord.bytesWritten
        val paused = baseRecord.copy(
            stateName = DownloadState.PAUSED.name,
            bytesWritten = partBytes,
            userPaused = true,
            updatedAtMs = System.currentTimeMillis()
        )
        persistenceStore.upsert(paused)
        notificationHelper.cancelNotification(songId)
        _downloads.update { it + (songId to paused.toTrackDownloadInfo(DownloadState.PAUSED, "Paused")) }
    }

    private fun cleanupCancelledPart(songId: String, partialFile: File) {
        if (partialFile.exists()) runCatching { partialFile.delete() }
        persistenceStore.remove(songId)
        notificationHelper.cancelNotification(songId)
        _downloads.update { it + (songId to TrackDownloadInfo(songId, DownloadState.IDLE)) }
    }

    private fun markFailed(record: PersistedDownloadRecord, message: String) {
        val songId = record.song.id
        val failed = record.copy(
            stateName = DownloadState.FAILED.name,
            errorMessage = message,
            userPaused = false,
            updatedAtMs = System.currentTimeMillis()
        )
        persistenceStore.upsert(failed)
        notificationHelper.cancelNotification(songId)
        _downloads.update { it + (songId to failed.toTrackDownloadInfo(DownloadState.FAILED, message)) }
    }

    private fun findMediaStoreUri(fileName: String): Uri? {
        return try {
            val cleanName = sanitizeFileName(fileName).ifBlank { return null }
            val projection = arrayOf(MediaStore.Audio.Media._ID)
            val (selection, selectionArgs) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?" to
                    arrayOf(cleanName, "Music/LofiQ%")
            } else {
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ?" to arrayOf(cleanName)
            }
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID))
                    ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                } else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun deleteManagedMediaStoreEntry(targetFileName: String): Boolean {
        if (targetFileName.isBlank()) return false
        val cleanName = sanitizeFileName(targetFileName).ifBlank { return false }
        var deletedAny = false
        runCatching {
            val projection = arrayOf(MediaStore.Audio.Media._ID)
            val (selection, selectionArgs) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?" to
                    arrayOf(cleanName, "Music/LofiQ%")
            } else {
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ?" to arrayOf(cleanName)
            }
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                null
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol))
                    val rows = runCatching { context.contentResolver.delete(uri, null, null) }.getOrDefault(0)
                    if (rows > 0) deletedAny = true
                }
            }
        }
        return deletedAny
    }

    private fun queryContentUriDisplayName(uriString: String): String? {
        if (!uriString.startsWith("content://")) return null
        return runCatching {
            val uri = Uri.parse(uriString)
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else null
            }
        }.getOrNull()
    }

    private fun deletePhysicalAndMediaStoreCopiesForEntity(
        songId: String,
        title: String?,
        artist: String?,
        sourceUrl: String?
    ) {
        val targetPath = sourceUrl ?: _downloads.value[songId]?.localFilePath
        val inferredDisplayName = if (!targetPath.isNullOrBlank() && targetPath.startsWith("content://")) {
            queryContentUriDisplayName(targetPath)
        } else null
        recordDeletedTombstone(
            songId = songId,
            title = title,
            artist = artist,
            sourceUrl = targetPath,
            fileName = inferredDisplayName
        )

        if (!targetPath.isNullOrBlank()) {
            if (targetPath.startsWith("content://")) {
                val parsedUri = runCatching { Uri.parse(targetPath) }.getOrNull()
                if (parsedUri?.authority == MediaStore.AUTHORITY) {
                    val rowsDeleted = runCatching { context.contentResolver.delete(parsedUri, null, null) }.getOrDefault(0)
                    if (rowsDeleted == 0 && !inferredDisplayName.isNullOrBlank()) {
                        deleteManagedMediaStoreEntry(inferredDisplayName)
                    }
                } else {
                    SafDownloadStorage.deleteSafDocumentSafely(context, targetPath)
                }
                if (!inferredDisplayName.isNullOrBlank()) {
                    val pubByName = File(getPublicLofiQDir(), inferredDisplayName)
                    SafeFilePathValidator.resolveManagedFileForDeletion(pubByName.absolutePath, getManagedDownloadRoots())?.let {
                        if (it.exists()) it.delete()
                        deleteManagedMediaStoreEntry(it.name)
                    }
                }
            } else {
                val safeFile = SafeFilePathValidator.resolveManagedFileForDeletion(
                    targetPath = targetPath,
                    managedRoots = getManagedDownloadRoots()
                )
                if (safeFile != null) {
                    if (safeFile.exists()) safeFile.delete()
                    deleteManagedMediaStoreEntry(safeFile.name)
                } else {
                    LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Blocked deletion outside managed LofiQ storage for $songId")
                }
            }
        }

        for (ext in AudioContainerIntegrityValidator.SUPPORTED_EXTENSIONS) {
            val pubFile = getPublicFileForSong(songId, title, artist, ext)
            SafeFilePathValidator.resolveManagedFileForDeletion(pubFile.absolutePath, getManagedDownloadRoots())?.let {
                recordDeletedTombstone(songId, title, artist, it.absolutePath, it.name)
                if (it.exists()) it.delete()
                deleteManagedMediaStoreEntry(it.name)
            }
            val privFile = getPrivateDownloadFile(songId, title, artist, ext)
            SafeFilePathValidator.resolveManagedFileForDeletion(privFile.absolutePath, getManagedDownloadRoots())?.let {
                recordDeletedTombstone(songId, title, artist, it.absolutePath, it.name)
                if (it.exists()) it.delete()
            }
            val legFile = getLegacyDownloadFile(songId, ext)
            SafeFilePathValidator.resolveManagedFileForDeletion(legFile.absolutePath, getManagedDownloadRoots())?.let {
                recordDeletedTombstone(songId, title, artist, it.absolutePath, it.name)
                if (it.exists()) it.delete()
            }
        }
    }

    fun deleteDownload(songId: String) {
        controlActions[songId] = ControlAction.CANCEL
        activeJobTokens[songId] = -2L
        activeHttpCalls.remove(songId)?.cancel()
        val priorJob = activeJobs.remove(songId)
        priorJob?.cancel()
        val record = persistenceStore.get(songId)
        val partialName = record?.partialFileName ?: DownloadRecoveryPolicy.partialFileNameForSong(songId)
        val part = persistenceStore.partialFileFor(songId, partialName)
        if (part.exists()) runCatching { part.delete() }
        val legacyCachePart = File(context.cacheDir, DownloadRecoveryPolicy.partialFileNameForSong(songId))
        if (legacyCachePart.exists()) runCatching { legacyCachePart.delete() }
        persistenceStore.remove(songId)
        notificationHelper.cancelNotification(songId)
        recordDeletedTombstone(
            songId = songId,
            title = record?.song?.title,
            artist = record?.song?.artist,
            sourceUrl = record?.destinationPath
        )

        scope.launch {
            runCatching { priorJob?.join() }
            val songMutex = songExecutionMutexes[songId]
            val deleteBlock: suspend () -> Unit = {
                reconcileMutex.withLock {
                    try {
                        val stalePart = persistenceStore.partialFileFor(songId, partialName)
                        if (stalePart.exists()) runCatching { stalePart.delete() }
                        persistenceStore.remove(songId)

                        val entity = songDao.getById(songId)
                        deletePhysicalAndMediaStoreCopiesForEntity(
                            songId = songId,
                            title = entity?.title ?: record?.song?.title,
                            artist = entity?.artist ?: record?.song?.artist,
                            sourceUrl = entity?.sourceUrl ?: _downloads.value[songId]?.localFilePath
                        )

                        val allDownloads = runCatching { songDao.getDownloadsSync() }.getOrDefault(emptyList())
                        val targetNormTitle = sanitizeFileName(entity?.title ?: record?.song?.title ?: "").lowercase()
                        val targetNormArtist = sanitizeFileName(entity?.artist ?: record?.song?.artist ?: "").lowercase()
                        val duplicateIds = allDownloads.filter { other ->
                            other.id == songId ||
                                (entity?.sourceUrl?.isNotBlank() == true && other.sourceUrl == entity.sourceUrl) ||
                                (targetNormTitle.isNotBlank() &&
                                    sanitizeFileName(other.title).lowercase() == targetNormTitle &&
                                    sanitizeFileName(other.artist).lowercase() == targetNormArtist)
                        }.map { it.id }.ifEmpty { listOf(songId) }

                        for (dupId in duplicateIds) {
                            if (favoriteDao.isFavorite(dupId) || songDao.isReferencedByUserCollections(dupId)) {
                                songDao.removeDownloadStatus(dupId, fallbackProviderId = "youtube")
                            } else {
                                songDao.deleteDownload(dupId)
                            }
                        }

                        _downloads.update { it - duplicateIds.toSet() }
                        val remaining = runCatching { songDao.getDownloadsSync() }.getOrDefault(emptyList())
                        _storageStats.value = computeStorageStatsFromEntities(remaining)
                        databaseHealthTracker?.reportHealthy()
                        LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Deleted downloaded track $songId (rows=${duplicateIds.size})")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        databaseHealthTracker?.reportFailure(e)
                        LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Failed to delete download $songId: ${e.message}")
                    } finally {
                        cleanupSongTrackingMaps(songId)
                    }
                }
            }
            if (songMutex != null) {
                songMutex.withLock { deleteBlock() }
            } else {
                deleteBlock()
            }
        }
    }

    /**
     * Computes count and total disk bytes occupied by completed and partial LofiQ downloads without blocking UI threads.
     */
    suspend fun getDownloadedStorageStats(): DownloadStorageStats = withContext(dispatchers.io) {
        val entities = songDao.getDownloadsSync()
        val stats = computeStorageStatsFromEntities(entities)
        _storageStats.value = stats
        stats
    }

    private fun computeStorageStatsFromEntities(entities: List<SongEntity>): DownloadStorageStats {
        val seenPaths = mutableSetOf<String>()
        var bytes = 0L
        for (entity in entities) {
            if (entity.sourceUrl.startsWith("content://")) {
                if (seenPaths.add(entity.sourceUrl)) {
                    val uriBytes = queryContentUriByteSize(entity.sourceUrl)
                    if (uriBytes > 0L) {
                        bytes += uriBytes
                    } else {
                        findAnyExistingDownloadFile(entity.id, entity.title, entity.artist)?.let { f ->
                            if (f.isFile && seenPaths.add(f.absolutePath)) bytes += f.length()
                        }
                    }
                }
                continue
            }
            val candidates = mutableListOf<File>()
            entity.sourceUrl.takeIf { it.isNotBlank() }?.let { raw ->
                SafeFilePathValidator.resolveManagedFileForDeletion(raw, getManagedDownloadRoots())?.let { candidates.add(it) }
            }
            findAnyExistingDownloadFile(entity.id, entity.title, entity.artist)?.let { candidates.add(it) }
            for (file in candidates) {
                val abs = file.absolutePath
                if (file.isFile && file.exists() && seenPaths.add(abs)) {
                    bytes += file.length()
                }
            }
        }
        val partialDir = getPartialDownloadsDir()
        val partialBytes = partialDir.listFiles()?.filter { it.isFile }?.sumOf { it.length().coerceAtLeast(0L) } ?: 0L
        return DownloadStorageStats(
            count = entities.size,
            totalBytes = bytes,
            activeOrQueuedCount = activeAndQueuedCount(),
            partialBytes = partialBytes
        )
    }

    private fun queryContentUriByteSize(uriString: String): Long {
        return runCatching {
            val uri = Uri.parse(uriString)
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE)
                    if (idx >= 0) cursor.getLong(idx).coerceAtLeast(0L) else 0L
                } else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }

    /**
     * Safely deletes all LofiQ-downloaded and partial tracks while preserving favorites, playlists, and unrelated local music.
     */
    suspend fun deleteAllDownloads(): Int = withContext(dispatchers.io) {
        if (workManagerSchedulingEnabled) {
            runCatching {
                androidx.work.WorkManager.getInstance(context).cancelUniqueWork(TrackDownloadWorker.UNIQUE_WORK_NAME)
            }
        }
        val jobsToAwait = mutableListOf<Job>()
        activeJobs.keys.toList().forEach { id ->
            controlActions[id] = ControlAction.CANCEL
            activeJobTokens[id] = -2L
            activeHttpCalls.remove(id)?.cancel()
            activeJobs.remove(id)?.let { job ->
                job.cancel()
                jobsToAwait.add(job)
            }
            notificationHelper.cancelNotification(id)
        }
        jobsToAwait.forEach { runCatching { it.join() } }
        activeHttpCalls.clear()
        controlActions.clear()
        activeJobTokens.clear()
        lastProgressPersistTimes.clear()
        persistenceStore.getAll().keys.toList().forEach { id ->
            val rec = persistenceStore.get(id)
            if (rec != null) {
                recordDeletedTombstone(id, rec.song.title, rec.song.artist, rec.destinationPath)
                val part = persistenceStore.partialFileFor(id, rec.partialFileName)
                if (part.exists()) runCatching { part.delete() }
            }
            persistenceStore.remove(id)
        }
        getPartialDownloadsDir().listFiles()?.forEach { f -> if (f.isFile) runCatching { f.delete() } }

        reconcileMutex.withLock {
            val entities = songDao.getDownloadsSync()
            var removedCount = 0
            for (entity in entities) {
                try {
                    deletePhysicalAndMediaStoreCopiesForEntity(
                        songId = entity.id,
                        title = entity.title,
                        artist = entity.artist,
                        sourceUrl = entity.sourceUrl
                    )

                    if (favoriteDao.isFavorite(entity.id) || songDao.isReferencedByUserCollections(entity.id)) {
                        songDao.removeDownloadStatus(entity.id, fallbackProviderId = "youtube")
                    } else {
                        songDao.deleteDownload(entity.id)
                    }
                    removedCount++
                } catch (e: Exception) {
                    LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Error removing ${entity.id}: ${e.message}")
                }
            }
            _downloads.value = emptyMap()
            _storageStats.value = DownloadStorageStats(count = 0, totalBytes = 0L, activeOrQueuedCount = 0, partialBytes = 0L)
            databaseHealthTracker?.reportHealthy()
            LofiQLogger.i(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Cleared $removedCount downloaded track(s)")
            removedCount
        }
    }

    /**
     * Discovers offline downloads on device storage and reconciles Room records cleanly.
     */
    fun reconcileDownloads() {
        scope.launch {
            reconcileDownloadsSync()
        }
    }

    suspend fun reconcileDownloadsSync() = withContext(dispatchers.io) {
        reconcileMutex.withLock {
            try {
                val lofiqDir = getPublicLofiQDir()
                val privateDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "downloads")
                val legacyDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads")

                val currentDownloads = songDao.getDownloadsSync().ifEmpty {
                    songDao.observeDownloads().firstOrNull() ?: emptyList()
                }
                val currentDownloadsById = currentDownloads.associateBy { it.id }.toMutableMap()
                val currentDownloadsByPath = currentDownloads.associateBy { it.sourceUrl }.toMutableMap()
                val trackedNamesLower = HashSet<String>()
                for (dl in currentDownloads) {
                    if (dl.sourceUrl.startsWith("content://")) {
                        queryContentUriDisplayName(dl.sourceUrl)?.let { trackedNamesLower.add(it.lowercase()) }
                    } else if (dl.sourceUrl.isNotBlank()) {
                        trackedNamesLower.add(File(dl.sourceUrl).name.lowercase())
                    }
                    AudioContainerIntegrityValidator.SUPPORTED_EXTENSIONS.forEach { ext ->
                        trackedNamesLower.add(buildDisplayFileName(dl.title, dl.artist, dl.id, ext).lowercase())
                    }
                }

                val allKnownSongs = songDao.observeAll().firstOrNull() ?: emptyList()
                val allSongsByTitleArtist = allKnownSongs.associateBy {
                    "${sanitizeFileName(it.title).lowercase()}||${sanitizeFileName(it.artist).lowercase()}"
                }

                val scannedDirs = listOf(lofiqDir, privateDir)
                val discoveredFiles = scannedDirs.flatMap { dir ->
                    dir.listFiles { file ->
                        file.isFile &&
                            file.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES &&
                            OfflinePlayabilityChecker.hasSupportedAudioExtension(file.name)
                    }?.toList() ?: emptyList()
                }

                val songsToUpsert = mutableListOf<SongEntity>()
                val infoUpdates = mutableMapOf<String, TrackDownloadInfo>()

                for (file in discoveredFiles) {
                    val filePath = file.absolutePath
                    if (isFileTombstoned(file)) {
                        SafeFilePathValidator.resolveManagedFileForDeletion(filePath, getManagedDownloadRoots())?.let { safe ->
                            if (safe.exists()) runCatching { safe.delete() }
                            deleteManagedMediaStoreEntry(safe.name)
                        }
                        continue
                    }

                    val existingDl = currentDownloadsByPath[filePath]
                    if (existingDl != null) {
                        infoUpdates[existingDl.id] = TrackDownloadInfo(
                            songId = existingDl.id,
                            state = DownloadState.COMPLETED,
                            progress = 1f,
                            localFilePath = filePath,
                            deliveredContainerExt = file.extension.lowercase()
                        )
                        continue
                    }

                    if (trackedNamesLower.contains(file.name.lowercase())) {
                        continue
                    }

                    val fileNameWithoutExt = file.nameWithoutExtension
                    var matchedSong: SongEntity? = null

                    if (fileNameWithoutExt.contains(" - ")) {
                        val parts = fileNameWithoutExt.split(" - ", limit = 2)
                        val titlePart = sanitizeFileName(parts[0]).lowercase()
                        val artistPart = sanitizeFileName(parts[1]).lowercase()
                        matchedSong = allSongsByTitleArtist["$titlePart||$artistPart"]
                    }
                    if (matchedSong == null && fileNameWithoutExt.contains(" - ")) {
                        val titlePart = sanitizeFileName(fileNameWithoutExt.split(" - ", limit = 2)[0]).lowercase()
                        matchedSong = allKnownSongs.firstOrNull { sanitizeFileName(it.title).lowercase() == titlePart }
                    }
                    if (matchedSong == null) {
                        matchedSong = allKnownSongs.firstOrNull {
                            it.id == fileNameWithoutExt ||
                                it.id.replace(Regex("""[^a-zA-Z0-9_-]"""), "_") == fileNameWithoutExt ||
                                fileNameWithoutExt.endsWith(it.id)
                        }
                    }

                    if (matchedSong != null) {
                        if (deletedTombstones.containsKey("id:${matchedSong.id.lowercase()}")) {
                            continue
                        }
                        val updated = matchedSong.copy(
                            sourceUrl = filePath,
                            providerId = "local_download",
                            addedAt = if (matchedSong.providerId == "local_download") matchedSong.addedAt else file.lastModified()
                        )
                        songsToUpsert.add(updated)
                        infoUpdates[updated.id] = TrackDownloadInfo(
                            songId = updated.id,
                            state = DownloadState.COMPLETED,
                            progress = 1f,
                            localFilePath = filePath,
                            deliveredContainerExt = file.extension.lowercase()
                        )
                        currentDownloadsById[updated.id] = updated
                        currentDownloadsByPath[filePath] = updated
                        trackedNamesLower.add(file.name.lowercase())
                    } else {
                        val extracted = extractMetadataFromFile(file)
                        if (extracted != null && !deletedTombstones.containsKey("id:${extracted.id.lowercase()}")) {
                            songsToUpsert.add(extracted)
                            infoUpdates[extracted.id] = TrackDownloadInfo(
                                songId = extracted.id,
                                state = DownloadState.COMPLETED,
                                progress = 1f,
                                localFilePath = filePath,
                                deliveredContainerExt = file.extension.lowercase()
                            )
                            currentDownloadsById[extracted.id] = extracted
                            currentDownloadsByPath[filePath] = extracted
                            trackedNamesLower.add(file.name.lowercase())
                        }
                    }
                }

                if (songsToUpsert.isNotEmpty()) {
                    songDao.insertOrUpdateAll(songsToUpsert)
                }
                if (infoUpdates.isNotEmpty()) {
                    _downloads.update { it + infoUpdates }
                }

                val existingFilePaths = discoveredFiles.map { it.absolutePath }.toSet()
                val deletedIds = mutableListOf<String>()

                for ((id, entity) in currentDownloadsById) {
                    if (activeJobs[id]?.isActive == true || persistenceStore.get(id) != null) {
                        continue
                    }
                    val isReadableContentUri = entity.sourceUrl.startsWith("content://") &&
                        (SafDownloadStorage.documentExists(context, entity.sourceUrl) ||
                            com.lofiq.core.common.NetworkConnectivityUiHelper.isReadableLocalUriOrFile(context, entity.sourceUrl))

                    val exists = (entity.sourceUrl.isNotBlank() && !entity.sourceUrl.startsWith("content://") &&
                        (existingFilePaths.contains(entity.sourceUrl) ||
                            (File(entity.sourceUrl).exists() && File(entity.sourceUrl).length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES))) ||
                        isReadableContentUri ||
                        findAnyExistingDownloadFile(entity.id, entity.title, entity.artist) != null ||
                        discoveredFiles.any {
                            it.nameWithoutExtension.contains(entity.id) ||
                                (entity.title.isNotBlank() && it.nameWithoutExtension.startsWith(sanitizeFileName(entity.title), ignoreCase = true))
                        } ||
                        (legacyDir.exists() && (legacyDir.listFiles()?.any {
                            it.isFile && it.length() > AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES &&
                                it.nameWithoutExtension.contains(entity.id)
                        } == true))

                    if (!exists) {
                        deletedIds.add(id)
                    }
                }

                for (id in deletedIds) {
                    // Preserve song metadata if referenced by Liked Songs, any Playlist, or Listening History
                    if (favoriteDao.isFavorite(id) || songDao.isReferencedByUserCollections(id)) {
                        songDao.removeDownloadStatus(id, fallbackProviderId = "youtube")
                    } else {
                        songDao.deleteDownload(id)
                    }
                }
                if (deletedIds.isNotEmpty()) {
                    _downloads.update { it - deletedIds.toSet() }
                }
                val finalEntities = songDao.getDownloadsSync()
                _storageStats.value = computeStorageStatsFromEntities(finalEntities)
                databaseHealthTracker?.reportHealthy()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                databaseHealthTracker?.reportFailure(e)
                LofiQLogger.e(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Reconcile error: ${e.message}")
            }
        }
    }

    private fun extractMetadataFromFile(file: File): SongEntity? {
        val retriever = android.media.MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val title = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()
                ?.ifBlank { null }
                ?: if (file.nameWithoutExtension.contains(" - ")) file.nameWithoutExtension.substringBefore(" - ").trim() else file.nameWithoutExtension
            val artist = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.trim()
                ?.ifBlank { null }
                ?: if (file.nameWithoutExtension.contains(" - ")) file.nameWithoutExtension.substringAfter(" - ").trim() else "Offline Track"
            val album = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim() ?: "Downloads"
            val durationMs = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val durationSec = (durationMs / 1000L).coerceAtLeast(0L)

            val stableId = "dl_" + file.name.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")

            var embeddedArtUrl = ""
            val pic = retriever.embeddedPicture
            if (pic != null && pic.isNotEmpty()) {
                runCatching {
                    val artDir = File(context.filesDir, "extracted_art")
                    if (!artDir.exists()) artDir.mkdirs()
                    val artFile = File(artDir, "$stableId.jpg")
                    if (!artFile.exists() || artFile.length() < 100L) {
                        artFile.writeBytes(pic)
                    }
                    embeddedArtUrl = "file://${artFile.absolutePath}"
                }
            }

            SongEntity(
                id = stableId,
                title = title.ifBlank { file.nameWithoutExtension },
                artist = artist.ifBlank { "Unknown Artist" },
                album = album,
                durationSeconds = durationSec,
                artworkUrl = embeddedArtUrl,
                highResArtworkUrl = embeddedArtUrl,
                sourceUrl = file.absolutePath,
                providerId = "local_download",
                quality = "HIGH",
                addedAt = file.lastModified()
            )
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Cannot extract metadata from ${file.name}: ${e.message}")
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun PersistedDownloadRecord.toTrackDownloadInfo(
        resolvedState: DownloadState,
        messageOverride: String? = errorMessage
    ): TrackDownloadInfo {
        val ratio = when {
            resolvedState == DownloadState.COMPLETED -> 1f
            expectedTotalBytes > 0L -> (bytesWritten.toFloat() / expectedTotalBytes.toFloat()).coerceIn(0f, 0.94f)
            bytesWritten > 0L -> 0.45f
            else -> 0f
        }
        return TrackDownloadInfo(
            songId = song.id,
            state = resolvedState,
            progress = ratio,
            localFilePath = destinationPath,
            errorMessage = messageOverride,
            bytesDownloaded = bytesWritten,
            totalBytes = expectedTotalBytes,
            speedBytesPerSec = 0L,
            etaSeconds = -1L,
            isIndeterminate = resolvedState == DownloadState.DOWNLOADING && expectedTotalBytes <= 0L,
            targetQuality = runCatching { AudioQuality.valueOf(requestedQuality) }.getOrDefault(AudioQuality.HIGH),
            deliveredContainerExt = deliveredContainer,
            deliveredBitrateKbps = deliveredBitrateKbps ?: 0
        )
    }
}
