package com.lofiq.data.lyrics.parser

import com.lofiq.data.lyrics.model.LyricWord
import com.lofiq.data.lyrics.model.LyricsLine
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.util.Locale
import java.util.regex.Pattern
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

data class ParsedLyricsContent(
    val lines: List<LyricsLine>,
    val hasWordTiming: Boolean
)

/**
 * Multi-format lyrics parser supporting:
 * - Plain text
 * - Standard LRC (`[mm:ss.xx]`, multi-timestamp lines, global `[offset: +/-ms]`)
 * - Enhanced A2 LRC (`<mm:ss.xx>` authentic word/syllable timestamps)
 * - Structured TTML word/syllable & background-vocal timing XML
 *
 * Strictly never fabricates word timings when a source only carries line timestamps.
 */
object LrcParser {

    private val TIME_TAG_PATTERN = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]")
    private val OFFSET_PATTERN = Pattern.compile("\\[offset:\\s*([+-]?\\d+)\\s*]", Pattern.CASE_INSENSITIVE)
    private val WORD_TAG_REGEX = Regex("<(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?>([^<]*)")
    private val WORD_TAG_STRIP_REGEX = Regex("<\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?>")
    private val NON_LYRIC_META_TAG_REGEX = Regex("^\\[(ti|ar|al|by|re|ve|la|length|offset):.*]$", RegexOption.IGNORE_CASE)
    private const val DEFAULT_LAST_WORD_TAIL_MS = 800L

    fun parse(lrcContent: String): List<LyricsLine> = parseRich(lrcContent).lines

    /**
     * Parses LRC / Enhanced A2 LRC content, returning lines alongside whether genuine
     * `<mm:ss.xx>` word timestamps were discovered.
     */
    fun parseRich(lrcContent: String): ParsedLyricsContent {
        if (lrcContent.isBlank()) return ParsedLyricsContent(emptyList(), hasWordTiming = false)

        val lines = lrcContent.lines()
        var offsetMs = 0L

        for (raw in lines) {
            val offsetMatcher = OFFSET_PATTERN.matcher(raw.trim())
            if (offsetMatcher.find()) {
                offsetMs = offsetMatcher.group(1)?.toLongOrNull() ?: 0L
            }
        }

        data class RawTimedLine(
            val timeMs: Long,
            val body: String,
            val hasExplicitWordTags: Boolean
        )

        val raws = mutableListOf<RawTimedLine>()
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || NON_LYRIC_META_TAG_REGEX.matches(line)) continue

            val matcher = TIME_TAG_PATTERN.matcher(line)
            val timestamps = mutableListOf<Long>()
            var lastMatchEnd = 0

            while (matcher.find()) {
                val minutes = matcher.group(1)?.toLongOrNull() ?: continue
                val seconds = matcher.group(2)?.toLongOrNull() ?: continue
                if (seconds >= 60L || minutes < 0L) continue
                val fracMs = parseFractionMs(matcher.group(3))
                val totalMs = ((minutes * 60_000L) + (seconds * 1_000L) + fracMs + offsetMs).coerceAtLeast(0L)
                timestamps.add(totalMs)
                lastMatchEnd = matcher.end()
            }

            if (timestamps.isNotEmpty()) {
                val body = line.substring(lastMatchEnd).trim()
                val hasWords = WORD_TAG_REGEX.containsMatchIn(body)
                for (ts in timestamps) {
                    raws.add(RawTimedLine(timeMs = ts, body = body, hasExplicitWordTags = hasWords))
                }
            }
        }

        if (raws.isEmpty()) return ParsedLyricsContent(emptyList(), hasWordTiming = false)
        raws.sortBy { it.timeMs }

        var anyWordTimed = false
        val parsedLines = mutableListOf<LyricsLine>()

        for (i in raws.indices) {
            val current = raws[i]
            val nextTimeMs = raws.getOrNull(i + 1)?.timeMs
            val decodedBody = decodeHtmlEntities(current.body)

            if (current.hasExplicitWordTags) {
                val words = parseEnhancedWordRuns(
                    rawBody = decodedBody,
                    offsetMs = offsetMs,
                    fallbackEndMs = nextTimeMs
                )
                if (words.isNotEmpty()) {
                    anyWordTimed = true
                    val isBg = isParentheticalBackground(words.joinToString(" ") { it.text })
                    val displayText = buildWordsDisplayText(words).let {
                        if (isBg) stripOuterParens(it) else it
                    }
                    val cleanedWords = if (isBg) {
                        words.map { w ->
                            val cleanTok = stripOuterParens(w.text)
                            w.copy(text = cleanTok)
                        }.filter { it.text.isNotBlank() }
                    } else {
                        words
                    }
                    val lineStart = minOf(current.timeMs, cleanedWords.firstOrNull()?.startMs ?: current.timeMs)
                    val lineEnd = maxOf(
                        lineStart,
                        nextTimeMs ?: (cleanedWords.maxOfOrNull { it.endMs } ?: (lineStart + DEFAULT_LAST_WORD_TAIL_MS))
                    )
                    parsedLines.add(
                        LyricsLine(
                            timeMs = lineStart,
                            endTimeMs = lineEnd,
                            text = displayText,
                            words = cleanedWords,
                            isBackgroundVocal = isBg
                        )
                    )
                    continue
                }
            }

            val stripped = WORD_TAG_STRIP_REGEX.replace(decodedBody, "").trim()
            val isBg = isParentheticalBackground(stripped)
            val displayText = if (isBg) stripOuterParens(stripped) else stripped
            val endMs = if (nextTimeMs != null && nextTimeMs > current.timeMs) nextTimeMs else 0L
            parsedLines.add(
                LyricsLine(
                    timeMs = current.timeMs,
                    endTimeMs = endMs,
                    text = displayText,
                    words = emptyList(),
                    isBackgroundVocal = isBg
                )
            )
        }

        return ParsedLyricsContent(
            lines = parsedLines.sortedBy { it.timeMs },
            hasWordTiming = anyWordTimed
        )
    }

    private fun parseEnhancedWordRuns(
        rawBody: String,
        offsetMs: Long,
        fallbackEndMs: Long?
    ): List<LyricWord> {
        val matches = WORD_TAG_REGEX.findAll(rawBody).toList()
        if (matches.isEmpty()) return emptyList()

        data class RawRun(val startMs: Long, val text: String, val appendToPrev: Boolean)

        val runs = mutableListOf<RawRun>()
        for (match in matches) {
            val min = match.groupValues[1].toLongOrNull() ?: continue
            val sec = match.groupValues[2].toLongOrNull() ?: continue
            if (sec >= 60L) continue
            val fracMs = parseFractionMs(match.groupValues[3].ifEmpty { null })
            val ts = ((min * 60_000L) + (sec * 1_000L) + fracMs + offsetMs).coerceAtLeast(0L)

            val rawSeg = decodeHtmlEntities(match.groupValues[4])
            val prevEndedWithoutSpace = runs.lastOrNull()?.let { prev ->
                prev.text.isNotEmpty() && !prev.text.last().isWhitespace()
            } == true && rawSeg.firstOrNull()?.isWhitespace() == false

            val tokenText = rawSeg.trim()
            if (tokenText.isNotBlank()) {
                runs.add(RawRun(startMs = ts, text = rawSeg, appendToPrev = prevEndedWithoutSpace))
            }
        }
        if (runs.isEmpty()) return emptyList()

        return runs.mapIndexed { idx, run ->
            val endMs = runs.getOrNull(idx + 1)?.startMs
                ?: fallbackEndMs?.takeIf { it > run.startMs }
                ?: (run.startMs + DEFAULT_LAST_WORD_TAIL_MS)
            LyricWord(
                startMs = run.startMs,
                endMs = endMs.coerceAtLeast(run.startMs + 80L),
                text = run.text.trim(),
                appendToPrevious = run.appendToPrev
            )
        }
    }

    /**
     * Parses TTML XML (`<p begin="..." end="...">` and `<span begin="..." end="...">`) cleanly
     * with XXE protections enabled. Returns genuine word timing ONLY when `<span>` timing exists.
     */
    fun parseTtml(ttmlXml: String): ParsedLyricsContent {
        if (ttmlXml.isBlank() || !ttmlXml.contains("<p", ignoreCase = true)) {
            return ParsedLyricsContent(emptyList(), hasWordTiming = false)
        }
        return runCatching {
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                isXIncludeAware = false
                isExpandEntityReferences = false
            }
            val builder = factory.newDocumentBuilder()
            val doc = builder.parse(InputSource(StringReader(ttmlXml)))
            val pNodes = doc.getElementsByTagName("p")

            var anyWordTimed = false
            val lines = mutableListOf<LyricsLine>()

            for (i in 0 until pNodes.length) {
                val pElem = pNodes.item(i) as? Element ?: continue
                val pStart = parseTtmlTimestamp(pElem.getAttribute("begin")) ?: continue
                val pEnd = parseTtmlTimestamp(pElem.getAttribute("end")) ?: pStart
                val roleAttr = pElem.getAttribute("ttm:role")
                val isBgLine = roleAttr.equals("x-bg", ignoreCase = true)

                val words = mutableListOf<LyricWord>()
                val textBuilder = StringBuilder()

                val childNodes = pElem.childNodes
                var trailingSpace = true
                for (c in 0 until childNodes.length) {
                    val child = childNodes.item(c)
                    when (child.nodeType) {
                        Node.TEXT_NODE -> {
                            val rawTxt = decodeHtmlEntities(child.nodeValue ?: "")
                            if (rawTxt.isNotBlank()) {
                                textBuilder.append(rawTxt)
                            }
                            if (rawTxt.isNotEmpty()) {
                                trailingSpace = rawTxt.last().isWhitespace()
                            }
                        }
                        Node.ELEMENT_NODE -> {
                            val span = child as? Element ?: continue
                            if (!span.tagName.equals("span", ignoreCase = true)) {
                                val fallbackTxt = decodeHtmlEntities(span.textContent ?: "").trim()
                                if (fallbackTxt.isNotBlank()) {
                                    if (textBuilder.isNotEmpty() && !textBuilder.last().isWhitespace()) textBuilder.append(' ')
                                    textBuilder.append(fallbackTxt)
                                }
                                continue
                            }
                            val spanTextRaw = decodeHtmlEntities(span.textContent ?: "")
                            val spanTrimmed = spanTextRaw.trim()
                            if (spanTrimmed.isEmpty()) {
                                trailingSpace = true
                                continue
                            }
                            val wStart = parseTtmlTimestamp(span.getAttribute("begin"))
                            val wEnd = parseTtmlTimestamp(span.getAttribute("end"))
                            val startsAttached = !trailingSpace && spanTextRaw.firstOrNull()?.isWhitespace() == false

                            if (words.isNotEmpty() && !startsAttached) {
                                textBuilder.append(' ')
                            }
                            textBuilder.append(spanTrimmed)
                            trailingSpace = spanTextRaw.last().isWhitespace()

                            if (wStart != null) {
                                anyWordTimed = true
                                words.add(
                                    LyricWord(
                                        startMs = wStart,
                                        endMs = (wEnd ?: (wStart + DEFAULT_LAST_WORD_TAIL_MS)).coerceAtLeast(wStart + 60L),
                                        text = spanTrimmed,
                                        appendToPrevious = startsAttached
                                    )
                                )
                            }
                        }
                    }
                }

                val display = textBuilder.toString().replace(Regex("\\s+"), " ").trim()
                if (display.isNotBlank() || words.isNotEmpty()) {
                    lines.add(
                        LyricsLine(
                            timeMs = pStart,
                            endTimeMs = pEnd.coerceAtLeast(pStart),
                            text = display.ifBlank { buildWordsDisplayText(words) },
                            words = words,
                            isBackgroundVocal = isBgLine
                        )
                    )
                }
            }

            ParsedLyricsContent(
                lines = lines.sortedBy { it.timeMs },
                hasWordTiming = anyWordTimed
            )
        }.getOrElse {
            ParsedLyricsContent(emptyList(), hasWordTiming = false)
        }
    }

    internal fun parseTtmlTimestamp(raw: String?): Long? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.endsWith("ms", ignoreCase = true)) {
            return value.dropLast(2).toDoubleOrNull()?.toLong()?.coerceAtLeast(0L)
        }
        if (value.endsWith("s", ignoreCase = true)) {
            return (value.dropLast(1).toDoubleOrNull()?.times(1000.0))?.toLong()?.coerceAtLeast(0L)
        }
        val parts = value.split(":")
        return when (parts.size) {
            3 -> {
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val s = parts[2].toDoubleOrNull() ?: return null
                ((h * 3_600_000.0) + (m * 60_000.0) + (s * 1_000.0)).toLong().coerceAtLeast(0L)
            }
            2 -> {
                val m = parts[0].toLongOrNull() ?: return null
                val s = parts[1].toDoubleOrNull() ?: return null
                ((m * 60_000.0) + (s * 1_000.0)).toLong().coerceAtLeast(0L)
            }
            1 -> (parts[0].toDoubleOrNull()?.times(1_000.0))?.toLong()?.coerceAtLeast(0L)
            else -> null
        }
    }

    fun parsePlainText(plainText: String): List<LyricsLine> {
        if (plainText.isBlank()) return emptyList()
        return plainText.lines()
            .map { decodeHtmlEntities(it.trim()) }
            .filter { it.isNotEmpty() }
            .mapIndexed { index, text -> LyricsLine(timeMs = index.toLong(), text = text) }
    }

    private fun parseFractionMs(fracStr: String?): Long {
        if (fracStr.isNullOrEmpty()) return 0L
        return when (fracStr.length) {
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
    }

    private fun buildWordsDisplayText(words: List<LyricWord>): String {
        if (words.isEmpty()) return ""
        return buildString {
            words.forEachIndexed { idx, word ->
                if (idx > 0 && !word.appendToPrevious) append(' ')
                append(word.text)
            }
        }.trim()
    }

    private fun isParentheticalBackground(text: String): Boolean {
        val t = text.trim()
        return (t.startsWith("(") && t.endsWith(")") && t.length > 2) ||
            (t.startsWith("（") && t.endsWith("）") && t.length > 2)
    }

    private fun stripOuterParens(text: String): String {
        val t = text.trim()
        return when {
            t.startsWith("(") && t.endsWith(")") && t.length > 2 -> t.substring(1, t.length - 1).trim()
            t.startsWith("（") && t.endsWith("）") && t.length > 2 -> t.substring(1, t.length - 1).trim()
            else -> t
        }
    }

    internal fun decodeHtmlEntities(text: String): String {
        if ('&' !in text) return text
        return text
            .replace(Regex("&#x([0-9a-fA-F]+);")) { match ->
                val cp = match.groupValues[1].toIntOrNull(16)
                if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
            }
            .replace(Regex("&#(\\d+);")) { match ->
                val cp = match.groupValues[1].toIntOrNull(10)
                if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else match.value
            }
            .replace("&apos;", "'")
            .replace("&#039;", "'")
            .replace("&quot;", "\"")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
    }
}
