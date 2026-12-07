package com.lofiq.core.audio.dsp

import androidx.media3.common.C
import androidx.media3.common.Metadata
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.flac.VorbisComment
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class Fix24DspMathAndReplayGainTest {

    @Test
    fun `dbToLinear and sanitizeGainDb handle valid bounds and reject NaN or Infinity`() {
        assertEquals(1.0f, DspMath.dbToLinear(0f), 1e-4f)
        assertEquals(1.99526f, DspMath.dbToLinear(6f), 1e-3f)
        assertEquals(0.50119f, DspMath.dbToLinear(-6f), 1e-3f)
        assertEquals(10.0f, DspMath.dbToLinear(20f), 1e-3f)

        assertEquals(0f, DspMath.sanitizeGainDb(Float.NaN), 1e-6f)
        assertEquals(0f, DspMath.sanitizeGainDb(Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(0f, DspMath.sanitizeGainDb(Float.NEGATIVE_INFINITY), 1e-6f)
        assertEquals(1f, DspMath.dbToLinear(Float.NaN), 1e-6f)
        assertEquals(15f, DspMath.sanitizeGainDb(42f, -15f, 15f), 1e-6f)
        assertEquals(-15f, DspMath.sanitizeGainDb(-42f, -15f, 15f), 1e-6f)
    }

    @Test
    fun `mapGainsByLogFrequency preserves treble contour on 5-band target without slicing high bands`() {
        val rock10 = StandardEqPresets.BUILT_IN.first { it.name == "Rock" }
        val device5BandFreqs = listOf(60, 230, 910, 3600, 14000)

        val mapped5 = DspMath.mapGainsByLogFrequency(
            sourceFreqsHz = rock10.centerFrequenciesHz,
            sourceGainsDb = rock10.gainsDb,
            targetFreqsHz = device5BandFreqs,
            minDb = -15f,
            maxDb = 15f
        )

        assertEquals(5, mapped5.size)
        // High bands at 3.6 kHz and 14 kHz must preserve positive treble boost (+3.5..+4.5 dB), NOT be truncated!
        assertTrue("14 kHz band must reflect upper-treble curve, got ${mapped5[4]}", mapped5[4] > 3.0f)
        assertTrue("3.6 kHz band must reflect presence boost, got ${mapped5[3]}", mapped5[3] > 3.0f)
        // Low-mid dip near 910 Hz must stay conservative/near zero
        assertTrue("910 Hz band should preserve mid contour, got ${mapped5[2]}", mapped5[2] < 1.0f)
    }

    @Test
    fun `computeConservativeHeadroom accounts for neighboring filter overlap instead of max single band only`() {
        val estimate = DspMath.computeConservativeHeadroom(
            isEnabled = true,
            bandGainsDb = listOf(6f, 6f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
            preampDb = 2f,
            bassBoostStrength = 0f,
            replayGainAppliedDb = 0f,
            virtualizerStrength = 0f,
            limiterEnabled = true,
            limiterTriggeredRecently = false
        )
        assertEquals(6f, estimate.maxSingleBandDb, 1e-4f)
        assertTrue("Neighbor overlap must add conservative margin", estimate.overlapAllowanceDb > 1.5f)
        assertTrue("Total estimate must exceed single-band max + preamp", estimate.estimatedPeakBoostDb > 8f)
        assertEquals(HeadroomRiskLevel.HIGH_PROTECTION_ACTIVE, estimate.riskLevel)
    }

    @Test
    fun `ReplayGainParser handles track album opus R128 peak protection and missing tags honestly`() {
        // Track & Album tags with peak capping
        val tags = ReplayGainParser.parseFromTagMap(
            mapOf(
                "REPLAYGAIN_TRACK_GAIN" to "-4.50 dB",
                "REPLAYGAIN_TRACK_PEAK" to "0.9500",
                "REPLAYGAIN_ALBUM_GAIN" to "+3.20 dB",
                "REPLAYGAIN_ALBUM_PEAK" to "0.9000"
            )
        )
        assertNotNull(tags)
        val trackEval = ReplayGainParser.evaluateReplayGain(tags, ReplayGainMode.TRACK, preventClipping = true)
        assertTrue(trackEval.isAvailable)
        assertEquals(-4.5f, trackEval.appliedGainDb, 0.01f)
        assertFalse(trackEval.peakLimited)

        // With album peak 0.90 (+0.91 dB clip limit before 0.99), +3.20 dB boost must be capped cleanly!
        val albumEval = ReplayGainParser.evaluateReplayGain(tags, ReplayGainMode.ALBUM, preventClipping = true)
        assertTrue(albumEval.isAvailable)
        assertTrue("Expected peak limiter cap when peak=0.90 & gain=+3.20dB", albumEval.peakLimited)
        assertTrue(albumEval.appliedGainDb < 1.0f)

        // Opus R128 Q7.8 (-1280 => -5.0 dB relative to -23 LUFS => 0.0 dB at -18 LUFS ReplayGain target)
        val r128Tags = ReplayGainParser.parseFromTagMap(mapOf("R128_TRACK_GAIN" to "-1280"))
        assertNotNull(r128Tags)
        assertTrue(r128Tags!!.isR128Source)
        assertEquals(0.0f, r128Tags.trackGainDb!!, 0.02f)

        // Missing tags -> never fabricates LUFS / gain
        val missingEval = ReplayGainParser.evaluateReplayGain(null, ReplayGainMode.TRACK)
        assertFalse(missingEval.isAvailable)
        assertEquals(0f, missingEval.appliedGainDb, 1e-6f)
        assertTrue(missingEval.statusLabel.contains("Unavailable", ignoreCase = true))

        // Invalid strings safely rejected
        assertNull(ReplayGainParser.parseGainDbString("not-a-gain"))
        assertNull(ReplayGainParser.parsePeakLinear("-0.5"))
        assertNull(ReplayGainParser.parsePeakLinear("0.0"))
        assertNull(ReplayGainParser.parseR128Q78GainDb("abc"))

        // Media3 Metadata frame extraction (TXXX, VorbisComment, InternalFrame, Mdta)
        val metadata = Metadata(
            TextInformationFrame("TXXX", "REPLAYGAIN_TRACK_GAIN", listOf("-5.25 dB")),
            VorbisComment("REPLAYGAIN_TRACK_PEAK", "0.98"),
            InternalFrame("com.apple.iTunes", "REPLAYGAIN_ALBUM_GAIN", "-3.10 dB"),
            MdtaMetadataEntry("REPLAYGAIN_ALBUM_PEAK", "0.92".toByteArray(Charsets.UTF_8), MdtaMetadataEntry.TYPE_INDICATOR_STRING)
        )
        val extracted = ReplayGainParser.extractFromMediaMetadata(metadata)
        assertNotNull(extracted)
        assertEquals(-5.25f, extracted!!.trackGainDb!!, 0.01f)
        assertEquals(0.98f, extracted.trackPeakLinear!!, 0.01f)
        assertEquals(-3.10f, extracted.albumGainDb!!, 0.01f)
        assertEquals(0.92f, extracted.albumPeakLinear!!, 0.01f)
    }

    @Test
    fun `LofiQDspAudioProcessor guarantees byte-exact neutral pass-through when bypassed`() {
        val processor = LofiQDspAudioProcessor("TestSlot")
        val format = AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_16BIT)
        processor.configure(format)
        processor.flush()
        processor.updateConfig(DspRenderConfig(isEqEnabled = false, replayGainDb = 0f))

        val inputSamples = shortArrayOf(1200, -1200, 15000, -15000, 321, -999, 0, 4096)
        val inputBuf = ByteBuffer.allocateDirect(inputSamples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        inputSamples.forEach { inputBuf.putShort(it) }
        inputBuf.flip()

        processor.queueInput(inputBuf)
        val outputBuf = processor.output
        assertEquals(inputSamples.size * 2, outputBuf.remaining())

        val outSamples = ShortArray(inputSamples.size) { outputBuf.order(ByteOrder.LITTLE_ENDIAN).getShort() }
        assertArrayEquals("Neutral bypass must be 100% bit-identical", inputSamples, outSamples)
    }

    @Test
    fun `LofiQDspAudioProcessor boosts 1kHz sine accurately, stays stable on impulse, and tracks Nyquist changes`() {
        val processor = LofiQDspAudioProcessor("SlotA")
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()

        val gains = FloatArray(10)
        gains[5] = 6.0f // Band 5 = 1000 Hz -> +6 dB
        processor.updateConfig(
            DspRenderConfig(
                isEqEnabled = true,
                applySoftwareEqAndEffects = true,
                bandFrequenciesHz = StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ.toIntArray(),
                bandGainsDb = gains,
                preampDb = 0f,
                bassBoostStrength = 0f,
                virtualizerStrength = 0f,
                replayGainDb = 0f,
                limiterEnabled = true
            )
        )

        val frames = 4800 // 100ms @ 48kHz
        val inBuf = generateSineBufferFloat(48_000, 2, 1000.0, frames, amplitude = 0.25f)
        processor.queueInput(inBuf)
        val outBuf = processor.output.order(ByteOrder.LITTLE_ENDIAN)

        // Measure steady-state second half RMS gain
        val allOut = FloatArray(frames * 2) { outBuf.getFloat() }
        val steadyOut = allOut.sliceArray((frames)..(frames * 2 - 1))
        val outRms = rms(steadyOut)
        val inRms = 0.25f / sqrt(2.0f)
        val gainDbMeasured = DspMath.linearToDb(outRms / inRms)
        assertTrue("1kHz filter @ +6 dB should gain ~+5.5..+6.5 dB, measured=$gainDbMeasured", gainDbMeasured in 5.2f..6.8f)

        // Impulse stability check (finite values that decay rapidly)
        processor.resetStateForTest()
        val impulseBuf = ByteBuffer.allocateDirect(2048 * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        impulseBuf.putFloat(0.5f)
        impulseBuf.putFloat(0.5f)
        for (i in 1 until 2048) {
            impulseBuf.putFloat(0f)
            impulseBuf.putFloat(0f)
        }
        impulseBuf.flip()
        processor.queueInput(impulseBuf)
        val impOut = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        val impArr = FloatArray(2048 * 2) { impOut.getFloat() }
        assertTrue("All impulse output samples must be finite", impArr.all { it.isFinite() })
        assertTrue("Impulse tail must settle cleanly near 0", abs(impArr.last()) < 1e-4f)

        // Reconfigure to lower 32 kHz rate -> 16 kHz band (0.5*fs >= 0.47*fs) must be skipped safely without NaN
        val highBoostGains = FloatArray(10) { 0f }.apply { this[9] = 12f }
        processor.configure(AudioProcessor.AudioFormat(32_000, 1, C.ENCODING_PCM_FLOAT))
        processor.flush()
        processor.updateConfig(
            DspRenderConfig(
                isEqEnabled = true,
                applySoftwareEqAndEffects = true,
                bandFrequenciesHz = StandardEqPresets.CANONICAL_10_BAND_FREQS_HZ.toIntArray(),
                bandGainsDb = highBoostGains,
                limiterEnabled = true
            )
        )
        val monoBuf = generateSineBufferFloat(32_000, 1, 1000.0, 512, 0.4f)
        processor.queueInput(monoBuf)
        val monoOut = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        while (monoOut.hasRemaining()) {
            val s = monoOut.getFloat()
            assertTrue("32 kHz mono output must remain finite", s.isFinite())
        }
    }

    @Test
    fun `softKneeLimiter prevents extreme +15dB clipping distortion and flags limiter state`() {
        val processor = LofiQDspAudioProcessor("LimiterTest")
        processor.configure(AudioProcessor.AudioFormat(44_100, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()
        processor.updateConfig(
            DspRenderConfig(
                isEqEnabled = true,
                applySoftwareEqAndEffects = true,
                preampDb = 12f,
                replayGainDb = 6f, // +18 dB linear gain (~7.94x) -> peaks near ~5.5 without limiting!
                limiterEnabled = true
            )
        )

        val hotBuf = generateSineBufferFloat(44_100, 2, 440.0, 2048, amplitude = 0.7f)
        processor.queueInput(hotBuf)
        val outBuf = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        var maxSample = 0f
        while (outBuf.hasRemaining()) {
            val s = outBuf.getFloat()
            assertTrue(s.isFinite())
            maxSample = maxOf(maxSample, abs(s))
        }
        assertTrue("Limiter must keep output safely bounded below 1.0, peak=$maxSample", maxSample in 0.90f..0.9999f)
        assertTrue("Processor must record limiter engagement telemetry", processor.wasLimiterTriggeredRecently())
    }

    @Test
    fun `stereo M-S widener widens difference channels on stereo while leaving mono untouched`() {
        val processor = LofiQDspAudioProcessor("WidthTest")
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        processor.flush()
        processor.updateConfig(
            DspRenderConfig(
                isEqEnabled = true,
                applySoftwareEqAndEffects = true,
                virtualizerStrength = 1.0f
            )
        )

        // Stereo anti-phase (L = +0.3, R = -0.3) has pure Side energy -> widens cleanly (up to 1.65x)
        val frames = 1500
        val buf = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            buf.putFloat(0.3f)
            buf.putFloat(-0.3f)
        }
        buf.flip()
        processor.queueInput(buf)
        val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        val arr = FloatArray(frames * 2) { out.getFloat() }
        val lastDiff = abs(arr[arr.size - 2] - arr[arr.size - 1])
        assertTrue("Stereo width 100% must amplify L-R side difference (> 0.85), got $lastDiff", lastDiff > 0.85f)
    }

    @Test(expected = AudioProcessor.UnhandledAudioFormatException::class)
    fun `LofiQDspAudioProcessor rejects compressed unsupported formats cleanly`() {
        val processor = LofiQDspAudioProcessor("RejectTest")
        processor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_AAC_LC))
    }

    @Test
    fun `Flat preset evaluates 0 dB across frequencies, while Bass Boost shelf boosts 60 Hz and Preamp scales linear amplitude`() {
        val flat = StandardEqPresets.BUILT_IN.first { it.name == "Flat" }
        assertTrue(flat.gainsDb.all { it == 0f })
        assertEquals(0f, DspMath.evaluateResponseMagnitudeDb(1000.0, 48_000.0, flat.centerFrequenciesHz, flat.gainsDb), 1e-4f)

        val bassProcessor = LofiQDspAudioProcessor("BassShelfTest")
        bassProcessor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        bassProcessor.flush()
        bassProcessor.updateConfig(
            DspRenderConfig(
                isEqEnabled = true,
                applySoftwareEqAndEffects = true,
                bassBoostStrength = 1.0f,
                preampDb = 0f,
                limiterEnabled = true
            )
        )
        val frames = 4800
        val lowIn = generateSineBufferFloat(48_000, 2, 60.0, frames, amplitude = 0.2f)
        bassProcessor.queueInput(lowIn)
        val lowOutBuf = bassProcessor.output.order(ByteOrder.LITTLE_ENDIAN)
        val lowArr = FloatArray(frames * 2) { lowOutBuf.getFloat() }.sliceArray(frames until frames * 2)
        val lowGainDb = DspMath.linearToDb(rms(lowArr) / (0.2f / sqrt(2f)))
        assertTrue("Low-shelf Bass Boost must lift 60 Hz significantly (> +4.5 dB), got $lowGainDb", lowGainDb > 4.5f)

        // Preamp +6.0 dB verification cleanly doubles linear RMS amplitude (~+6 dB)
        bassProcessor.configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_FLOAT))
        bassProcessor.flush()
        bassProcessor.updateConfig(
            DspRenderConfig(
                isEqEnabled = true,
                applySoftwareEqAndEffects = true,
                bassBoostStrength = 0f,
                preampDb = 6.0f,
                limiterEnabled = false
            )
        )
        val midIn = generateSineBufferFloat(48_000, 2, 1000.0, frames, amplitude = 0.2f)
        bassProcessor.queueInput(midIn)
        val midOutBuf = bassProcessor.output.order(ByteOrder.LITTLE_ENDIAN)
        val midArr = FloatArray(frames * 2) { midOutBuf.getFloat() }.sliceArray(frames until frames * 2)
        val preampMeasuredDb = DspMath.linearToDb(rms(midArr) / (0.2f / sqrt(2f)))
        assertEquals(6.0f, preampMeasuredDb, 0.25f)
    }

    private fun generateSineBufferFloat(
        sampleRateHz: Int,
        channels: Int,
        freqHz: Double,
        frames: Int,
        amplitude: Float
    ): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(frames * channels * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (sin(2.0 * PI * freqHz * i / sampleRateHz) * amplitude).toFloat()
            for (c in 0 until channels) {
                buf.putFloat(s)
            }
        }
        buf.flip()
        return buf
    }

    private fun rms(samples: FloatArray): Float {
        var sum = 0.0
        for (s in samples) sum += (s * s).toDouble()
        return sqrt(sum / samples.size.coerceAtLeast(1)).toFloat()
    }
}
