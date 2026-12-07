package com.lofiq.data.lyrics.translation

import com.lofiq.data.lyrics.model.Lyrics
import com.lofiq.data.lyrics.model.LyricsLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Collections
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class SupportedTranslationLanguage(
    val tag: String,
    val displayName: String
)

sealed interface LyricsTranslationOutcome {
    data class Success(val translatedLyrics: Lyrics) : LyricsTranslationOutcome
    data class SameLanguage(val detectedLanguage: String) : LyricsTranslationOutcome
    data class Unavailable(val reason: String) : LyricsTranslationOutcome
}

/**
 * Optional, user-triggered lyric translator preserving original timestamps, word sync weights,
 * and source lyrics untouched in memory. Never uploads user identity or background history.
 */
@Singleton
class LyricsTranslationProvider @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) {
    companion object {
        val SUPPORTED_LANGUAGES = listOf(
            SupportedTranslationLanguage("en", "English"),
            SupportedTranslationLanguage("hi", "Hindi"),
            SupportedTranslationLanguage("ml", "Malayalam"),
            SupportedTranslationLanguage("ta", "Tamil"),
            SupportedTranslationLanguage("te", "Telugu"),
            SupportedTranslationLanguage("kn", "Kannada"),
            SupportedTranslationLanguage("es", "Spanish"),
            SupportedTranslationLanguage("fr", "French"),
            SupportedTranslationLanguage("ja", "Japanese"),
            SupportedTranslationLanguage("ar", "Arabic")
        )
        private const val DELIMITER_PREFIX = "\n@@LFQ_"
        private const val DELIMITER_SUFFIX = "@@\n"
        private const val MAX_CACHE = 12
    }

    private val client: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private val cacheLock = Any()
    private val memoryCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, LyricsTranslationOutcome>(MAX_CACHE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LyricsTranslationOutcome>?): Boolean =
                size > MAX_CACHE
        }
    )

    suspend fun translateLyrics(
        lyrics: Lyrics,
        targetLanguageTag: String
    ): LyricsTranslationOutcome = withContext(Dispatchers.IO) {
        if (lyrics.lines.isEmpty()) {
            return@withContext LyricsTranslationOutcome.Unavailable("No lyric lines available to translate.")
        }
        val cleanTarget = normalizeLangTag(targetLanguageTag)
        val cacheKey = "${lyrics.canonicalKey}:$cleanTarget"
        synchronized(cacheLock) {
            memoryCache[cacheKey]?.let { return@withContext it }
        }

        val translatableIndices = lyrics.lines.indices.filter { lyrics.lines[it].text.isNotBlank() }
        if (translatableIndices.isEmpty()) {
            return@withContext LyricsTranslationOutcome.Unavailable("No translatable text found.")
        }

        val translatedByIndex = HashMap<Int, String>(translatableIndices.size)
        var detectedSourceLang: String? = null

        try {
            val batches = buildBatches(translatableIndices, lyrics.lines)
            for (batch in batches) {
                val joined = batch.joinToString("") { idx ->
                    "${DELIMITER_PREFIX}$idx$DELIMITER_SUFFIX${lyrics.lines[idx].text}"
                }
                val (translatedPayload, srcLang) = requestTranslation(joined, cleanTarget)
                    ?: return@withContext LyricsTranslationOutcome.Unavailable("Translation service unavailable right now.")
                if (detectedSourceLang == null && !srcLang.isNullOrBlank()) {
                    detectedSourceLang = srcLang
                }
                if (normalizeLangTag(srcLang.orEmpty()) == cleanTarget && batch == batches.first()) {
                    return@withContext LyricsTranslationOutcome.SameLanguage(cleanTarget)
                }

                val parsedMap = parseDelimitedTranslations(translatedPayload)
                if (parsedMap.isEmpty()) {
                    return@withContext LyricsTranslationOutcome.Unavailable("Malformed translation alignment rejected.")
                }
                for (idx in batch) {
                    val tx = parsedMap[idx]?.trim()
                    if (!tx.isNullOrBlank()) {
                        translatedByIndex[idx] = tx
                    }
                }
            }

            if (translatedByIndex.isEmpty()) {
                return@withContext LyricsTranslationOutcome.Unavailable("Translation unavailable.")
            }

            val updatedLines: List<LyricsLine> = lyrics.lines.mapIndexed { idx, line ->
                val tx = translatedByIndex[idx]
                if (!tx.isNullOrBlank()) line.copy(translation = tx) else line
            }
            val displayLang = SUPPORTED_LANGUAGES.firstOrNull { it.tag == cleanTarget }?.displayName
                ?: cleanTarget.uppercase()
            val updated = lyrics.copy(
                lines = updatedLines,
                translationLanguage = displayLang,
                translationSource = "Auto (${detectedSourceLang ?: "auto"} -> $displayLang)",
                isTranslationMachineGenerated = true
            )
            val outcome = LyricsTranslationOutcome.Success(updated)
            synchronized(cacheLock) {
                memoryCache[cacheKey] = outcome
            }
            outcome
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            LyricsTranslationOutcome.Unavailable("Connect to the internet to translate lyrics.")
        } catch (_: Exception) {
            LyricsTranslationOutcome.Unavailable("Translation unavailable for this track.")
        }
    }

    internal fun parseDelimitedTranslations(raw: String): Map<Int, String> {
        val pattern = Regex("""@@LFQ_(\d+)@@""")
        val matches = pattern.findAll(raw).toList()
        if (matches.isEmpty()) return emptyMap()
        val out = LinkedHashMap<Int, String>()
        for (i in matches.indices) {
            val idx = matches[i].groupValues[1].toIntOrNull() ?: continue
            val contentStart = matches[i].range.last + 1
            val contentEnd = matches.getOrNull(i + 1)?.range?.first ?: raw.length
            val segment = raw.substring(contentStart, contentEnd).trim()
            if (segment.isNotBlank()) out[idx] = segment
        }
        return out
    }

    private fun buildBatches(indices: List<Int>, lines: List<LyricsLine>): List<List<Int>> {
        val batches = mutableListOf<List<Int>>()
        var current = mutableListOf<Int>()
        var charCount = 0
        for (idx in indices) {
            val len = lines[idx].text.length + 18
            if (current.isNotEmpty() && charCount + len > 2400) {
                batches.add(current)
                current = mutableListOf()
                charCount = 0
            }
            current.add(idx)
            charCount += len
        }
        if (current.isNotEmpty()) batches.add(current)
        return batches
    }

    private fun requestTranslation(text: String, targetLang: String): Pair<String, String?>? {
        val url = "https://translate.googleapis.com/translate_a/single".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("client", "gtx")
            ?.addQueryParameter("sl", "auto")
            ?.addQueryParameter("tl", targetLang)
            ?.addQueryParameter("dt", "t")
            ?.addQueryParameter("q", text)
            ?.build() ?: return null

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string() ?: return null
            val root = json.parseToJsonElement(body) as? JsonArray ?: return null
            val segments = root.getOrNull(0) as? JsonArray ?: return null
            val translated = buildString {
                for (seg in segments) {
                    val arr = seg as? JsonArray ?: continue
                    val piece = arr.getOrNull(0)?.jsonPrimitive?.content ?: continue
                    append(piece)
                }
            }
            val detectedLang = runCatching { root.getOrNull(2)?.jsonPrimitive?.content }.getOrNull()
            return translated to detectedLang
        }
    }

    private fun normalizeLangTag(raw: String): String {
        val base = raw.trim().lowercase().substringBefore('-').substringBefore('_')
        return when (base) {
            "in" -> "id"
            "iw" -> "he"
            else -> base
        }
    }
}
