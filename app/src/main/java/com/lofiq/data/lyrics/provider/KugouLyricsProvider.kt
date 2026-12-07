package com.lofiq.data.lyrics.provider

import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.matcher.LyricsIdentityMatcher
import com.lofiq.data.lyrics.model.LyricsResult
import com.lofiq.data.lyrics.parser.LrcParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KugouLyricsProvider @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "Kugou"

    override suspend fun getLyrics(
        title: String,
        artist: String,
        album: String?,
        durationSeconds: Long?
    ): LyricsResult? = getLyricsForSong(
        Song(
            id = "lookup",
            title = title,
            artist = artist,
            album = album.orEmpty(),
            durationSeconds = durationSeconds ?: 0L
        )
    )

    override suspend fun getLyricsForSong(song: Song): LyricsResult? = withContext(Dispatchers.IO) {
        val cleanTitle = song.title.trim()
        val primaryArtist = song.artist.split(",", "&", "feat.", "ft.").firstOrNull()?.trim().orEmpty()
        val keyword = if (primaryArtist.isNotBlank()) "$primaryArtist - $cleanTitle" else cleanTitle
        val durationMs = if (song.durationSeconds > 0L) song.durationSeconds * 1000L else 0L

        val searchUrl = "https://krcs.kugou.com/search".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("ver", "1")
            ?.addQueryParameter("man", "yes")
            ?.addQueryParameter("client", "mobi")
            ?.addQueryParameter("keyword", keyword)
            ?.apply {
                if (durationMs > 0L) addQueryParameter("duration", durationMs.toString())
            }
            ?.build() ?: return@withContext null

        val searchRequest = Request.Builder()
            .url(searchUrl)
            .header("User-Agent", "Mozilla/5.0")
            .get()
            .build()

        try {
            val bestCandidate = okHttpClient.newCall(searchRequest).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null

                val jsonElement = json.parseToJsonElement(body).jsonObject
                val candidates = jsonElement["candidates"]?.jsonArray
                if (candidates.isNullOrEmpty()) return@withContext null

                var winningObj: Pair<kotlinx.serialization.json.JsonObject, Double>? = null
                for (candElem in candidates) {
                    val obj = candElem as? kotlinx.serialization.json.JsonObject ?: continue
                    val candTitle = obj["song"]?.jsonPrimitive?.contentOrNull
                    val candSinger = obj["singer"]?.jsonPrimitive?.contentOrNull
                    val candDurSec = obj["duration"]?.jsonPrimitive?.longOrNull?.div(1000L)
                    val eval = LyricsIdentityMatcher.evaluateCandidate(
                        song = song,
                        candidateTitle = candTitle,
                        candidateArtist = candSinger,
                        candidateDurationSec = candDurSec
                    )
                    if (!eval.isAccepted) continue
                    val currBestScore = winningObj?.second ?: Double.NEGATIVE_INFINITY
                    if (eval.score > currBestScore) {
                        winningObj = obj to eval.score
                    }
                }
                winningObj?.first ?: return@withContext null
            }

            val id = bestCandidate["id"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
            val accessKey = bestCandidate["accesskey"]?.jsonPrimitive?.contentOrNull ?: return@withContext null
            val matchedTitle = bestCandidate["song"]?.jsonPrimitive?.contentOrNull
            val matchedArtist = bestCandidate["singer"]?.jsonPrimitive?.contentOrNull
            val matchedDurSec = bestCandidate["duration"]?.jsonPrimitive?.longOrNull?.div(1000L)

            val downloadUrl = "https://krcs.kugou.com/download".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("ver", "1")
                ?.addQueryParameter("client", "mobi")
                ?.addQueryParameter("id", id)
                ?.addQueryParameter("accesskey", accessKey)
                ?.addQueryParameter("fmt", "lrc")
                ?.addQueryParameter("charset", "utf8")
                ?.build() ?: return@withContext null

            val downloadRequest = Request.Builder()
                .url(downloadUrl)
                .header("User-Agent", "Mozilla/5.0")
                .get()
                .build()

            okHttpClient.newCall(downloadRequest).execute().use { dlResponse ->
                if (!dlResponse.isSuccessful) return@withContext null
                val dlBody = dlResponse.body?.string() ?: return@withContext null

                val dlJson = json.parseToJsonElement(dlBody).jsonObject
                val base64Content = dlJson["content"]?.jsonPrimitive?.contentOrNull ?: return@withContext null

                val cleanedBase64 = base64Content.replace("\n", "").replace("\r", "").trim()
                val decodedBytes = Base64.getDecoder().decode(cleanedBase64)
                val lrcText = String(decodedBytes, StandardCharsets.UTF_8)

                if (lrcText.isBlank()) return@withContext null
                val parsed = LrcParser.parseRich(lrcText)
                LyricsResult(
                    lrcText = lrcText,
                    plainText = null,
                    source = name,
                    isSynced = parsed.lines.isNotEmpty(),
                    isWordSynced = parsed.hasWordTiming,
                    matchedTitle = matchedTitle,
                    matchedArtist = matchedArtist,
                    matchedDurationSec = matchedDurSec
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
