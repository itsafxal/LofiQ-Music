package com.lofiq.performance

import com.lofiq.ui.navigation.AdaptiveScrollTracker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Permanent automated architectural and rendering performance guardrails.
 * Prevents high-frequency root recompositions, banned expensive glass shapes,
 * duplicate ambient GPU passes, and micro-jitter navigation thrashing.
 */
class PerformanceRegressionInvariantTest {

    private fun resolveMainKotlinRoot(): File {
        val candidates = listOf(
            File("src/main/java/com/lofiq"),
            File("app/src/main/java/com/lofiq")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main/java/com/lofiq from ${File(".").absolutePath}")
    }

    @Test
    fun `core feed and queue models carry Compose Immutable annotation`() {
        // @Immutable has BINARY retention, so inspect Song.kt declarations directly
        val songKt = File(resolveMainKotlinRoot(), "core/model/Song.kt").readText()
        val requiredModels = listOf("Song", "Artist", "Album", "Playlist", "QueueItem")
        requiredModels.forEach { modelName ->
            val pattern = Regex("@Immutable\\s+(?:@Serializable\\s+)?data class $modelName\\b")
            assertTrue(
                "$modelName in core/model/Song.kt must remain annotated with @Immutable to keep scrolling LazyRows skippable",
                pattern.containsMatchIn(songKt)
            )
        }
    }

    @Test
    fun `root screens never collect high-frequency 200ms playerState or playbackProgress`() {
        val root = resolveMainKotlinRoot()
        val homeScreen = File(root, "feature/home/HomeScreen.kt").readText()
        val mainScreen = File(root, "ui/navigation/MainScreen.kt").readText()

        assertFalse(
            "HomeScreen must not collect playerState directly (breaks 60/120fps during playback)",
            homeScreen.contains(".playerState.collectAsState")
        )
        assertFalse(
            "HomeScreen must not collect 200ms playbackProgress directly",
            homeScreen.contains(".playbackProgress.collectAsState")
        )
        assertFalse(
            "MainScreen root must not collect playerState directly",
            mainScreen.contains(".playerState.collectAsState")
        )
        assertFalse(
            "MainScreen root must not collect 200ms playbackProgress directly",
            mainScreen.contains(".playbackProgress.collectAsState")
        )
        assertTrue(
            "MainScreen must keep AdaptiveBottomControlsOverlay isolated from MainScreen NavHost composition",
            mainScreen.contains("private fun AdaptiveBottomControlsOverlay(")
        )
    }

    @Test
    fun `banned expensive SquircleShape and OrganicGlassShape remain absent from codebase`() {
        val root = resolveMainKotlinRoot()
        val uiFiles = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()

        uiFiles.forEach { file ->
            val content = file.readText()
            assertFalse(
                "SquircleShape is banned for performance reasons in ${file.name}",
                content.contains("SquircleShape")
            )
            assertFalse(
                "OrganicGlassShape is banned for performance reasons in ${file.name}",
                content.contains("OrganicGlassShape")
            )
        }
    }

    @Test
    fun `ambient atmosphere uses single consolidated Canvas pass and AudioPipelineBadge avoids composition glow thrashing`() {
        val root = resolveMainKotlinRoot()
        val atmosphere = File(root, "ui/components/AmbientAppAtmosphere.kt").readText()
        val canvasCount = Regex("\\bCanvas\\s*\\(").findAll(atmosphere).count()
        assertTrue(
            "AmbientAppAtmosphere must use at most 1 consolidated Canvas draw pass (found $canvasCount)",
            canvasCount <= 1
        )

        val badge = File(root, "feature/player/pipeline/AudioPipelineBadge.kt").readText()
        assertFalse(
            "AudioPipelineBadge must read breathing glow in Draw phase (drawBehind/Canvas), not .border(1.dp, borderBrush)",
            badge.contains(".border(1.dp, borderBrush")
        )
    }

    @Test
    fun `adaptive scroll tracker ignores horizontal carousels and micro-jitter reversals`() {
        val tracker = AdaptiveScrollTracker(
            collapseThresholdPx = 56f,
            expandThresholdPx = 42f
        )

        // Horizontal carousel swipes must never collapse bottom navigation
        repeat(25) {
            tracker.onVerticalScroll(deltaX = -32f, deltaY = -8f, isCompactLocked = false)
        }
        assertTrue(tracker.scrollPreferenceExpanded)

        // Sub-threshold vertical micro-jitter reversals must not oscillate state
        repeat(20) { i ->
            val dy = if (i % 2 == 0) -12f else 10f
            tracker.onVerticalScroll(deltaX = 0f, deltaY = dy, isCompactLocked = false)
        }
        assertTrue(tracker.scrollPreferenceExpanded)

        // Clear downward scroll past threshold collapses smoothly
        tracker.onVerticalScroll(deltaX = 0f, deltaY = -64f, isCompactLocked = false)
        assertFalse(tracker.scrollPreferenceExpanded)
    }

    @Test
    fun `home shelves remain Immutable and HomeScreen avoids scroll-frame bounds state mutations or idle blur`() {
        val root = resolveMainKotlinRoot()
        val homeViewModel = File(root, "feature/home/HomeViewModel.kt").readText()
        val homeScreen = File(root, "feature/home/HomeScreen.kt").readText()
        val mainScreen = File(root, "ui/navigation/MainScreen.kt").readText()

        assertTrue(
            "HomeShelf must be annotated with @Immutable to keep LazyRow shelves Compose-skippable",
            Regex("@Immutable\\s+data class HomeShelf\\b").containsMatchIn(homeViewModel)
        )
        assertTrue(
            "HomeUiState must be annotated with @Immutable",
            Regex("@Immutable\\s+data class HomeUiState\\b").containsMatchIn(homeViewModel)
        )
        assertFalse(
            "HomeScreen must not write Compose mutableState bounds on every scroll frame via profileIconBoundsInRoot/rootBoundsInRoot",
            homeScreen.contains("profileIconBoundsInRoot =") || homeScreen.contains("rootBoundsInRoot =")
        )
        assertTrue(
            "HomeScreen must isolate backdrop blur inside HomeMenuBlurContainer when menu transition is active",
            homeScreen.contains("private fun HomeMenuBlurContainer(")
        )
        assertTrue(
            "HomeScreen shelves must accept primitive currentSongId rather than whole currentSong objects",
            homeScreen.contains("private fun HomeCarouselShelf(\n    shelf: HomeShelf,\n    currentSongId: String?,") ||
                Regex("private fun HomeCarouselShelf\\([^)]*currentSongId: String\\?").containsMatchIn(homeScreen)
        )
        assertTrue(
            "MainScreen must project SettingsUiState to visual-only state with distinctUntilChanged",
            mainScreen.contains("MainVisualSettings") && mainScreen.contains(".distinctUntilChanged()")
        )
    }

    @Test
    fun `queue sheet and lyrics views isolate high-frequency ticks and draw-phase drag transforms`() {
        val root = resolveMainKotlinRoot()
        val queueSheet = File(root, "feature/queue/QueueSheet.kt").readText()
        val lyricsView = File(root, "feature/lyrics/LyricsView.kt").readText()
        val fullPlayer = File(root, "feature/player/FullPlayerSheet.kt").readText()

        assertTrue(
            "QueueSheet must isolate structural state from 5s position ticks via distinctUntilChanged",
            queueSheet.contains("QueueSheetStateSnapshot") && queueSheet.contains(".distinctUntilChanged()")
        )
        assertTrue(
            "QueueSheet must compute drag translation inside graphicsLayer via lambda provider",
            queueSheet.contains("dragOffsetProvider: () -> Float")
        )
        assertFalse(
            "LyricsView SyncedLyricsBody must not collect 200ms playbackProgress in top-level composition scope",
            lyricsView.contains("val playbackProgress by playbackEngine.playbackProgress.collectAsStateWithLifecycle()")
        )
        assertTrue(
            "LyricsView must compute distinct active line and word highlight state changes",
            lyricsView.contains("if (resolved != activeIndex)") && lyricsView.contains("computeWordHighlightState")
        )
        assertTrue(
            "FullPlayerSheet must pause underlying seekbar/badge/lyric tickers when covered by modal sheets",
            fullPlayer.contains("hasModalOverlay") && fullPlayer.contains("isObscured = hasModalOverlay")
        )
    }

    @Test
    fun `file_paths xml exposes shared_lyrics cache root used by LyricsShareCardHelper`() {
        val root = resolveMainKotlinRoot()
        val filePathsXml = listOf(
            File("src/main/res/xml/file_paths.xml"),
            File("app/src/main/res/xml/file_paths.xml")
        ).firstOrNull { it.isFile }
            ?: error("file_paths.xml must exist under app/src/main/res/xml")

        val helperSource = File(root, "data/lyrics/share/LyricsShareCardHelper.kt").readText()
        assertTrue(
            "LyricsShareCardHelper must continue writing cards under cacheDir/shared_lyrics",
            helperSource.contains("\"shared_lyrics\"")
        )

        val xmlText = filePathsXml.readText()
        assertTrue(
            "file_paths.xml must expose <cache-path ... path=\"shared_lyrics\" /> for FileProvider",
            Regex("<cache-path\\b[^>]*path\\s*=\\s*\"shared_lyrics\"").containsMatchIn(xmlText)
        )
    }
}
