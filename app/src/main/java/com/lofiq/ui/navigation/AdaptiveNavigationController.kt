package com.lofiq.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Presentation states for LofiQ's shared adaptive floating bottom navigation + MiniPlayer.
 */
enum class AdaptiveNavMode {
    /** Full 3-tab Liquid Glass capsule (Home | Library | Search) with MiniPlayer stacked above it. */
    EXPANDED,

    /** Single circular Liquid Glass Home button on bottom-left with compact MiniPlayer capsule beside it. */
    COMPACT,

    /** Intentionally hidden (Full Player overlay, soft keyboard visible, etc.). */
    HIDDEN
}

/**
 * Pure Kotlin scroll-direction hysteresis engine.
 * Tracks vertical scroll deltas, ignores horizontal-dominant gestures, prevents micro-jitter flickering,
 * and respects locked compact routes (Settings & secondary screens).
 */
class AdaptiveScrollTracker(
    private val collapseThresholdPx: Float,
    private val expandThresholdPx: Float,
    private val overscrollExpandThresholdPx: Float = 18f
) {
    var scrollPreferenceExpanded by mutableStateOf(true)
        private set

    private var accumulatedDownPx = 0f
    private var accumulatedUpPx = 0f

    fun onVerticalScroll(deltaX: Float, deltaY: Float, isCompactLocked: Boolean) {
        if (isCompactLocked) return
        if (abs(deltaY) <= 0.25f) return
        // Ignore horizontal carousel / pager gestures
        if (abs(deltaX) > 0.5f && abs(deltaY) <= abs(deltaX) * 1.15f) return

        if (deltaY < 0f) {
            // Finger moving upward -> scrolling downward toward later content
            accumulatedUpPx = 0f
            accumulatedDownPx += -deltaY
            if (scrollPreferenceExpanded && accumulatedDownPx >= collapseThresholdPx) {
                scrollPreferenceExpanded = false
                accumulatedDownPx = 0f
            }
        } else {
            // Finger moving downward -> scrolling upward toward earlier content
            accumulatedDownPx = 0f
            accumulatedUpPx += deltaY
            if (!scrollPreferenceExpanded && accumulatedUpPx >= expandThresholdPx) {
                scrollPreferenceExpanded = true
                accumulatedUpPx = 0f
            }
        }
    }

    fun onOverscrollTop(availableY: Float, isCompactLocked: Boolean) {
        if (isCompactLocked) return
        if (availableY >= overscrollExpandThresholdPx && !scrollPreferenceExpanded) {
            expand()
        }
    }

    fun onReachedTop(isCompactLocked: Boolean) {
        if (isCompactLocked) return
        if (!scrollPreferenceExpanded) {
            expand()
        }
    }

    fun expand() {
        scrollPreferenceExpanded = true
        accumulatedDownPx = 0f
        accumulatedUpPx = 0f
    }

    fun collapse() {
        scrollPreferenceExpanded = false
        accumulatedDownPx = 0f
        accumulatedUpPx = 0f
    }

    fun resetAccumulators() {
        accumulatedDownPx = 0f
        accumulatedUpPx = 0f
    }
}

private val PRIMARY_ADAPTIVE_ROUTES = setOf(
    NavScreen.HOME.route,
    NavScreen.LIBRARY.route,
    NavScreen.SEARCH.route
)

internal fun isPrimaryAdaptiveRoute(route: String): Boolean {
    if (route in PRIMARY_ADAPTIVE_ROUTES) return true
    return route.startsWith("search_query")
}

internal fun resolveCompactNavTarget(
    route: String,
    compactLockKeys: Collection<String>
): NavScreen {
    return if (route == "local_music" || (route == NavScreen.LIBRARY.route && "library_detail" in compactLockKeys)) {
        NavScreen.LIBRARY
    } else {
        NavScreen.HOME
    }
}

internal fun computeCompactMiniPlayerWidthDp(
    totalWidthDp: Float,
    buttonSizeDp: Float = 64f,
    gapDp: Float = 10f
): Float = (totalWidthDp - (buttonSizeDp * 2f) - (gapDp * 2f)).coerceAtLeast(136f)

internal fun resolveEffectiveNavMode(
    route: String,
    isFullPlayerVisible: Boolean,
    isImeVisible: Boolean,
    hasCompactOverride: Boolean,
    scrollPreferenceExpanded: Boolean
): AdaptiveNavMode {
    if (isFullPlayerVisible || isImeVisible) {
        return AdaptiveNavMode.HIDDEN
    }
    if (!isPrimaryAdaptiveRoute(route) || hasCompactOverride) {
        return AdaptiveNavMode.COMPACT
    }
    return if (scrollPreferenceExpanded) AdaptiveNavMode.EXPANDED else AdaptiveNavMode.COMPACT
}

/**
 * Shared application-wide controller coordinating scroll-driven collapse/expansion,
 * route-level compact locks (Settings & secondary pages), and compact Home button actions.
 */
@Stable
class AdaptiveNavigationController(
    collapseThresholdPx: Float,
    expandThresholdPx: Float
) {
    val scrollTracker = AdaptiveScrollTracker(
        collapseThresholdPx = collapseThresholdPx,
        expandThresholdPx = expandThresholdPx
    )

    var currentRoute by mutableStateOf(NavScreen.HOME.route)
        private set

    var isFullPlayerVisible by mutableStateOf(false)
        private set

    var isImeVisible by mutableStateOf(false)
        private set

    var isTvMode by mutableStateOf(false)
        private set

    private val compactOverrideKeys = mutableStateListOf<String>()

    /** Incremented when compact Home button requests clearing inline secondary overlays and returning Home. */
    var homeReturnSignal by mutableIntStateOf(0)
        private set

    /** Incremented when Home tab or compact Home button is double-tapped while on HomeScreen root. */
    var homeDoubleTapRefreshSignal by mutableIntStateOf(0)
        private set

    private var lastHomeRootTapMs: Long = 0L

    /** Incremented when contextual compact Library button requests returning to the Library main screen. */
    var libraryReturnSignal by mutableIntStateOf(0)
        private set

    /** Incremented when compact Search button is tapped while already on Search to focus input. */
    var searchFocusSignal by mutableIntStateOf(0)
        private set

    val hasCompactOverride: Boolean
        get() = compactOverrideKeys.isNotEmpty()

    val compactNavTarget: NavScreen
        get() = resolveCompactNavTarget(currentRoute, compactOverrideKeys)

    fun hasCompactLock(key: String): Boolean = compactOverrideKeys.contains(key)

    val isCompactLocked: Boolean
        get() = isTvMode || !isPrimaryAdaptiveRoute(currentRoute) || hasCompactOverride

    val currentMode: AdaptiveNavMode
        get() = resolveEffectiveNavMode(
            route = currentRoute,
            isFullPlayerVisible = isFullPlayerVisible,
            isImeVisible = isImeVisible,
            hasCompactOverride = hasCompactOverride,
            scrollPreferenceExpanded = if (isTvMode) true else scrollTracker.scrollPreferenceExpanded
        )

    fun updateTvMode(enabled: Boolean) {
        if (isTvMode != enabled) {
            isTvMode = enabled
            if (enabled) {
                scrollTracker.expand()
            }
        }
    }

    fun updateEnvironment(
        route: String,
        fullPlayerVisible: Boolean,
        imeVisible: Boolean
    ) {
        val routeChanged = route != currentRoute
        currentRoute = route
        isFullPlayerVisible = fullPlayerVisible
        isImeVisible = imeVisible
        if (routeChanged) {
            scrollTracker.resetAccumulators()
            if (isPrimaryAdaptiveRoute(route) && !hasCompactOverride) {
                scrollTracker.expand()
            }
        }
    }

    fun acquireCompactLock(key: String) {
        if (!compactOverrideKeys.contains(key)) {
            compactOverrideKeys.add(key)
        }
        scrollTracker.resetAccumulators()
    }

    fun releaseCompactLock(key: String) {
        compactOverrideKeys.remove(key)
        if (!isCompactLocked) {
            scrollTracker.expand()
        }
    }

    fun expandFromUserAction() {
        scrollTracker.expand()
    }

    fun onReachedPrimaryTop() {
        scrollTracker.onReachedTop(isCompactLocked = isCompactLocked)
    }

    fun notifyReturnHomeRequested() {
        homeReturnSignal += 1
        scrollTracker.expand()
    }

    enum class HomeTapOutcome {
        NAVIGATED_HOME,
        SINGLE_TAP_AT_HOME,
        DOUBLE_TAP_REFRESH
    }

    /**
     * Unified handler for both the expanded bottom Home tab and the compact circular Home button.
     * Single-tap returns Home / expands the nav bar; a second tap within [DOUBLE_TAP_WINDOW_MS]
     * while already on the root HomeScreen triggers a smooth scroll-to-top and controlled refresh.
     */
    fun onHomeButtonActivated(
        isCurrentlyOnHomeRoot: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): HomeTapOutcome {
        if (!isCurrentlyOnHomeRoot) {
            lastHomeRootTapMs = 0L
            notifyReturnHomeRequested()
            return HomeTapOutcome.NAVIGATED_HOME
        }

        scrollTracker.expand()
        val elapsed = nowMs - lastHomeRootTapMs
        return if (lastHomeRootTapMs > 0L && elapsed in 0L..DOUBLE_TAP_WINDOW_MS) {
            lastHomeRootTapMs = 0L
            homeDoubleTapRefreshSignal += 1
            HomeTapOutcome.DOUBLE_TAP_REFRESH
        } else {
            lastHomeRootTapMs = nowMs
            homeReturnSignal += 1
            HomeTapOutcome.SINGLE_TAP_AT_HOME
        }
    }

    companion object {
        const val DOUBLE_TAP_WINDOW_MS: Long = 350L
    }

    fun notifyReturnLibraryRequested() {
        libraryReturnSignal += 1
        scrollTracker.expand()
    }

    fun notifySearchFocusRequested() {
        searchFocusSignal += 1
    }

    val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource
        ): Offset {
            if (source == NestedScrollSource.UserInput || source == NestedScrollSource.SideEffect) {
                if (consumed.y != 0f) {
                    scrollTracker.onVerticalScroll(
                        deltaX = consumed.x,
                        deltaY = consumed.y,
                        isCompactLocked = isCompactLocked
                    )
                } else if (available.y > 0f && abs(available.y) > abs(available.x) * 1.15f) {
                    scrollTracker.onOverscrollTop(
                        availableY = available.y,
                        isCompactLocked = isCompactLocked
                    )
                }
            }
            return Offset.Zero
        }
    }
}

val LocalAdaptiveNavController = compositionLocalOf<AdaptiveNavigationController?> { null }

@Composable
fun rememberAdaptiveNavigationController(): AdaptiveNavigationController {
    val density = LocalDensity.current
    val collapseThresholdPx = with(density) { 44.dp.toPx() }
    val expandThresholdPx = with(density) { 28.dp.toPx() }
    return remember(collapseThresholdPx, expandThresholdPx) {
        AdaptiveNavigationController(
            collapseThresholdPx = collapseThresholdPx,
            expandThresholdPx = expandThresholdPx
        )
    }
}

/**
 * Forces compact navigation mode while a secondary screen/detail view is mounted inside a tab
 * (e.g., Artist/Album/Playlist detail, Liked Songs, Downloads, Playlists), automatically releasing on exit.
 */
@Composable
fun LockCompactNavigationWhileActive(
    key: String,
    active: Boolean = true
) {
    val controller = LocalAdaptiveNavController.current ?: return
    DisposableEffect(controller, key, active) {
        if (active) {
            controller.acquireCompactLock(key)
        } else {
            controller.releaseCompactLock(key)
        }
        onDispose {
            controller.releaseCompactLock(key)
        }
    }
}
