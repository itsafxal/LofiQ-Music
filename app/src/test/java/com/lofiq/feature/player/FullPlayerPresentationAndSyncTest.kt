package com.lofiq.feature.player

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FullPlayerPresentationAndSyncTest {

    @Test
    fun `presentation state switches deterministically between normal player, queue, and lyrics`() {
        var state = FullPlayerPresentationState()
        assertEquals(FullPlayerContentMode.NORMAL_PLAYER, state.mode)
        assertTrue(state.shouldShowLowerControls)
        assertFalse(state.isOverlayContentActive)

        // Open compact queue -> lower controls stay visible
        state = state.toggleQueue()
        assertEquals(FullPlayerContentMode.QUEUE, state.mode)
        assertFalse(state.isExpanded)
        assertTrue(state.shouldShowLowerControls)
        assertTrue(state.isOverlayContentActive)

        // Expand queue -> lower controls collapse
        state = state.expandContent()
        assertTrue(state.isExpanded)
        assertFalse(state.shouldShowLowerControls)

        // Direct switch Queue -> Lyrics resets expansion cleanly to compact Lyrics
        state = state.openLyrics()
        assertEquals(FullPlayerContentMode.LYRICS, state.mode)
        assertFalse(state.isExpanded)
        assertTrue(state.shouldShowLowerControls)

        // Toggle active Lyrics closes back to normal player
        state = state.toggleLyrics()
        assertEquals(FullPlayerContentMode.NORMAL_PLAYER, state.mode)
        assertFalse(state.isOverlayContentActive)
    }

    @Test
    fun `immersive scroll connection ignores programmatic scroll and drag-reorder interactions`() {
        var isExpanded = false
        var isAtTop = true
        var isBusy = false
        var expandCalls = 0
        var collapseCalls = 0

        val conn = createImmersiveScrollConnection(
            isImmersiveMode = true,
            isExpandedProvider = { isExpanded },
            isAtTopBoundaryProvider = { isAtTop },
            isInteractionBusyProvider = { isBusy },
            expandThresholdPx = 100f,
            collapseThresholdPx = 120f,
            onExpand = {
                isExpanded = true
                expandCalls++
            },
            onCollapseToCompact = {
                isExpanded = false
                collapseCalls++
            }
        )

        // Programmatic SideEffect (e.g. Lyrics auto-follow) never expands even with large delta
        conn.onPreScroll(Offset(0f, -500f), NestedScrollSource.SideEffect)
        assertFalse(isExpanded)
        assertEquals(0, expandCalls)

        // Active queue drag-to-reorder ignores scroll expansion
        isBusy = true
        conn.onPreScroll(Offset(0f, -300f), NestedScrollSource.UserInput)
        assertFalse(isExpanded)
        isBusy = false

        // Genuine user upward scroll past threshold expands content
        conn.onPreScroll(Offset(0f, -60f), NestedScrollSource.UserInput)
        conn.onPreScroll(Offset(0f, -60f), NestedScrollSource.UserInput)
        assertTrue(isExpanded)
        assertEquals(1, expandCalls)

        // Scrolling down while NOT at top boundary never accidentally collapses back to compact
        isAtTop = false
        conn.onPreScroll(Offset(0f, 300f), NestedScrollSource.UserInput)
        assertTrue(isExpanded)
        assertEquals(0, collapseCalls)

        // At top boundary, intentional downward drag past threshold collapses back to compact
        isAtTop = true
        conn.onPreScroll(Offset(0f, 70f), NestedScrollSource.UserInput)
        conn.onPreScroll(Offset(0f, 70f), NestedScrollSource.UserInput)
        assertFalse(isExpanded)
        assertEquals(1, collapseCalls)
    }

    @Test
    fun `FullPlayerSheet removes redundant top drag pill and uses unified insets plus immersive content modes`() {
        val candidates = listOf(
            File("src/main/java/com/lofiq"),
            File("app/src/main/java/com/lofiq")
        )
        val root = candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main/java/com/lofiq")

        val fullPlayer = File(root, "feature/player/FullPlayerSheet.kt").readText()
        assertFalse(
            "FullPlayerSheet must remove the redundant top horizontal drag pill indicator",
            fullPlayer.contains("Top drag/collapse pill indicator") || fullPlayer.contains(".width(36.dp)")
        )
        assertTrue(
            "FullPlayerSheet must respect statusBars and displayCutout insets",
            fullPlayer.contains("WindowInsets.statusBars") && fullPlayer.contains("WindowInsets.displayCutout")
        )
        assertTrue(
            "FullPlayerSheet must host integrated QueueContent and SyncedLyricsContent modes",
            fullPlayer.contains("QueueContent(") && fullPlayer.contains("SyncedLyricsContent(")
        )
        assertTrue(
            "FullPlayerSheet must gate root swipe gestures when Queue or Lyrics mode is active",
            fullPlayer.contains("allowRootSwipeGestures")
        )
    }
}
