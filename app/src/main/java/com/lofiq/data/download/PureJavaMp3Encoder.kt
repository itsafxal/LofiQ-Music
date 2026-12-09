package com.lofiq.data.download

import de.sciss.jump3r.mp3.BRHist
import de.sciss.jump3r.mp3.BitStream
import de.sciss.jump3r.mp3.GainAnalysis
import de.sciss.jump3r.mp3.GetAudio
import de.sciss.jump3r.mp3.ID3Tag
import de.sciss.jump3r.mp3.Lame
import de.sciss.jump3r.mp3.LameGlobalFlags
import de.sciss.jump3r.mp3.MPEGMode
import de.sciss.jump3r.mp3.Parse
import de.sciss.jump3r.mp3.Presets
import de.sciss.jump3r.mp3.Quantize
import de.sciss.jump3r.mp3.QuantizePVT
import de.sciss.jump3r.mp3.Reservoir
import de.sciss.jump3r.mp3.Takehiro
import de.sciss.jump3r.mp3.VBRTag
import de.sciss.jump3r.mp3.VbrMode
import de.sciss.jump3r.mp3.Version
import de.sciss.jump3r.mpg.Common
import de.sciss.jump3r.mpg.Interface
import de.sciss.jump3r.mpg.MPGLib
import java.io.Closeable
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Java/Kotlin LAME MP3 encoder wrapper built directly on `de.sciss.jump3r.mp3.*`
 * without `javax.sound.sampled` dependencies so it runs natively on Android ART and JVM tests.
 */
class PureJavaMp3Encoder(
    inputSampleRate: Int,
    inputChannels: Int,
    targetBitrateKbps: Int = 256,
    encodingQuality: Int = 4
) : Closeable {

    val sampleRate: Int = inputSampleRate.coerceAtLeast(8_000)
    val channels: Int = if (inputChannels <= 1) 1 else 2
    val bitrateKbps: Int = snapMp3Bitrate(targetBitrateKbps)

    private val lame = Lame()
    private val gfp: LameGlobalFlags
    private var closed = false

    private var leftChunk = IntArray(CHUNK_SAMPLES)
    private var rightChunk = IntArray(CHUNK_SAMPLES)
    private var mp3OutBuffer = ByteArray(recommendedOutputBufferSize(CHUNK_SAMPLES))

    init {
        val gaud = GetAudio()
        val ga = GainAnalysis()
        val bs = BitStream()
        val presets = Presets()
        val qupvt = QuantizePVT()
        val qu = Quantize()
        val vbr = VBRTag()
        val ver = Version()
        val id3 = ID3Tag()
        val rv = Reservoir()
        val tak = Takehiro()
        val parse = Parse()
        val mpg = MPGLib()
        val intf = Interface()
        val common = Common()
        // Keep BRHist instantiated to mirror standard module construction cleanly.
        @Suppress("UNUSED_VARIABLE")
        val hist = BRHist()

        lame.setModules(ga, bs, presets, qupvt, qu, vbr, ver, id3, mpg)
        bs.setModules(ga, mpg, ver, vbr)
        id3.setModules(bs, ver)
        presets.setModules(lame)
        qu.setModules(bs, rv, qupvt, tak)
        qupvt.setModules(tak, rv, lame.enc.psy)
        rv.setModules(bs)
        tak.setModules(qupvt)
        vbr.setModules(lame, bs, ver)
        gaud.setModules(parse, mpg)
        parse.setModules(ver, id3, presets)
        mpg.setModules(intf, common)
        intf.setModules(vbr, common)

        val flags = lame.lame_init()
        flags.num_channels = channels
        flags.in_samplerate = sampleRate
        flags.out_samplerate = normalizeMpegSampleRate(sampleRate)
        flags.mode = if (channels == 1) MPEGMode.MONO else MPEGMode.JOINT_STEREO
        flags.VBR = VbrMode.vbr_off
        flags.brate = bitrateKbps
        flags.quality = encodingQuality.coerceIn(0, 9)
        flags.write_id3tag_automatic = false
        flags.findReplayGain = false

        id3.id3tag_init(flags)
        val initCode = lame.lame_init_params(flags)
        require(initCode >= 0) { "LAME initialization failed with code $initCode" }
        gfp = flags
    }

    /**
     * Encodes interleaved little-endian 16-bit PCM bytes (or 32-bit float PCM) and streams
     * valid MPEG Audio Layer III frames into [outputStream].
     */
    fun encodePcmStream(
        pcmBuffer: ByteBuffer,
        byteCount: Int,
        sourceChannels: Int,
        isFloatPcm: Boolean,
        outputStream: OutputStream
    ) {
        if (closed || byteCount <= 0) return
        val bytesPerSample = if (isFloatPcm) 4 else 2
        val safeChannels = sourceChannels.coerceAtLeast(1)
        val frameSize = bytesPerSample * safeChannels
        val totalFrames = byteCount / frameSize
        if (totalFrames <= 0) return

        val dup = pcmBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        var framesRemaining = totalFrames

        while (framesRemaining > 0) {
            val batchFrames = framesRemaining.coerceAtMost(CHUNK_SAMPLES)
            for (i in 0 until batchFrames) {
                val leftScaled = readScaledSample32(dup, isFloatPcm)
                val rightScaled = if (safeChannels >= 2) {
                    val r = readScaledSample32(dup, isFloatPcm)
                    for (extra in 2 until safeChannels) {
                        readScaledSample32(dup, isFloatPcm)
                    }
                    r
                } else {
                    leftScaled
                }
                leftChunk[i] = leftScaled
                rightChunk[i] = if (channels == 1) leftScaled else rightScaled
            }

            val encodedBytes = lame.lame_encode_buffer_int(
                gfp,
                leftChunk,
                rightChunk,
                batchFrames,
                mp3OutBuffer,
                0,
                mp3OutBuffer.size
            )
            if (encodedBytes < 0) {
                throw IllegalStateException("MP3 frame encoding failed (code=$encodedBytes)")
            }
            if (encodedBytes > 0) {
                outputStream.write(mp3OutBuffer, 0, encodedBytes)
            }
            framesRemaining -= batchFrames
        }
    }

    /**
     * Flushes trailing buffered MP3 frames at end of track.
     */
    fun flushTo(outputStream: OutputStream) {
        if (closed) return
        val flushBuf = ByteArray(7200)
        val flushed = lame.lame_encode_flush(gfp, flushBuf, 0, flushBuf.size)
        if (flushed > 0) {
            outputStream.write(flushBuf, 0, flushed)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { lame.lame_close(gfp) }
    }

    private fun readScaledSample32(buf: ByteBuffer, isFloatPcm: Boolean): Int {
        return if (isFloatPcm) {
            val f = buf.float.coerceIn(-1.0f, 1.0f)
            val s = (f * 32767.0f).toInt().coerceIn(-32768, 32767)
            s shl 16
        } else {
            val s = buf.short.toInt()
            s shl 16
        }
    }

    companion object {
        private const val CHUNK_SAMPLES = 2304
        private val VALID_SAMPLE_RATES = setOf(8000, 11025, 12000, 16000, 22050, 24000, 32000, 44100, 48000)

        fun normalizeMpegSampleRate(rate: Int): Int {
            return if (rate in VALID_SAMPLE_RATES) rate else 44100
        }

        fun snapMp3Bitrate(bitrateKbps: Int): Int {
            return when {
                bitrateKbps >= 288 -> 320
                bitrateKbps >= 224 -> 256
                bitrateKbps >= 176 -> 192
                bitrateKbps >= 144 -> 160
                else -> 128
            }
        }

        private fun recommendedOutputBufferSize(samplesPerChannel: Int): Int {
            return (1.25 * samplesPerChannel + 7200).toInt().coerceAtLeast(8192)
        }
    }
}
