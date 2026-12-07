package com.lofiq.data.lyrics

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.common.NetworkErrorClassifier
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.embedded.LocalEmbeddedLyricsReader
import com.lofiq.data.lyrics.matcher.LyricsIdentityMatcher
import com.lofiq.data.lyrics.model.LyricWord
import com.lofiq.data.lyrics.model.Lyrics
import com.lofiq.data.lyrics.model.LyricsLine
import com.lofiq.data.lyrics.model.LyricsLookupStatus
import com.lofiq.data.lyrics.model.LyricsResult
import com.lofiq.data.lyrics.model.LyricsSyncType
import com.lofiq.data.lyrics.parser.LrcParser
import com.lofiq.data.lyrics.provider.BetterLyricsProvider
import com.lofiq.data.lyrics.provider.KugouLyricsProvider
import com.lofiq.data.lyrics.provider.LrcLibLyricsProvider
import com.lofiq.data.lyrics.provider.LyricsProvider
import com.lofiq.data.lyrics.translation.LyricsTranslationOutcome
import com.lofiq.data.lyrics.translation.LyricsTranslationProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
private data class SerializableLyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val appendToPrevious: Boolean = false
)

@Serializable
private data class SerializableLyricsLine(
    val timeMs: Long,
    val text: String,
    val endTimeMs: Long = 0L,
    val words: List<SerializableLyricWord> = emptyList(),
    val isBackgroundVocal: Boolean = false
)

@Serializable
private data class CachedLyricsPayload(
    val songId: String,
    val canonicalKey: String,
    val syncType: String,
    val source: String,
    val plainText: String? = null,
    val isInstrumental: Boolean = false,
    val lines: List<SerializableLyricsLine> = emptyList()
)

@Singleton
class LyricsRepository @VisibleForTesting internal constructor(
    private val context: Context?,
    private val lrcLibProvider: LrcLibLyricsProvider,
    private val kugouProvider: KugouLyricsProvider,
    private val betterLyricsProvider: BetterLyricsProvider?,
    private val translationProvider: LyricsTranslationProvider?,
    private val metadataCacheDao: MetadataCacheDao?,
    private val dispatchers: DispatcherProvider,
    private val isOfflineChecker: (() -> Boolean)? = null
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        lrcLibProvider: LrcLibLyricsProvider,
        kugouProvider: KugouLyricsProvider,
        betterLyricsProvider: BetterLyricsProvider,
        translationProvider: LyricsTranslationProvider,
        metadataCacheDao: MetadataCacheDao,
        dispatchers: DispatcherProvider
    ) : this(
        context = context,
        lrcLibProvider = lrcLibProvider,
        kugouProvider = kugouProvider,
        betterLyricsProvider = betterLyricsProvider,
        translationProvider = translationProvider,
        metadataCacheDao = metadataCacheDao,
        dispatchers = dispatchers,
        isOfflineChecker = null
    )

    companion object {
        private const val MAX_MEMORY_ENTRIES = 40
        private const val PREFIX_LYRICS_CACHE = "lyrics_v2_"
        private const val LYRICS_CACHE_TTL_MS = 14L * 24L * 60L * 60L * 1000L
        private val cacheJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }

    private val memoryCacheLock = Any()
    private val memoryCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, Lyrics>(MAX_MEMORY_ENTRIES, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Lyrics>?): Boolean =
                size > MAX_MEMORY_ENTRIES
        }
    )

    private val providers: List<LyricsProvider> = buildList {
        betterLyricsProvider?.let { add(it) }
        add(lrcLibProvider)
        add(kugouProvider)
    }

    suspend fun getLyrics(song: Song): Lyrics = withContext(dispatchers.io) {
        val canonicalKey = LyricsIdentityMatcher.canonicalRecordingKey(song)

        // 1. Bounded LRU memory cache keyed strictly on canonical recording identity
        synchronized(memoryCacheLock) {
            memoryCache[canonicalKey]?.let { return@withContext it }
        }

        // 2. Embedded / local container lyrics (always inspected independently of network cache)
        extractEmbeddedLyrics(song, canonicalKey)?.let { embedded ->
            putMemoryCache(canonicalKey, embedded)
            return@withContext embedded
        }

        // 3. Persistent verified offline lyrics cache (only returns positive verified lyrics for exact recording)
        readDiskCache(canonicalKey)?.let { cached ->
            putMemoryCache(canonicalKey, cached)
            return@withContext cached
        }

        val isOfflineNow = isOfflineChecker?.invoke() == true
        if (isOfflineNow) {
            return@withContext Lyrics(
                songId = song.id,
                canonicalKey = canonicalKey,
                lines = emptyList(),
                syncType = LyricsSyncType.NOT_FOUND,
                source = "Offline",
                status = LyricsLookupStatus.OFFLINE,
                canShareExcerpt = false
            )
        }

        // 4. Multi-source retrieval with strict identity validation & quality priority:
        //    WORD_SYNCED > LINE_SYNCED > PLAIN
        var hadNetworkFailure = false
        var hadProviderError = false
        var hadMismatchRejected = false
        var bestSyncedOrPlain: Lyrics? = null

        for (provider in providers) {
            try {
                LofiQLogger.d(LofiQLogger.Category.PLAYBACK, "[LYRICS] Querying ${provider.name} for '${song.title}'")
                val result = provider.getLyricsForSong(song) ?: continue

                // Enforce secondary repository-level recording identity guard on all returned metadata
                val eval = LyricsIdentityMatcher.evaluateCandidate(
                    song = song,
                    candidateTitle = result.matchedTitle,
                    candidateArtist = result.matchedArtist,
                    candidateAlbum = result.matchedAlbum,
                    candidateDurationSec = result.matchedDurationSec,
                    isInstrumentalCandidate = result.isInstrumental,
                    candidateLyricsText = result.plainText ?: result.lrcText
                )
                if (!eval.isAccepted) {
                    hadMismatchRejected = true
                    LofiQLogger.d(
                        LofiQLogger.Category.PLAYBACK,
                        "[LYRICS] Rejected ${provider.name} mismatch: ${eval.reason}"
                    )
                    continue
                }

                val parsed = convertResultToLyrics(song, canonicalKey, result) ?: continue
                val isPlaceholderInstrumental = parsed.lines.size <= 2 &&
                    parsed.lines.all { line -> line.text.contains("instrumental", ignoreCase = true) } &&
                    !song.title.contains("instrumental", ignoreCase = true)
                if (parsed.syncType == LyricsSyncType.WORD_SYNCED && !isPlaceholderInstrumental) {
                    putMemoryCache(canonicalKey, parsed)
                    writeDiskCache(canonicalKey, parsed)
                    return@withContext parsed
                }
                val currentIsPlaceholder = bestSyncedOrPlain != null &&
                    bestSyncedOrPlain.lines.size <= 2 &&
                    bestSyncedOrPlain.lines.all { it.text.contains("instrumental", ignoreCase = true) }
                if (bestSyncedOrPlain == null ||
                    (currentIsPlaceholder && !isPlaceholderInstrumental) ||
                    (!isPlaceholderInstrumental && parsed.syncType == LyricsSyncType.LINE_SYNCED && bestSyncedOrPlain.syncType == LyricsSyncType.PLAIN)
                ) {
                    bestSyncedOrPlain = parsed
                }
                if (parsed.syncType == LyricsSyncType.LINE_SYNCED && provider.name == "LRCLIB" && !isPlaceholderInstrumental) {
                    // Authentic LRCLIB line-synced hit; no need to ask Kugou fallback
                    break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is java.io.IOException || NetworkErrorClassifier.isLikelyNetworkFailure(e)) {
                    hadNetworkFailure = true
                } else {
                    hadProviderError = true
                }
                LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[LYRICS] Provider ${provider.name} failed: ${e.message}")
            }
        }

        if (bestSyncedOrPlain != null) {
            putMemoryCache(canonicalKey, bestSyncedOrPlain)
            writeDiskCache(canonicalKey, bestSyncedOrPlain)
            return@withContext bestSyncedOrPlain
        }

        val status = when {
            hadNetworkFailure -> LyricsLookupStatus.OFFLINE
            hadMismatchRejected && !hadProviderError -> LyricsLookupStatus.MISMATCH_REJECTED
            hadProviderError -> LyricsLookupStatus.ERROR
            else -> LyricsLookupStatus.NOT_FOUND
        }

        val negativeLyrics = Lyrics(
            songId = song.id,
            canonicalKey = canonicalKey,
            lines = emptyList(),
            syncType = LyricsSyncType.NOT_FOUND,
            source = when (status) {
                LyricsLookupStatus.OFFLINE -> "Offline"
                LyricsLookupStatus.MISMATCH_REJECTED -> "Identity Mismatch"
                LyricsLookupStatus.ERROR -> "Provider Error"
                else -> "None"
            },
            status = status,
            canShareExcerpt = false
        )

        // Never cache transient network or provider failures as negative proof
        if (status == LyricsLookupStatus.NOT_FOUND || status == LyricsLookupStatus.MISMATCH_REJECTED) {
            putMemoryCache(canonicalKey, negativeLyrics)
        }
        negativeLyrics
    }

    suspend fun translateLyrics(lyrics: Lyrics, targetLanguageTag: String): LyricsTranslationOutcome {
        val provider = translationProvider
            ?: return LyricsTranslationOutcome.Unavailable("Translation unavailable.")
        return provider.translateLyrics(lyrics, targetLanguageTag)
    }

    fun invalidateSongCache(song: Song) {
        val key = LyricsIdentityMatcher.canonicalRecordingKey(song)
        synchronized(memoryCacheLock) {
            memoryCache.remove(key)
        }
    }

    fun clearCache() {
        synchronized(memoryCacheLock) {
            memoryCache.clear()
        }
    }

    private fun extractEmbeddedLyrics(song: Song, canonicalKey: String): Lyrics? {
        if (!song.lyrics.isNullOrBlank()) {
            val rich = LrcParser.parseRich(song.lyrics)
            if (rich.lines.isNotEmpty()) {
                return Lyrics(
                    songId = song.id,
                    canonicalKey = canonicalKey,
                    lines = rich.lines,
                    syncType = if (rich.hasWordTiming) LyricsSyncType.WORD_SYNCED else LyricsSyncType.LINE_SYNCED,
                    source = "Embedded",
                    plainText = song.lyrics,
                    status = LyricsLookupStatus.LOADED
                )
            }
            val plain = LrcParser.parsePlainText(song.lyrics)
            if (plain.isNotEmpty()) {
                return Lyrics(
                    songId = song.id,
                    canonicalKey = canonicalKey,
                    lines = plain,
                    syncType = LyricsSyncType.PLAIN,
                    source = "Embedded",
                    plainText = song.lyrics,
                    status = LyricsLookupStatus.LOADED
                )
            }
        }

        val localUriOrPath = when {
            song.sourceUrl.isNotBlank() && !song.sourceUrl.startsWith("http", ignoreCase = true) -> song.sourceUrl
            song.id.startsWith("content://") || song.id.startsWith("file://") || song.id.startsWith("/") -> song.id
            else -> null
        } ?: return null

        val extracted = LocalEmbeddedLyricsReader.extract(context, localUriOrPath) ?: return null
        val rich = if (extracted.isSynced) LrcParser.parseRich(extracted.rawText) else null
        return if (rich != null && rich.lines.isNotEmpty()) {
            Lyrics(
                songId = song.id,
                canonicalKey = canonicalKey,
                lines = rich.lines,
                syncType = if (rich.hasWordTiming) LyricsSyncType.WORD_SYNCED else LyricsSyncType.LINE_SYNCED,
                source = "Embedded (${extracted.containerFormat})",
                plainText = extracted.rawText,
                status = LyricsLookupStatus.LOADED
            )
        } else {
            val plain = LrcParser.parsePlainText(extracted.rawText)
            if (plain.isEmpty()) return null
            Lyrics(
                songId = song.id,
                canonicalKey = canonicalKey,
                lines = plain,
                syncType = LyricsSyncType.PLAIN,
                source = "Embedded (${extracted.containerFormat})",
                plainText = extracted.rawText,
                status = LyricsLookupStatus.LOADED
            )
        }
    }

    private fun convertResultToLyrics(song: Song, canonicalKey: String, result: LyricsResult): Lyrics? {
        if (!result.ttmlXml.isNullOrBlank()) {
            val ttml = LrcParser.parseTtml(result.ttmlXml)
            if (ttml.lines.isNotEmpty()) {
                return Lyrics(
                    songId = song.id,
                    canonicalKey = canonicalKey,
                    lines = ttml.lines,
                    syncType = if (ttml.hasWordTiming) LyricsSyncType.WORD_SYNCED else LyricsSyncType.LINE_SYNCED,
                    source = result.source,
                    plainText = result.plainText ?: ttml.lines.joinToString("\n") { it.text },
                    language = result.language,
                    isInstrumental = result.isInstrumental,
                    status = LyricsLookupStatus.LOADED,
                    canShareExcerpt = result.canShareExcerpt && !result.isInstrumental
                )
            }
        }

        if (!result.lrcText.isNullOrBlank()) {
            val rich = LrcParser.parseRich(result.lrcText)
            if (rich.lines.isNotEmpty()) {
                return Lyrics(
                    songId = song.id,
                    canonicalKey = canonicalKey,
                    lines = rich.lines,
                    syncType = if (rich.hasWordTiming) LyricsSyncType.WORD_SYNCED else LyricsSyncType.LINE_SYNCED,
                    source = result.source,
                    plainText = result.plainText ?: result.lrcText,
                    language = result.language,
                    isInstrumental = result.isInstrumental,
                    status = LyricsLookupStatus.LOADED,
                    canShareExcerpt = result.canShareExcerpt && !result.isInstrumental
                )
            }
        }

        if (!result.plainText.isNullOrBlank()) {
            val plain = LrcParser.parsePlainText(result.plainText)
            if (plain.isNotEmpty()) {
                return Lyrics(
                    songId = song.id,
                    canonicalKey = canonicalKey,
                    lines = plain,
                    syncType = LyricsSyncType.PLAIN,
                    source = result.source,
                    plainText = result.plainText,
                    language = result.language,
                    isInstrumental = result.isInstrumental,
                    status = LyricsLookupStatus.LOADED,
                    canShareExcerpt = result.canShareExcerpt && !result.isInstrumental
                )
            }
        }
        return null
    }

    private fun putMemoryCache(canonicalKey: String, lyrics: Lyrics) {
        synchronized(memoryCacheLock) {
            memoryCache[canonicalKey] = lyrics
        }
    }

    private suspend fun readDiskCache(canonicalKey: String): Lyrics? {
        val dao = metadataCacheDao ?: return null
        return runCatching {
            val entity = dao.get(diskKey(canonicalKey)) ?: return null
            if (entity.expiresAt <= System.currentTimeMillis()) return null
            val payload = cacheJson.decodeFromString<CachedLyricsPayload>(entity.jsonContent)
            if (payload.canonicalKey != canonicalKey) return null
            val sync = LyricsSyncType.valueOf(payload.syncType)
            if (sync == LyricsSyncType.NOT_FOUND || payload.lines.isEmpty()) return null
            Lyrics(
                songId = payload.songId,
                canonicalKey = payload.canonicalKey,
                lines = payload.lines.map { line ->
                    LyricsLine(
                        timeMs = line.timeMs,
                        text = line.text,
                        endTimeMs = line.endTimeMs,
                        words = line.words.map { w ->
                            LyricWord(w.startMs, w.endMs, w.text, w.appendToPrevious)
                        },
                        isBackgroundVocal = line.isBackgroundVocal
                    )
                },
                syncType = sync,
                source = payload.source,
                plainText = payload.plainText,
                isInstrumental = payload.isInstrumental,
                status = LyricsLookupStatus.LOADED
            )
        }.getOrNull()
    }

    private suspend fun writeDiskCache(canonicalKey: String, lyrics: Lyrics) {
        val dao = metadataCacheDao ?: return
        if (lyrics.syncType == LyricsSyncType.NOT_FOUND || lyrics.lines.isEmpty()) return
        runCatching {
            val payload = CachedLyricsPayload(
                songId = lyrics.songId,
                canonicalKey = canonicalKey,
                syncType = lyrics.syncType.name,
                source = lyrics.source,
                plainText = lyrics.plainText,
                isInstrumental = lyrics.isInstrumental,
                lines = lyrics.lines.map { line ->
                    SerializableLyricsLine(
                        timeMs = line.timeMs,
                        text = line.text,
                        endTimeMs = line.endTimeMs,
                        words = line.words.map { w ->
                            SerializableLyricWord(w.startMs, w.endMs, w.text, w.appendToPrevious)
                        },
                        isBackgroundVocal = line.isBackgroundVocal
                    )
                }
            )
            val encoded = cacheJson.encodeToString(payload)
            if (encoded.length <= 200_000) {
                val now = System.currentTimeMillis()
                dao.put(
                    CachedMetadataEntity(
                        key = diskKey(canonicalKey),
                        jsonContent = encoded,
                        cachedAt = now,
                        expiresAt = now + LYRICS_CACHE_TTL_MS
                    )
                )
            }
        }
    }

    private fun diskKey(canonicalKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(canonicalKey.toByteArray())
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return PREFIX_LYRICS_CACHE + hex
    }
}
