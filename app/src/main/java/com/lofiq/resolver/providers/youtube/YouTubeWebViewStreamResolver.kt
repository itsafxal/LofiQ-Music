package com.lofiq.resolver.providers.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.lofiq.core.common.DispatcherProvider
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.model.AudioQuality
import com.lofiq.resolver.core.ResolutionResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thread-safe header store linking intercepted WebView GoogleVideo URLs to the exact Chromium
 * WebView User-Agent used to mint their BotGuard PO Token (`pot=`).
 */
object GoogleVideoStreamHeaderStore {
    private val headersByUrl = Collections.synchronizedMap(
        object : LinkedHashMap<String, Map<String, String>>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, String>>?): Boolean =
                size > 32
        }
    )

    fun put(url: String, headers: Map<String, String>) {
        if (url.isBlank() || headers.isEmpty()) return
        headersByUrl[url] = headers
    }

    fun get(url: String): Map<String, String>? = headersByUrl[url]
}

data class SessionPoToken(
    val poToken: String,
    val visitorData: String,
    val userAgent: String,
    val capturedAtMs: Long
) {
    fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean =
        poToken.isNotBlank() && (nowMs - capturedAtMs) < 4L * 60L * 60L * 1000L
}

/**
 * Resolves full-length YouTube audio streams carrying a valid BotGuard PO Token (`pot=`) using a
 * short-lived offscreen Android WebView when unauthenticated mobile InnerTube URLs hit the 1 MB
 * GoogleVideo HTTP 403 restriction.
 *
 * Captures both progressive/ranged `pot=` audio URLs and BotGuard `serviceIntegrityDimensions.poToken`
 * + `visitorData` from `/youtubei/v1/player` inside Chromium, immediately aborting WebView media
 * loading so no background speaker audio or memory leaks occur.
 */
@Singleton
class YouTubeWebViewStreamResolver @Inject constructor(
    @ApplicationContext private val context: Context? = null,
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val dispatchers: DispatcherProvider,
    private val cipherDecipherer: YouTubeCipherDecipherer? = null
) {
    private val extractionMutex = Mutex()

    @Volatile
    private var cachedSessionPoToken: SessionPoToken? = null

    private val cachedPoResults = Collections.synchronizedMap(
        object : LinkedHashMap<String, ResolutionResult>(24, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ResolutionResult>?): Boolean =
                size > 24
        }
    )

    fun getFreshSessionPoToken(): SessionPoToken? =
        cachedSessionPoToken?.takeIf { it.isFresh() }

    suspend fun extractPotVerifiedStream(
        videoId: String,
        preferredQuality: AudioQuality,
        timeoutMs: Long = 10_500L
    ): ResolutionResult? {
        if (context == null || videoId.isBlank()) return null

        cachedPoResults[videoId]?.let { cached ->
            if (!cached.isExpired && cached.streamUrl.contains("pot=", ignoreCase = true)) {
                GoogleVideoStreamHeaderStore.put(cached.streamUrl, cached.headers)
                return cached
            } else {
                cachedPoResults.remove(videoId)
            }
        }

        // Background <video> WebViews on m.youtube.com/music.youtube.com only receive binary SABR
        // streams (no progressive pot= URL) and cause OS AUDIOFOCUS_LOSS interruptions plus ~10s stalls.
        // Only serve previously captured valid pot= URLs; otherwise let fast fallback handle recovery.
        return null
    }

    private inner class PoBridge(
        private val videoId: String,
        private val preferredQuality: AudioQuality,
        private val webViewUa: String,
        private val captured: CompletableDeferred<ResolutionResult?>
    ) {
        @JavascriptInterface
        fun onPlayerCall(reqBody: String?, respBody: String?) {
            val req = reqBody.orEmpty()
            val resp = respBody.orEmpty()
            val poToken = runCatching {
                val obj = json.parseToJsonElement(req).jsonObject
                obj["serviceIntegrityDimensions"]?.jsonObject?.get("poToken")?.jsonPrimitive?.contentOrNull.orEmpty()
            }.getOrDefault("")
            val visitorData = runCatching {
                val obj = json.parseToJsonElement(req).jsonObject
                obj["context"]?.jsonObject?.get("client")?.jsonObject?.get("visitorData")?.jsonPrimitive?.contentOrNull.orEmpty()
            }.getOrDefault("")

            LofiQLogger.i(
                LofiQLogger.Category.RESOLVER,
                "[WEBVIEW_POT] Player API hook $videoId reqLen=${req.length} respLen=${resp.length} poLen=${poToken.length} visLen=${visitorData.length}"
            )

            if (poToken.isNotBlank()) {
                cachedSessionPoToken = SessionPoToken(
                    poToken = poToken,
                    visitorData = visitorData,
                    userAgent = webViewUa,
                    capturedAtMs = System.currentTimeMillis()
                )
            }

            if (resp.isBlank() || captured.isCompleted) return

            runCatching {
                val root = json.parseToJsonElement(resp).jsonObject
                val playabilityStatus = root["playabilityStatus"]?.jsonObject
                    ?.get("status")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (playabilityStatus.isNotBlank() && !playabilityStatus.equals("OK", ignoreCase = true)) {
                    LofiQLogger.w(
                        LofiQLogger.Category.RESOLVER,
                        "[WEBVIEW_POT] Player API non-OK playability=$playabilityStatus for $videoId"
                    )
                    return@runCatching
                }
                val streamingData = root["streamingData"]?.jsonObject ?: return@runCatching
                val adaptive = streamingData["adaptiveFormats"]?.jsonArray?.mapNotNull { elem ->
                    val obj = elem.jsonObject
                    val mime = obj["mimeType"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase()
                    if (!mime.startsWith("audio/")) return@mapNotNull null
                    val rawUrl = obj["url"]?.jsonPrimitive?.contentOrNull
                    val cipher = obj["signatureCipher"]?.jsonPrimitive?.contentOrNull
                        ?: obj["cipher"]?.jsonPrimitive?.contentOrNull
                    val bitrate = obj["bitrate"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 128000
                    Triple(mime, bitrate, rawUrl to cipher)
                }.orEmpty()

                val directStream = adaptive.firstOrNull { !it.third.first.isNullOrBlank() }
                if (directStream != null) {
                    val baseUrl = directStream.third.first!!
                    val finalUrl = if (poToken.isNotBlank() && !baseUrl.contains("pot=", ignoreCase = true)) {
                        val sep = if (baseUrl.contains("?")) "&" else "?"
                        "$baseUrl${sep}pot=${Uri.encode(poToken)}"
                    } else {
                        baseUrl
                    }
                    val headers = mapOf("User-Agent" to webViewUa)
                    GoogleVideoStreamHeaderStore.put(finalUrl, headers)
                    val cleanMime = directStream.first.substringBefore(";").trim()
                    val codec = if (cleanMime.contains("webm") || cleanMime.contains("opus")) "opus" else "aac"
                    captured.complete(
                        ResolutionResult(
                            songId = videoId,
                            streamUrl = finalUrl,
                            mimeType = cleanMime,
                            bitrateKbps = directStream.second / 1000,
                            quality = preferredQuality,
                            providerId = "youtube",
                            codec = codec,
                            sampleRate = if (codec == "opus") 48000 else 44100,
                            channels = 2,
                            expiryEpochMs = extractExpiryMs(Uri.parse(finalUrl)),
                            headers = headers,
                            isCacheable = true
                        )
                    )
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun createConfiguredWebView(
        context: Context,
        videoId: String,
        preferredQuality: AudioQuality,
        captured: CompletableDeferred<ResolutionResult?>
    ): WebView {
        val instance = WebView(context)
        instance.visibility = View.VISIBLE
        instance.alpha = 0f
        instance.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY)
        )
        instance.layout(0, 0, 360, 200)
        instance.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadsImagesAutomatically = false
            blockNetworkImage = true
            userAgentString = DESKTOP_CHROME_UA
        }
        val webViewUa = DESKTOP_CHROME_UA

        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(instance, true)
        }

        instance.addJavascriptInterface(
            PoBridge(videoId, preferredQuality, webViewUa, captured),
            "LofiQPoBridge"
        )

        val hookJs = """
            (function() {
              if (window.__lofiqHooksInstalled) return;
              window.__lofiqHooksInstalled = true;
              function decodeBody(b) {
                try {
                  if (!b) return '';
                  if (typeof b === 'string') return b;
                  if (b instanceof ArrayBuffer || ArrayBuffer.isView(b)) {
                    return new TextDecoder('utf-8').decode(b);
                  }
                } catch(e){}
                return '';
              }
              try {
                var origFetch = window.fetch;
                if (origFetch) {
                  window.fetch = function(input, init) {
                    var url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    var isPlayer = url && url.indexOf('/youtubei/v1/player') !== -1;
                    var reqPromise = Promise.resolve('');
                    if (isPlayer) {
                      if (init && init.body) {
                        reqPromise = Promise.resolve(decodeBody(init.body));
                      } else if (input && typeof input.clone === 'function') {
                        reqPromise = input.clone().text().catch(function(){ return ''; });
                      }
                    }
                    var p = origFetch.apply(this, arguments);
                    if (isPlayer) {
                      p.then(function(resp) {
                        try {
                          Promise.all([reqPromise, resp.clone().text()]).then(function(pair) {
                            if (window.LofiQPoBridge) window.LofiQPoBridge.onPlayerCall(pair[0], pair[1]);
                          }).catch(function(){});
                        } catch(e){}
                      }).catch(function(){});
                    }
                    return p;
                  };
                }
                var origOpen = XMLHttpRequest.prototype.open;
                var origSend = XMLHttpRequest.prototype.send;
                XMLHttpRequest.prototype.open = function(m, u) {
                  this.__lofiqUrl = u || '';
                  return origOpen.apply(this, arguments);
                };
                XMLHttpRequest.prototype.send = function(body) {
                  var u = this.__lofiqUrl || '';
                  if (u.indexOf('/youtubei/v1/player') !== -1) {
                    var reqStr = decodeBody(body);
                    this.addEventListener('load', function() {
                      try {
                        if (window.LofiQPoBridge) window.LofiQPoBridge.onPlayerCall(reqStr, this.responseText || '');
                      } catch(e){}
                    });
                  }
                  return origSend.apply(this, arguments);
                };
              } catch(e){}
            })();
        """.trimIndent()

        instance.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                view?.evaluateJavascript(hookJs, null)
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val uri = request?.url ?: return null
                val host = uri.host.orEmpty()
                if (!host.contains("googlevideo.com", ignoreCase = true) ||
                    !uri.path.orEmpty().contains("videoplayback")
                ) {
                    return null
                }

                val mimeRaw = uri.getQueryParameter("mime").orEmpty().lowercase()
                val pot = uri.getQueryParameter("pot").orEmpty()
                if (pot.isNotBlank()) {
                    cachedSessionPoToken = SessionPoToken(
                        poToken = pot,
                        visitorData = cachedSessionPoToken?.visitorData.orEmpty(),
                        userAgent = webViewUa,
                        capturedAtMs = System.currentTimeMillis()
                    )
                }
                LofiQLogger.i(
                    LofiQLogger.Category.RESOLVER,
                    "[WEBVIEW_POT] Intercepted videoplayback for $videoId c=${uri.getQueryParameter("c").orEmpty()} mime=$mimeRaw hasPot=${pot.isNotBlank()} sabr=${uri.getQueryParameter("sabr").orEmpty()}"
                )

                if (mimeRaw.startsWith("audio/") && pot.isNotBlank() && !captured.isCompleted) {
                    val cleanUrl = stripMseRangeParameters(uri)
                    val itag = uri.getQueryParameter("itag").orEmpty()
                    val codec = if (mimeRaw.contains("webm") || mimeRaw.contains("opus")) "opus" else "aac"
                    val bitrateKbps = inferBitrateKbps(itag, uri.getQueryParameter("clen")?.toLongOrNull())
                    val headers = mapOf("User-Agent" to webViewUa)
                    GoogleVideoStreamHeaderStore.put(cleanUrl, headers)

                    val res = ResolutionResult(
                        songId = videoId,
                        streamUrl = cleanUrl,
                        mimeType = mimeRaw.substringBefore(";").trim(),
                        bitrateKbps = bitrateKbps,
                        quality = preferredQuality,
                        providerId = "youtube",
                        codec = codec,
                        sampleRate = if (codec == "opus") 48000 else 44100,
                        channels = 2,
                        expiryEpochMs = extractExpiryMs(uri),
                        headers = headers,
                        isCacheable = true
                    )
                    LofiQLogger.i(
                        LofiQLogger.Category.RESOLVER,
                        "[WEBVIEW_POT] Captured full-track pot= stream for $videoId (mime=${res.mimeType}, itag=$itag, bitrate=${bitrateKbps}kbps)"
                    )
                    captured.complete(res)
                }

                // Abort media transfers inside WebView immediately once captured or for audio/video segments
                // so WebView never outputs speaker audio or buffers video unnecessarily.
                if (mimeRaw.startsWith("audio/") || mimeRaw.startsWith("video/") || captured.isCompleted) {
                    return emptyInterceptResponse()
                }
                return null
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (captured.isCompleted) return
                view?.evaluateJavascript(hookJs, null)
                view?.evaluateJavascript(
                    """
                    (function() {
                      try {
                        var vids = document.querySelectorAll('video,audio');
                        for (var i = 0; i < vids.length; i++) {
                          vids[i].muted = true;
                          vids[i].volume = 0;
                        }
                      } catch (e) {}
                    })();
                    """.trimIndent(),
                    null
                )
            }
        }

        return instance
    }

    internal companion object {
        private const val DESKTOP_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private val TRANSIENT_MSE_PARAMS = setOf("range", "rn", "rbuf", "ump", "srfvp", "alr")

        internal fun stripMseRangeParameters(uri: Uri): String {
            val builder = uri.buildUpon().clearQuery()
            for (name in uri.queryParameterNames) {
                if (name.lowercase() in TRANSIENT_MSE_PARAMS) continue
                for (value in uri.getQueryParameters(name)) {
                    builder.appendQueryParameter(name, value)
                }
            }
            return builder.build().toString()
        }

        private fun inferBitrateKbps(itag: String, contentLengthBytes: Long?): Int {
            return when (itag) {
                "251" -> 160
                "140" -> 128
                "250" -> 70
                "249" -> 50
                "139" -> 48
                "141" -> 256
                else -> if (contentLengthBytes != null && contentLengthBytes > 2_000_000L) 145 else 128
            }
        }

        private fun extractExpiryMs(uri: Uri): Long {
            val expSec = uri.getQueryParameter("expire")?.toLongOrNull()
            return if (expSec != null && expSec > 0L) {
                expSec * 1000L
            } else {
                System.currentTimeMillis() + (5L * 3600L * 1000L)
            }
        }

        private fun emptyInterceptResponse(): WebResourceResponse =
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
    }
}
