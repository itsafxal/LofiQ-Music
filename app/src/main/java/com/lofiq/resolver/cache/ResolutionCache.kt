package com.lofiq.resolver.cache

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.resolver.core.ResolutionResult
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ResolutionCache @Inject constructor(
    private val metadataCacheDao: MetadataCacheDao,
    private val json: Json,
    private val dispatchers: DispatcherProvider,
    private val databaseHealthTracker: com.lofiq.core.database.safety.DatabaseHealthTracker? = null
) {
    // Pure thread-safe LRU memory cache (capacity 100)
    private val memoryCache: MutableMap<String, ResolutionResult> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ResolutionResult>(100, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolutionResult>?): Boolean {
                return size > 100
            }
        }
    )

    companion object {
        private const val CACHE_PREFIX = "res_v6_"
        private const val LEGACY_CACHE_PREFIX_V5 = "res_v5_"
        private const val DISK_PRUNE_INTERVAL_MS = 6L * 60 * 60 * 1000L
    }

    @Volatile
    private var lastDiskPruneMs: Long = 0L

    suspend fun get(cacheKey: String): ResolutionResult? = withContext(dispatchers.io) {
        // 1. Check memory cache first
        val memoryResult = memoryCache[cacheKey]
        if (memoryResult != null) {
            if (isValidCachedResult(memoryResult)) {
                LofiQLogger.d(LofiQLogger.Category.CACHE, "Resolution memory cache hit for: $cacheKey")
                return@withContext memoryResult
            } else {
                memoryCache.remove(cacheKey)
            }
        }

        // 2. Check persistent DB cache with versioned prefix
        val dbKey = "$CACHE_PREFIX$cacheKey"
        try {
            val cachedEntity = metadataCacheDao.get(dbKey)
            if (cachedEntity != null) {
                val now = System.currentTimeMillis()
                if (cachedEntity.expiresAt == 0L || cachedEntity.expiresAt > now) {
                    val result = json.decodeFromString<ResolutionResult>(cachedEntity.jsonContent)
                    if (isValidCachedResult(result)) {
                        memoryCache[cacheKey] = result
                        LofiQLogger.d(LofiQLogger.Category.CACHE, "Resolution disk cache hit for: $cacheKey")
                        return@withContext result
                    } else {
                        metadataCacheDao.delete(dbKey)
                    }
                } else {
                    metadataCacheDao.delete(dbKey)
                }
            }
        } catch (e: Exception) {
            if (e is android.database.sqlite.SQLiteException || e is IllegalStateException) {
                databaseHealthTracker?.reportFailure(e)
            }
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to read cached resolution: ${e.message}")
        }
        null
    }

    private fun isValidCachedResult(result: ResolutionResult): Boolean {
        if (result.cachePolicyVersion < ResolutionResult.CURRENT_POLICY_VERSION) return false
        if (result.isExpired) return false
        if (result.streamUrl.isBlank()) return false
        val validScheme = result.streamUrl.startsWith("http://", ignoreCase = true) ||
            result.streamUrl.startsWith("https://", ignoreCase = true) ||
            result.streamUrl.startsWith("content://", ignoreCase = true) ||
            result.streamUrl.startsWith("file://", ignoreCase = true)
        if (!validScheme) return false
        if (result.mimeType.isBlank() || (!result.mimeType.startsWith("audio/") && result.mimeType != "video/mp4")) return false
        if (result.bitrateKbps <= 0) return false
        return true
    }

    suspend fun put(cacheKey: String, result: ResolutionResult) = withContext(dispatchers.io) {
        if (!result.isCacheable) return@withContext

        // Put in memory cache
        memoryCache[cacheKey] = result

        // Put in persistent DB with versioned prefix
        val dbKey = "$CACHE_PREFIX$cacheKey"
        try {
            val jsonStr = json.encodeToString(result)
            metadataCacheDao.put(
                CachedMetadataEntity(
                    key = dbKey,
                    jsonContent = jsonStr,
                    cachedAt = System.currentTimeMillis(),
                    expiresAt = result.expiryEpochMs
                )
            )
            LofiQLogger.d(LofiQLogger.Category.CACHE, "Resolution cached for: $cacheKey")
            pruneExpiredDiskEntriesIfDue()
        } catch (e: Exception) {
            if (e is android.database.sqlite.SQLiteException || e is IllegalStateException) {
                databaseHealthTracker?.reportFailure(e)
            }
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to persist resolution cache: ${e.message}")
        }
    }

    suspend fun invalidate(cacheKey: String) = withContext(dispatchers.io) {
        memoryCache.remove(cacheKey)
        val dbKey = "$CACHE_PREFIX$cacheKey"
        try {
            metadataCacheDao.delete(dbKey)
            metadataCacheDao.delete("$LEGACY_CACHE_PREFIX_V5$cacheKey")
            metadataCacheDao.delete("resolution_$cacheKey")
            LofiQLogger.d(LofiQLogger.Category.CACHE, "Resolution invalidated for: $cacheKey")
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.CACHE, "Failed to delete cached resolution: ${e.message}")
        }
    }

    private suspend fun pruneExpiredDiskEntriesIfDue() {
        val now = System.currentTimeMillis()
        if (now - lastDiskPruneMs < DISK_PRUNE_INTERVAL_MS) return
        lastDiskPruneMs = now
        runCatching {
            metadataCacheDao.deleteExpired(now)
        }
    }

    /**
     * Batch-loads valid unexpired stream resolutions from Room into memory LRU on cold launch
     * so tapping recently played or pre-cached tracks avoids disk I/O before playback starts.
     */
    suspend fun prewarmMemoryFromDisk(limit: Int = 40) = withContext(dispatchers.io) {
        runCatching {
            val now = System.currentTimeMillis()
            val entries = metadataCacheDao.getByPrefix(CACHE_PREFIX)
            var loaded = 0
            for (entity in entries.sortedByDescending { it.cachedAt }) {
                if (loaded >= limit) break
                val cacheKey = entity.key.removePrefix(CACHE_PREFIX)
                if (cacheKey.isBlank() || memoryCache.containsKey(cacheKey)) continue
                if (entity.expiresAt in 1L..now) {
                    runCatching { metadataCacheDao.delete(entity.key) }
                    continue
                }
                val decoded = runCatching { json.decodeFromString<ResolutionResult>(entity.jsonContent) }.getOrNull()
                if (decoded != null && isValidCachedResult(decoded)) {
                    memoryCache[cacheKey] = decoded
                    loaded++
                }
            }
        }
    }

    suspend fun clear() = withContext(dispatchers.io) {
        memoryCache.clear()
        runCatching {
            metadataCacheDao.deleteExpired(Long.MAX_VALUE)
        }.onFailure { e ->
            if (e is android.database.sqlite.SQLiteException || e is IllegalStateException) {
                databaseHealthTracker?.reportFailure(e)
            }
        }
    }
}

