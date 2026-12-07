package com.lofiq.data.lyrics.provider

import com.lofiq.core.model.Song
import com.lofiq.data.lyrics.matcher.LyricsIdentityMatcher
import com.lofiq.data.lyrics.model.LyricsResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LrcLibLyricsProvider @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json
) : LyricsProvider {

    override val name: String = "LRCLIB"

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
        val cleanTitle = cleanTrackTitle(song.title)
        val cleanArtist = cleanArtistName(song.artist)
        val durationSeconds = song.durationSeconds.takeIf { it > 0L }
        val album = song.album.takeIf { it.isNotBlank() }

        // 1. Try exact get endpoint first, validating candidate identity
        val exactResult = tryExactGet(song, cleanTitle, cleanArtist, album, durationSeconds)
        if (exactResult != null) return@withContext exactResult

        // 2. Fallback to search endpoint, ranking ALL results via LyricsIdentityMatcher
        trySearch(song, cleanTitle, cleanArtist)
    }

    private fun tryExactGet(
        song: Song,
        title: String,
        artist: String,
        album: String?,
        durationSeconds: Long?
    ): LyricsResult? {
        val urlBuilder = "https://lrclib.net/api/get".toHttpUrlOrNull()?.newBuilder() ?: return null
        urlBuilder.addQueryParameter("track_name", title)
        urlBuilder.addQueryParameter("artist_name", artist)
        if (!album.isNullOrBlank()) {
            urlBuilder.addQueryParameter("album_name", album)
        }
        if (durationSeconds != null && durationSeconds > 0L) {
            urlBuilder.addQueryParameter("duration", durationSeconds.toString())
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", "LofiQ/1.2 (https://github.com/itsafxal/LofiQ-Music)")
            .get()
            .build()

        return try {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bodyString = response.body?.string() ?: return null
                val parsed = parseLyricsJson(bodyString) ?: return null
                val eval = LyricsIdentityMatcher.evaluateCandidate(
                    song = song,
                    candidateTitle = parsed.matchedTitle,
                    candidateArtist = parsed.matchedArtist,
                    candidateAlbum = parsed.matchedAlbum,
                    candidateDurationSec = parsed.matchedDurationSec,
                    isInstrumentalCandidate = parsed.isInstrumental,
                    candidateLyricsText = parsed.plainText ?: parsed.lrcText
                )
                if (eval.isAccepted) parsed else null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun trySearch(song: Song, title: String, artist: String): LyricsResult? {
        val urlBuilder = "https://lrclib.net/api/search".toHttpUrlOrNull()?.newBuilder() ?: return null
        urlBuilder.addQueryParameter("track_name", title)
        urlBuilder.addQueryParameter("artist_name", artist)

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", "LofiQ/1.2 (https://github.com/itsafxal/LofiQ-Music)")
            .get()
            .build()

        return try {
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val bodyString = response.body?.string() ?: return null
                val jsonElement = json.parseToJsonElement(bodyString)
                if (jsonElement !is JsonArray || jsonElement.isEmpty()) return null

                var bestResult: LyricsResult? = null
                var bestScore = Double.NEGATIVE_INFINITY
                for (item in jsonElement) {
                    val obj = item as? JsonObject ?: continue
                    val parsed = parseLyricsJsonObject(obj) ?: continue
                    val eval = LyricsIdentityMatcher.evaluateCandidate(
                        song = song,
                        candidateTitle = parsed.matchedTitle,
                        candidateArtist = parsed.matchedArtist,
                        candidateAlbum = parsed.matchedAlbum,
                        candidateDurationSec = parsed.matchedDurationSec,
                        isInstrumentalCandidate = parsed.isInstrumental,
                        candidateLyricsText = parsed.plainText ?: parsed.lrcText
                    )
                    if (!eval.isAccepted) continue
                    val syncedBonus = if (parsed.isSynced) 25.0 else 0.0
                    val totalScore = eval.score + syncedBonus
                    if (totalScore > bestScore) {
                        bestScore = totalScore
                        bestResult = parsed
                    }
                }
                bestResult
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun parseLyricsJson(jsonStr: String): LyricsResult? {
        return try {
            val element = json.parseToJsonElement(jsonStr)
            if (element is JsonObject) parseLyricsJsonObject(element) else null
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseLyricsJsonObject(obj: JsonObject): LyricsResult? {
        val trackName = obj["trackName"]?.jsonPrimitive?.contentOrNull
        val artistName = obj["artistName"]?.jsonPrimitive?.contentOrNull
        val albumName = obj["albumName"]?.jsonPrimitive?.contentOrNull
        val durationSec = obj["duration"]?.jsonPrimitive?.doubleOrNull?.toLong()
        val instrumental = obj["instrumental"]?.jsonPrimitive?.booleanOrNull ?: false

        if (instrumental) {
            return LyricsResult(
                lrcText = "[00:00.00] ♪ Instrumental ♪",
                plainText = "♪ Instrumental ♪",
                source = name,
                isSynced = true,
                matchedTitle = trackName,
                matchedArtist = artistName,
                matchedAlbum = albumName,
                matchedDurationSec = durationSec,
                isInstrumental = true
            )
        }

        val synced = obj["syncedLyrics"]?.jsonPrimitive?.contentOrNull
        val plain = obj["plainLyrics"]?.jsonPrimitive?.contentOrNull

        if (synced.isNullOrBlank() && plain.isNullOrBlank()) return null

        return LyricsResult(
            lrcText = synced?.takeIf { it.isNotBlank() },
            plainText = plain?.takeIf { it.isNotBlank() },
            source = name,
            isSynced = !synced.isNullOrBlank(),
            matchedTitle = trackName,
            matchedArtist = artistName,
            matchedAlbum = albumName,
            matchedDurationSec = durationSec,
            isInstrumental = false
        )
    }

    private fun cleanTrackTitle(title: String): String {
        return title
            .replace(Regex("(?i)\\s*[\\[(](official\\s*(music\\s*)?video|official\\s*audio|lyric\\s*video|lyrics|audio|video|from\\s*\"[^\"]+\")[\\])]"), "")
            .replace(Regex("(?i)\\s*[\\[(]feat\\.?\\s*[^)\\]]+[\\])]"), "")
            .replace(Regex("(?i)\\s*[\\[(]ft\\.?\\s*[^)\\]]+[\\])]"), "")
            .trim()
    }

    private fun cleanArtistName(artist: String): String {
        return artist
            .split(",", "&", "feat.", "ft.", "- Topic").firstOrNull()?.trim() ?: artist.trim()
    }
}
