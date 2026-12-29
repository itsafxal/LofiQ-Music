package com.lofiq.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveNavigationControllerTest {

    private fun newController(
        collapseThresholdPx: Float = 120f,
        expandThresholdPx: Float = 75f
    ) = AdaptiveNavigationController(
        collapseThresholdPx = collapseThresholdPx,
        expandThresholdPx = expandThresholdPx
    )

    @Test
    fun `home opens in expanded mode and collapses on downward vertical scroll past threshold`() {
        val controller = newController()
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)

        // Sub-threshold downward scroll should not collapse yet
        controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = -50f, isCompactLocked = false)
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)

        // Exceeding collapse threshold transitions cleanly to COMPACT
        controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = -80f, isCompactLocked = false)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)
    }

    @Test
    fun `upward scroll or reaching primary top restores expanded mode`() {
        val controller = newController()
        controller.scrollTracker.collapse()
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)

        // Sub-threshold upward nudge must not flicker back to EXPANDED
        controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = 20f, isCompactLocked = false)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)

        // Reversing down cancels upward accumulator (hysteresis)
        controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = -10f, isCompactLocked = false)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)

        // Intentional upward scroll past threshold restores EXPANDED
        controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = 80f, isCompactLocked = false)
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)

        // Reaching top after fast fling restores EXPANDED
        controller.scrollTracker.collapse()
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)
        controller.onReachedPrimaryTop()
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)
    }

    @Test
    fun `horizontal carousel scrolling never collapses expanded navigation`() {
        val controller = newController()
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)

        // Predominantly horizontal drags with slight vertical wobble must be ignored
        repeat(10) {
            controller.scrollTracker.onVerticalScroll(deltaX = -90f, deltaY = -20f, isCompactLocked = false)
        }
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)
    }

    @Test
    fun `compact Home action expands in-place on Home and emits return signal from other screens`() {
        val controller = newController()
        controller.scrollTracker.collapse()
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)

        val beforeSignal = controller.homeReturnSignal
        controller.notifyReturnHomeRequested()
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)
        assertEquals(beforeSignal + 1, controller.homeReturnSignal)
    }

    @Test
    fun `settings and secondary routes remain permanently compact even when scrolling upward`() {
        val controller = newController()

        listOf(
            "settings",
            "developer",
            "seekbar_style",
            "app_icon_theme",
            "equalizer",
            "local_music",
            "explore"
        ).forEach { route ->
            controller.updateEnvironment(route = route, fullPlayerVisible = false, imeVisible = false)
            assertTrue("Route $route must lock compact mode", controller.isCompactLocked)
            assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)

            controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = 300f, isCompactLocked = controller.isCompactLocked)
            controller.scrollTracker.onOverscrollTop(availableY = 100f, isCompactLocked = controller.isCompactLocked)
            assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)
        }

        // Navigating back to Home restores scroll-adaptive expanded navigation
        controller.updateEnvironment(route = NavScreen.HOME.route, fullPlayerVisible = false, imeVisible = false)
        assertFalse(controller.isCompactLocked)
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)
    }

    @Test
    fun `inline detail overlays lock compact mode on primary tabs and restore on release`() {
        val controller = newController()
        controller.updateEnvironment(route = NavScreen.LIBRARY.route, fullPlayerVisible = false, imeVisible = false)
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)

        controller.acquireCompactLock("library_detail")
        assertTrue(controller.isCompactLocked)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)

        // Upward scroll inside secondary detail screen does not expand 3-tab bar
        controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = 200f, isCompactLocked = controller.isCompactLocked)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)

        // Releasing inline detail restores Library expanded state
        controller.releaseCompactLock("library_detail")
        assertFalse(controller.isCompactLocked)
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)
    }

    @Test
    fun `full player or visible IME keyboard forces HIDDEN without losing scroll preference`() {
        val controller = newController()
        controller.updateEnvironment(route = NavScreen.SEARCH.route, fullPlayerVisible = false, imeVisible = true)
        assertEquals(AdaptiveNavMode.HIDDEN, controller.currentMode)

        controller.updateEnvironment(route = NavScreen.SEARCH.route, fullPlayerVisible = false, imeVisible = false)
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)

        // Collapse on Search, then open Full Player -> HIDDEN -> dismiss Full Player -> still COMPACT
        controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = -200f, isCompactLocked = false)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)

        controller.updateEnvironment(route = NavScreen.SEARCH.route, fullPlayerVisible = true, imeVisible = false)
        assertEquals(AdaptiveNavMode.HIDDEN, controller.currentMode)

        controller.updateEnvironment(route = NavScreen.SEARCH.route, fullPlayerVisible = false, imeVisible = false)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)
    }

    @Test
    fun `search query routes are treated as primary scroll-adaptive destinations`() {
        assertTrue(isPrimaryAdaptiveRoute(NavScreen.HOME.route))
        assertTrue(isPrimaryAdaptiveRoute(NavScreen.LIBRARY.route))
        assertTrue(isPrimaryAdaptiveRoute(NavScreen.SEARCH.route))
        assertTrue(isPrimaryAdaptiveRoute("search_query/{query}"))
        assertFalse(isPrimaryAdaptiveRoute("settings"))
        assertFalse(isPrimaryAdaptiveRoute("equalizer"))
    }

    @Test
    fun `compact circular button shows Library for Library child screens and Home elsewhere`() {
        val controller = newController()

        // Home, Search, Settings, and Library main screen (unlocked) keep Home target
        controller.updateEnvironment(route = NavScreen.HOME.route, fullPlayerVisible = false, imeVisible = false)
        assertEquals(NavScreen.HOME, controller.compactNavTarget)

        controller.updateEnvironment(route = NavScreen.LIBRARY.route, fullPlayerVisible = false, imeVisible = false)
        assertEquals(NavScreen.HOME, controller.compactNavTarget)

        // Library child screens (Liked Songs, Downloads, Playlists, Playlist details) acquire "library_detail"
        controller.acquireCompactLock("library_detail")
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)
        assertEquals(NavScreen.LIBRARY, controller.compactNavTarget)

        // Tapping compact Library button emits libraryReturnSignal and restores EXPANDED
        val beforeHomeSignal = controller.homeReturnSignal
        val beforeLibSignal = controller.libraryReturnSignal
        controller.notifyReturnLibraryRequested()
        assertEquals(beforeHomeSignal, controller.homeReturnSignal)
        assertEquals(beforeLibSignal + 1, controller.libraryReturnSignal)

        controller.releaseCompactLock("library_detail")
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)
        assertEquals(NavScreen.HOME, controller.compactNavTarget)

        // Dedicated Local Music route shows contextual compact Library button
        controller.updateEnvironment(route = "local_music", fullPlayerVisible = false, imeVisible = false)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)
        assertEquals(NavScreen.LIBRARY, controller.compactNavTarget)

        // Settings and unrelated secondary routes keep circular Home button
        controller.updateEnvironment(route = "settings", fullPlayerVisible = false, imeVisible = false)
        assertEquals(AdaptiveNavMode.COMPACT, controller.currentMode)
        assertEquals(NavScreen.HOME, controller.compactNavTarget)
    }

    @Test
    fun `compact miniplayer width accounts symmetrically for left button and right circular search button`() {
        // On a 390dp viewport with 16dp horizontal padding (totalWidth = 358dp):
        // 358 - (64 * 2) - (10 * 2) = 210dp
        assertEquals(210f, computeCompactMiniPlayerWidthDp(totalWidthDp = 358f), 0.01f)
        // Minimum clamp protects ultra-narrow viewports
        assertEquals(136f, computeCompactMiniPlayerWidthDp(totalWidthDp = 240f), 0.01f)
    }

    @Test
    fun `search focus signal increments independently when tapping circular Search while on Search`() {
        val controller = newController()
        controller.updateEnvironment(route = NavScreen.SEARCH.route, fullPlayerVisible = false, imeVisible = false)
        val initialFocusSignal = controller.searchFocusSignal
        val initialHomeSignal = controller.homeReturnSignal
        val initialLibSignal = controller.libraryReturnSignal

        controller.notifySearchFocusRequested()

        assertEquals(initialFocusSignal + 1, controller.searchFocusSignal)
        assertEquals(initialHomeSignal, controller.homeReturnSignal)
        assertEquals(initialLibSignal, controller.libraryReturnSignal)
    }

    @Test
    fun `TV mode preserves expanded primary navigation during vertical D-pad scrolling`() {
        val controller = newController()
        controller.updateTvMode(true)
        controller.updateEnvironment(route = NavScreen.HOME.route, fullPlayerVisible = false, imeVisible = false)

        // Downward scroll past collapse threshold must keep EXPANDED on TV so D-pad tabs remain reachable
        controller.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = -120f, isCompactLocked = controller.isCompactLocked)
        assertEquals(AdaptiveNavMode.EXPANDED, controller.currentMode)

        // FullPlayer still hides bottom controls on TV
        controller.updateEnvironment(route = NavScreen.HOME.route, fullPlayerVisible = true, imeVisible = false)
        assertEquals(AdaptiveNavMode.HIDDEN, controller.currentMode)
    }
}
