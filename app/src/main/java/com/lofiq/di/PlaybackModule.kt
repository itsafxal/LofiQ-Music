package com.lofiq.di

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.lofiq.auth.AuthRepository
import com.lofiq.feature.equalizer.AudioEffectsController
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@UnstableApi
@Module
@InstallIn(SingletonComponent::class)
object PlaybackModule {

    @javax.inject.Qualifier
    @Retention(AnnotationRetention.BINARY)
    annotation class FadePlayer

    private fun createMediaSourceFactory(
        context: Context,
        httpClient: OkHttpClient,
        authRepository: AuthRepository
    ): DefaultMediaSourceFactory {
        val playbackHttpClient = httpClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                var request = chain.request()
                val host = request.url.host
                val urlStr = request.url.toString()
                if (host.contains("googlevideo.com")) {
                    val reqBuilder = request.newBuilder()
                    // Strip credentials & origin headers for CDN stream playback to prevent 403 Forbidden
                    reqBuilder.removeHeader("Cookie")
                    reqBuilder.removeHeader("Authorization")
                    reqBuilder.removeHeader("Referer")
                    reqBuilder.removeHeader("Origin")

                    val customHeaders = com.lofiq.resolver.providers.youtube.GoogleVideoStreamHeaderStore.get(urlStr)
                    val ua = customHeaders?.get("User-Agent")?.takeIf { it.isNotBlank() } ?: when {
                        urlStr.contains("c=ANDROID_VR") -> "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
                        urlStr.contains("c=ANDROID_MUSIC") -> "com.google.android.apps.youtube.music/7.27.52 (Linux; U; Android 11) gzip"
                        urlStr.contains("c=IOS") || urlStr.contains("c=EgVo2aDSNQ") -> "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
                        urlStr.contains("c=WEB") || urlStr.contains("c=WEB_REMIX") || urlStr.contains("c=MWEB") -> "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"
                        else -> "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip"
                    }
                    reqBuilder.header("User-Agent", ua)
                    request = reqBuilder.build()
                } else if (com.lofiq.core.security.AuthWebViewPolicy.isYouTubePlaybackAuthHost(host)) {
                    val reqBuilder = request.newBuilder()
                    val authHeaders = authRepository.getCachedAuthHeaders()
                    authHeaders["Cookie"]?.let { reqBuilder.header("Cookie", it) }
                    authHeaders["Authorization"]?.let { reqBuilder.header("Authorization", it) }
                    request = reqBuilder.build()
                }
                chain.proceed(request)
            }
            .build()

        val httpDataSourceFactory = OkHttpDataSource.Factory(playbackHttpClient)
            .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")

        val extractorsFactory = androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)

        val chunkedGoogleVideoFactory = ChunkedGoogleVideoDataSourceFactory(httpDataSourceFactory)
        val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(context, chunkedGoogleVideoFactory)

        return DefaultMediaSourceFactory(dataSourceFactory, extractorsFactory)
    }

    /**
     * Wraps GoogleVideo progressive URLs with bounded Byte-Range requests (448 KB chunks)
     * so clients such as YouTube IOS do not immediately reject open-ended `Range: bytes=0-` with HTTP 403.
     */
    private class ChunkedGoogleVideoDataSourceFactory(
        private val upstreamFactory: androidx.media3.datasource.HttpDataSource.Factory
    ) : androidx.media3.datasource.DataSource.Factory {
        override fun createDataSource(): androidx.media3.datasource.DataSource =
            ChunkedGoogleVideoDataSource(upstreamFactory.createDataSource())
    }

    private class ChunkedGoogleVideoDataSource(
        private val upstream: androidx.media3.datasource.HttpDataSource
    ) : androidx.media3.datasource.DataSource {
        companion object {
            private const val CHUNK_SIZE_BYTES = 448_000L
        }

        private var baseDataSpec: androidx.media3.datasource.DataSpec? = null
        private var chunkedMode: Boolean = false
        private var currentPosition: Long = 0L
        private var remainingRequested: Long = C.LENGTH_UNSET.toLong()
        private var totalContentLength: Long = C.LENGTH_UNSET.toLong()
        private var currentChunkRemaining: Long = 0L
        private var openedUpstream: Boolean = false

        override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
            upstream.addTransferListener(transferListener)
        }

        override fun open(dataSpec: androidx.media3.datasource.DataSpec): Long {
            baseDataSpec = dataSpec
            currentPosition = dataSpec.position
            remainingRequested = dataSpec.length
            totalContentLength = C.LENGTH_UNSET.toLong()
            currentChunkRemaining = 0L

            val uriStr = dataSpec.uri.toString()
            val isGoogleVideo = dataSpec.uri.host?.contains("googlevideo.com", ignoreCase = true) == true
            val hasPoToken = !dataSpec.uri.getQueryParameter("pot").isNullOrBlank()
            val alreadyHasRangeParam = dataSpec.uri.getQueryParameter("range") != null
            val isChunkTargetClient = uriStr.contains("c=IOS") ||
                uriStr.contains("c=EgVo2aDSNQ") ||
                uriStr.contains("c=ANDROID")
            chunkedMode = isGoogleVideo &&
                !hasPoToken &&
                !alreadyHasRangeParam &&
                isChunkTargetClient &&
                (dataSpec.length == C.LENGTH_UNSET.toLong() || dataSpec.length > CHUNK_SIZE_BYTES)

            if (!chunkedMode) {
                openedUpstream = true
                return upstream.open(dataSpec)
            }

            if (!openNextChunk()) {
                return 0L
            }
            return when {
                dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
                totalContentLength != C.LENGTH_UNSET.toLong() ->
                    (totalContentLength - dataSpec.position).coerceAtLeast(0L)
                else -> C.LENGTH_UNSET.toLong()
            }
        }

        private fun openNextChunk(): Boolean {
            val spec = baseDataSpec ?: return false
            if (remainingRequested == 0L) return false
            if (totalContentLength != C.LENGTH_UNSET.toLong() && currentPosition >= totalContentLength) {
                return false
            }

            closeUpstreamQuietly()
            val maxByRemaining = if (remainingRequested != C.LENGTH_UNSET.toLong()) {
                minOf(CHUNK_SIZE_BYTES, remainingRequested)
            } else {
                CHUNK_SIZE_BYTES
            }
            val maxByTotal = if (totalContentLength != C.LENGTH_UNSET.toLong()) {
                minOf(maxByRemaining, (totalContentLength - currentPosition).coerceAtLeast(0L))
            } else {
                maxByRemaining
            }
            if (maxByTotal <= 0L) return false

            val chunkSpec = spec.buildUpon()
                .setPosition(currentPosition)
                .setLength(maxByTotal)
                .build()

            val openedLen = upstream.open(chunkSpec)
            openedUpstream = true

            // Parse total object size from Content-Range: bytes start-end/total (case-insensitive for HTTP/2)
            if (totalContentLength == C.LENGTH_UNSET.toLong()) {
                val contentRange = upstream.responseHeaders.entries
                    .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                    ?.value
                    ?.firstOrNull()
                val slashTotal = contentRange?.substringAfter('/', "")?.trim()?.toLongOrNull()
                if (slashTotal != null && slashTotal > 0L) {
                    totalContentLength = slashTotal
                }
            }

            currentChunkRemaining = if (openedLen != C.LENGTH_UNSET.toLong()) openedLen else maxByTotal
            return currentChunkRemaining > 0L || openedLen == C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (!chunkedMode) return upstream.read(buffer, offset, length)
            if (length == 0) return 0
            if (remainingRequested == 0L) return C.RESULT_END_OF_INPUT

            while (true) {
                val toRead = if (remainingRequested != C.LENGTH_UNSET.toLong()) {
                    minOf(length.toLong(), remainingRequested).toInt()
                } else {
                    length
                }
                val bytesRead = upstream.read(buffer, offset, toRead)
                if (bytesRead > 0) {
                    currentPosition += bytesRead
                    if (remainingRequested != C.LENGTH_UNSET.toLong()) {
                        remainingRequested = (remainingRequested - bytesRead).coerceAtLeast(0L)
                    }
                    if (currentChunkRemaining > 0L) {
                        currentChunkRemaining = (currentChunkRemaining - bytesRead).coerceAtLeast(0L)
                    }
                    return bytesRead
                }
                if (bytesRead == C.RESULT_END_OF_INPUT) {
                    if (!openNextChunk()) {
                        return C.RESULT_END_OF_INPUT
                    }
                } else {
                    return bytesRead
                }
            }
        }

        override fun getUri(): android.net.Uri? = upstream.uri ?: baseDataSpec?.uri

        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

        override fun close() {
            closeUpstreamQuietly()
            baseDataSpec = null
            chunkedMode = false
        }

        private fun closeUpstreamQuietly() {
            if (openedUpstream) {
                openedUpstream = false
                runCatching { upstream.close() }
            }
        }
    }

    private fun createDspRenderersFactory(
        context: Context,
        audioEffectsController: AudioEffectsController,
        slotIndex: Int
    ): DefaultRenderersFactory {
        return object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf(audioEffectsController.getOrCreateSlotProcessor(slotIndex)))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }
    }

    @Provides
    @Singleton
    fun provideExoPlayer(
        @ApplicationContext context: Context,
        httpClient: OkHttpClient,
        authRepository: AuthRepository,
        audioEffectsController: AudioEffectsController
    ): ExoPlayer {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val mediaSourceFactory = createMediaSourceFactory(context, httpClient, authRepository)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                15_000, // minBufferMs
                45_000, // maxBufferMs
                500,    // bufferForPlaybackMs (fast initial start)
                1_500   // bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        return ExoPlayer.Builder(
            context,
            createDspRenderersFactory(context, audioEffectsController, slotIndex = 0)
        )
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, false) // Centralized app-level audio focus managed via PlaybackAudioFocusManager
            .setHandleAudioBecomingNoisy(false) // Centralized via PlaybackAudioFocusManager
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }

    @Provides
    @Singleton
    @FadePlayer
    fun provideFadePlayer(
        @ApplicationContext context: Context,
        httpClient: OkHttpClient,
        authRepository: AuthRepository,
        audioEffectsController: AudioEffectsController
    ): ExoPlayer {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val mediaSourceFactory = createMediaSourceFactory(context, httpClient, authRepository)

        // Symmetric full-track playback load control so Slot B performs identically after handover
        // while keeping memory footprint controlled during early background preloading.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                12_000, // minBufferMs
                35_000, // maxBufferMs
                500,    // bufferForPlaybackMs (fast standby readiness)
                1_500   // bufferForPlaybackAfterRebufferMs
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        return ExoPlayer.Builder(
            context,
            createDspRenderersFactory(context, audioEffectsController, slotIndex = 1)
        )
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttributes, false) // Centralized app-level audio focus managed via PlaybackAudioFocusManager
            .setHandleAudioBecomingNoisy(false) // Centralized via PlaybackAudioFocusManager
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
    }
}
