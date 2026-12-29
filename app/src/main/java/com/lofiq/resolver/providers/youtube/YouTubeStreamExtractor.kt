package com.lofiq.resolver.providers.youtube

import com.lofiq.auth.AuthRepository
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.common.awaitResponse
import com.lofiq.core.model.AudioQuality
import com.lofiq.resolver.core.ResolveRequest
import com.lofiq.resolver.core.ResolutionResult
import com.lofiq.resolver.core.ResolverException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class YouTubeStreamExtractor @Inject constructor(
    private val httpClient: OkHttpClient,
    private val json: Json,
    private val dispatchers: DispatcherProvider,
    private val authRepository: AuthRepository? = null,
    private val cipherDecipherer: YouTubeCipherDecipherer? = null,
    private val webViewStreamResolver: YouTubeWebViewStreamResolver? = null
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun extractAudioStream(request: ResolveRequest): ResolutionResult = withContext(dispatchers.io) {
        val videoId = com.lofiq.resolver.core.TrackIdentityMatcher.extractYouTubeVideoId(request.songId) ?: request.songId
        var lastStatusReason: String? = null

        if (request.forceYouTubePoToken && webViewStreamResolver != null) {
            val sessionPo = webViewStreamResolver.getFreshSessionPoToken()
            if (sessionPo != null) {
                val quickPoResult = extractViaInnerTubeWithSessionPoToken(videoId, request.preferredQuality, sessionPo)
                if (quickPoResult != null && isValidResolutionResult(quickPoResult)) {
                    return@withContext quickPoResult
                }
            }
            val poResult = webViewStreamResolver.extractPotVerifiedStream(videoId, request.preferredQuality)
            if (poResult != null && isValidResolutionResult(poResult)) {
                return@withContext poResult
            }
            val freshSessionPo = webViewStreamResolver.getFreshSessionPoToken()
            if (freshSessionPo != null) {
                val postPoResult = extractViaInnerTubeWithSessionPoToken(videoId, request.preferredQuality, freshSessionPo)
                if (postPoResult != null && isValidResolutionResult(postPoResult)) {
                    return@withContext postPoResult
                }
            }
        }

        // Tier 1: Race primary InnerTube clients including TV_EMBED & ANDROID in 1 RTT
        val tier1 = raceExtractors(
            videoId = videoId,
            extractors = listOf(
                "ANDROID_VR" to { extractViaInnerTubeAndroidVr(videoId, request.preferredQuality) },
                "IOS" to { extractViaInnerTubeIos(videoId, request.preferredQuality) },
                "ANDROID_MUSIC" to { extractViaInnerTubeAndroidMusic(videoId, request.preferredQuality) },
                "TV_EMBED" to { extractViaInnerTubeTvSimplyEmbedded(videoId, request.preferredQuality) },
                "ANDROID" to { extractViaInnerTubeAndroid(videoId, request.preferredQuality) }
            )
        )
        if (tier1.first != null && isValidResolutionResult(tier1.first!!)) {
            return@withContext tier1.first!!
        }
        if (tier1.second != null) lastStatusReason = tier1.second

        // Tier 2: Race secondary clients only when primary Tier 1 clients fail
        val tier2 = raceExtractors(
            videoId = videoId,
            extractors = listOf(
                "ANDROID_TESTSUITE" to { extractViaInnerTubeAndroidTestSuite(videoId, request.preferredQuality) },
                "TVHTML5" to { extractViaInnerTubeTvHtml5(videoId, request.preferredQuality) }
            )
        )
        if (tier2.first != null && isValidResolutionResult(tier2.first!!)) {
            return@withContext tier2.first!!
        }
        if (tier2.second != null) lastStatusReason = tier2.second

        // Tier 3: Authenticated Web clients + Piped/Invidious mirrors under a strict bounded budget
        val tier3BudgetMs = if (request.allowFallback) 1_100L else 1_800L
        val tier3 = withTimeoutOrNull(tier3BudgetMs) {
            val authHeaders = runCatching { authRepository?.getAuthHeaders() ?: emptyMap() }.getOrDefault(emptyMap())
            raceExtractors(
                videoId = videoId,
                extractors = listOf(
                    "WEB_REMIX" to { extractViaInnerTubeWebRemix(videoId, request.preferredQuality, authHeaders) },
                    "WEB" to { extractViaInnerTubeWeb(videoId, request.preferredQuality, authHeaders) },
                    "MIRRORS" to { extractViaPipedFallback(videoId, request.preferredQuality) }
                )
            )
        }
        if (tier3?.first != null && isValidResolutionResult(tier3.first!!)) {
            return@withContext tier3.first!!
        }
        if (tier3?.second != null) lastStatusReason = tier3.second

        if (!request.forceYouTubePoToken && webViewStreamResolver != null) {
            val poFallback = webViewStreamResolver.extractPotVerifiedStream(videoId, request.preferredQuality)
            if (poFallback != null && isValidResolutionResult(poFallback)) {
                return@withContext poFallback
            }
        }

        val structuredReason = when {
            lastStatusReason != null -> "YouTube playback restricted for videoId: $videoId ($lastStatusReason)"
            else -> "No direct unthrottled audio stream found on YouTube for videoId: $videoId"
        }

        LofiQLogger.w(
            LofiQLogger.Category.RESOLVER,
            "[RESOLVER] videoId=$videoId audioFormats=0 validSources=0 reason=$structuredReason"
        )

        throw ResolverException.SourceUnavailable(
            songId = videoId,
            reason = structuredReason
        )
    }

    private suspend fun raceExtractors(
        videoId: String,
        extractors: List<Pair<String, suspend () -> Pair<ResolutionResult?, String?>>>
    ): Pair<ResolutionResult?, String?> = supervisorScope {
        val results = Channel<Pair<ResolutionResult?, String?>>(extractors.size)
        val jobs = extractors.map { (name, block) ->
            launch {
                val res = try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LofiQLogger.w(LofiQLogger.Category.RESOLVER, "InnerTube $name extraction failed for $videoId: ${e.message}")
                    null to e.message
                }
                results.trySend(res)
            }
        }

        var lastError: String? = null
        try {
            repeat(extractors.size) {
                val pair = results.receive()
                val candidate = pair.first
                if (candidate != null && isValidResolutionResult(candidate)) {
                    jobs.forEach { it.cancel() }
                    return@supervisorScope pair
                }
                if (!pair.second.isNullOrBlank()) {
                    lastError = pair.second
                }
            }
        } finally {
            jobs.forEach { it.cancel() }
            results.close()
        }
        null to lastError
    }

    private suspend fun extractViaInnerTubeWithSessionPoToken(
        videoId: String,
        preferredQuality: AudioQuality,
        sessionPo: SessionPoToken
    ): ResolutionResult? {
        return try {
            val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
            val payload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", "IOS")
                        put("clientVersion", "20.10.4")
                        put("deviceMake", "Apple")
                        put("platform", "MOBILE")
                        put("deviceModel", "iPhone16,2")
                        put("osName", "iPhone")
                        put("osVersion", "18.3.2.22D82")
                        put("hl", getClientLanguage())
                        put("gl", getClientCountry())
                        if (sessionPo.visitorData.isNotBlank()) {
                            put("visitorData", sessionPo.visitorData)
                        }
                    }
                }
                put("videoId", videoId)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                putJsonObject("serviceIntegrityDimensions") {
                    put("poToken", sessionPo.poToken)
                }
                putJsonObject("playbackContext") {
                    putJsonObject("contentPlaybackContext") {
                        put("html5Preference", "HTML5_PREF_WANTS")
                    }
                }
            }
            val reqBuilder = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("User-Agent", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
                .header("X-YouTube-Client-Name", "5")
                .header("X-YouTube-Client-Version", "20.10.4")
            if (sessionPo.visitorData.isNotBlank()) {
                reqBuilder.header("X-Goog-Visitor-Id", sessionPo.visitorData)
            }
            httpClient.newCall(reqBuilder.build()).awaitResponse().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val (parsed, _) = parseInnerTubePlayerResponse(videoId, body, preferredQuality, sourceClientTag = "IOS")
                if (parsed == null) return null
                val finalUrl = if (!parsed.streamUrl.contains("pot=", ignoreCase = true)) {
                    val sep = if (parsed.streamUrl.contains("?")) "&" else "?"
                    "${parsed.streamUrl}${sep}pot=${android.net.Uri.encode(sessionPo.poToken)}"
                } else {
                    parsed.streamUrl
                }
                parsed.copy(streamUrl = finalUrl)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LofiQLogger.w(LofiQLogger.Category.RESOLVER, "[WEBVIEW_POT] InnerTube poToken call failed: ${e.message}")
            null
        }
    }

    private fun getClientCountry(): String = java.util.Locale.getDefault().country.takeIf { it.isNotBlank() } ?: "IN"
    private fun getClientLanguage(): String = java.util.Locale.getDefault().language.takeIf { it.isNotBlank() } ?: "en"

    private suspend fun extractViaInnerTubeAndroidTestSuite(
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "ANDROID_TESTSUITE")
                    put("clientVersion", "1.9")
                    put("androidSdkVersion", 30)
                    put("osName", "Android")
                    put("osVersion", "11")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "Google-YouTube-Internal-Testing-Suite")
            .header("X-YouTube-Client-Name", "3")
            .header("X-YouTube-Client-Version", "1.9")

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality)
        }
    }

    private suspend fun extractViaInnerTubeTvSimplyEmbedded(
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "TVHTML5_SIMPLY_EMBEDDED_PLAYER")
                    put("clientVersion", "2.0")
                    put("platform", "TV")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
                putJsonObject("thirdParty") {
                    put("embedUrl", "https://www.youtube.com/embed/$videoId")
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "Mozilla/5.0 (SMART-TV; Linux; Tizen 5.0) AppleWebKit/538.1 (KHTML, like Gecko) Version/5.0 TV Safari/538.1")
            .header("X-YouTube-Client-Name", "85")
            .header("X-YouTube-Client-Version", "2.0")

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality)
        }
    }

    private val mirrorManager: PipedMirrorManager by lazy {
        PipedMirrorManager(httpClient, json, dispatchers)
    }

    private suspend fun extractViaPipedFallback(
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val healthyMirrors = mirrorManager.getHealthyStreamMirrors().take(2)
        val pipedResult = withTimeoutOrNull(900L) {
            raceExtractors(
                videoId = videoId,
                extractors = healthyMirrors.map { mirror ->
                    mirror to suspend { fetchFromPipedMirror(mirror, videoId, preferredQuality) }
                }
            )
        }
        if (pipedResult?.first != null && isValidResolutionResult(pipedResult.first!!)) {
            return pipedResult
        }

        // Invidious Fallback Mirrors: race top 2 fast hosts in parallel under strict timeout
        val invidiousMirrors = listOf(
            "https://invidious.nerdvpn.de",
            "https://invidious.drgns.space"
        )
        val invidiousResult = withTimeoutOrNull(900L) {
            raceExtractors(
                videoId = videoId,
                extractors = invidiousMirrors.map { mirror ->
                    mirror to suspend { fetchFromInvidiousMirror(mirror, videoId, preferredQuality) }
                }
            )
        }
        if (invidiousResult?.first != null && isValidResolutionResult(invidiousResult.first!!)) {
            return invidiousResult
        }

        return Pair(null, "All stream mirrors failed or returned no audio streams")
    }

    private suspend fun fetchFromPipedMirror(
        mirror: String,
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val start = System.currentTimeMillis()
        try {
            val url = "$mirror/streams/$videoId"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .build()
            val response = mirrorManager.fastMirrorClient.newCall(request).awaitResponse()
            val latency = System.currentTimeMillis() - start
            response.use { resp ->
                if (!resp.isSuccessful) {
                    mirrorManager.recordFailure(mirror, "HTTP ${resp.code}", MirrorCapability.STREAM)
                    return Pair(null, "HTTP ${resp.code}")
                }
                val body = resp.body?.string() ?: return Pair(null, "Empty Piped body")
                val root = json.parseToJsonElement(body).jsonObject
                val audioStreams = root["audioStreams"]?.jsonArray ?: return Pair(null, "No audioStreams")
                val extracted = mutableListOf<ExtractedAudioFormat>()
                for (stream in audioStreams) {
                    val obj = stream.jsonObject
                    val streamUrl = obj["url"]?.jsonPrimitive?.contentOrNull ?: continue
                    if (!isValidUrl(streamUrl)) continue
                    val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull ?: "audio/mp4"
                    val bitrate = obj["bitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 128000
                    val codec = obj["codec"]?.jsonPrimitive?.contentOrNull ?: if (mime.contains("webm")) "opus" else "aac"
                    val cleanMime = mime.substringBefore(";").trim()
                    extracted.add(
                        ExtractedAudioFormat(
                            url = streamUrl,
                            mimeType = cleanMime,
                            bitrate = bitrate,
                            durationMs = 0L,
                            codec = codec
                        )
                    )
                }
                if (extracted.isNotEmpty()) {
                    mirrorManager.recordSuccess(mirror, latency, MirrorCapability.STREAM)
                    return Pair(buildMirrorResult(videoId, "piped_proxy", extracted, preferredQuality), null)
                } else {
                    mirrorManager.recordFailure(mirror, "No audio streams in response", MirrorCapability.STREAM)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            mirrorManager.recordFailure(mirror, e.message, MirrorCapability.STREAM)
            LofiQLogger.d(LofiQLogger.Category.RESOLVER, "Piped mirror $mirror failed for $videoId: ${e.message}")
        }
        return Pair(null, "Piped mirror failed")
    }

    private suspend fun fetchFromInvidiousMirror(
        mirror: String,
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        try {
            val url = "$mirror/api/v1/videos/$videoId"
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .build()
            val response = mirrorManager.fastMirrorClient.newCall(request).awaitResponse()
            response.use { resp ->
                if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
                val body = resp.body?.string() ?: return Pair(null, "Empty Invidious body")
                val root = json.parseToJsonElement(body).jsonObject
                val adaptiveFormats = root["adaptiveFormats"]?.jsonArray ?: return Pair(null, "No adaptiveFormats")
                val extracted = mutableListOf<ExtractedAudioFormat>()
                for (stream in adaptiveFormats) {
                    val obj = stream.jsonObject
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: ""
                    if (!type.startsWith("audio/")) continue
                    val streamUrl = obj["url"]?.jsonPrimitive?.contentOrNull ?: continue
                    if (!isValidUrl(streamUrl)) continue
                    val bitrate = obj["bitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 128000
                    val cleanMime = type.substringBefore(";").trim()
                    val codec = if (cleanMime.contains("webm")) "opus" else "aac"
                    extracted.add(
                        ExtractedAudioFormat(
                            url = streamUrl,
                            mimeType = cleanMime,
                            bitrate = bitrate,
                            durationMs = 0L,
                            codec = codec
                        )
                    )
                }
                if (extracted.isNotEmpty()) {
                    return Pair(buildMirrorResult(videoId, "invidious_proxy", extracted, preferredQuality), null)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LofiQLogger.d(LofiQLogger.Category.RESOLVER, "Invidious mirror $mirror failed for $videoId: ${e.message}")
        }
        return Pair(null, "Invidious mirror failed")
    }

    private fun buildMirrorResult(
        videoId: String,
        providerId: String,
        extracted: List<ExtractedAudioFormat>,
        preferredQuality: AudioQuality
    ): ResolutionResult {
        val selected = selectPreferredAudioFormat(extracted, preferredQuality)
        return ResolutionResult(
            songId = videoId,
            streamUrl = selected.url,
            mimeType = selected.mimeType,
            durationMs = selected.durationMs,
            bitrateKbps = selected.bitrate / 1000,
            quality = preferredQuality,
            providerId = providerId,
            codec = selected.codec,
            sampleRate = selected.sampleRate,
            channels = selected.channels,
            expiryEpochMs = extractExpiryFromUrl(selected.url),
            isCacheable = true
        )
    }

    private suspend fun extractViaInnerTubeWebRemix(
        videoId: String,
        preferredQuality: AudioQuality,
        authHeaders: Map<String, String>
    ): Pair<ResolutionResult?, String?> {
        val url = "https://music.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB_REMIX")
                    put("clientVersion", "1.20260320.01.00")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                    put("signatureTimestamp", 20737)
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
            .header("Referer", "https://music.youtube.com/")
            .header("Origin", "https://music.youtube.com")
            .header("X-Origin", "https://music.youtube.com")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", "1.20260320.01.00")

        authHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality)
        }
    }

    private suspend fun extractViaInnerTubeWeb(
        videoId: String,
        preferredQuality: AudioQuality,
        authHeaders: Map<String, String>
    ): Pair<ResolutionResult?, String?> {
        val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "WEB")
                    put("clientVersion", "2.20240813.01.00")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                    put("signatureTimestamp", 20725)
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
            .header("Referer", "https://www.youtube.com/")
            .header("Origin", "https://www.youtube.com")
            .header("X-Origin", "https://www.youtube.com")
            .header("X-YouTube-Client-Name", "1")
            .header("X-YouTube-Client-Version", "2.20240813.01.00")

        if (authHeaders.containsKey("Cookie")) {
            val cookies = authHeaders["Cookie"]!!
            val sapisid = com.lofiq.auth.AuthCryptoUtils.extractSapisid(cookies)
            reqBuilder.header("Cookie", cookies)
            if (!sapisid.isNullOrBlank()) {
                val ytAuth = com.lofiq.auth.AuthCryptoUtils.generateSapisidHash(sapisid, "https://www.youtube.com")
                reqBuilder.header("Authorization", ytAuth)
            }
        }

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality)
        }
    }

    private suspend fun extractViaInnerTubeAndroidVr(
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "ANDROID_VR")
                    put("clientVersion", "1.60.19")
                    put("deviceMake", "Oculus")
                    put("deviceModel", "Quest 3")
                    put("androidSdkVersion", 32)
                    put("osName", "Android")
                    put("osVersion", "12L")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip")
            .header("X-YouTube-Client-Name", "28")

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality)
        }
    }

    private suspend fun extractViaInnerTubeAndroidMusic(
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "ANDROID_MUSIC")
                    put("clientVersion", "7.27.52")
                    put("androidSdkVersion", 30)
                    put("osName", "Android")
                    put("osVersion", "11")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip")
            .header("X-YouTube-Client-Name", "21")

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality)
        }
    }

    private suspend fun extractViaInnerTubeAndroid(
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "ANDROID")
                    put("clientVersion", "21.26.364")
                    put("androidSdkVersion", 30)
                    put("osName", "Android")
                    put("osVersion", "11")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip")
            .header("X-YouTube-Client-Name", "3")
            .header("X-YouTube-Client-Version", "21.26.364")

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality)
        }
    }

    private suspend fun extractViaInnerTubeIos(
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "IOS")
                    put("clientVersion", "20.10.4")
                    put("deviceMake", "Apple")
                    put("platform", "MOBILE")
                    put("deviceModel", "iPhone16,2")
                    put("osName", "iPhone")
                    put("osVersion", "18.3.2.22D82")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)")
            .header("X-YouTube-Client-Name", "5")
            .header("X-YouTube-Client-Version", "20.10.4")

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality, sourceClientTag = "IOS")
        }
    }

    private suspend fun extractViaInnerTubeTvHtml5(
        videoId: String,
        preferredQuality: AudioQuality
    ): Pair<ResolutionResult?, String?> {
        val url = "https://www.youtube.com/youtubei/v1/player?key=AIzaSyAO_FJ2SlqU8Q4STEHLGCilw_Y9_11qcW8&prettyPrint=false"
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "TVHTML5")
                    put("clientVersion", "7.20240813.07.00")
                    put("platform", "TV")
                    put("hl", getClientLanguage())
                    put("gl", getClientCountry())
                }
            }
            put("videoId", videoId)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                }
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("User-Agent", "Mozilla/5.0 (SmartHub; SMART-TV; U; Linux/SmartTV)")
            .header("X-YouTube-Client-Name", "7")

        val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
        response.use { resp ->
            if (!resp.isSuccessful) return Pair(null, "HTTP ${resp.code}")
            val body = resp.body?.string() ?: return Pair(null, "Empty response body")
            return parseInnerTubePlayerResponse(videoId, body, preferredQuality)
        }
    }

    internal suspend fun parseInnerTubePlayerResponse(
        videoId: String,
        jsonStr: String,
        preferredQuality: AudioQuality,
        sourceClientTag: String = ""
    ): Pair<ResolutionResult?, String?> {
        try {
            val root = json.parseToJsonElement(jsonStr).jsonObject
            val playability = root["playabilityStatus"]?.jsonObject
            val status = playability?.get("status")?.jsonPrimitive?.contentOrNull
            val reason = playability?.get("reason")?.jsonPrimitive?.contentOrNull

            if (status != null && status != "OK") {
                val failureDescription = if (!reason.isNullOrBlank()) "$status: $reason" else status
                LofiQLogger.w(
                    LofiQLogger.Category.RESOLVER,
                    "[RESOLVER] videoId=$videoId playabilityStatus=$status reason=$reason"
                )
                return Pair(null, failureDescription)
            }

            val streamingData = root["streamingData"]?.jsonObject ?: return Pair(null, "No streamingData in response")
            val adaptiveFormats = streamingData["adaptiveFormats"]?.jsonArray ?: JsonArray(emptyList())
            val regularFormats = streamingData["formats"]?.jsonArray ?: JsonArray(emptyList())
            val allFormats = adaptiveFormats + regularFormats

            // Inspect and filter all received formats
            var totalAudioFormats = 0
            var cipherFailedThisResponse = false
            val validAudioStreams = mutableListOf<ExtractedAudioFormat>()

            for (item in allFormats) {
                val formatObj = item.jsonObject
                val mimeTypeRaw = formatObj["mimeType"]?.jsonPrimitive?.contentOrNull ?: continue
                val isAudio = mimeTypeRaw.startsWith("audio/") || mimeTypeRaw.startsWith("video/mp4")
                if (!isAudio) continue

                totalAudioFormats++

                // Extract stream URL if legitimately available or decipher signatureCipher
                var streamUrl = formatObj["url"]?.jsonPrimitive?.contentOrNull
                if ((streamUrl.isNullOrBlank() || !isValidUrl(streamUrl)) && !cipherFailedThisResponse) {
                    val cipher = formatObj["signatureCipher"]?.jsonPrimitive?.contentOrNull
                        ?: formatObj["cipher"]?.jsonPrimitive?.contentOrNull
                    if (!cipher.isNullOrBlank() && cipherDecipherer != null) {
                        streamUrl = cipherDecipherer.decipher(cipher)
                        if (streamUrl.isNullOrBlank()) {
                            cipherFailedThisResponse = true
                        }
                    }
                }

                if (streamUrl.isNullOrBlank() || !isValidUrl(streamUrl)) continue

                val bitrate = formatObj["bitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 128000
                val approxDurationMs = formatObj["approxDurationMs"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                val cleanMimeType = mimeTypeRaw.substringBefore(";").trim()
                val codec = if (cleanMimeType.contains("webm") || cleanMimeType.contains("opus")) "opus" else "aac"
                val audioSampleRate = formatObj["audioSampleRate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 44100
                val audioChannels = formatObj["audioChannels"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 2

                validAudioStreams.add(
                    ExtractedAudioFormat(
                        url = streamUrl,
                        mimeType = cleanMimeType,
                        bitrate = bitrate,
                        durationMs = approxDurationMs,
                        codec = codec,
                        sampleRate = audioSampleRate,
                        channels = audioChannels
                    )
                )
            }

            if (validAudioStreams.isEmpty()) {
                val emptyReason = "No direct URLs in $totalAudioFormats audio formats (requires authentication or cipher)"
                LofiQLogger.d(
                    LofiQLogger.Category.RESOLVER,
                    "[RESOLVER] videoId=$videoId audioFormats=$totalAudioFormats validSources=0 reason=$emptyReason"
                )
                return Pair(null, emptyReason)
            }

            // Strongly prefer audio-only streams over combined video+audio containers so Media3 never
            // initializes a hardware video decoder (e.g., c2.qti.avc.decoder) or wastes video bandwidth.
            val selected = selectPreferredAudioFormat(validAudioStreams, preferredQuality)

            val expiryEpochMs = extractExpiryFromUrl(selected.url)

            val streamHeaders = when {
                selected.url.contains("c=ANDROID_VR") -> mapOf(
                    "User-Agent" to "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
                )
                selected.url.contains("c=ANDROID_MUSIC") -> mapOf(
                    "User-Agent" to "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip"
                )
                selected.url.contains("c=ANDROID") || selected.url.contains("c=ANDROID_TESTSUITE") -> mapOf(
                    "User-Agent" to "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"
                )
                sourceClientTag == "IOS" || selected.url.contains("c=IOS") || selected.url.contains("c=EgVo2aDSNQ") -> mapOf(
                    "User-Agent" to "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
                )
                selected.url.contains("c=WEB_REMIX") -> mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
                )
                selected.url.contains("c=WEB") -> mapOf(
                    "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
                )
                else -> mapOf(
                    "User-Agent" to "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"
                )
            }

            val result = ResolutionResult(
                songId = videoId,
                streamUrl = selected.url,
                mimeType = selected.mimeType,
                durationMs = selected.durationMs,
                bitrateKbps = selected.bitrate / 1000,
                quality = preferredQuality,
                providerId = "youtube",
                codec = selected.codec,
                sampleRate = selected.sampleRate,
                channels = selected.channels,
                expiryEpochMs = expiryEpochMs,
                headers = streamHeaders,
                isCacheable = true
            )

            LofiQLogger.i(
                LofiQLogger.Category.RESOLVER,
                "[RESOLVER] videoId=$videoId audioFormats=$totalAudioFormats validSources=${validAudioStreams.size} selected=${result.mimeType} bitrate=${result.bitrateKbps}kbps quality=${preferredQuality.name} expiry=$expiryEpochMs"
            )

            return Pair(result, null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LofiQLogger.e(LofiQLogger.Category.RESOLVER, "Error parsing player response: ${e.message}")
            return Pair(null, "Parsing error: ${e.message}")
        }
    }

    private fun isValidResolutionResult(result: ResolutionResult): Boolean {
        if (result.streamUrl.isBlank()) return false
        if (!isValidUrl(result.streamUrl)) return false
        if (result.mimeType.isBlank() || (!result.mimeType.startsWith("audio/") && result.mimeType != "video/mp4")) return false
        if (result.bitrateKbps <= 0) return false
        return true
    }

    private fun isValidUrl(urlStr: String): Boolean {
        return try {
            val u = URL(urlStr)
            u.protocol == "http" || u.protocol == "https"
        } catch (e: Exception) {
            false
        }
    }

    private fun extractExpiryFromUrl(url: String): Long {
        return try {
            val pattern = java.util.regex.Pattern.compile("expire=(\\d+)")
            val matcher = pattern.matcher(url)
            if (matcher.find()) {
                val expireSec = matcher.group(1)?.toLongOrNull() ?: 0L
                expireSec * 1000L
            } else {
                System.currentTimeMillis() + (6 * 3600 * 1000L) // Default 6h expiry
            }
        } catch (e: Exception) {
            System.currentTimeMillis() + (6 * 3600 * 1000L)
        }
    }

    internal data class ExtractedAudioFormat(
        val url: String,
        val mimeType: String,
        val bitrate: Int,
        val durationMs: Long,
        val codec: String = "aac",
        val sampleRate: Int = 44100,
        val channels: Int = 2
    )

    companion object {
        internal fun selectPreferredAudioFormat(
            streams: List<ExtractedAudioFormat>,
            preferredQuality: AudioQuality
        ): ExtractedAudioFormat {
            val pureAudio = streams.filter { it.mimeType.startsWith("audio/") }
            val pool = if (pureAudio.isNotEmpty()) pureAudio else streams
            val sorted = pool.sortedByDescending { it.bitrate }
            return when (preferredQuality) {
                AudioQuality.DATA_SAVER -> sorted.last()
                AudioQuality.STANDARD -> {
                    sorted.firstOrNull { it.bitrate in 90_000..140_000 }
                        ?: if (sorted.size > 1) sorted[sorted.size / 2] else sorted.first()
                }
                AudioQuality.HIGH, AudioQuality.AUTO -> sorted.first()
            }
        }
    }
}
