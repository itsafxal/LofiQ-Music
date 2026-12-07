package com.lofiq.core.security

import android.net.Uri

/**
 * Pure Kotlin URL / origin validator for authentication WebViews and outbound media auth headers.
 * Uses exact parsed URI scheme + host/subdomain rules (never substring contains checks).
 */
object AuthWebViewPolicy {

    private val GOOGLE_YT_AUTH_SUFFIXES = setOf(
        "accounts.google.com",
        "accounts.youtube.com",
        "music.youtube.com",
        "youtube.com",
        "myaccount.google.com",
        "consent.google.com",
        "consent.youtube.com",
        "gds.google.com",
        "accounts.google.co.in",
        "accounts.google.co.uk"
    )

    private val SPOTIFY_OFFSCREEN_SUFFIXES = setOf(
        "open.spotify.com",
        "accounts.spotify.com",
        "www.spotify.com",
        "spotify.com",
        "login.spotify.com"
    )

    private val SPOTIFY_INTERACTIVE_LOGIN_SUFFIXES = SPOTIFY_OFFSCREEN_SUFFIXES + setOf(
        "accounts.google.com",
        "appleid.apple.com",
        "m.facebook.com",
        "www.facebook.com"
    )

    private val YOUTUBE_PLAYBACK_AUTH_SUFFIXES = setOf(
        "youtube.com",
        "ytimg.com"
    )

    /**
     * Parses a URL safely and extracts normalized scheme, host, and absence of credentials (`userInfo`).
     * Works identically on Android (via [Uri]) and JVM unit tests when [Uri.parse] is mocked or fallback needed.
     */
    internal fun parseHttpsOrigin(url: String?): Pair<String, String>? {
        val raw = url?.trim().orEmpty()
        if (raw.isBlank()) return null
        val lower = raw.lowercase()
        if (!lower.startsWith("https://")) return null

        val authority = lower.removePrefix("https://")
            .substringBefore("/")
            .substringBefore("?")
            .substringBefore("#")

        // Reject userinfo spoofing (https://accounts.google.com@evil.com) or empty authority
        if (authority.isBlank() || authority.contains("@")) return null

        val host = if (authority.startsWith("[")) {
            // Reject raw IPv6 literals as auth hosts
            return null
        } else {
            authority.substringBefore(":")
        }

        if (host.isBlank() || host.contains("\\") || host.any { it.isWhitespace() || it.isISOControl() }) {
            return null
        }
        return "https" to host
    }

    fun isExactOrSubdomain(host: String, baseDomain: String): Boolean {
        val normalizedHost = host.trim().lowercase().trimEnd('.')
        val normalizedBase = baseDomain.trim().lowercase().trimEnd('.')
        if (normalizedHost.isBlank() || normalizedBase.isBlank()) return false
        return normalizedHost == normalizedBase || normalizedHost.endsWith(".$normalizedBase")
    }

    fun isAllowedYouTubeAuthUrl(url: String?): Boolean {
        val (_, host) = parseHttpsOrigin(url) ?: return false
        return GOOGLE_YT_AUTH_SUFFIXES.any { isExactOrSubdomain(host, it) }
    }

    fun isYouTubeMusicSessionUrl(url: String?): Boolean {
        val (_, host) = parseHttpsOrigin(url) ?: return false
        val isYtDomain = isExactOrSubdomain(host, "youtube.com")
        val isAccounts = isExactOrSubdomain(host, "accounts.youtube.com") || isExactOrSubdomain(host, "accounts.google.com")
        return isYtDomain && !isAccounts
    }

    fun isYouTubePlaybackAuthHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase()?.trimEnd('.') ?: return false
        if (normalized.isBlank()) return false
        return YOUTUBE_PLAYBACK_AUTH_SUFFIXES.any { isExactOrSubdomain(normalized, it) }
    }

    fun isAllowedSpotifyInteractiveUrl(url: String?): Boolean {
        val (_, host) = parseHttpsOrigin(url) ?: return false
        return SPOTIFY_INTERACTIVE_LOGIN_SUFFIXES.any { isExactOrSubdomain(host, it) }
    }

    fun isAllowedSpotifyTokenWebViewUrl(url: String?): Boolean {
        val (_, host) = parseHttpsOrigin(url) ?: return false
        return SPOTIFY_OFFSCREEN_SUFFIXES.any { isExactOrSubdomain(host, it) }
    }

    /**
     * Checks whether a scheme is explicitly banned from navigation / external launch in auth WebViews.
     */
    fun isDangerousOrDisallowedScheme(url: String?): Boolean {
        val raw = url?.trim()?.lowercase().orEmpty()
        if (raw.isBlank()) return true
        if (raw.startsWith("https://")) return false
        // Explicitly reject http://, file://, content://, intent://, market://, javascript:, data:, vbscript:, spotify:
        return true
    }

    /**
     * Sanitizes a remote URL before storing into Room (e.g., from Firestore cloud sync).
     * Never allows `file://`, `content://`, or local filesystem paths imported from remote cloud documents.
     */
    fun sanitizeRemoteSourceUrl(sourceUrl: String?): String {
        val raw = sourceUrl?.trim().orEmpty()
        if (raw.isBlank()) return ""
        return if (raw.startsWith("https://", ignoreCase = true) || raw.startsWith("http://", ignoreCase = true)) {
            raw
        } else {
            ""
        }
    }
}
