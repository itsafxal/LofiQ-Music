package com.lofiq.data.lyrics.model

import androidx.compose.runtime.Immutable

enum class LyricsSyncType {
    WORD_SYNCED,
    LINE_SYNCED,
    PLAIN,
    NOT_FOUND
}

enum class LyricsLookupStatus {
    LOADED,
    MISMATCH_REJECTED,
    OFFLINE,
    ERROR,
    NOT_FOUND
}

@Immutable
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val appendToPrevious: Boolean = false
)

@Immutable
data class LyricsLine(
    val timeMs: Long,
    val text: String,
    val endTimeMs: Long = 0L,
    val words: List<LyricWord> = emptyList(),
    val translation: String? = null,
    val isBackgroundVocal: Boolean = false
) {
    val hasWordTiming: Boolean
        get() = words.isNotEmpty()

    val isRtl: Boolean
        get() = isRtlScriptText(text)
}

@Immutable
data class Lyrics(
    val songId: String,
    val lines: List<LyricsLine>,
    val syncType: LyricsSyncType,
    val source: String,
    val plainText: String? = null,
    val translation: String? = null,
    val canonicalKey: String = songId,
    val translationLanguage: String? = null,
    val translationSource: String? = null,
    val isTranslationMachineGenerated: Boolean = false,
    val language: String? = null,
    val isInstrumental: Boolean = false,
    val status: LyricsLookupStatus = if (syncType == LyricsSyncType.NOT_FOUND) LyricsLookupStatus.NOT_FOUND else LyricsLookupStatus.LOADED,
    val canShareExcerpt: Boolean = syncType != LyricsSyncType.NOT_FOUND && lines.isNotEmpty(),
    val fetchedAtMs: Long = System.currentTimeMillis()
) {
    val hasWordTiming: Boolean
        get() = syncType == LyricsSyncType.WORD_SYNCED && lines.any { it.words.isNotEmpty() }

    /**
     * Resolves the active lyric line index for [positionMs] adjusted by [offsetMs].
     * Never returns a stale negative playback timestamp or highlights unsynchronized lyrics.
     */
    fun resolveActiveLineIndex(positionMs: Long, offsetMs: Long = 0L): Int {
        if ((syncType != LyricsSyncType.LINE_SYNCED && syncType != LyricsSyncType.WORD_SYNCED) || lines.isEmpty()) {
            return -1
        }
        val adjustedPos = (positionMs + offsetMs).coerceAtLeast(0L)
        for (i in lines.indices.reversed()) {
            if (adjustedPos >= lines[i].timeMs) {
                return i
            }
        }
        return if (adjustedPos < lines.first().timeMs) 0 else -1
    }
}

data class LyricsResult(
    val lrcText: String? = null,
    val plainText: String? = null,
    val ttmlXml: String? = null,
    val source: String,
    val isSynced: Boolean = !lrcText.isNullOrBlank() || !ttmlXml.isNullOrBlank(),
    val isWordSynced: Boolean = false,
    val matchedTitle: String? = null,
    val matchedArtist: String? = null,
    val matchedAlbum: String? = null,
    val matchedDurationSec: Long? = null,
    val isInstrumental: Boolean = false,
    val language: String? = null,
    val canShareExcerpt: Boolean = true
)

internal fun isRtlScriptText(text: CharSequence?): Boolean {
    if (text.isNullOrBlank()) return false
    var rtl = 0
    var ltr = 0
    var firstStrong: Boolean? = null
    var i = 0
    while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        when (Character.getDirectionality(cp)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> {
                if (firstStrong == null) firstStrong = true
                rtl++
            }
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> {
                if (firstStrong == null) firstStrong = false
                ltr++
            }
        }
        i += Character.charCount(cp)
    }
    return firstStrong == true || (rtl > 0 && rtl >= ltr)
}
