package com.lofiq.security

import com.lofiq.core.security.AuthWebViewPolicy
import com.lofiq.core.security.SecurityRedactor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AuthWebViewPolicyAndLoggingTest {

    private fun locateRepoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (!File(dir, "settings.gradle.kts").exists()) {
            val parent = dir.parentFile ?: break
            dir = parent
        }
        return dir
    }

    @Test
    fun `YouTube and Google auth origin policy allows official HTTPS hosts and blocks spoofed domains`() {
        assertTrue(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("https://accounts.google.com/AccountChooser"))
        assertTrue(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("https://music.youtube.com/"))
        assertTrue(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("https://www.youtube.com/signin"))

        // Spoofed / deceptive domains MUST fail
        assertFalse(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("https://accounts.google.com.evil.com/login"))
        assertFalse(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("https://evil-youtube.com/"))
        assertFalse(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("https://evilyoutube.com/"))
        assertFalse(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("https://accounts.google.com@attacker.example/"))
        assertFalse(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("http://music.youtube.com/"))
        assertFalse(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("file:///data/data/com.sargamify.app/files/secret"))
        assertFalse(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("javascript:alert(1)"))
        assertFalse(AuthWebViewPolicy.isAllowedYouTubeAuthUrl("intent://music.youtube.com/#Intent;end"))
    }

    @Test
    fun `Spotify token WebView strictly locks to Spotify origins and blocks third party URLs`() {
        assertTrue(AuthWebViewPolicy.isAllowedSpotifyTokenWebViewUrl("https://open.spotify.com/"))
        assertTrue(AuthWebViewPolicy.isAllowedSpotifyTokenWebViewUrl("https://accounts.spotify.com/authorize"))

        assertFalse(AuthWebViewPolicy.isAllowedSpotifyTokenWebViewUrl("https://accounts.spotify.com.attacker.com/"))
        assertFalse(AuthWebViewPolicy.isAllowedSpotifyTokenWebViewUrl("https://evilspotify.com/"))
        assertFalse(AuthWebViewPolicy.isAllowedSpotifyTokenWebViewUrl("http://open.spotify.com/"))
        assertFalse(AuthWebViewPolicy.isAllowedSpotifyTokenWebViewUrl("content://com.other.provider/data"))
        assertFalse(AuthWebViewPolicy.isAllowedSpotifyInteractiveUrl("intent://scan/#Intent;scheme=spotify;end"))
    }

    @Test
    fun `Playback auth header host matching rejects lookalike domains`() {
        assertTrue(AuthWebViewPolicy.isYouTubePlaybackAuthHost("music.youtube.com"))
        assertTrue(AuthWebViewPolicy.isYouTubePlaybackAuthHost("i.ytimg.com"))
        assertFalse(AuthWebViewPolicy.isYouTubePlaybackAuthHost("evil-youtube.com"))
        assertFalse(AuthWebViewPolicy.isYouTubePlaybackAuthHost("youtube.com.evil.net"))
        assertFalse(AuthWebViewPolicy.isYouTubePlaybackAuthHost("not-ytimg.com"))
    }

    @Test
    fun `SecurityRedactor masks cookies, tokens, headers, API keys, emails and UIDs`() {
        val dirty = "Authorization: SAPISIDHASH 1700000_abcdef Cookie: sp_dc=secret_cookie_value; SAPISID=xyz123; " +
            "url=https://music.youtube.com/youtubei/v1/browse?key=AIzaSySyntheticKey123&token=tok999 " +
            "email=afsal.user@gmail.com UID: 987654321abcdef"

        val clean = SecurityRedactor.redactForLog(dirty)

        assertFalse(clean.contains("secret_cookie_value"))
        assertFalse(clean.contains("xyz123"))
        assertFalse(clean.contains("1700000_abcdef"))
        assertFalse(clean.contains("AIzaSySyntheticKey123"))
        assertFalse(clean.contains("tok999"))
        assertFalse(clean.contains("afsal.user@gmail.com"))
        assertFalse(clean.contains("987654321abcdef"))
        assertTrue(clean.contains("[REDACTED]"))
    }

    @Test
    fun `security configuration, backup exclusions, TLS and release guardrails hold in source`() {
        val root = locateRepoRoot()

        val appModule = File(root, "app/src/main/java/com/lofiq/di/AppModule.kt").readText()
        assertTrue("HTTP logging must be gated behind BuildConfig.DEBUG", appModule.contains("if (BuildConfig.DEBUG)"))
        assertTrue(appModule.contains("redactHeader(\"Authorization\")"))
        assertTrue(appModule.contains("redactHeader(\"Cookie\")"))

        val netConfig = File(root, "app/src/main/res/xml/network_security_config.xml").readText()
        assertFalse("Cleartext traffic exceptions must be absent", netConfig.contains("cleartextTrafficPermitted=\"true\""))

        val kugou = File(root, "app/src/main/java/com/lofiq/data/lyrics/provider/KugouLyricsProvider.kt").readText()
        assertFalse("Kugou must not use cleartext HTTP", kugou.contains("http://krcs.kugou.com"))
        assertTrue("Kugou must use HTTPS", kugou.contains("https://krcs.kugou.com"))

        for (backupFile in listOf("app/src/main/res/xml/backup_rules.xml", "app/src/main/res/xml/data_extraction_rules.xml")) {
            val xml = File(root, backupFile).readText()
            assertTrue("$backupFile must exclude lofiq_secure_credentials", xml.contains("lofiq_secure_credentials.preferences_pb"))
            assertTrue("$backupFile must exclude lofiq_fcm_prefs", xml.contains("lofiq_fcm_prefs.xml"))
            assertTrue("$backupFile must exclude lofiq_search_history", xml.contains("lofiq_search_history.preferences_pb"))
            assertTrue("$backupFile must exclude lofiq_user_preferences", xml.contains("lofiq_user_preferences.preferences_pb"))
            assertTrue("$backupFile must exclude lofiq_music.db", xml.contains("lofiq_music.db"))
            assertTrue("$backupFile must exclude lofiq_crash_state", xml.contains("lofiq_crash_state.xml"))
        }

        val devScreen = File(root, "app/src/main/java/com/lofiq/feature/developer/DeveloperScreen.kt").readText()
        assertFalse("Hardcoded passcode dialog must be removed", devScreen.contains("6-digit PIN"))
        assertFalse("Admin diagnostics tap trigger must be removed", devScreen.contains("onNavigateToDiagnostics"))

        val manifest = File(root, "app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("FileProvider") && manifest.contains("android:exported=\"false\""))
        assertFalse(manifest.contains("FLAG_MUTABLE"))
    }
}
