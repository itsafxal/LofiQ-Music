package com.lofiq.data.download

import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Song
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class PersistedDownloadRecord(
    val song: Song,
    val stateName: String,
    val saveToPublicStorage: Boolean = true,
    val safTreeUri: String? = null,
    val requestedQuality: String = AudioQuality.HIGH.name,
    val deliveredQuality: String? = null,
    val deliveredCodec: String? = null,
    val deliveredContainer: String? = null,
    val deliveredBitrateKbps: Int? = null,
    val partialFileName: String,
    val bytesWritten: Long = 0L,
    val expectedTotalBytes: Long = -1L,
    val eTag: String? = null,
    val lastModified: String? = null,
    val acceptRangesSupported: Boolean? = null,
    val streamUrl: String? = null,
    val streamHeaders: Map<String, String> = emptyMap(),
    val streamExpiryEpochMs: Long = 0L,
    val userPaused: Boolean = false,
    val wifiOnlyDeferred: Boolean = false,
    val retryAttempt: Int = 0,
    val errorMessage: String? = null,
    val destinationPath: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
private data class PersistedDownloadQueueEnvelope(
    val schemaVersion: Int = 1,
    val records: List<PersistedDownloadRecord> = emptyList()
)

/**
 * Durable atomic store persisting queued, active, paused, waiting, failed, and
 * finalizing download records strictly inside app-private `filesDir` (never `cacheDir`),
 * surviving process termination and Clear Cache safely.
 */
class DownloadPersistenceStore(
    private val metaDir: File,
    private val partialDir: File
) {
    private val storeFile = File(metaDir, "queue_state_v1.json")
    private val tempFile = File(metaDir, "queue_state_v1.json.tmp")
    private val lock = Any()
    private val cache = ConcurrentHashMap<String, PersistedDownloadRecord>()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    init {
        runCatching {
            if (!metaDir.exists()) metaDir.mkdirs()
            if (!partialDir.exists()) partialDir.mkdirs()
        }
    }

    fun partialFileFor(songId: String, partialFileName: String = DownloadRecoveryPolicy.partialFileNameForSong(songId)): File {
        if (!partialDir.exists()) runCatching { partialDir.mkdirs() }
        return File(partialDir, partialFileName)
    }

    fun loadAndRecover(): MutableMap<String, PersistedDownloadRecord> = synchronized(lock) {
        if (!storeFile.exists() || storeFile.length() == 0L) {
            return@synchronized linkedMapOf()
        }
        val envelope = runCatching {
            json.decodeFromString<PersistedDownloadQueueEnvelope>(storeFile.readText(Charsets.UTF_8))
        }.getOrElse { error ->
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Could not decode persisted queue: ${error.message}")
            return@synchronized linkedMapOf()
        }

        val recovered = linkedMapOf<String, PersistedDownloadRecord>()
        for (raw in envelope.records) {
            val partFile = partialFileFor(raw.song.id, raw.partialFileName)
            val realPartBytes = if (partFile.exists() && partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L

            val state = runCatching { DownloadState.valueOf(raw.stateName) }.getOrDefault(DownloadState.FAILED)
            val recoveredState = when (state) {
                DownloadState.COMPLETED, DownloadState.CANCELLED -> state
                DownloadState.PAUSED -> DownloadState.PAUSED
                DownloadState.WAITING_FOR_WIFI -> DownloadState.WAITING_FOR_WIFI
                DownloadState.WAITING_FOR_NETWORK -> DownloadState.WAITING_FOR_NETWORK
                DownloadState.FAILED -> DownloadState.FAILED
                // Active transient states interrupted by process kill must NEVER remain stuck in DOWNLOADING!
                DownloadState.DOWNLOADING, DownloadState.RESOLVING, DownloadState.VERIFYING, DownloadState.QUEUED, DownloadState.IDLE -> {
                    when {
                        raw.userPaused -> DownloadState.PAUSED
                        raw.wifiOnlyDeferred -> DownloadState.WAITING_FOR_WIFI
                        else -> DownloadState.QUEUED
                    }
                }
            }

            // Reconcile persisted byte count with real filesystem partial size conservatively
            val reconciledBytes = if (recoveredState == DownloadState.COMPLETED) {
                raw.bytesWritten
            } else {
                realPartBytes
            }

            recovered[raw.song.id] = raw.copy(
                stateName = recoveredState.name,
                bytesWritten = reconciledBytes,
                streamHeaders = emptyMap(), // Never retain transient auth cookies or tokens in persisted JSON
                streamUrl = null, // Never retain signed/ephemeral stream URLs across process restarts
                updatedAtMs = raw.updatedAtMs
            )
        }
        cache.clear()
        cache.putAll(recovered)
        recovered
    }

    fun getAll(): Map<String, PersistedDownloadRecord> = cache.toMap()

    fun get(songId: String): PersistedDownloadRecord? = cache[songId]

    fun upsert(record: PersistedDownloadRecord) {
        cache[record.song.id] = record
        saveAll(cache.values.toList())
    }

    fun upsertAll(records: Collection<PersistedDownloadRecord>) {
        if (records.isEmpty()) return
        for (record in records) {
            cache[record.song.id] = record
        }
        saveAll(cache.values.toList())
    }

    fun remove(songId: String) {
        if (cache.remove(songId) != null) {
            saveAll(cache.values.toList())
        }
    }

    fun removeAll(songIds: Collection<String>) {
        if (songIds.isEmpty()) return
        var removedAny = false
        for (songId in songIds) {
            if (cache.remove(songId) != null) {
                removedAny = true
            }
        }
        if (removedAny) {
            saveAll(cache.values.toList())
        }
    }

    fun saveAll(records: Collection<PersistedDownloadRecord>) = synchronized(lock) {
        runCatching {
            if (!metaDir.exists()) metaDir.mkdirs()
            // Sanitize transient credentials & signed CDN stream URLs so neither auth headers nor query tokens persist on disk.
            val safeRecords = records.map { rec ->
                rec.copy(
                    streamHeaders = emptyMap(),
                    streamUrl = null
                )
            }
            val payload = json.encodeToString(PersistedDownloadQueueEnvelope(records = safeRecords))
            tempFile.writeText(payload, Charsets.UTF_8)
            if (storeFile.exists() && !tempFile.renameTo(storeFile)) {
                tempFile.copyTo(storeFile, overwrite = true)
                tempFile.delete()
            } else if (!storeFile.exists()) {
                tempFile.renameTo(storeFile)
            }
        }.onFailure { error ->
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[DOWNLOAD] Failed persisting queue state: ${error.message}")
            runCatching { if (tempFile.exists()) tempFile.delete() }
        }
    }
}
