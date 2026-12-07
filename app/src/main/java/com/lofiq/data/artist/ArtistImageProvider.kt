package com.lofiq.data.artist

import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.database.dao.MetadataCacheDao
import com.lofiq.core.database.entities.CachedMetadataEntity
import com.lofiq.data.model.ArtistCardData
import com.lofiq.feature.home.discovery.ArtistIdentityNormalizer
import com.lofiq.feature.home.discovery.MusicLanguage
import com.lofiq.feature.home.discovery.OnboardingCatalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ResolvedArtistProfile(
    val canonicalKey: String,
    val canonicalId: String,
    val displayName: String,
    val portraitUrl: String,
    val source: String = "",
    val resolvedAtMs: Long = System.currentTimeMillis()
)

@Singleton
class ArtistImageProvider @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    private val dispatchers: DispatcherProvider,
    private val metadataCacheDao: MetadataCacheDao
) {
    private val runtimeCache = ConcurrentHashMap<String, ResolvedArtistProfile>()
    private val negativeCacheTimestamps = ConcurrentHashMap<String, Long>()
    private val inFlightLookups = ConcurrentHashMap<String, Deferred<ResolvedArtistProfile>>()
    private val lookupSemaphore = Semaphore(6)

    companion object {
        private const val PREFIX_ARTIST_CACHE = "artist_profile_v3_"
        private const val PREFIX_ARTIST_CATALOG_CACHE = "artist_catalog_v3_"
        private const val POSITIVE_TTL_MS = 14L * 24L * 60L * 60L * 1000L // 14 days
        private const val CATALOG_TTL_MS = 12L * 60L * 60L * 1000L       // 12 hours
        private const val NEGATIVE_TTL_MS = 3L * 60L * 1000L             // 3 minutes (short transient miss TTL)
        private const val MAX_RUNTIME_CACHE = 300

        /**
         * Strict portrait URL validation rejecting song/album artwork, Deezer empty-hash URLs
         * (`.../images/artist//500x500...`), and generic placeholder avatars.
         */
        fun isValidPortraitUrl(url: String?): Boolean {
            val candidate = url?.trim().orEmpty()
            if (candidate.isBlank()) return false
            if (!candidate.startsWith("http://", ignoreCase = true) &&
                !candidate.startsWith("https://", ignoreCase = true)
            ) return false
            val lower = candidate.lowercase()
            if (lower.contains("/images/artist//")) return false
            if (lower.contains("artist-default") ||
                lower.contains("default-artist") ||
                lower.contains("no_image") ||
                lower.contains("placeholder") ||
                lower.contains("/default.") ||
                lower.contains("_default")
            ) return false
            return !ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl(candidate)
        }
    }

    // Direct High-Resolution CDN Studio Portraits (500x500 verified artist portraits)
    private val curatedArtistPortraits = mapOf(
        "arijit singh" to "https://cdn-images.dzcdn.net/images/artist/ac5350cff290edd5b69fa584b8b1bd4f/500x500-000000-80-0-0.jpg",
        "anirudh ravichander" to "https://cdn-images.dzcdn.net/images/artist/9da0a547b39e99bc35c6a9724aef91bf/500x500-000000-80-0-0.jpg",
        "a r rahman" to "https://cdn-images.dzcdn.net/images/artist/bd34315ef977a62a9e28c1ab19bb8ac4/500x500-000000-80-0-0.jpg",
        "shreya ghoshal" to "https://cdn-images.dzcdn.net/images/artist/3bb832d37d10ff2affcfa9afdc7c68a0/500x500-000000-80-0-0.jpg",
        "sid sriram" to "https://cdn-images.dzcdn.net/images/artist/fbe3e1d17fc6958e047f011f74233f82/500x500-000000-80-0-0.jpg",
        "diljit dosanjh" to "https://cdn-images.dzcdn.net/images/artist/79b85e695e0ca6529e56bf3b628e92bd/500x500-000000-80-0-0.jpg",
        "pritam" to "https://cdn-images.dzcdn.net/images/artist/d4914ccd414067cd5e2c108867079a85/500x500-000000-80-0-0.jpg",
        "sushin shyam" to "https://cdn-images.dzcdn.net/images/artist/6ba914ca28d2c5cc21dc3effa07c690d/500x500-000000-80-0-0.jpg",
        "sonu nigam" to "https://cdn-images.dzcdn.net/images/artist/812220125c4f0db57050438b65afcf78/500x500-000000-80-0-0.jpg",
        "k s chithra" to "https://cdn-images.dzcdn.net/images/artist/8b1cb6dd371bf47574e8af73276bbced/500x500-000000-80-0-0.jpg",
        "k j yesudas" to "https://cdn-images.dzcdn.net/images/artist/b42a9228338e4e3792e51bcad5e14cb9/500x500-000000-80-0-0.jpg",
        "atif aslam" to "https://cdn-images.dzcdn.net/images/artist/0ea90444148fff9c11d77f06a344724e/500x500-000000-80-0-0.jpg",
        "yuvan shankar raja" to "https://cdn-images.dzcdn.net/images/artist/1dbf7d81a2e964d9c707e53478407974/500x500-000000-80-0-0.jpg",
        "taylor swift" to "https://cdn-images.dzcdn.net/images/artist/cc2495870fe1a792ad0cdb05501ad5ec/500x500-000000-80-0-0.jpg",
        "harris jayaraj" to "https://cdn-images.dzcdn.net/images/artist/b10caf45eae518a2b16997874ded7143/500x500-000000-80-0-0.jpg",
        "g v prakash kumar" to "https://cdn-images.dzcdn.net/images/artist/3c26ba207ebaeef950daa30f2e0f20e2/500x500-000000-80-0-0.jpg",
        "santhosh narayanan" to "https://cdn-images.dzcdn.net/images/artist/74004fed94dddf9ae2d7c83084eaf1ad/500x500-000000-80-0-0.jpg",
        "devi sri prasad" to "https://cdn-images.dzcdn.net/images/artist/abd95cd3882021d0f16006cc391f993c/500x500-000000-80-0-0.jpg",
        "armaan malik" to "https://cdn-images.dzcdn.net/images/artist/3aacd4e00a34aefb6041d30e0cc5bc5e/500x500-000000-80-0-0.jpg",
        "neha kakkar" to "https://cdn-images.dzcdn.net/images/artist/3a0f7ba65d6d8c1081b461ee49cb59e8/500x500-000000-80-0-0.jpg",
        "badshah" to "https://cdn-images.dzcdn.net/images/artist/5b90b89299a7d42f81d79afa263a85d2/500x500-000000-80-0-0.jpg",
        "sunidhi chauhan" to "https://cdn-images.dzcdn.net/images/artist/37dbd33ae8cf7075e247968acf4b48da/500x500-000000-80-0-0.jpg",
        "mohit chauhan" to "https://cdn-images.dzcdn.net/images/artist/f9533880207ac5714b65e760e5686af8/500x500-000000-80-0-0.jpg",
        "alka yagnik" to "https://cdn-images.dzcdn.net/images/artist/ebb52754c04679e33acf4d6056fa211a/500x500-000000-80-0-0.jpg",
        "kumar sanu" to "https://cdn-images.dzcdn.net/images/artist/7ad58f1c03087a082e22a718acc3f1fc/500x500-000000-80-0-0.jpg",
        "udit narayan" to "https://cdn-images.dzcdn.net/images/artist/287f18b3d4798dfff688a9246184b084/500x500-000000-80-0-0.jpg",
        "kk" to "https://cdn-images.dzcdn.net/images/artist/205e23b632a1877c197921edee92bb49/500x500-000000-80-0-0.jpg",
        "kishore kumar" to "https://cdn-images.dzcdn.net/images/artist/5972263348ad902e29a4749e748ff452/500x500-000000-80-0-0.jpg",
        "lata mangeshkar" to "https://cdn-images.dzcdn.net/images/artist/837d46f90f541736e07817f463317c80/500x500-000000-80-0-0.jpg",
        "mohammed rafi" to "https://cdn-images.dzcdn.net/images/artist/9e79b89a9b2073fae0cc2f6bce278abe/500x500-000000-80-0-0.jpg",
        "darshan raval" to "https://cdn-images.dzcdn.net/images/artist/9428424029a929927b7081b70d3a0fc6/500x500-000000-80-0-0.jpg",
        "jubin nautiyal" to "https://cdn-images.dzcdn.net/images/artist/9031b483049b5551abcb11529873b4f6/500x500-000000-80-0-0.jpg",
        "guru randhawa" to "https://cdn-images.dzcdn.net/images/artist/108309345087dbd61b29766185e93b72/500x500-000000-80-0-0.jpg",
        "honey singh" to "https://cdn-images.dzcdn.net/images/artist/7859b461c10352f02a11368905f0903f/500x500-000000-80-0-0.jpg",
        "karan aujla" to "https://cdn-images.dzcdn.net/images/artist/a91a1d5ea91e85e4f0966569b50e8d6a/500x500-000000-80-0-0.jpg",
        "ap dhillon" to "https://cdn-images.dzcdn.net/images/artist/52594ac9fa763dc163ed13d21cb130ec/500x500-000000-80-0-0.jpg",
        "shankar mahadevan" to "https://cdn-images.dzcdn.net/images/artist/aefd6e3d941a0a1fd8baea6cf4a03c6a/500x500-000000-80-0-0.jpg",
        "hariharan" to "https://cdn-images.dzcdn.net/images/artist/a649d4b377e1a336844cb3788ec4d5c9/500x500-000000-80-0-0.jpg",
        "jonita gandhi" to "https://cdn-images.dzcdn.net/images/artist/f756c825ab0eb367cd85f077c28d0719/500x500-000000-80-0-0.jpg",
        "the weeknd" to "https://cdn-images.dzcdn.net/images/artist/581693b4724a7fcfa754455101e13a44/500x500-000000-80-0-0.jpg",
        "ed sheeran" to "https://cdn-images.dzcdn.net/images/artist/d6bb84390641d8ae9118228d9544e53d/500x500-000000-80-0-0.jpg",
        "dua lipa" to "https://cdn-images.dzcdn.net/images/artist/877872aaf75694f11d53c318700ab2b5/500x500-000000-80-0-0.jpg",
        "billie eilish" to "https://cdn-images.dzcdn.net/images/artist/8eab1a9a644889aabaca1e193e05f984/500x500-000000-80-0-0.jpg",
        "drake" to "https://cdn-images.dzcdn.net/images/artist/70223888f501f4b843142e071abda364/500x500-000000-80-0-0.jpg",
        "justin bieber" to "https://cdn-images.dzcdn.net/images/artist/fe097f693cebf1f882e3da79e99e3bf9/500x500-000000-80-0-0.jpg",
        "post malone" to "https://cdn-images.dzcdn.net/images/artist/a5a8cca44e7eab2db7d44e039bed2574/500x500-000000-80-0-0.jpg",
        "bruno mars" to "https://cdn-images.dzcdn.net/images/artist/90f0b5b11df4f87ee878f38569b5995b/500x500-000000-80-0-0.jpg",
        "ariana grande" to "https://cdn-images.dzcdn.net/images/artist/721d8fab84b315502de422b8d0901509/500x500-000000-80-0-0.jpg",
        "coldplay" to "https://cdn-images.dzcdn.net/images/artist/3087954bca22f306324912e5ac8375c3/500x500-000000-80-0-0.jpg",
        "zayn" to "https://cdn-images.dzcdn.net/images/artist/1789e943d6bc7ee4a6efe32233d1a90b/500x500-000000-80-0-0.jpg"
    )

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    /**
     * Dynamically discovers a diverse, language-relevant roster of artists (playback singers,
     * rappers/hip-hop artists, composers, bands, producers, independent musicians) from live
     * InnerTube & JioSaavn catalogs with paginated queries and disk caching.
     */
    suspend fun discoverDynamicArtistsForLanguage(
        language: MusicLanguage,
        page: Int = 0,
        limit: Int = 18
    ): List<ArtistCardData> = withContext(dispatchers.io) {
        val safePage = page.coerceIn(0, 6)
        val cacheKey = "${PREFIX_ARTIST_CATALOG_CACHE}${language.name.lowercase()}_p$safePage"

        runCatching {
            val cached = metadataCacheDao.get(cacheKey)
            if (cached != null && cached.expiresAt > System.currentTimeMillis() && cached.jsonContent.isNotBlank()) {
                val decoded = json.decodeFromString<List<ArtistCardData>>(cached.jsonContent)
                if (decoded.isNotEmpty()) return@withContext decoded.take(limit)
            }
        }

        val pageQueries = when (safePage) {
            0 -> listOf(
                "${language.searchPrefix} popular singers composers artists",
                "${language.searchPrefix} rap hip hop artists"
            )
            1 -> listOf(
                "${language.searchPrefix} playback singers top artists",
                "${language.searchPrefix} indie bands independent music artists"
            )
            2 -> listOf(
                "${language.searchPrefix} music directors producers composers",
                "${language.searchPrefix} new rising artists 2026"
            )
            else -> listOf(
                "${language.searchPrefix} evergreen melody singers artists",
                "${language.searchPrefix} underground hip hop independent artists"
            )
        }

        val collected = LinkedHashMap<String, ArtistCardData>()
        val seenPortraitUrls = HashSet<String>()
        val noiseArtistPattern = Regex("""(?i)\b(best singer|reality show|cover song|karaoke|star singer|super singer|idea star|comedy|troll|vlog)\b""")
        fun addCandidate(name: String, portraitUrl: String = "", id: String? = null, subtitle: String = "${language.displayName} Artist") {
            val cleanName = ArtistIdentityNormalizer.canonicalDisplayName(name)
            val key = ArtistIdentityNormalizer.canonicalKey(cleanName)
            if (key.isBlank() || cleanName.length < 2 || ArtistIdentityNormalizer.isGenericChannelOrNoise(cleanName) || noiseArtistPattern.containsMatchIn(cleanName)) return
            val existing = collected[key]
            val candidateUrl = portraitUrl.takeIf { it.isNotBlank() && !ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl(it) }.orEmpty()
            val validPortrait = if (candidateUrl.isNotBlank() && (existing?.artworkUrl == candidateUrl || seenPortraitUrls.add(candidateUrl))) {
                candidateUrl
            } else {
                ""
            }
            if (existing == null) {
                collected[key] = ArtistCardData(
                    id = id?.ifBlank { null } ?: "artist_$key",
                    name = cleanName,
                    subtitle = subtitle,
                    artworkUrl = validPortrait
                )
            } else if (existing.artworkUrl.isBlank() && validPortrait.isNotBlank()) {
                collected[key] = existing.copy(artworkUrl = validPortrait, id = id?.ifBlank { null } ?: existing.id)
            }
        }

        // Seed flagship language artists first on Page 0 before live expansion so cover uploaders never displace core icons
        if (safePage == 0) {
            OnboardingCatalog.suggestedArtistsForLanguages(listOf(language), limit = (limit / 2).coerceAtLeast(6)).forEach { seededName ->
                val spaceKey = ArtistIdentityNormalizer.canonicalKey(seededName).replace("_", " ")
                val curatedUrl = curatedArtistPortraits[spaceKey].orEmpty()
                addCandidate(name = seededName, portraitUrl = curatedUrl, subtitle = "${language.displayName} Artist")
            }
        }

        for (query in pageQueries) {
            // Query structured catalog credits first, then official InnerTube artist topic profiles
            queryJioSaavnArtistsFromQuery(query, limit = 8).forEach { card ->
                addCandidate(
                    name = card.name,
                    portraitUrl = card.artworkUrl,
                    id = card.id,
                    subtitle = "${language.displayName} Artist"
                )
            }
            queryJioSaavnSongArtistsFromSearch(query, limit = 10).forEach { card ->
                addCandidate(
                    name = card.name,
                    portraitUrl = card.artworkUrl,
                    id = card.id,
                    subtitle = "${language.displayName} Artist"
                )
            }
            queryInnerTubeArtists(query, maxItems = 10).forEach { profile ->
                val isRap = query.contains("rap", ignoreCase = true)
                addCandidate(
                    name = profile.displayName,
                    portraitUrl = profile.portraitUrl,
                    id = profile.canonicalId,
                    subtitle = if (isRap) "${language.displayName} Rap & Hip-Hop" else "${language.displayName} Artist"
                )
            }
        }

        if (safePage == 0 && collected.size < limit) {
            OnboardingCatalog.suggestedArtistsForLanguages(listOf(language), limit = limit).forEach { seededName ->
                addCandidate(name = seededName, subtitle = "${language.displayName} Artist")
            }
        }

        val result = collected.values.take(limit).toList()
        if (result.isNotEmpty()) {
            runCatching {
                val now = System.currentTimeMillis()
                metadataCacheDao.put(
                    CachedMetadataEntity(
                        key = cacheKey,
                        jsonContent = json.encodeToString(result),
                        cachedAt = now,
                        expiresAt = now + CATALOG_TTL_MS
                    )
                )
            }
        }
        result
    }

    /**
     * Dynamically searches live artists matching [query], prioritizing selected [languages].
     */
    suspend fun searchArtistsDynamic(
        query: String,
        languages: List<MusicLanguage>,
        limit: Int = 18
    ): List<ArtistCardData> = withContext(dispatchers.io) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return@withContext emptyList()

        val collected = LinkedHashMap<String, ArtistCardData>()
        fun addEntry(name: String, portrait: String = "", id: String? = null) {
            val clean = ArtistIdentityNormalizer.canonicalDisplayName(name)
            val key = ArtistIdentityNormalizer.canonicalKey(clean)
            if (key.isBlank() || ArtistIdentityNormalizer.isGenericChannelOrNoise(clean)) return
            val safeUrl = portrait.takeIf { isValidPortraitUrl(it) }.orEmpty()
            val prev = collected[key]
            if (prev == null) {
                collected[key] = ArtistCardData(
                    id = id?.ifBlank { null } ?: "artist_$key",
                    name = clean,
                    subtitle = "Artist",
                    artworkUrl = safeUrl
                )
            } else if (prev.artworkUrl.isBlank() && safeUrl.isNotBlank()) {
                collected[key] = prev.copy(artworkUrl = safeUrl, id = id?.ifBlank { null } ?: prev.id)
            }
        }

        val queryLower = trimmed.lowercase()
        val languageSeedMatches = OnboardingCatalog.suggestedArtistsForLanguages(languages, limit = 40)
            .filter { it.lowercase().contains(queryLower) }
        languageSeedMatches.forEach { seeded ->
            val spaceKey = ArtistIdentityNormalizer.canonicalKey(seeded).replace("_", " ")
            addEntry(seeded, curatedArtistPortraits[spaceKey].orEmpty())
        }

        // Prioritize broad exact artist query first, then language-scoped queries
        val queries = buildList {
            add(trimmed)
            languages.firstOrNull()?.let { add("$trimmed ${it.searchPrefix}") }
        }.distinct()

        for (q in queries) {
            coroutineScope {
                val innerTubeDef = async { queryInnerTubeArtists(q, maxItems = 12) }
                val deezerDef = async { queryDeezerArtistCandidates(q, limit = 6) }
                val saavnAutoDef = async { queryJioSaavnArtistsFromQuery(q, limit = 10) }
                val saavnSongArtistsDef = async { queryJioSaavnSongArtistsFromSearch(q, limit = 12) }

                innerTubeDef.await().forEach { profile ->
                    addEntry(profile.displayName, profile.portraitUrl, profile.canonicalId)
                }
                deezerDef.await().forEach { card ->
                    addEntry(card.name, card.artworkUrl, card.id)
                }
                saavnAutoDef.await().forEach { card ->
                    addEntry(card.name, card.artworkUrl, card.id)
                }
                saavnSongArtistsDef.await().forEach { card ->
                    addEntry(card.name, card.artworkUrl, card.id)
                }
            }
            if (collected.size >= limit) break
        }

        val sorted = collected.values
            .sortedByDescending { card ->
                val lower = card.name.lowercase()
                val words = lower.split(Regex("""[\s._-]+""")).filter { it.isNotBlank() }
                var score = 0
                if (lower == queryLower) score += 100
                if (words.any { it == queryLower }) score += 50
                if (lower.startsWith(queryLower)) score += 30
                if (curatedArtistPortraits.containsKey(ArtistIdentityNormalizer.canonicalKey(card.name).replace("_", " "))) score += 25
                if (card.artworkUrl.isNotBlank()) score += 10
                score
            }
            .take(limit)
            .toList()

        // Concurrently fill portraits for any top candidates still lacking a verified image
        val missingNames = sorted.filter { !isValidPortraitUrl(it.artworkUrl) }.take(8).map { it.name }
        if (missingNames.isEmpty()) return@withContext sorted

        val enrichedMap = resolveArtistPortraitsBatch(missingNames, maxCount = 8)
        sorted.map { card ->
            if (isValidPortraitUrl(card.artworkUrl)) {
                card
            } else {
                val key = ArtistIdentityNormalizer.canonicalKey(card.name)
                val resolved = enrichedMap[key]
                if (resolved != null && isValidPortraitUrl(resolved.portraitUrl)) {
                    card.copy(
                        id = resolved.canonicalId.ifBlank { card.id },
                        artworkUrl = resolved.portraitUrl
                    )
                } else {
                    card
                }
            }
        }
    }

    private fun queryInnerTubeArtists(query: String, maxItems: Int = 12): List<ResolvedArtistProfile> {
        return try {
            val ytUrl = "https://music.youtube.com/youtubei/v1/search?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
            val escaped = query.replace("\\", "\\\\").replace("\"", "\\\"")
            val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20251013.03.00","hl":"en","gl":"IN"}},"query":"$escaped","params":"Eg-KAQwIABAAGAAgACgAMABqChAGGAMQCBAEEAU%3D"}"""
            val req = Request.Builder()
                .url(ytUrl)
                .post(payload.toRequestBody(jsonMediaType))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Referer", "https://music.youtube.com/")
                .header("Origin", "https://music.youtube.com")
                .build()

            okHttpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return emptyList()
                val root = json.parseToJsonElement(body)
                parseInnerTubeArtistRenderers(root, maxItems = maxItems)
            }
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "InnerTube dynamic artist catalog lookup failed for '$query': ${e.message}")
            emptyList()
        }
    }

    private fun queryJioSaavnArtistsFromQuery(query: String, limit: Int = 8): List<ArtistCardData> {
        return try {
            val saavnUrl = "https://www.jiosaavn.com/api.php".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("__call", "autocomplete.get")
                ?.addQueryParameter("query", query)
                ?.addQueryParameter("_format", "json")
                ?.addQueryParameter("_marker", "0")
                ?.addQueryParameter("ctx", "android")
                ?.build() ?: return emptyList()

            val req = Request.Builder()
                .url(saavnUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .get()
                .build()

            val out = mutableListOf<ArtistCardData>()
            okHttpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return emptyList()
                val root = json.parseToJsonElement(body).jsonObject

                val artistsData = root["artists"]?.jsonObject?.get("data")?.jsonArray
                if (artistsData != null) {
                    for (elem in artistsData.take(limit)) {
                        val obj = elem.jsonObject
                        val rawName = obj["title"]?.jsonPrimitive?.content ?: obj["name"]?.jsonPrimitive?.content.orEmpty()
                        val splitArtists = ArtistIdentityNormalizer.extractArtists(rawName)
                        val rawImg = obj["image"]?.jsonPrimitive?.content.orEmpty()
                        val safeImg = if (isValidPortraitUrl(rawImg)) {
                            rawImg.replace("150x150", "500x500").replace("50x50", "500x500")
                        } else ""
                        if (splitArtists.size > 1) {
                            // Never emit multi-artist combined credit strings as a single artist entity
                            for (single in splitArtists) {
                                val singleKey = ArtistIdentityNormalizer.canonicalKey(single)
                                if (singleKey.isNotBlank() &&
                                    !ArtistIdentityNormalizer.isGenericChannelOrNoise(single) &&
                                    out.none { it.id == "artist_$singleKey" }
                                ) {
                                    out += ArtistCardData(id = "artist_$singleKey", name = single, subtitle = "Artist", artworkUrl = "")
                                }
                            }
                        } else {
                            val cleanName = ArtistIdentityNormalizer.canonicalDisplayName(rawName)
                            val key = ArtistIdentityNormalizer.canonicalKey(cleanName)
                            if (key.isNotBlank() && !ArtistIdentityNormalizer.isGenericChannelOrNoise(cleanName)) {
                                out += ArtistCardData(id = "artist_$key", name = cleanName, subtitle = "Artist", artworkUrl = safeImg)
                            }
                        }
                    }
                }

                // Supplement with structured primary_artists credits from returned songs
                val songsData = root["songs"]?.jsonObject?.get("data")?.jsonArray
                if (songsData != null && out.size < limit) {
                    for (elem in songsData.take(6)) {
                        val obj = elem.jsonObject
                        val primaryArtists = obj["more_info"]?.jsonObject?.get("primary_artists")?.jsonPrimitive?.content.orEmpty()
                        for (artistName in ArtistIdentityNormalizer.extractArtists(primaryArtists)) {
                            val key = ArtistIdentityNormalizer.canonicalKey(artistName)
                            if (key.isNotBlank() && out.none { it.id == "artist_$key" }) {
                                out += ArtistCardData(id = "artist_$key", name = artistName, subtitle = "Artist", artworkUrl = "")
                            }
                        }
                    }
                }
            }
            out.distinctBy { ArtistIdentityNormalizer.canonicalKey(it.name) }.take(limit)
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "JioSaavn dynamic artist query failed for '$query': ${e.message}")
            emptyList()
        }
    }

    private fun queryJioSaavnSongArtistsFromSearch(query: String, limit: Int = 10): List<ArtistCardData> {
        return try {
            val saavnUrl = "https://www.jiosaavn.com/api.php".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("__call", "search.getResults")
                ?.addQueryParameter("q", query)
                ?.addQueryParameter("_format", "json")
                ?.addQueryParameter("_marker", "0")
                ?.addQueryParameter("api_version", "4")
                ?.addQueryParameter("ctx", "android")
                ?.addQueryParameter("n", "12")
                ?.build() ?: return emptyList()

            val req = Request.Builder()
                .url(saavnUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .get()
                .build()

            val out = mutableListOf<ArtistCardData>()
            val seenKeys = LinkedHashSet<String>()
            okHttpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return emptyList()
                val results = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return emptyList()

                for (elem in results) {
                    val obj = elem.jsonObject
                    val moreInfo = obj["more_info"]?.jsonObject
                    val artistMap = moreInfo?.get("artistMap")?.jsonObject
                    val structuredArtists = buildList {
                        artistMap?.get("primary_artists")?.jsonArray?.let { addAll(it) }
                        artistMap?.get("artists")?.jsonArray?.let { addAll(it) }
                    }

                    if (structuredArtists.isNotEmpty()) {
                        for (artistElem in structuredArtists) {
                            val aObj = artistElem.jsonObject
                            val cleanName = ArtistIdentityNormalizer.canonicalDisplayName(
                                aObj["name"]?.jsonPrimitive?.content.orEmpty()
                            )
                            val key = ArtistIdentityNormalizer.canonicalKey(cleanName)
                            if (key.isBlank() || ArtistIdentityNormalizer.isGenericChannelOrNoise(cleanName) || !seenKeys.add(key)) {
                                continue
                            }
                            val rawImg = aObj["image"]?.jsonPrimitive?.content.orEmpty()
                            val safeImg = if (isValidPortraitUrl(rawImg)) {
                                rawImg.replace("150x150", "500x500").replace("50x50", "500x500")
                            } else ""
                            out += ArtistCardData(id = "artist_$key", name = cleanName, subtitle = "Artist", artworkUrl = safeImg)
                        }
                    }

                    val primaryCredits = moreInfo?.get("music")?.jsonPrimitive?.content.orEmpty() + "," +
                        moreInfo?.get("singers")?.jsonPrimitive?.content.orEmpty()
                    for (artistName in ArtistIdentityNormalizer.extractArtists(primaryCredits)) {
                        val key = ArtistIdentityNormalizer.canonicalKey(artistName)
                        if (key.isNotBlank() && seenKeys.add(key)) {
                            out += ArtistCardData(id = "artist_$key", name = artistName, subtitle = "Artist", artworkUrl = "")
                        }
                    }
                    if (out.size >= limit) break
                }
            }
            out.take(limit)
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "JioSaavn song-artist search discovery failed for '$query': ${e.message}")
            emptyList()
        }
    }

    /**
     * Backward-compatible URL accessor returning ONLY verified artist portraits (never song thumbnails).
     */
    suspend fun getArtistPortraitUrl(artistName: String): String {
        return resolveArtistProfile(artistName).portraitUrl
    }

    /**
     * Concurrently resolves verified portraits for multiple artist names, deduplicating keys and
     * bounding concurrency cleanly.
     */
    suspend fun resolveArtistPortraitsBatch(
        names: List<String>,
        maxCount: Int = 16
    ): Map<String, ResolvedArtistProfile> = coroutineScope {
        val uniqueNames = names
            .flatMap { ArtistIdentityNormalizer.extractArtists(it) }
            .distinctBy { ArtistIdentityNormalizer.canonicalKey(it) }
            .filter { ArtistIdentityNormalizer.canonicalKey(it).isNotBlank() }
            .take(maxCount)
        if (uniqueNames.isEmpty()) return@coroutineScope emptyMap()
        uniqueNames.map { name ->
            async {
                resolveArtistProfile(name)
            }
        }.awaitAll().associateBy { it.canonicalKey }
    }

    /**
     * Resolves canonical artist identity (normalized key, canonical channel/artist ID if known,
     * display name, and verified artist portrait URL). Never substitutes a song or album thumbnail.
     */
    suspend fun resolveArtistProfile(artistName: String): ResolvedArtistProfile = withContext(dispatchers.io) {
        val primaryName = ArtistIdentityNormalizer.extractArtists(artistName).firstOrNull()
            ?: artistName.trim()
        val displayName = ArtistIdentityNormalizer.canonicalDisplayName(primaryName)
        val canonicalKey = ArtistIdentityNormalizer.canonicalKey(displayName)
        val fallbackId = "artist_$canonicalKey"

        if (canonicalKey.isBlank() || displayName.equals("unknown artist", ignoreCase = true)) {
            return@withContext ResolvedArtistProfile(
                canonicalKey = fallbackId,
                canonicalId = fallbackId,
                displayName = displayName.ifBlank { "Artist" },
                portraitUrl = ""
            )
        }

        // 1. In-memory positive cache (strictly validated)
        runtimeCache[canonicalKey]?.let { cached ->
            if (isValidPortraitUrl(cached.portraitUrl)) {
                return@withContext cached
            } else {
                runtimeCache.remove(canonicalKey)
            }
        }

        // 2. Curated CDN artist portraits (normalized lookup key matches aliases too)
        val normalizedSpaceKey = canonicalKey.replace("_", " ")
        curatedArtistPortraits[normalizedSpaceKey]?.let { curatedUrl ->
            if (isValidPortraitUrl(curatedUrl)) {
                val profile = ResolvedArtistProfile(
                    canonicalKey = canonicalKey,
                    canonicalId = fallbackId,
                    displayName = displayName,
                    portraitUrl = curatedUrl,
                    source = "curated_cdn"
                )
                cachePositiveProfile(profile)
                return@withContext profile
            }
        }

        // 3. Persistent Room cache
        runCatching {
            val entity = metadataCacheDao.get(PREFIX_ARTIST_CACHE + canonicalKey)
            if (entity != null && entity.expiresAt > System.currentTimeMillis() && entity.jsonContent.isNotBlank()) {
                val diskProfile = json.decodeFromString<ResolvedArtistProfile>(entity.jsonContent)
                if (isValidPortraitUrl(diskProfile.portraitUrl)) {
                    runtimeCache[canonicalKey] = diskProfile
                    return@withContext diskProfile
                }
            }
        }

        // 4. Short-lived negative cache check so legitimate misses avoid hammering endpoints
        val lastFail = negativeCacheTimestamps[canonicalKey]
        if (lastFail != null && (System.currentTimeMillis() - lastFail) < NEGATIVE_TTL_MS) {
            return@withContext ResolvedArtistProfile(canonicalKey, fallbackId, displayName, "")
        }

        // 5. Deduplicate concurrent in-flight network lookups for the same canonical artist key
        val existingDeferred = inFlightLookups[canonicalKey]
        if (existingDeferred != null && existingDeferred.isActive) {
            return@withContext existingDeferred.await()
        }

        val deferred = CompletableDeferred<ResolvedArtistProfile>()
        val raced = inFlightLookups.putIfAbsent(canonicalKey, deferred)
        if (raced != null && raced.isActive) {
            return@withContext raced.await()
        } else if (raced != null) {
            inFlightLookups[canonicalKey] = deferred
        }

        try {
            val resolved = lookupSemaphore.withPermit {
                resolveArtistProfileFromNetwork(displayName, canonicalKey, fallbackId)
            }
            deferred.complete(resolved)
            resolved
        } catch (t: Throwable) {
            deferred.complete(ResolvedArtistProfile(canonicalKey, fallbackId, displayName, ""))
            ResolvedArtistProfile(canonicalKey, fallbackId, displayName, "")
        } finally {
            inFlightLookups.remove(canonicalKey, deferred)
        }
    }

    private suspend fun resolveArtistProfileFromNetwork(
        displayName: String,
        canonicalKey: String,
        fallbackId: String
    ): ResolvedArtistProfile {
        var sawTransportError = false

        // 1. YouTube Music InnerTube structured Artist entity lookup
        val ytResult = runCatching { queryInnerTubeArtist(displayName, canonicalKey, fallbackId) }
        if (ytResult.isFailure) sawTransportError = true
        ytResult.getOrNull()?.takeIf { isValidPortraitUrl(it.portraitUrl) }?.let { ytProfile ->
            cachePositiveProfile(ytProfile)
            return ytProfile
        }

        // 2. Deezer Artist Search API (filtering out Deezer's empty-hash `/images/artist//` URLs)
        val dzResult = runCatching { queryDeezerArtist(displayName, canonicalKey, fallbackId) }
        if (dzResult.isFailure) sawTransportError = true
        dzResult.getOrNull()?.takeIf { isValidPortraitUrl(it.portraitUrl) }?.let { dzProfile ->
            cachePositiveProfile(dzProfile)
            return dzProfile
        }

        // 3. JioSaavn Autocomplete strict artists.data section
        val jsAutoResult = runCatching { queryJioSaavnArtist(displayName, canonicalKey, fallbackId) }
        if (jsAutoResult.isFailure) sawTransportError = true
        jsAutoResult.getOrNull()?.takeIf { isValidPortraitUrl(it.portraitUrl) }?.let { jsProfile ->
            cachePositiveProfile(jsProfile)
            return jsProfile
        }

        // 4. JioSaavn search.getResults structured artistMap portraits (crucial for Indian playback singers/rappers/composers)
        val jsMapResult = runCatching { queryJioSaavnArtistFromSongSearch(displayName, canonicalKey, fallbackId) }
        if (jsMapResult.isFailure) sawTransportError = true
        jsMapResult.getOrNull()?.takeIf { isValidPortraitUrl(it.portraitUrl) }?.let { mapProfile ->
            cachePositiveProfile(mapProfile)
            return mapProfile
        }

        // Record short negative cache ONLY if endpoints responded without transport errors
        if (!sawTransportError) {
            negativeCacheTimestamps[canonicalKey] = System.currentTimeMillis()
        }
        return ResolvedArtistProfile(canonicalKey, fallbackId, displayName, "")
    }

    private suspend fun cachePositiveProfile(profile: ResolvedArtistProfile) {
        if (!isValidPortraitUrl(profile.portraitUrl)) return
        if (runtimeCache.size >= MAX_RUNTIME_CACHE) {
            runtimeCache.keys.firstOrNull()?.let { runtimeCache.remove(it) }
        }
        runtimeCache[profile.canonicalKey] = profile
        negativeCacheTimestamps.remove(profile.canonicalKey)
        runCatching {
            val now = System.currentTimeMillis()
            metadataCacheDao.put(
                CachedMetadataEntity(
                    key = PREFIX_ARTIST_CACHE + profile.canonicalKey,
                    jsonContent = json.encodeToString(profile),
                    cachedAt = now,
                    expiresAt = now + POSITIVE_TTL_MS
                )
            )
        }
    }

    private fun queryDeezerArtistCandidates(query: String, limit: Int = 6): List<ArtistCardData> {
        return try {
            val deezerUrl = "https://api.deezer.com/search/artist".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("q", query)
                ?.addQueryParameter("limit", limit.toString())
                ?.build() ?: return emptyList()

            val request = Request.Builder()
                .url(deezerUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .get()
                .build()

            val out = mutableListOf<ArtistCardData>()
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return emptyList()
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return emptyList()
                val dataArray = json.parseToJsonElement(body).jsonObject["data"]?.jsonArray ?: return emptyList()
                for (elem in dataArray) {
                    val obj = elem.jsonObject
                    val rawName = obj["name"]?.jsonPrimitive?.content.orEmpty()
                    val cleanName = ArtistIdentityNormalizer.canonicalDisplayName(rawName)
                    val key = ArtistIdentityNormalizer.canonicalKey(cleanName)
                    if (key.isBlank() || ArtistIdentityNormalizer.isGenericChannelOrNoise(cleanName)) continue
                    val picBig = obj["picture_big"]?.jsonPrimitive?.content
                        ?: obj["picture_medium"]?.jsonPrimitive?.content
                        ?: obj["picture"]?.jsonPrimitive?.content
                    val safeImg = picBig?.takeIf { isValidPortraitUrl(it) }.orEmpty()
                    if (safeImg.isNotBlank()) {
                        out += ArtistCardData(id = "artist_$key", name = cleanName, subtitle = "Artist", artworkUrl = safeImg)
                    }
                }
            }
            out
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "Deezer artist catalog search failed for '$query': ${e.message}")
            emptyList()
        }
    }

    private fun queryJioSaavnArtistFromSongSearch(
        displayName: String,
        canonicalKey: String,
        fallbackId: String
    ): ResolvedArtistProfile? {
        return try {
            val saavnUrl = "https://www.jiosaavn.com/api.php".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("__call", "search.getResults")
                ?.addQueryParameter("q", displayName)
                ?.addQueryParameter("_format", "json")
                ?.addQueryParameter("_marker", "0")
                ?.addQueryParameter("api_version", "4")
                ?.addQueryParameter("ctx", "android")
                ?.addQueryParameter("n", "12")
                ?.build() ?: return null

            val req = Request.Builder()
                .url(saavnUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .get()
                .build()

            okHttpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return null
                val results = json.parseToJsonElement(body).jsonObject["results"]?.jsonArray ?: return null

                for (elem in results) {
                    val artistMap = elem.jsonObject["more_info"]?.jsonObject?.get("artistMap")?.jsonObject ?: continue
                    val structured = buildList {
                        artistMap["primary_artists"]?.jsonArray?.let { addAll(it) }
                        artistMap["artists"]?.jsonArray?.let { addAll(it) }
                        artistMap["featured_artists"]?.jsonArray?.let { addAll(it) }
                    }
                    for (artistElem in structured) {
                        val aObj = artistElem.jsonObject
                        val candName = ArtistIdentityNormalizer.canonicalDisplayName(
                            aObj["name"]?.jsonPrimitive?.content.orEmpty()
                        )
                        if (!namesMatchReasonably(displayName, candName)) continue
                        val rawImg = aObj["image"]?.jsonPrimitive?.content.orEmpty()
                        if (isValidPortraitUrl(rawImg)) {
                            val highRes = rawImg.replace("150x150", "500x500").replace("50x50", "500x500")
                            return ResolvedArtistProfile(
                                canonicalKey = canonicalKey,
                                canonicalId = fallbackId,
                                displayName = displayName,
                                portraitUrl = highRes,
                                source = "jiosaavn_artist_map"
                            )
                        }
                    }
                }
            }
            null
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "JioSaavn artistMap lookup failed for $displayName: ${e.message}")
            null
        }
    }

    private fun queryDeezerArtist(
        displayName: String,
        canonicalKey: String,
        fallbackId: String
    ): ResolvedArtistProfile? {
        return try {
            val deezerUrl = "https://api.deezer.com/search/artist".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("q", displayName)
                ?.addQueryParameter("limit", "3")
                ?.build() ?: return null

            val request = Request.Builder()
                .url(deezerUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .get()
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return null
                val root = json.parseToJsonElement(body).jsonObject
                val dataArray = root["data"]?.jsonArray ?: return null

                for (elem in dataArray) {
                    val obj = elem.jsonObject
                    val foundName = obj["name"]?.jsonPrimitive?.content.orEmpty()
                    if (!namesMatchReasonably(displayName, foundName)) continue
                    val picBig = obj["picture_big"]?.jsonPrimitive?.content
                        ?: obj["picture_medium"]?.jsonPrimitive?.content
                        ?: obj["picture"]?.jsonPrimitive?.content
                    if (isValidPortraitUrl(picBig)) {
                        return ResolvedArtistProfile(
                            canonicalKey = canonicalKey,
                            canonicalId = fallbackId,
                            displayName = displayName,
                            portraitUrl = picBig!!,
                            source = "deezer"
                        )
                    }
                }
            }
            null
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "Deezer artist portrait lookup failed for $displayName: ${e.message}")
            null
        }
    }

    private fun queryInnerTubeArtist(
        displayName: String,
        canonicalKey: String,
        fallbackId: String
    ): ResolvedArtistProfile? {
        return try {
            val ytUrl = "https://music.youtube.com/youtubei/v1/search?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
            val escaped = displayName.replace("\\", "\\\\").replace("\"", "\\\"")
            val payload = """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20251013.03.00","hl":"en","gl":"IN"}},"query":"$escaped","params":"Eg-KAQwIABAAGAAgACgAMABqChAGGAMQCBAEEAU%3D"}"""
            val req = Request.Builder()
                .url(ytUrl)
                .post(payload.toRequestBody(jsonMediaType))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .header("Referer", "https://music.youtube.com/")
                .header("Origin", "https://music.youtube.com")
                .build()

            okHttpClient.newCall(req).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return null
                val root = json.parseToJsonElement(body)
                parseInnerTubeArtistProfile(root, displayName, canonicalKey, fallbackId)
            }
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "YouTube Music artist avatar lookup failed for $displayName: ${e.message}")
            null
        }
    }

    /**
     * Parses structured InnerTube `musicResponsiveListItemRenderer` nodes strictly requiring
     * an artist `browseEndpoint` (`UC...` / `MPLA...`) and verified channel avatar URL.
     */
    internal fun parseInnerTubeArtistRenderers(
        root: JsonElement,
        maxItems: Int = 16
    ): List<ResolvedArtistProfile> {
        val renderers = mutableListOf<JsonObject>()
        collectArtistRenderers(root, renderers, maxItems = maxItems.coerceAtLeast(8))

        val results = mutableListOf<ResolvedArtistProfile>()
        for (renderer in renderers) {
            val browseId = renderer["navigationEndpoint"]?.jsonObject
                ?.get("browseEndpoint")?.jsonObject
                ?.get("browseId")?.jsonPrimitive?.content.orEmpty()
            if (!browseId.startsWith("UC") && !browseId.startsWith("MPLA")) continue

            val titleText = renderer["flexColumns"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("musicResponsiveListItemFlexColumnRenderer")?.jsonObject
                ?.get("text")?.jsonObject
                ?.get("runs")?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("text")?.jsonPrimitive?.content.orEmpty()

            val displayName = ArtistIdentityNormalizer.canonicalDisplayName(titleText)
            val canonicalKey = ArtistIdentityNormalizer.canonicalKey(displayName)
            if (canonicalKey.isBlank() || ArtistIdentityNormalizer.isGenericChannelOrNoise(displayName)) continue

            val thumbnails = renderer["thumbnail"]?.jsonObject
                ?.get("musicThumbnailRenderer")?.jsonObject
                ?.get("thumbnail")?.jsonObject
                ?.get("thumbnails")?.jsonArray

            val rawThumbUrl = thumbnails?.lastOrNull()?.jsonObject?.get("url")?.jsonPrimitive?.content.orEmpty()
            if (rawThumbUrl.isBlank() || ArtistIdentityNormalizer.isLikelyTrackThumbnailUrl(rawThumbUrl)) continue

            val highResAvatar = if (rawThumbUrl.contains("googleusercontent.com") || rawThumbUrl.contains("ggpht.com")) {
                rawThumbUrl.substringBefore("=") + "=s500-c-k-c0x00ffffff-no-rj"
            } else {
                rawThumbUrl
            }

            results += ResolvedArtistProfile(
                canonicalKey = canonicalKey,
                canonicalId = browseId.ifBlank { "artist_$canonicalKey" },
                displayName = displayName,
                portraitUrl = highResAvatar,
                source = "ytmusic"
            )
            if (results.size >= maxItems) break
        }
        return results
    }

    /**
     * Walks structured InnerTube `musicResponsiveListItemRenderer` nodes strictly requiring
     * an artist `browseEndpoint` (`UC...` / `MPLA...`) and verified channel avatar URL.
     */
    internal fun parseInnerTubeArtistProfile(
        root: JsonElement,
        expectedArtistName: String,
        canonicalKey: String,
        fallbackId: String
    ): ResolvedArtistProfile? {
        val parsed = parseInnerTubeArtistRenderers(root, maxItems = 12)
        val match = parsed.firstOrNull { namesMatchReasonably(expectedArtistName, it.displayName) } ?: return null
        return match.copy(
            canonicalKey = canonicalKey,
            canonicalId = match.canonicalId.ifBlank { fallbackId },
            displayName = expectedArtistName
        )
    }

    private fun collectArtistRenderers(element: JsonElement, out: MutableList<JsonObject>, maxItems: Int = 16) {
        if (out.size >= maxItems) return
        when (element) {
            is JsonObject -> {
                element["musicResponsiveListItemRenderer"]?.let { r ->
                    if (r is JsonObject) out.add(r)
                }
                for (value in element.values) {
                    collectArtistRenderers(value, out, maxItems)
                }
            }
            is JsonArray -> {
                for (item in element) {
                    collectArtistRenderers(item, out, maxItems)
                }
            }
            else -> Unit
        }
    }

    private fun queryJioSaavnArtist(
        displayName: String,
        canonicalKey: String,
        fallbackId: String
    ): ResolvedArtistProfile? {
        return try {
            val saavnUrl = "https://www.jiosaavn.com/api.php".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("__call", "autocomplete.get")
                ?.addQueryParameter("query", displayName)
                ?.addQueryParameter("_format", "json")
                ?.addQueryParameter("_marker", "0")
                ?.addQueryParameter("ctx", "android")
                ?.build() ?: return null

            val request = Request.Builder()
                .url(saavnUrl)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .get()
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return null

                val root = json.parseToJsonElement(body).jsonObject
                val data = root["artists"]?.jsonObject?.get("data")?.jsonArray ?: return null
                for (elem in data) {
                    val obj = elem.jsonObject
                    val foundTitle = obj["title"]?.jsonPrimitive?.content
                        ?: obj["name"]?.jsonPrimitive?.content.orEmpty()
                    if (!namesMatchReasonably(displayName, foundTitle)) continue
                    val rawImage = obj["image"]?.jsonPrimitive?.content
                    if (isValidPortraitUrl(rawImage)) {
                        val highRes = rawImage!!.replace("150x150", "500x500").replace("50x50", "500x500")
                        return ResolvedArtistProfile(
                            canonicalKey = canonicalKey,
                            canonicalId = fallbackId,
                            displayName = displayName,
                            portraitUrl = highRes,
                            source = "jiosaavn"
                        )
                    }
                }
            }
            null
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.SEARCH, "JioSaavn artist image lookup failed for $displayName: ${e.message}")
            null
        }
    }

    internal fun namesMatchReasonably(expected: String, candidate: String): Boolean {
        if (candidate.isBlank()) return false
        val normExpected = ArtistIdentityNormalizer.canonicalKey(expected)
        val normCandidate = ArtistIdentityNormalizer.canonicalKey(candidate)
        if (normExpected.isBlank() || normCandidate.isBlank()) return false
        return normExpected == normCandidate ||
            normCandidate.startsWith(normExpected) ||
            normExpected.startsWith(normCandidate)
    }
}
