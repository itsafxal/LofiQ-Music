package com.lofiq.core.audio.dsp

import androidx.media3.common.Metadata
import androidx.media3.container.MdtaMetadataEntry
import androidx.media3.extractor.metadata.id3.InternalFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import java.util.Locale
import kotlin.math.log10

/**
 * Clean-room ReplayGain & Opus EBU R128 tag parser and peak-safe gain evaluator.
 * Strictly reads genuine audio loudness metadata (never invents LUFS or treats
 * provider metadata as ReplayGain).
 */
object ReplayGainParser {

    private const val MAX_TAG_ABS_DB = 24f
    private const val MIN_VALID_PEAK = 1e-4f
    private const val MAX_VALID_PEAK = 10f
    private const val SAFETY_PEAK_CEILING = 0.99f
    private const val R128_TO_RG2_SHIFT_DB = 5.0f // EBU R128 -23 LUFS -> ReplayGain 2.0 -18 LUFS

    private val DB_NUMBER_REGEX = Regex("""([+-]?\d+(?:\.\d+)?)""")

    fun parseGainDbString(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        val match = DB_NUMBER_REGEX.find(raw.trim()) ?: return null
        val value = match.groupValues[1].toFloatOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        return value.coerceIn(-MAX_TAG_ABS_DB, MAX_TAG_ABS_DB)
    }

    /**
     * Parses RFC 7845 Opus `R128_TRACK_GAIN` / `R128_ALBUM_GAIN` values stored as Q7.8
     * signed fixed-point 1/256 dB integers referenced to -23 LUFS, normalized cleanly
     * into ReplayGain (-18 LUFS) dB space (+5.0 dB shift).
     */
    fun parseR128Q78GainDb(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        val fixedPoint = raw.trim().toIntOrNull() ?: return null
        val dbRelativeMinus23 = fixedPoint / 256.0f
        if (dbRelativeMinus23.isNaN() || dbRelativeMinus23.isInfinite()) return null
        return (dbRelativeMinus23 + R128_TO_RG2_SHIFT_DB).coerceIn(-MAX_TAG_ABS_DB, MAX_TAG_ABS_DB)
    }

    fun parsePeakLinear(raw: String?): Float? {
        if (raw.isNullOrBlank()) return null
        val value = raw.trim().toFloatOrNull() ?: return null
        if (value.isNaN() || value.isInfinite()) return null
        if (value < MIN_VALID_PEAK || value > MAX_VALID_PEAK) return null
        return value
    }

    fun parseFromTagMap(rawTags: Map<String, String>): ReplayGainTags? {
        if (rawTags.isEmpty()) return null
        val normalized = rawTags.entries.associate { (k, v) ->
            k.trim().uppercase(Locale.ROOT) to v.trim()
        }

        val r128Track = parseR128Q78GainDb(normalized["R128_TRACK_GAIN"])
        val r128Album = parseR128Q78GainDb(normalized["R128_ALBUM_GAIN"])

        val rgTrack = parseGainDbString(
            normalized["REPLAYGAIN_TRACK_GAIN"]
                ?: normalized["----:COM.APPLE.ITUNES:REPLAYGAIN_TRACK_GAIN"]
        )
        val rgAlbum = parseGainDbString(
            normalized["REPLAYGAIN_ALBUM_GAIN"]
                ?: normalized["----:COM.APPLE.ITUNES:REPLAYGAIN_ALBUM_GAIN"]
        )
        val rgTrackPeak = parsePeakLinear(
            normalized["REPLAYGAIN_TRACK_PEAK"]
                ?: normalized["----:COM.APPLE.ITUNES:REPLAYGAIN_TRACK_PEAK"]
        )
        val rgAlbumPeak = parsePeakLinear(
            normalized["REPLAYGAIN_ALBUM_PEAK"]
                ?: normalized["----:COM.APPLE.ITUNES:REPLAYGAIN_ALBUM_PEAK"]
        )

        // Prefer RFC 7845 Opus R128 tags when present so dual-tagged Opus files do not double-apply OpusHead.output_gain
        val finalTrack = r128Track ?: rgTrack
        val finalAlbum = r128Album ?: rgAlbum
        if (finalTrack == null && finalAlbum == null && rgTrackPeak == null && rgAlbumPeak == null) {
            return null
        }

        val usedR128 = (r128Track != null) || (r128Album != null && finalAlbum == r128Album)
        return ReplayGainTags(
            trackGainDb = finalTrack,
            trackPeakLinear = rgTrackPeak,
            albumGainDb = finalAlbum,
            albumPeakLinear = rgAlbumPeak,
            sourceLabel = if (usedR128) "Opus R128 Tag" else "ReplayGain Tag",
            isR128Source = usedR128
        )
    }

    /**
     * Extracts ReplayGain / Opus R128 tags embedded inside Media3 `Metadata` frames
     * delivered cleanly from local FLAC, MP3, Ogg Opus, or M4A demuxers.
     */
    @Suppress("DEPRECATION")
    fun extractFromMediaMetadata(metadata: Metadata?): ReplayGainTags? {
        if (metadata == null || metadata.length() == 0) return null
        val collected = LinkedHashMap<String, String>()
        for (i in 0 until metadata.length()) {
            when (val entry = metadata.get(i)) {
                is androidx.media3.extractor.metadata.flac.VorbisComment -> {
                    val key = entry.key.trim().uppercase(Locale.ROOT)
                    if (isRelevantReplayGainKey(key)) {
                        collected[key] = entry.value
                    }
                }
                is TextInformationFrame -> {
                    if (entry.id.equals("TXXX", ignoreCase = true) && !entry.description.isNullOrBlank()) {
                        val key = entry.description.orEmpty().trim().uppercase(Locale.ROOT)
                        val textVal = entry.values.firstOrNull() ?: entry.value
                        if (isRelevantReplayGainKey(key) && !textVal.isNullOrBlank()) {
                            collected[key] = textVal
                        }
                    }
                }
                is InternalFrame -> {
                    val desc = entry.description.trim().uppercase(Locale.ROOT)
                    if (isRelevantReplayGainKey(desc)) {
                        collected[desc] = entry.text
                    }
                }
                is MdtaMetadataEntry -> {
                    val key = entry.key.trim().uppercase(Locale.ROOT)
                    if (isRelevantReplayGainKey(key) && entry.typeIndicator == MdtaMetadataEntry.TYPE_INDICATOR_STRING) {
                        val strVal = String(entry.value, Charsets.UTF_8)
                        collected[key] = strVal
                    }
                }
            }
        }
        return parseFromTagMap(collected)
    }

    private fun isRelevantReplayGainKey(upperKey: String): Boolean =
        upperKey.contains("REPLAYGAIN_") || upperKey == "R128_TRACK_GAIN" || upperKey == "R128_ALBUM_GAIN"

    /**
     * Computes exact non-destructive ReplayGain attenuation/boost, respecting peak-clipping
     * ceilings and refusing to invent fallback gains when tags are missing.
     */
    fun evaluateReplayGain(
        tags: ReplayGainTags?,
        mode: ReplayGainMode,
        replayGainPreampDb: Float = 0f,
        preventClipping: Boolean = true
    ): ReplayGainEvaluation {
        if (mode == ReplayGainMode.OFF) {
            return ReplayGainEvaluation(
                appliedGainDb = 0f,
                mode = ReplayGainMode.OFF,
                isAvailable = false,
                statusLabel = "Off"
            )
        }
        if (tags == null) {
            return ReplayGainEvaluation(
                appliedGainDb = 0f,
                mode = mode,
                isAvailable = false,
                statusLabel = "${mode.displayName}: Unavailable (No ReplayGain tags)"
            )
        }

        val safeRgPreamp = DspMath.sanitizeGainDb(replayGainPreampDb, -6f, 6f)
        val rawGainDb: Float?
        val peakLinear: Float?
        var albumFallbackToTrack = false

        when (mode) {
            ReplayGainMode.TRACK -> {
                rawGainDb = tags.trackGainDb
                peakLinear = tags.trackPeakLinear
            }
            ReplayGainMode.ALBUM -> {
                if (tags.albumGainDb != null) {
                    rawGainDb = tags.albumGainDb
                    peakLinear = tags.albumPeakLinear ?: tags.trackPeakLinear
                } else {
                    rawGainDb = tags.trackGainDb
                    peakLinear = tags.trackPeakLinear
                    albumFallbackToTrack = tags.trackGainDb != null
                }
            }
            ReplayGainMode.OFF -> {
                rawGainDb = null
                peakLinear = null
            }
        }

        if (rawGainDb == null) {
            return ReplayGainEvaluation(
                appliedGainDb = 0f,
                mode = mode,
                isAvailable = false,
                statusLabel = "${mode.displayName}: Unavailable (No ${if (mode == ReplayGainMode.ALBUM) "album/track" else "track"} tags)"
            )
        }

        var effectiveDb = (rawGainDb + safeRgPreamp).coerceIn(-24f, 18f)
        var peakLimited = false
        if (preventClipping && peakLinear != null && peakLinear > 0f) {
            val maxGainBeforeClipDb = (20.0 * log10((SAFETY_PEAK_CEILING / peakLinear).toDouble())).toFloat()
            if (effectiveDb > maxGainBeforeClipDb) {
                effectiveDb = maxGainBeforeClipDb.coerceIn(-24f, 18f)
                peakLimited = true
            }
        }

        val formattedGain = String.format(Locale.US, "%+.2f dB", effectiveDb)
        val suffix = buildString {
            if (albumFallbackToTrack) append(" (Track fallback)")
            if (peakLimited) append(" • Peak-limited")
            if (tags.isR128Source) append(" • R128")
        }
        return ReplayGainEvaluation(
            appliedGainDb = effectiveDb,
            mode = mode,
            isAvailable = true,
            peakLimited = peakLimited,
            usedAlbumFallbackToTrack = albumFallbackToTrack,
            statusLabel = "${mode.displayName}: $formattedGain$suffix"
        )
    }
}
