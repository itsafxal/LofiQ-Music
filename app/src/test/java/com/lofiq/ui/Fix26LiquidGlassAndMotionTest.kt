package com.lofiq.ui

import android.content.Context
import android.os.Build
import com.lofiq.ui.backdrop.RuntimeShaderCacheImpl
import com.lofiq.ui.backdrop.ShaderCapabilityCircuitBreaker
import com.lofiq.ui.backdrop.backdrops.canSampleBackdropSource
import com.lofiq.ui.components.glass.resolveModalBackdropSpec
import com.lofiq.ui.navigation.AdaptiveNavMode
import com.lofiq.ui.navigation.AdaptiveNavigationController
import com.lofiq.ui.theme.LiquidGlassTier
import com.lofiq.ui.theme.isReducedMotionPreferred
import com.lofiq.ui.theme.resolveLiquidGlassRenderSpec
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class Fix26LiquidGlassAndMotionTest {

    @After
    fun resetShaderBreaker() {
        ShaderCapabilityCircuitBreaker.lensShaderFailed = false
    }

    private fun resolveMainRoot(): File {
        val a = File("src/main/java/com/lofiq")
        val b = File("app/src/main/java/com/lofiq")
        return if (a.isDirectory) a else b
    }

    @Test
    fun `glass capability ladder resolves exact optical, frost, lightweight, and classic fallback tiers`() {
        // API 33+ with live backdrop & glass ON -> FULL_REFRACTIVE (0.33f scale, lens enabled)
        val refractive = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            isLiquidGlassEnabled = true,
            isPerformanceMode = false,
            hasLiveBackdrop = true
        )
        assertEquals(LiquidGlassTier.FULL_REFRACTIVE, refractive.tier)
        assertEquals(0.33f, refractive.resolutionScale, 0.001f)
        assertTrue(refractive.useLensRefraction)
        assertTrue(refractive.useDirectionalHighlight)

        // API 31-32 or preferFrost -> FULL_FROST (0.25f scale, lens disabled)
        val frost = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.S,
            isLiquidGlassEnabled = true,
            isPerformanceMode = false,
            hasLiveBackdrop = true
        )
        assertEquals(LiquidGlassTier.FULL_FROST, frost.tier)
        assertEquals(0.25f, frost.resolutionScale, 0.001f)
        assertFalse(frost.useLensRefraction)

        // API 29 or no live backdrop -> LIGHTWEIGHT (0f blur)
        val lightweight = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.Q,
            isLiquidGlassEnabled = true,
            isPerformanceMode = false,
            hasLiveBackdrop = true
        )
        assertEquals(LiquidGlassTier.LIGHTWEIGHT, lightweight.tier)
        assertEquals(0f, lightweight.blurRadiusDp, 0.001f)

        // Performance Mode ON or Glass OFF -> CLASSIC_FALLBACK
        val classic = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            isLiquidGlassEnabled = true,
            isPerformanceMode = true,
            hasLiveBackdrop = true
        )
        assertEquals(LiquidGlassTier.CLASSIC_FALLBACK, classic.tier)
        assertFalse(classic.useLensRefraction)
    }

    @Test
    fun `RuntimeShaderCache circuit breaker isolates shader failure without repeated retries`() {
        var compileAttempts = 0
        val failingCache = RuntimeShaderCacheImpl {
            compileAttempts++
            throw IllegalArgumentException("Simulated AGSL compile failure")
        }
        assertNull(failingCache.obtainRuntimeShaderOrNull("Refraction", "invalid"))
        assertTrue(failingCache.hasFailedShader("Refraction"))
        assertTrue(ShaderCapabilityCircuitBreaker.lensShaderFailed)
        // Second query short-circuits immediately without invoking shader compiler again
        assertNull(failingCache.obtainRuntimeShaderOrNull("Refraction", "invalid"))
        assertEquals(1, compileAttempts)
    }

    @Test
    fun `LayerBackdrop recursive capture guard skips sampling while isRecording is true`() {
        assertFalse(
            canSampleBackdropSource(
                isRecording = true,
                isReleased = false,
                widthPx = 1080,
                heightPx = 1920
            )
        )
        assertFalse(
            canSampleBackdropSource(
                isRecording = false,
                isReleased = true,
                widthPx = 1080,
                heightPx = 1920
            )
        )
        assertTrue(
            canSampleBackdropSource(
                isRecording = false,
                isReleased = false,
                widthPx = 1080,
                heightPx = 1920
            )
        )
        val root = resolveMainRoot()
        val drawBackdrop = File(root, "ui/backdrop/DrawBackdropModifier.kt").readText()
        assertTrue(
            "DrawBackdropModifier must guard exportedBackdrop against self-capture and active recording recursion",
            drawBackdrop.contains("it !== backdrop && !it.isRecording")
        )
    }

    @Test
    fun `modal window blur spec disables cross-window blur in Performance Mode and older APIs`() {
        val activeBlur = resolveModalBackdropSpec(
            sdkInt = Build.VERSION_CODES.S,
            crossWindowBlurEnabled = true,
            isPerformanceMode = false
        )
        assertTrue(activeBlur.enableBlurBehind)
        assertTrue(activeBlur.blurRadiusDp > 0)

        val perfDisabled = resolveModalBackdropSpec(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            crossWindowBlurEnabled = true,
            isPerformanceMode = true
        )
        assertFalse(perfDisabled.enableBlurBehind)
        assertEquals(0, perfDisabled.blurRadiusDp)

        val legacyDisabled = resolveModalBackdropSpec(
            sdkInt = Build.VERSION_CODES.R,
            crossWindowBlurEnabled = true,
            isPerformanceMode = false
        )
        assertFalse(legacyDisabled.enableBlurBehind)
    }

    @Test
    fun `adaptive navigation controller preserves smooth expand, collapse, Home double-tap, and interruption safety`() {
        val ctrl = AdaptiveNavigationController(collapseThresholdPx = 56f, expandThresholdPx = 42f)
        ctrl.updateEnvironment(route = "home", fullPlayerVisible = false, imeVisible = false)
        assertEquals(AdaptiveNavMode.EXPANDED, ctrl.currentMode)

        // Rapid downward scroll collapses to COMPACT
        ctrl.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = -80f, isCompactLocked = ctrl.isCompactLocked)
        assertEquals(AdaptiveNavMode.COMPACT, ctrl.currentMode)

        // Rapid interruption upward scroll restores EXPANDED
        ctrl.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = 70f, isCompactLocked = ctrl.isCompactLocked)
        assertEquals(AdaptiveNavMode.EXPANDED, ctrl.currentMode)

        // Collapse then double-tap Home on Home root -> expands cleanly + triggers double-tap refresh on second tap
        ctrl.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = -80f, isCompactLocked = ctrl.isCompactLocked)
        assertEquals(AdaptiveNavMode.COMPACT, ctrl.currentMode)
        val firstTap = ctrl.onHomeButtonActivated(isCurrentlyOnHomeRoot = true, nowMs = 1_000L)
        assertEquals(AdaptiveNavigationController.HomeTapOutcome.SINGLE_TAP_AT_HOME, firstTap)
        assertEquals(AdaptiveNavMode.EXPANDED, ctrl.currentMode)

        val prevRefresh = ctrl.homeDoubleTapRefreshSignal
        val secondTap = ctrl.onHomeButtonActivated(isCurrentlyOnHomeRoot = true, nowMs = 1_180L)
        assertEquals(AdaptiveNavigationController.HomeTapOutcome.DOUBLE_TAP_REFRESH, secondTap)
        assertEquals(prevRefresh + 1, ctrl.homeDoubleTapRefreshSignal)

        // Full player visible hides bottom navigation immediately without altering scroll intent
        ctrl.updateEnvironment(route = "home", fullPlayerVisible = true, imeVisible = false)
        assertEquals(AdaptiveNavMode.HIDDEN, ctrl.currentMode)
        ctrl.updateEnvironment(route = "home", fullPlayerVisible = false, imeVisible = false)
        assertEquals(AdaptiveNavMode.EXPANDED, ctrl.currentMode)

        // Compact-locked route (Settings) never expands on upward scroll
        ctrl.updateEnvironment(route = "settings", fullPlayerVisible = false, imeVisible = false)
        assertEquals(AdaptiveNavMode.COMPACT, ctrl.currentMode)
        ctrl.scrollTracker.onVerticalScroll(deltaX = 0f, deltaY = 120f, isCompactLocked = ctrl.isCompactLocked)
        assertEquals(AdaptiveNavMode.COMPACT, ctrl.currentMode)
    }

    @Test
    fun `Draw-phase animations, FullPlayer non-snapshot drag bounds, Reduced Motion, and hidden blur lifecycle invariants hold`() {
        val root = resolveMainRoot()

        val mainScreen = File(root, "ui/navigation/MainScreen.kt").readText()
        assertTrue(
            "MainScreen must provide LocalReducedMotionEnabled",
            mainScreen.contains("LocalReducedMotionEnabled provides")
        )
        assertTrue(
            "MainScreen must gate Shared Backdrop capture with foreground lifecycle state",
            mainScreen.contains("isAppForegroundStarted")
        )
        assertTrue(
            "MainScreen must pause AmbientAppAtmosphere transitions when covered or backgrounded",
            mainScreen.contains("isActive = !isFullPlayerVisible && isAppForegroundStarted")
        )

        val fullPlayer = File(root, "feature/player/FullPlayerSheet.kt").readText()
        assertFalse(
            "FullPlayerSheet must not mutate snapshot state bounds on every vertical swipe-dismiss drag frame",
            fullPlayer.contains("playerRootBoundsInRoot =") || fullPlayer.contains("moreButtonBoundsInRoot =")
        )
        assertTrue(
            "FullPlayerSheet must use non-snapshot PlayerOverlayBoundsTracker",
            fullPlayer.contains("PlayerOverlayBoundsTracker")
        )

        val animKt = File(root, "ui/animation/LiquidAnimation.kt").readText()
        assertFalse(
            "LiquidShimmerBox and LiquidBufferingWave must execute in Draw phase (not Composition .scale()/.fillMaxHeight(fraction))",
            animKt.contains(".scale(animatedScale)") || animKt.contains(".scale(pressScale)") || animKt.contains(".fillMaxHeight(fraction)")
        )

        val navBarKt = File(root, "ui/navigation/BottomNavBar.kt").readText()
        assertFalse(
            "BottomNavBar sliding pill must not create a parent-child exportedBackdrop cycle",
            navBarKt.contains("barExportBackdrop")
        )
        assertFalse(
            "BottomNavBar tab icon scales must use Draw-phase graphicsLayer instead of Composition .scale()",
            navBarKt.contains(".scale(animatedIconScale)")
        )

        val glassComponentsKt = File(root, "ui/components/glass/GlassComponents.kt").readText()
        assertFalse(
            "GlassButton and GlassIconButton must use Draw-phase graphicsLayer instead of Composition .scale()",
            glassComponentsKt.contains(".scale(scale)")
        )

        // Splash deletion and banned shapes remain absent
        assertFalse(File(root, "ui/components/splash/LofiQAnimatedSplashScreen.kt").exists())
        val ctx = mockk<Context>(relaxed = true)
        assertFalse(isReducedMotionPreferred(ctx))
    }
}
