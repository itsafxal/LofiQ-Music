package com.lofiq.data.lyrics.embedded

import android.content.Context
import android.net.Uri
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale

data class ExtractedEmbeddedLyrics(
    val rawText: String,
    val isSynced: Boolean,
    val containerFormat: String
)

/**
 * Read-only container-native lyrics extractor for local/downloaded audio files.
 *
 * Strictly never modifies or rewrites audio files, preserving ReplayGain metadata
 * and FIX 25 file container integrity. Reads up to 1 MB metadata header bounds:
 * - ID3v2 (`SYLT` binary synced frames converted to `[mm:ss.xx]` LRC + `USLT` unsynchronized / inline LRC)
 * - MP4 / M4A (`ftyp` -> `moov.udta.meta.ilst.©lyr`)
 * - FLAC (`fLaC` Vorbis Comments: `SYNCEDLYRICS`, `LYRICS`, `UNSYNCEDLYRICS`)
 * - Ogg / Opus (`OggS` Vorbis/Opus Comments: `SYNCEDLYRICS`, `LYRICS`, `UNSYNCEDLYRICS`)
 */
object LocalEmbeddedLyricsReader {

    private const val MAX_HEADER_BYTES = 1024 * 1024
    private val LRC_TIMESTAMP_CHECK = Regex("""\[\d{1,3}:\d{2}(?:[.:]\d{1,3})?]""")
    private val COPYRIGHT_LYR_ATOM = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())

    fun extract(context: Context?, sourcePathOrUri: String?): ExtractedEmbeddedLyrics? {
        if (sourcePathOrUri.isNullOrBlank()) return null
        return runCatching {
            val stream: InputStream? = when {
                sourcePathOrUri.startsWith("content://") ->
                    context?.contentResolver?.openInputStream(Uri.parse(sourcePathOrUri))
                else -> {
                    val file = File(sourcePathOrUri.removePrefix("file://"))
                    file.takeIf { it.isFile && it.canRead() }?.inputStream()
                }
            }
            stream?.use { raw ->
                extractFromStream(BufferedInputStream(raw, 16 * 1024))
            }
        }.getOrNull()
    }

    internal fun extractFromStream(stream: BufferedInputStream): ExtractedEmbeddedLyrics? {
        stream.mark(16)
        val head = ByteArray(16)
        val n = readAtMost(stream, head, 16)
        stream.reset()
        if (n < 4) return null

        val magic = String(head, 0, 4, Charsets.US_ASCII)
        return when {
            n >= 10 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() ->
                parseId3v2(stream)
            magic == "fLaC" -> parseFlac(stream)
            magic == "OggS" -> parseOgg(stream)
            n >= 8 && String(head, 4, 4, Charsets.US_ASCII) == "ftyp" -> parseMp4(stream)
            else -> null
        }
    }

    private fun parseId3v2(stream: InputStream): ExtractedEmbeddedLyrics? {
        val header = ByteArray(10)
        if (!readExact(stream, header, 10)) return null
        val major = header[3].toInt() and 0xFF
        val flags = header[5].toInt() and 0xFF
        val tagSize = syncSafeInt(header, 6).coerceIn(0, MAX_HEADER_BYTES * 2)
        if (tagSize <= 0) return null

        val body = ByteArray(tagSize)
        val read = readAtMost(stream, body, tagSize)
        if (read < 10) return null

        var pos = 0
        if ((flags and 0x40) != 0 && read >= 4) {
            val extSize = if (major == 4) syncSafeInt(body, 0) else beInt(body, 0) + 4
            pos = extSize.coerceIn(0, read)
        }

        val candidates = mutableListOf<Pair<String, Boolean>>()
        val minFrameHead = if (major <= 2) 6 else 10

        while (pos + minFrameHead <= read) {
            if (body[pos] == 0.toByte()) break
            val frameId: String
            val frameSize: Int
            val frameFlags: Int
            if (major <= 2) {
                frameId = String(body, pos, 3, Charsets.US_ASCII)
                frameSize = ((body[pos + 3].toInt() and 0xFF) shl 16) or
                    ((body[pos + 4].toInt() and 0xFF) shl 8) or
                    (body[pos + 5].toInt() and 0xFF)
                frameFlags = 0
                pos += 6
            } else {
                frameId = String(body, pos, 4, Charsets.US_ASCII)
                frameSize = if (major == 4) syncSafeInt(body, pos + 4) else beInt(body, pos + 4)
                frameFlags = ((body[pos + 8].toInt() and 0xFF) shl 8) or (body[pos + 9].toInt() and 0xFF)
                pos += 10
            }
            if (frameSize <= 0 || pos + frameSize > read) break

            val frameData = if ((flags and 0x80) != 0 || (frameFlags and 0x0002) != 0) {
                deUnsync(body, pos, frameSize)
            } else {
                body.copyOfRange(pos, pos + frameSize)
            }
            pos += frameSize

            if (frameId == "SYLT" || frameId == "SLT") {
                parseId3SyltFrame(frameData)?.takeIf { it.isNotBlank() }?.let {
                    candidates.add(it to true)
                }
            } else if (frameId == "USLT" || frameId == "ULT") {
                parseId3UsltFrame(frameData)?.takeIf { it.isNotBlank() }?.let { txt ->
                    candidates.add(txt to LRC_TIMESTAMP_CHECK.containsMatchIn(txt))
                }
            }
        }

        val best = candidates.firstOrNull { it.second } ?: candidates.firstOrNull() ?: return null
        return ExtractedEmbeddedLyrics(
            rawText = best.first,
            isSynced = best.second,
            containerFormat = "ID3v2"
        )
    }

    private fun parseId3UsltFrame(data: ByteArray): String? {
        if (data.size < 5) return null
        val encoding = data[0].toInt() and 0xFF
        val charset = id3Charset(encoding)
        val termSize = if (encoding == 1 || encoding == 2) 2 else 1
        // Skip encoding(1) + language(3) + empty descriptor terminated by NUL
        var idx = 4
        while (idx + termSize <= data.size) {
            val isTerm = if (termSize == 2) data[idx] == 0.toByte() && data[idx + 1] == 0.toByte() else data[idx] == 0.toByte()
            idx += termSize
            if (isTerm) break
        }
        if (idx >= data.size) return null
        return String(data, idx, data.size - idx, charset).trim('\u0000', ' ', '\r', '\n').takeIf { it.isNotBlank() }
    }

    private fun parseId3SyltFrame(data: ByteArray): String? {
        // ID3v2 SYLT: encoding(1) + language(3) + timestampFormat(1) + contentType(1) + descriptor\0 + [text\0 + uint32 timestamp]...
        if (data.size < 7) return null
        val encoding = data[0].toInt() and 0xFF
        val charset = id3Charset(encoding)
        val tsFormat = data[4].toInt() and 0xFF // 2 == milliseconds
        if (tsFormat != 2) return null
        val termSize = if (encoding == 1 || encoding == 2) 2 else 1

        var idx = 6
        while (idx + termSize <= data.size) {
            val isTerm = if (termSize == 2) data[idx] == 0.toByte() && data[idx + 1] == 0.toByte() else data[idx] == 0.toByte()
            idx += termSize
            if (isTerm) break
        }

        val lines = mutableListOf<String>()
        while (idx < data.size) {
            val start = idx
            var end = start
            var foundTerm = false
            while (end + termSize <= data.size) {
                val isTerm = if (termSize == 2) data[end] == 0.toByte() && data[end + 1] == 0.toByte() else data[end] == 0.toByte()
                if (isTerm) {
                    foundTerm = true
                    break
                }
                end += termSize
            }
            if (!foundTerm || end + termSize + 4 > data.size) break
            val token = String(data, start, end - start, charset).replace("\r", "").replace("\n", " ").trim()
            val tsPos = end + termSize
            val timeMs = beUInt(data, tsPos)
            idx = tsPos + 4
            if (token.isNotEmpty()) {
                val totalSec = timeMs / 1000L
                val min = totalSec / 60L
                val sec = totalSec % 60L
                val centi = (timeMs % 1000L) / 10L
                lines.add(String.format(Locale.US, "[%02d:%02d.%02d]%s", min, sec, centi, token))
            }
        }
        return lines.joinToString("\n").takeIf { it.isNotBlank() }
    }

    private fun parseMp4(stream: InputStream): ExtractedEmbeddedLyrics? {
        val header = ByteArray(8)
        var consumed = 0
        while (consumed < MAX_HEADER_BYTES * 2 && readExact(stream, header, 8)) {
            consumed += 8
            var boxSize = beUInt(header, 0)
            val boxType = String(header, 4, 4, Charsets.US_ASCII)
            var headLen = 8L
            if (boxSize == 1L) {
                val ext = ByteArray(8)
                if (!readExact(stream, ext, 8)) return null
                consumed += 8
                boxSize = beLong(ext, 0)
                headLen = 16L
            } else if (boxSize == 0L) {
                return null
            }
            val payloadSize = (boxSize - headLen).toInt()
            if (payloadSize <= 0) continue

            if (boxType == "moov") {
                val safeSize = payloadSize.coerceAtMost(MAX_HEADER_BYTES)
                val moovData = ByteArray(safeSize)
                val n = readAtMost(stream, moovData, safeSize)
                val lyrIdx = findSubsequence(moovData, n, COPYRIGHT_LYR_ATOM) ?: return null
                // Search inside ©lyr atom for 'data' sub-atom
                val maxEnd = (lyrIdx + 256 * 1024).coerceAtMost(n)
                val dataAtom = "data".toByteArray(Charsets.US_ASCII)
                val dataIdx = findSubsequence(moovData, maxEnd, dataAtom, startOffset = lyrIdx + 4) ?: return null
                if (dataIdx >= 4 && dataIdx + 12 <= n) {
                    val dataSize = beInt(moovData, dataIdx - 4)
                    val textOffset = dataIdx + 12
                    val textLen = (dataSize - 16).coerceIn(0, n - textOffset)
                    if (textLen > 0) {
                        val txt = String(moovData, textOffset, textLen, Charsets.UTF_8).trim()
                        if (txt.isNotBlank()) {
                            return ExtractedEmbeddedLyrics(
                                rawText = txt,
                                isSynced = LRC_TIMESTAMP_CHECK.containsMatchIn(txt),
                                containerFormat = "MP4/M4A"
                            )
                        }
                    }
                }
                return null
            } else {
                if (boxType == "mdat") return null
                if (!skipBytes(stream, payloadSize.toLong())) return null
            }
        }
        return null
    }

    private fun parseFlac(stream: InputStream): ExtractedEmbeddedLyrics? {
        val sig = ByteArray(4)
        if (!readExact(stream, sig, 4)) return null
        val blockHead = ByteArray(4)
        while (readExact(stream, blockHead, 4)) {
            val isLast = (blockHead[0].toInt() and 0x80) != 0
            val blockType = blockHead[0].toInt() and 0x7F
            val len = ((blockHead[1].toInt() and 0xFF) shl 16) or
                ((blockHead[2].toInt() and 0xFF) shl 8) or
                (blockHead[3].toInt() and 0xFF)
            if (len <= 0 || len > MAX_HEADER_BYTES) break

            if (blockType == 4) { // VORBIS_COMMENT
                val commentBytes = ByteArray(len)
                val read = readAtMost(stream, commentBytes, len)
                return extractLyricsFromVorbisComments(commentBytes, read, "FLAC")
            } else {
                if (!skipBytes(stream, len.toLong())) break
            }
            if (isLast) break
        }
        return null
    }

    private fun parseOgg(stream: InputStream): ExtractedEmbeddedLyrics? {
        val buf = ByteArray(128 * 1024)
        val n = readAtMost(stream, buf, buf.size)
        if (n <= 0) return null
        for (marker in listOf("SYNCEDLYRICS=", "LYRICS=", "UNSYNCEDLYRICS=")) {
            val idx = findCaseInsensitiveTag(buf, n, marker) ?: continue
            if (idx >= 4) {
                val totalEntryLen = leInt(buf, idx - 4)
                val start = idx + marker.length
                val len = (totalEntryLen - marker.length).coerceIn(0, n - start)
                if (len > 0) {
                    val txt = String(buf, start, len, Charsets.UTF_8).trim()
                    if (txt.isNotBlank()) {
                        return ExtractedEmbeddedLyrics(
                            rawText = txt,
                            isSynced = LRC_TIMESTAMP_CHECK.containsMatchIn(txt),
                            containerFormat = "Ogg/Opus"
                        )
                    }
                }
            }
        }
        return null
    }

    private fun extractLyricsFromVorbisComments(buf: ByteArray, size: Int, formatName: String): ExtractedEmbeddedLyrics? {
        if (size < 8) return null
        var pos = 0
        val vendorLen = leInt(buf, pos).coerceAtLeast(0)
        pos += 4 + vendorLen
        if (pos + 4 > size) return null
        val commentCount = leInt(buf, pos).coerceIn(0, 512)
        pos += 4

        var synced: String? = null
        var unsynced: String? = null
        for (i in 0 until commentCount) {
            if (pos + 4 > size) break
            val entryLen = leInt(buf, pos).coerceAtLeast(0)
            pos += 4
            if (pos + entryLen > size) break
            val entry = String(buf, pos, entryLen, Charsets.UTF_8)
            pos += entryLen
            val eqIdx = entry.indexOf('=')
            if (eqIdx > 0) {
                val key = entry.substring(0, eqIdx).uppercase(Locale.ROOT)
                val value = entry.substring(eqIdx + 1).trim()
                if (value.isNotBlank()) {
                    when (key) {
                        "SYNCEDLYRICS" -> synced = value
                        "LYRICS", "UNSYNCEDLYRICS" -> {
                            if (LRC_TIMESTAMP_CHECK.containsMatchIn(value) && synced == null) synced = value
                            else if (unsynced == null) unsynced = value
                        }
                    }
                }
            }
        }

        val chosen = synced ?: unsynced ?: return null
        return ExtractedEmbeddedLyrics(
            rawText = chosen,
            isSynced = synced != null || LRC_TIMESTAMP_CHECK.containsMatchIn(chosen),
            containerFormat = formatName
        )
    }

    private fun findCaseInsensitiveTag(buf: ByteArray, limit: Int, tag: String): Int? {
        val needle = tag.toByteArray(Charsets.US_ASCII)
        val upperDelta = ('a'.code - 'A'.code)
        outer@ for (i in 0..(limit - needle.size)) {
            for (j in needle.indices) {
                val b = buf[i + j].toInt() and 0xFF
                val n = needle[j].toInt() and 0xFF
                val match = b == n || (b in 'a'.code..'z'.code && b - upperDelta == n)
                if (!match) continue@outer
            }
            return i
        }
        return null
    }

    private fun findSubsequence(buf: ByteArray, limit: Int, needle: ByteArray, startOffset: Int = 0): Int? {
        if (needle.isEmpty() || limit - startOffset < needle.size) return null
        outer@ for (i in startOffset..(limit - needle.size)) {
            for (j in needle.indices) {
                if (buf[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return null
    }

    private fun id3Charset(enc: Int): Charset = when (enc) {
        0 -> Charsets.ISO_8859_1
        1 -> Charsets.UTF_16
        2 -> Charsets.UTF_16BE
        3 -> Charsets.UTF_8
        else -> Charsets.UTF_8
    }

    private fun deUnsync(src: ByteArray, offset: Int, len: Int): ByteArray {
        val out = ByteArrayOutputStream(len)
        var prevFF = false
        for (i in offset until (offset + len)) {
            val b = src[i].toInt() and 0xFF
            if (prevFF && b == 0x00) {
                prevFF = false
                continue
            }
            out.write(b)
            prevFF = b == 0xFF
        }
        return out.toByteArray()
    }

    private fun syncSafeInt(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0x7F) shl 21) or
            ((b[o + 1].toInt() and 0x7F) shl 14) or
            ((b[o + 2].toInt() and 0x7F) shl 7) or
            (b[o + 3].toInt() and 0x7F)

    private fun beInt(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    private fun beUInt(b: ByteArray, o: Int): Long = beInt(b, o).toLong() and 0xFFFFFFFFL

    private fun beLong(b: ByteArray, o: Int): Long {
        var r = 0L
        for (i in 0..7) r = (r shl 8) or (b[o + i].toLong() and 0xFFL)
        return r
    }

    private fun leInt(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun readAtMost(stream: InputStream, buf: ByteArray, len: Int): Int {
        var total = 0
        while (total < len) {
            val n = stream.read(buf, total, len - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun readExact(stream: InputStream, buf: ByteArray, len: Int): Boolean =
        readAtMost(stream, buf, len) == len

    private fun skipBytes(stream: InputStream, count: Long): Boolean {
        var remaining = count
        while (remaining > 0L) {
            val skipped = stream.skip(remaining)
            if (skipped > 0L) remaining -= skipped
            else {
                if (stream.read() == -1) return false
                remaining -= 1L
            }
        }
        return true
    }
}
