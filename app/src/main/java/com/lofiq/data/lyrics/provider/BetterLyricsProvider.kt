package com.lofiq.data.lyrics.provider

import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.model.LyricsResult
import com.lofiq.data.lyrics.parser.LrcParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Word/syllable-timed TTML lyrics source via public BetterLyrics metadata endpoint.
 * Never bypasses anti-bot challenges; degrades gracefully to LRCLIB / Kugou on HTTP/challenge failure.
 */
@Singleton
class BetterLyricsProvider @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "BetterLyrics"

    private val shortTimeoutClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    override suspend fun getLyrics(
        title: String,
        artist: String,
        album: String?,
        durationSeconds: Long?
    ): LyricsResult? = withContext(Dispatchers.IO) {
        val cleanTitle = cleanTrackTitle(title)
        val cleanArtist = artist.split(",", "&", "feat.", "ft.", "- Topic").firstOrNull()?.trim().orEmpty().ifBlank { artist.trim() }
        if (cleanTitle.isBlank() || cleanArtist.isBlank()) return@withContext null

        val urlBuilder = "https://lyrics-api.boidu.dev/getLyrics".toHttpUrlOrNull()?.newBuilder()
            ?: return@withContext null
        urlBuilder.addQueryParameter("s", cleanTitle)
        urlBuilder.addQueryParameter("a", cleanArtist)
        if (durationSeconds != null && durationSeconds > 0L) {
            urlBuilder.addQueryParameter("d", durationSeconds.toString())
        }
        if (!album.isNullOrBlank()) {
            urlBuilder.addQueryParameter("al", album)
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", "LofiQ/1.2 (https://github.com/itsafxal/LofiQ-Music)")
            .get()
            .build()

        try {
            shortTimeoutClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string()?.trim() ?: return@withContext null
                if (body.isBlank()) return@withContext null
                parseResponseBody(body)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseResponseBody(body: String): LyricsResult? {
        val trimmed = body.trim()
        if (trimmed.startsWith("<")) {
            val parsed = LrcParser.parseTtml(trimmed)
            if (parsed.lines.isEmpty()) return null
            return LyricsResult(
                ttmlXml = trimmed,
                plainText = parsed.lines.joinToString("\n") { it.text },
                source = name,
                isSynced = true,
                isWordSynced = parsed.hasWordTiming
            )
        }

        val obj = runCatching { json.parseToJsonElement(trimmed) as? JsonObject }.getOrNull() ?: return null
        val ttml = obj["ttml"]?.jsonPrimitive?.contentOrNullSafe()
            ?: obj["lyrics"]?.jsonPrimitive?.contentOrNullSafe()?.takeIf { it.trimStart().startsWith("<") }
        if (!ttml.isNullOrBlank()) {
            val parsed = LrcParser.parseTtml(ttml)
            if (parsed.lines.isNotEmpty()) {
                return LyricsResult(
                    ttmlXml = ttml,
                    plainText = parsed.lines.joinToString("\n") { it.text },
                    source = name,
                    isSynced = true,
                    isWordSynced = parsed.hasWordTiming,
                    matchedTitle = obj["title"]?.jsonPrimitive?.contentOrNullSafe(),
                    matchedArtist = obj["artist"]?.jsonPrimitive?.contentOrNullSafe()
                )
            }
        }

        val lrc = obj["lrc"]?.jsonPrimitive?.contentOrNullSafe()
            ?: obj["syncedLyrics"]?.jsonPrimitive?.contentOrNullSafe()
        if (!lrc.isNullOrBlank()) {
            val parsed = LrcParser.parseRich(lrc)
            if (parsed.lines.isNotEmpty()) {
                return LyricsResult(
                    lrcText = lrc,
                    plainText = obj["plainLyrics"]?.jsonPrimitive?.contentOrNullSafe(),
                    source = name,
                    isSynced = true,
                    isWordSynced = parsed.hasWordTiming,
                    matchedTitle = obj["title"]?.jsonPrimitive?.contentOrNullSafe(),
                    matchedArtist = obj["artist"]?.jsonPrimitive?.contentOrNullSafe()
                )
            }
        }
        return null
    }

    private fun cleanTrackTitle(title: String): String {
        return title
            .replace(Regex("(?i)\\s*[\\[(](official\\s*(music\\s*)?video|official\\s*audio|lyric\\s*video|lyrics|audio|video)[\\])]"), "")
            .replace(Regex("(?i)\\s*[\\[(]from\\s*\"[^\"]+\"[\\])]"), "")
            .replace(Regex("(?i)\\s*[\\[(](?:feat|ft)\\.?\\s*[^)\\]]+[\\])]"), "")
            .trim()
    }

    private fun kotlinx.serialization.json.JsonPrimitive.contentOrNullSafe(): String? =
        if (isString) content else null
}
