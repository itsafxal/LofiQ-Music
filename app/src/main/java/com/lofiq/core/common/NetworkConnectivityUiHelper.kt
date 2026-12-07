package com.lofiq.core.common

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File

/**
 * Helper to open the system Internet Connectivity panel or Wireless Settings cleanly
 * from Offline Action Dialogs and Offline Banners without crashing on restricted OEMs.
 */
object NetworkConnectivityUiHelper {
    fun openInternetSettings(context: Context): Boolean {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY))
            }
            add(Intent(Settings.ACTION_WIRELESS_SETTINGS))
            add(Intent(Settings.ACTION_WIFI_SETTINGS))
            add(Intent(Settings.ACTION_SETTINGS))
        }

        for (intent in candidates) {
            val resolved = runCatching {
                val launchIntent = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (launchIntent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(launchIntent)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (resolved) return true
        }
        return false
    }

    /**
     * Checks whether a local URI (`content://` or `file://` or raw file path) points to an accessible
     * non-empty local audio resource on device storage.
     */
    fun isReadableLocalUriOrFile(context: Context, candidate: String): Boolean {
        if (candidate.isBlank()) return false
        if (candidate.startsWith("http://", ignoreCase = true) ||
            candidate.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        return when {
            candidate.startsWith("content://") -> {
                runCatching {
                    val uri = Uri.parse(candidate)
                    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                        afd.length != 0L
                    } ?: false
                }.getOrDefault(false)
            }
            candidate.startsWith("file://") -> {
                val path = Uri.parse(candidate).path ?: return false
                val file = File(path)
                file.isFile && file.canRead() && file.length() > MIN_VALID_AUDIO_BYTES
            }
            else -> {
                val file = File(candidate)
                file.isFile && file.canRead() && file.length() > MIN_VALID_AUDIO_BYTES
            }
        }
    }

    const val MIN_VALID_AUDIO_BYTES = 10_000L
}
