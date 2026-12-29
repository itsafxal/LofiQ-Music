package com.lofiq.data.jiosaavn

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.common.awaitResponse
import com.lofiq.core.model.Album
import com.lofiq.core.model.Artist
import com.lofiq.core.model.AudioQuality
import com.lofiq.core.model.Playlist
import com.lofiq.core.model.Song
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

data class JioSaavnSongPage(
    val songs: List<Song>,
    val totalCount: Int = 0,
    val page: Int = 1,
    val hasMore: Boolean = false
)

data class JioSaavnStructuredSearch(
    val songs: List<Song> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val suggestions: List<String> = emptyList()
)

@Singleton
class JioSaavnClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val dispatchers: DispatcherProvider
) {
    private val baseUrl = "https://www.jiosaavn.com/api.php"

    suspend fun searchSongs(query: String, limit: Int = 20): List<JioSaavnSong> =
        searchSongsPage(query = query, limit = limit, page = 1)

    suspend fun searchSongsPage(query: String, limit: Int = 20, page: Int = 1): List<JioSaavnSong> = withContext(dispatchers.io) {
        val builder = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("__call", "search.getResults")
            ?.addQueryParameter("q", query)
            ?.addQueryParameter("_format", "json")
            ?.addQueryParameter("_marker", "0")
            ?.addQueryParameter("api_version", "4")
            ?.addQueryParameter("ctx", "android")
            ?.addQueryParameter("n", limit.coerceIn(1, 40).toString())
        if (page > 1) {
            builder?.addQueryParameter("p", page.toString())
        }
        val url = builder?.build() ?: return@withContext emptyList()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .get()
            .build()

        try {
            okHttpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()

                val root = json.parseToJsonElement(body).jsonObject
                val results = root["results"]?.jsonArray ?: return@withContext emptyList()

                val songs = mutableListOf<JioSaavnSong>()
                for (elem in results) {
                    if (elem is JsonObject) {
                        val parsed = parseSongObject(elem)
                        if (parsed != null) songs.add(parsed)
                    }
                }
                songs
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.RESOLVER, "JioSaavn search failed: ${e.message}")
            emptyList()
        }
    }

    suspend fun searchSongsPaginated(
        query: String,
        limit: Int = 20,
        page: Int = 1
    ): JioSaavnSongPage = withContext(dispatchers.io) {
        val safePage = page.coerceAtLeast(1)
        val safeLimit = limit.coerceIn(1, 40)
        val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("__call", "search.getResults")
            ?.addQueryParameter("q", query)
            ?.addQueryParameter("_format", "json")
            ?.addQueryParameter("_marker", "0")
            ?.addQueryParameter("api_version", "4")
            ?.addQueryParameter("ctx", "android")
            ?.addQueryParameter("n", safeLimit.toString())
            ?.addQueryParameter("p", safePage.toString())
            ?.build() ?: return@withContext JioSaavnSongPage(emptyList())

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .get()
            .build()

        try {
            okHttpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return@withContext JioSaavnSongPage(emptyList())
                val body = response.body?.string() ?: return@withContext JioSaavnSongPage(emptyList())
                val root = json.parseToJsonElement(body).jsonObject
                val totalCount = root["total"]?.jsonPrimitive?.intOrNull ?: 0
                val results = root["results"]?.jsonArray ?: return@withContext JioSaavnSongPage(emptyList())
                val songs = results.mapNotNull { elem ->
                    (elem as? JsonObject)?.let { parseSongObject(it)?.toSong() }
                }
                val hasMore = songs.isNotEmpty() && (totalCount > safePage * safeLimit || songs.size >= safeLimit)
                JioSaavnSongPage(songs = songs, totalCount = totalCount, page = safePage, hasMore = hasMore)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.RESOLVER, "JioSaavn paginated search failed: ${e.message}")
            JioSaavnSongPage(emptyList())
        }
    }

    suspend fun getSongDetails(songId: String): JioSaavnSong? = withContext(dispatchers.io) {
        val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("__call", "song.getDetails")
            ?.addQueryParameter("pids", songId)
            ?.addQueryParameter("_format", "json")
            ?.addQueryParameter("_marker", "0")
            ?.addQueryParameter("ctx", "android")
            ?.addQueryParameter("api_version", "4")
            ?.build() ?: return@withContext null

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0")
            .get()
            .build()

        try {
            okHttpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string() ?: return@withContext null

                val root = json.parseToJsonElement(body).jsonObject
                val songObj = root[songId]?.jsonObject ?: root.values.firstOrNull()?.jsonObject
                songObj?.let { parseSongObject(it) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    fun resolveStreamUrl(song: JioSaavnSong, quality: AudioQuality = AudioQuality.HIGH): String? {
        val effectiveQuality = if ((quality == AudioQuality.HIGH || quality == AudioQuality.AUTO) && !song.has320kbps) AudioQuality.STANDARD else quality
        if (song.encryptedMediaUrl.isNotBlank()) {
            val decrypted = JioSaavnCrypto.decryptMediaUrl(song.encryptedMediaUrl, effectiveQuality)
            if (!decrypted.isNullOrBlank()) return decrypted
        }
        if (song.mediaPreviewUrl.isNotBlank()) {
            val derived = JioSaavnCrypto.deriveStreamFromPreviewUrl(song.mediaPreviewUrl, effectiveQuality)
            if (!derived.isNullOrBlank()) return derived
        }
        return null
    }

    private fun parseSongObject(obj: JsonObject): JioSaavnSong? {
        val id = obj["id"]?.jsonPrimitive?.content ?: return null
        val title = obj["song"]?.jsonPrimitive?.content
            ?: obj["title"]?.jsonPrimitive?.content ?: return null

        val moreInfo = obj["more_info"]?.jsonObject
        val artistMap = moreInfo?.get("artistMap")?.jsonObject
        val mapPrimaryArtists = extractArtistMapNames(artistMap, "primary_artists")
        val mapFeaturedArtists = extractArtistMapNames(artistMap, "featured_artists")
        val primaryArtists = obj["primary_artists"]?.jsonPrimitive?.contentOrNull
        val singers = moreInfo?.get("singers")?.jsonPrimitive?.contentOrNull
        val music = moreInfo?.get("music")?.jsonPrimitive?.contentOrNull
        val subtitle = obj["subtitle"]?.jsonPrimitive?.contentOrNull

        val artistList = (
            mapPrimaryArtists +
                mapFeaturedArtists +
                listOfNotNull(primaryArtists, singers, music, subtitle)
                    .flatMap { it.split(",", "&", "/", ";") }
            )
            .map { cleanHtmlEntities(it).trim() }
            .filter { it.isNotBlank() && !it.equals("Unknown Artist", ignoreCase = true) }
            .distinct()

        val artist = if (artistList.isNotEmpty()) {
            artistList.joinToString(", ")
        } else {
            primaryArtists ?: singers ?: music ?: subtitle ?: "Unknown Artist"
        }

        val album = obj["album"]?.jsonPrimitive?.content
            ?: moreInfo?.get("album")?.jsonPrimitive?.content ?: ""

        val year = obj["year"]?.jsonPrimitive?.content ?: ""
        val durationStr = obj["duration"]?.jsonPrimitive?.content
            ?: moreInfo?.get("duration")?.jsonPrimitive?.content ?: "0"
        val duration = durationStr.toLongOrNull() ?: 0L

        val rawImage = obj["image"]?.jsonPrimitive?.content ?: ""
        val highResImage = com.lofiq.core.common.ArtworkUtils.getHighResArtworkUrl(rawImage)

        val encryptedMediaUrl = moreInfo?.get("encrypted_media_url")?.jsonPrimitive?.content ?: ""
        val mediaPreviewUrl = moreInfo?.get("media_preview_url")?.jsonPrimitive?.content
            ?: obj["media_preview_url"]?.jsonPrimitive?.content ?: ""
        val has320 = moreInfo?.get("320kbps")?.jsonPrimitive?.content == "true"
        val language = obj["language"]?.jsonPrimitive?.contentOrNull
            ?: moreInfo?.get("language")?.jsonPrimitive?.contentOrNull ?: ""
        val label = moreInfo?.get("label")?.jsonPrimitive?.contentOrNull
            ?: moreInfo?.get("copyright_text")?.jsonPrimitive?.contentOrNull
            ?: obj["label"]?.jsonPrimitive?.contentOrNull ?: ""

        return JioSaavnSong(
            id = id,
            title = cleanHtmlEntities(title),
            artist = cleanHtmlEntities(artist),
            album = cleanHtmlEntities(album),
            year = year,
            durationSeconds = duration,
            artworkUrl = highResImage.ifBlank { rawImage },
            highResArtworkUrl = highResImage.ifBlank { rawImage },
            encryptedMediaUrl = encryptedMediaUrl,
            mediaPreviewUrl = mediaPreviewUrl,
            has320kbps = has320,
            language = cleanHtmlEntities(language),
            label = cleanHtmlEntities(label)
        )
    }

    private fun extractArtistMapNames(artistMap: JsonObject?, field: String): List<String> {
        val entries = artistMap?.get(field) as? JsonArray ?: return emptyList()
        return entries.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            obj["name"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        }
    }

    suspend fun getAutocomplete(query: String): Pair<List<com.lofiq.core.model.Song>, List<String>> {
        val structured = searchStructuredAutocomplete(query)
        return Pair(structured.songs, structured.suggestions)
    }

    suspend fun searchStructuredAutocomplete(query: String): JioSaavnStructuredSearch = withContext(dispatchers.io) {
        if (query.isBlank()) return@withContext JioSaavnStructuredSearch()
        val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("__call", "autocomplete.get")
            ?.addQueryParameter("query", query.trim())
            ?.addQueryParameter("_format", "json")
            ?.addQueryParameter("_marker", "0")
            ?.addQueryParameter("ctx", "android")
            ?.addQueryParameter("api_version", "4")
            ?.build() ?: return@withContext JioSaavnStructuredSearch()

        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
            .get()
            .build()

        try {
            okHttpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return@withContext JioSaavnStructuredSearch()
                val body = response.body?.string() ?: return@withContext JioSaavnStructuredSearch()

                val root = json.parseToJsonElement(body).jsonObject
                val songs = mutableListOf<Song>()
                val albums = mutableListOf<Album>()
                val artists = mutableListOf<Artist>()
                val playlists = mutableListOf<Playlist>()
                val suggestions = mutableListOf<String>()

                root["topquery"]?.jsonObject?.get("data")?.jsonArray?.forEach { elem ->
                    val obj = elem as? JsonObject ?: return@forEach
                    val rawTitle = obj["title"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val cleanTitle = cleanHtmlEntities(rawTitle.replace(Regex("""\s*-\s*\?+.*"""), "").replace(Regex("""\?+"""), "").trim())
                    if (cleanTitle.isNotBlank()) suggestions.add(cleanTitle)
                }

                root["songs"]?.jsonObject?.get("data")?.jsonArray?.forEach { elem ->
                    val obj = elem as? JsonObject ?: return@forEach
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val rawTitle = obj["title"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val cleanTitle = cleanHtmlEntities(rawTitle.replace(Regex("""\s*-\s*\?+.*"""), "").replace(Regex("""\?+"""), "").trim())
                    if (cleanTitle.isBlank()) return@forEach

                    val moreInfo = obj["more_info"]?.jsonObject
                    val rawArtists = moreInfo?.get("primary_artists")?.jsonPrimitive?.contentOrNull
                        ?: obj["description"]?.jsonPrimitive?.contentOrNull
                        ?: "Unknown Artist"
                    val cleanArtist = cleanHtmlEntities(
                        rawArtists.replace(Regex("""^.*?[-—–]\s*"""), "").replace(Regex("""\?+"""), "").trim()
                    ).ifBlank { "Unknown Artist" }

                    val rawImage = obj["image"]?.jsonPrimitive?.contentOrNull ?: ""
                    val highRes = com.lofiq.core.common.ArtworkUtils.getHighResArtworkUrl(rawImage)
                    val cleanAlbum = cleanHtmlEntities((obj["album"]?.jsonPrimitive?.contentOrNull ?: "").replace(Regex("""\s*-\s*\?+.*"""), "").trim())
                    val cleanLang = cleanHtmlEntities(
                        obj["language"]?.jsonPrimitive?.contentOrNull
                            ?: moreInfo?.get("language")?.jsonPrimitive?.contentOrNull ?: ""
                    )

                    songs.add(
                        Song(
                            id = id,
                            title = cleanTitle,
                            artist = cleanArtist,
                            album = cleanAlbum,
                            durationSeconds = 0L,
                            artworkUrl = highRes.ifBlank { rawImage },
                            highResArtworkUrl = highRes.ifBlank { rawImage },
                            providerId = "jiosaavn",
                            quality = AudioQuality.HIGH,
                            language = cleanLang
                        )
                    )
                    suggestions.add(cleanTitle)
                }

                root["albums"]?.jsonObject?.get("data")?.jsonArray?.forEach { elem ->
                    val obj = elem as? JsonObject ?: return@forEach
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val rawTitle = obj["title"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val cleanTitle = cleanHtmlEntities(rawTitle)
                    if (cleanTitle.isBlank()) return@forEach
                    val moreInfo = obj["more_info"]?.jsonObject
                    val artistName = cleanHtmlEntities(
                        moreInfo?.get("music")?.jsonPrimitive?.contentOrNull
                            ?: obj["music"]?.jsonPrimitive?.contentOrNull
                            ?: obj["description"]?.jsonPrimitive?.contentOrNull
                            ?: ""
                    )
                    val rawImg = obj["image"]?.jsonPrimitive?.contentOrNull ?: ""
                    val highRes = com.lofiq.core.common.ArtworkUtils.getHighResArtworkUrl(rawImg)
                    val year = obj["year"]?.jsonPrimitive?.contentOrNull
                        ?: moreInfo?.get("year")?.jsonPrimitive?.contentOrNull ?: ""
                    albums.add(
                        Album(
                            id = "saavn_alb_$id",
                            title = cleanTitle,
                            artist = artistName.ifBlank { "Album" },
                            artworkUrl = highRes.ifBlank { rawImg },
                            year = year
                        )
                    )
                    suggestions.add(cleanTitle)
                }

                root["artists"]?.jsonObject?.get("data")?.jsonArray?.forEach { elem ->
                    val obj = elem as? JsonObject ?: return@forEach
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val rawName = obj["title"]?.jsonPrimitive?.contentOrNull
                        ?: obj["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val cleanName = ArtistIdentityNormalizer.canonicalDisplayName(cleanHtmlEntities(rawName))
                    if (cleanName.isBlank() || ArtistIdentityNormalizer.isGenericChannelOrNoise(cleanName)) return@forEach
                    val rawImg = obj["image"]?.jsonPrimitive?.contentOrNull ?: ""
                    val safeImg = if (rawImg.isNotBlank() &&
                        !rawImg.contains("default", ignoreCase = true) &&
                        !ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl(rawImg)
                    ) {
                        com.lofiq.core.common.ArtworkUtils.getHighResArtworkUrl(rawImg)
                    } else ""
                    artists.add(
                        Artist(
                            id = "saavn_art_$id",
                            name = cleanName,
                            imageUrl = safeImg,
                            description = cleanHtmlEntities(obj["description"]?.jsonPrimitive?.contentOrNull ?: "Artist")
                        )
                    )
                    suggestions.add(cleanName)
                }

                root["playlists"]?.jsonObject?.get("data")?.jsonArray?.forEach { elem ->
                    val obj = elem as? JsonObject ?: return@forEach
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val rawTitle = obj["title"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                    val cleanTitle = cleanHtmlEntities(rawTitle)
                    if (cleanTitle.isBlank()) return@forEach
                    val rawImg = obj["image"]?.jsonPrimitive?.contentOrNull ?: ""
                    val highRes = com.lofiq.core.common.ArtworkUtils.getHighResArtworkUrl(rawImg)
                    val desc = cleanHtmlEntities(obj["description"]?.jsonPrimitive?.contentOrNull ?: "JioSaavn Playlist")
                    playlists.add(
                        Playlist(
                            id = "saavn_pl_$id",
                            name = cleanTitle,
                            description = desc,
                            artworkUrl = highRes.ifBlank { rawImg }
                        )
                    )
                }

                JioSaavnStructuredSearch(
                    songs = songs.distinctBy { it.id },
                    albums = albums.distinctBy { it.id },
                    artists = artists.distinctBy { ArtistIdentityNormalizer.canonicalKey(it.name) },
                    playlists = playlists.distinctBy { it.id },
                    suggestions = suggestions.distinct().take(12)
                )
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.RESOLVER, "JioSaavn structured autocomplete failed: ${e.message}")
            JioSaavnStructuredSearch()
        }
    }

    suspend fun fetchAlbumTracks(rawAlbumId: String): Pair<Album?, List<Song>> = withContext(dispatchers.io) {
        val albumId = rawAlbumId.removePrefix("saavn_alb_").trim()
        if (albumId.isBlank()) return@withContext null to emptyList()
        val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("__call", "content.getAlbumDetails")
            ?.addQueryParameter("albumid", albumId)
            ?.addQueryParameter("_format", "json")
            ?.addQueryParameter("_marker", "0")
            ?.addQueryParameter("ctx", "android")
            ?.addQueryParameter("api_version", "4")
            ?.build() ?: return@withContext null to emptyList()

        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").get().build()
        try {
            okHttpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return@withContext null to emptyList()
                val body = response.body?.string() ?: return@withContext null to emptyList()
                val root = json.parseToJsonElement(body).jsonObject
                val title = cleanHtmlEntities(root["title"]?.jsonPrimitive?.contentOrNull ?: root["name"]?.jsonPrimitive?.contentOrNull ?: "")
                val rawImg = root["image"]?.jsonPrimitive?.contentOrNull ?: ""
                val highRes = com.lofiq.core.common.ArtworkUtils.getHighResArtworkUrl(rawImg)
                val listArr = root["list"]?.jsonArray ?: root["songs"]?.jsonArray ?: return@withContext null to emptyList()
                val songs = listArr.mapNotNull { (it as? JsonObject)?.let { obj -> parseSongObject(obj)?.toSong() } }
                val album = if (title.isNotBlank()) {
                    Album(
                        id = "saavn_alb_$albumId",
                        title = title,
                        artist = cleanHtmlEntities(root["primary_artists"]?.jsonPrimitive?.contentOrNull ?: songs.firstOrNull()?.artist ?: ""),
                        artworkUrl = highRes.ifBlank { rawImg },
                        year = root["year"]?.jsonPrimitive?.contentOrNull ?: "",
                        songCount = songs.size
                    )
                } else null
                album to songs
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null to emptyList()
        }
    }

    suspend fun fetchPlaylistTracks(rawPlaylistId: String): Pair<Playlist?, List<Song>> = withContext(dispatchers.io) {
        val playlistId = rawPlaylistId.removePrefix("saavn_pl_").trim()
        if (playlistId.isBlank()) return@withContext null to emptyList()
        val url = baseUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("__call", "playlist.getDetails")
            ?.addQueryParameter("listid", playlistId)
            ?.addQueryParameter("_format", "json")
            ?.addQueryParameter("_marker", "0")
            ?.addQueryParameter("ctx", "android")
            ?.addQueryParameter("api_version", "4")
            ?.build() ?: return@withContext null to emptyList()

        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").get().build()
        try {
            okHttpClient.newCall(request).awaitResponse().use { response ->
                if (!response.isSuccessful) return@withContext null to emptyList()
                val body = response.body?.string() ?: return@withContext null to emptyList()
                val root = json.parseToJsonElement(body).jsonObject
                val title = cleanHtmlEntities(root["title"]?.jsonPrimitive?.contentOrNull ?: root["listname"]?.jsonPrimitive?.contentOrNull ?: "")
                val rawImg = root["image"]?.jsonPrimitive?.contentOrNull ?: ""
                val highRes = com.lofiq.core.common.ArtworkUtils.getHighResArtworkUrl(rawImg)
                val listArr = root["list"]?.jsonArray ?: root["songs"]?.jsonArray ?: return@withContext null to emptyList()
                val songs = listArr.mapNotNull { (it as? JsonObject)?.let { obj -> parseSongObject(obj)?.toSong() } }
                val pl = if (title.isNotBlank()) {
                    Playlist(
                        id = "saavn_pl_$playlistId",
                        name = title,
                        description = cleanHtmlEntities(root["subtitle"]?.jsonPrimitive?.contentOrNull ?: ""),
                        artworkUrl = highRes.ifBlank { rawImg },
                        songCount = songs.size
                    )
                } else null
                pl to songs
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null to emptyList()
        }
    }

    private fun cleanHtmlEntities(text: String): String {
        return text
            .replace("&quot;", "\"")
            .replace("&amp;", "&")
            .replace("&#039;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .trim()
    }
}
