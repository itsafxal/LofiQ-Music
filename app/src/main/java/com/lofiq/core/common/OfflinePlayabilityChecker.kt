package com.lofiq.core.common

import android.content.Context
import android.os.Environment
import com.lofiq.core.model.Song
import com.lofiq.data.download.AudioContainerIntegrityValidator
import java.io.File

/**
 * Authoritative verifier determining whether a track has genuine, verified offline audio
 * present on the device (downloaded M4A/MP3/WebM/Ogg/FLAC or local device library track).
 *
 * CRITICAL INVARIANT:
 * Cached artwork, Room catalog rows, Recent Search metadata, and expired streaming URLs
 * (`http://` / `https://`) must NEVER be treated as offline-playable.
 */
object OfflinePlayabilityChecker {

    private const val MIN_AUDIO_BYTES = NetworkConnectivityUiHelper.MIN_VALID_AUDIO_BYTES

    /**
     * Pure storage-independent check usable in JVM unit tests and fast filters
     * when candidate file paths are known directly on the [Song] or supplied via [fileValidator].
     */
    fun hasVerifiedOfflineSource(
        song: Song,
        isLocalPathReadable: (String) -> Boolean
    ): Boolean {
        if (song.providerId == "local" || song.id.startsWith("content://") || song.id.startsWith("file://")) {
            val idPlayable = !song.id.startsWith("http", ignoreCase = true) && isLocalPathReadable(song.id)
            if (idPlayable) return true
            val urlPlayable = song.sourceUrl.isNotBlank() && isLocalPathReadable(song.sourceUrl)
            if (urlPlayable) return true
        }

        if (song.providerId == "local_download" || song.sourceUrl.isNotBlank()) {
            if (isLocalPathReadable(song.sourceUrl)) return true
        }

        return false
    }

    /**
     * Full Android verification checking the song's recorded URI/path across SAF content URIs,
     * public `Music/LofiQ`, and app-private downloads for all supported audio containers.
     */
    fun isSongPlayableOffline(context: Context, song: Song): Boolean {
        val validator: (String) -> Boolean = { candidate ->
            NetworkConnectivityUiHelper.isReadableLocalUriOrFile(context, candidate)
        }
        if (hasVerifiedOfflineSource(song, validator)) {
            return true
        }

        val cleanTitle = song.title.replace(Regex("""[\\/:*?"<>|]"""), "_").replace(Regex("""\s+"""), " ").trim()
        val cleanArtist = song.artist.replace(Regex("""[\\/:*?"<>|]"""), "_").replace(Regex("""\s+"""), " ").trim()
        val sanitizedId = song.id.replace(Regex("""[^a-zA-Z0-9_-]"""), "_")
        val baseName = if (cleanTitle.isNotBlank() && cleanArtist.isNotBlank()) "$cleanTitle - $cleanArtist" else sanitizedId

        val dirs = listOfNotNull(
            runCatching { File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "LofiQ") }.getOrNull(),
            File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "downloads"),
            File(context.getExternalFilesDir(null) ?: context.filesDir, "downloads")
        )

        for (dir in dirs) {
            for (ext in AudioContainerIntegrityValidator.SUPPORTED_EXTENSIONS) {
                val named = File(dir, "$baseName.$ext")
                if (named.isFile && named.length() > MIN_AUDIO_BYTES) return true
                val byId = File(dir, "$sanitizedId.$ext")
                if (byId.isFile && byId.length() > MIN_AUDIO_BYTES) return true
            }
        }
        return false
    }

    fun hasSupportedAudioExtension(fileNameOrPath: String): Boolean {
        val ext = fileNameOrPath.substringAfterLast('.', "").lowercase()
        return ext in AudioContainerIntegrityValidator.SUPPORTED_EXTENSIONS
    }

    fun isLocalOrDownloadedSongId(song: Song): Boolean {
        return NetworkErrorClassifier.isLocalTrackIdentifier(
            providerId = song.providerId,
            songId = song.id,
            sourceUrl = song.sourceUrl
        )
    }
}
