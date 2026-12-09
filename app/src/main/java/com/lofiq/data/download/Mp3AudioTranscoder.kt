package com.lofiq.data.download

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Process
import com.lofiq.core.common.LofiQLogger
import com.lofiq.core.model.AudioQuality
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Decodes any verified downloaded audio stream (AAC/M4A, Opus/WebM, Vorbis/Ogg, FLAC, or MP4 audio track)
 * using Android's native `MediaExtractor` + `MediaCodec` (strictly stripping any accidental video track)
 * and encodes a genuine MPEG-1 Audio Layer III (`.mp3`, `audio/mpeg`) file via [PureJavaMp3Encoder].
 */
object Mp3AudioTranscoder {

    private const val CODEC_TIMEOUT_US = 10_000L

    data class TranscodeResult(
        val success: Boolean,
        val outputFile: File? = null,
        val bitrateKbps: Int = 0,
        val errorMessage: String? = null
    )

    fun resolveTargetMp3BitrateKbps(
        preferredQuality: AudioQuality,
        sourceBitrateKbps: Int
    ): Int {
        return when (preferredQuality) {
            AudioQuality.DATA_SAVER -> 128
            AudioQuality.STANDARD -> if (sourceBitrateKbps in 1..140) 160 else 192
            AudioQuality.HIGH, AudioQuality.AUTO -> if (sourceBitrateKbps >= 256) 320 else 256
        }
    }

    /**
     * Converts [sourceFile] to a standalone `.mp3` file at [targetMp3File].
     * Writes atomically through a `.mp3stage` file and never leaves half-written files on failure/cancel.
     */
    fun transcodeToMp3(
        sourceFile: File,
        targetMp3File: File,
        targetBitrateKbps: Int = 256,
        isCancelled: () -> Boolean = { false },
        onProgress: (Float) -> Unit = {}
    ): TranscodeResult {
        if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() < AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) {
            return TranscodeResult(false, errorMessage = "Source audio missing or invalid")
        }

        val stagedFile = File(targetMp3File.parentFile ?: sourceFile.parentFile, "${targetMp3File.name}.mp3stage")
        if (stagedFile.exists()) runCatching { stagedFile.delete() }

        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: PureJavaMp3Encoder? = null
        val previousThreadPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrNull()
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }

        return try {
            extractor.setDataSource(sourceFile.absolutePath)

            var audioTrackIndex = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/", ignoreCase = true)) {
                    audioTrackIndex = i
                    inputFormat = fmt
                    break
                }
            }

            if (audioTrackIndex < 0 || inputFormat == null) {
                return TranscodeResult(false, errorMessage = "No audio track found inside downloaded container")
            }

            extractor.selectTrack(audioTrackIndex)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION).coerceAtLeast(1L)
            } else {
                0L
            }

            var currentSampleRate = if (inputFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                44_100
            }
            var currentChannels = if (inputFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                2
            }
            var isFloatPcm = false

            decoder = MediaCodec.createDecoderByType(mime).also {
                it.configure(inputFormat, null, null, 0)
                it.start()
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var lastProgressEmitMs = 0L
            var decodedChunkCount = 0

            BufferedOutputStream(FileOutputStream(stagedFile), 32 * 1024).use { out ->
                while (!sawOutputEos) {
                    if (isCancelled()) {
                        return TranscodeResult(false, errorMessage = "MP3 conversion cancelled")
                    }

                    if (!sawInputEos) {
                        val inIdx = decoder.dequeueInputBuffer(CODEC_TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf: ByteBuffer? = decoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                val sampleSize = extractor.readSampleData(inBuf, 0)
                                if (sampleSize < 0) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    sawInputEos = true
                                } else {
                                    val pts = extractor.sampleTime.coerceAtLeast(0L)
                                    decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = decoder.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = decoder.outputFormat
                            if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                currentSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                currentChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            }
                            if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                isFloatPcm = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf: ByteBuffer? = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && bufferInfo.size > 0 && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                                val enc = encoder ?: PureJavaMp3Encoder(
                                    inputSampleRate = currentSampleRate,
                                    inputChannels = currentChannels,
                                    targetBitrateKbps = targetBitrateKbps
                                ).also { encoder = it }

                                outBuf.position(bufferInfo.offset)
                                outBuf.limit(bufferInfo.offset + bufferInfo.size)
                                enc.encodePcmStream(
                                    pcmBuffer = outBuf,
                                    byteCount = bufferInfo.size,
                                    sourceChannels = currentChannels,
                                    isFloatPcm = isFloatPcm,
                                    outputStream = out
                                )
                                decodedChunkCount++
                                if (decodedChunkCount % 32 == 0) {
                                    Thread.yield()
                                }
                            }

                            if (durationUs > 0L) {
                                val now = System.currentTimeMillis()
                                if (now - lastProgressEmitMs >= 200L) {
                                    lastProgressEmitMs = now
                                    onProgress((bufferInfo.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 1f))
                                }
                            }

                            decoder.releaseOutputBuffer(outIdx, false)
                            if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                sawOutputEos = true
                            }
                        }
                    }
                }

                encoder?.flushTo(out)
                out.flush()
            }

            if (!stagedFile.exists() || stagedFile.length() < AudioContainerIntegrityValidator.MIN_VALID_AUDIO_BYTES) {
                return TranscodeResult(false, errorMessage = "Converted MP3 output is empty or truncated")
            }

            if (targetMp3File.exists()) runCatching { targetMp3File.delete() }
            val moved = stagedFile.renameTo(targetMp3File) ||
                runCatching { stagedFile.copyTo(targetMp3File, overwrite = true); stagedFile.delete(); true }.getOrDefault(false)

            if (!moved || !targetMp3File.exists()) {
                return TranscodeResult(false, errorMessage = "Unable to finalize MP3 output file")
            }

            val resolvedBitrate = encoder?.bitrateKbps ?: PureJavaMp3Encoder.snapMp3Bitrate(targetBitrateKbps)
            LofiQLogger.i(
                LofiQLogger.Category.PLAYBACK,
                "[MP3_TRANSCODE] Converted '${sourceFile.name}' ($mime, ${currentSampleRate}Hz, ${currentChannels}ch) -> '${targetMp3File.name}' (${resolvedBitrate}kbps MP3, ${targetMp3File.length()} bytes)"
            )
            onProgress(1f)
            TranscodeResult(success = true, outputFile = targetMp3File, bitrateKbps = resolvedBitrate)
        } catch (t: Throwable) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[MP3_TRANSCODE] Failed converting '${sourceFile.name}' to MP3: ${t.message}")
            TranscodeResult(false, errorMessage = "MP3 conversion failed: ${t.message ?: "decoder error"}")
        } finally {
            if (previousThreadPriority != null) {
                runCatching { Process.setThreadPriority(previousThreadPriority) }
            }
            runCatching { encoder?.close() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { extractor.release() }
            if (stagedFile.exists()) runCatching { stagedFile.delete() }
        }
    }
}
