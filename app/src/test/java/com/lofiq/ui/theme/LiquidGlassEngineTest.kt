package com.lofiq.ui.theme

import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LiquidGlassEngineTest {

    private fun resolveMainKotlinRoot(): File {
        val candidates = listOf(
            File("src/main/java/com/lofiq"),
            File("app/src/main/java/com/lofiq")
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main/java/com/lofiq from ${File(".").absolutePath}")
    }

    @Test
    fun `API 33 plus with live backdrop resolves full optical refractive glass spec`() {
        val spec = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            isLiquidGlassEnabled = true,
            isPerformanceMode = false,
            hasLiveBackdrop = true
        )

        assertEquals(LiquidGlassTier.FULL_REFRACTIVE, spec.tier)
        assertTrue(spec.useLensRefraction)
        assertTrue(spec.useDirectionalHighlight)
        assertEquals(LiquidGlassOptics.BLUR_RADIUS_DP, spec.blurRadiusDp, 0.01f)
        assertEquals(LiquidGlassOptics.RESOLUTION_SCALE, spec.resolutionScale, 0.01f)
        assertEquals(LiquidGlassOptics.DEFAULT_VIBRANCY_SATURATION, spec.vibrancySaturation, 0.01f)
    }

    @Test
    fun `API 31 to 32 falls back cleanly to frost RenderEffect without AGSL lens`() {
        val spec = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.S,
            isLiquidGlassEnabled = true,
            isPerformanceMode = false,
            hasLiveBackdrop = true
        )

        assertEquals(LiquidGlassTier.FULL_FROST, spec.tier)
        assertFalse(spec.useLensRefraction)
        assertTrue(spec.useDirectionalHighlight)
        assertEquals(LiquidGlassOptics.FROST_BLUR_RADIUS_DP, spec.blurRadiusDp, 0.01f)
        assertEquals(LiquidGlassOptics.FROST_RESOLUTION_SCALE, spec.resolutionScale, 0.01f)
    }

    @Test
    fun `API 33 plus with preferFrost uses frost blur without refraction shader`() {
        val spec = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            isLiquidGlassEnabled = true,
            isPerformanceMode = false,
            hasLiveBackdrop = true,
            preferFrost = true
        )

        assertEquals(LiquidGlassTier.FULL_FROST, spec.tier)
        assertFalse(spec.useLensRefraction)
        assertEquals(LiquidGlassOptics.FROST_BLUR_RADIUS_DP, spec.blurRadiusDp, 0.01f)
        assertEquals(LiquidGlassOptics.FROST_RESOLUTION_SCALE, spec.resolutionScale, 0.01f)
    }

    @Test
    fun `API below 31 or missing live backdrop degrades cleanly to lightweight glass`() {
        val preAndroid12 = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.R,
            isLiquidGlassEnabled = true,
            isPerformanceMode = false,
            hasLiveBackdrop = true
        )
        assertEquals(LiquidGlassTier.LIGHTWEIGHT, preAndroid12.tier)
        assertFalse(preAndroid12.useLensRefraction)
        assertTrue(preAndroid12.useDirectionalHighlight)

        val noBackdrop = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            isLiquidGlassEnabled = true,
            isPerformanceMode = false,
            hasLiveBackdrop = false
        )
        assertEquals(LiquidGlassTier.LIGHTWEIGHT, noBackdrop.tier)
        assertFalse(noBackdrop.useLensRefraction)
        assertTrue(noBackdrop.useDirectionalHighlight)
    }

    @Test
    fun `Performance Mode or Liquid Glass disabled forces classic fallback with zero backdrop shaders`() {
        val glassOff = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            isLiquidGlassEnabled = false,
            isPerformanceMode = false,
            hasLiveBackdrop = true
        )
        assertEquals(LiquidGlassTier.CLASSIC_FALLBACK, glassOff.tier)
        assertFalse(glassOff.useLensRefraction)
        assertFalse(glassOff.useDirectionalHighlight)

        val perfOn = resolveLiquidGlassRenderSpec(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            isLiquidGlassEnabled = true,
            isPerformanceMode = true,
            hasLiveBackdrop = true
        )
        assertEquals(LiquidGlassTier.CLASSIC_FALLBACK, perfOn.tier)
        assertFalse(perfOn.useLensRefraction)
        assertFalse(perfOn.useDirectionalHighlight)
    }

    @Test
    fun `Apache-2 backdrop engine excludes non-upstream SnapshotBackdrop and preserves copyright attribution`() {
        val backdropDir = File(resolveMainKotlinRoot(), "ui/backdrop")
        assertTrue("Expected com.lofiq.ui.backdrop package directory", backdropDir.isDirectory)

        val ktFiles = backdropDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .toList()
        assertTrue("Expected vendored Apache-2.0 backdrop files", ktFiles.size >= 25)
        assertFalse(
            "SnapshotBackdrop must never be imported from GPL glue",
            ktFiles.any { it.name == "SnapshotBackdrop.kt" }
        )

        ktFiles.forEach { file ->
            val header = file.readText().take(400)
            assertTrue(
                "${file.name} must preserve Apache License 2.0 attribution",
                header.contains("Apache License 2.0") && header.contains("Kyant0/backdrop")
            )
            assertFalse(
                "${file.name} must not retain BitChord package name",
                file.readText().contains("com.music.bitchord")
            )
        }
    }

    @Test
    fun `MainScreen isolates shared appBackdrop recording from floating bottom controls overlay`() {
        val mainScreen = File(resolveMainKotlinRoot(), "ui/navigation/MainScreen.kt").readText()
        assertTrue(mainScreen.contains("LocalAppBackdrop provides appBackdrop"))
        assertTrue(mainScreen.contains("Modifier.layerBackdrop(appBackdrop)"))

        val navHostIdx = mainScreen.indexOf("NavHost(")
        val endBackdropIdx = mainScreen.indexOf("// End Shared Level A Backdrop Source")
        val overlayCallIdx = mainScreen.indexOf("AdaptiveBottomControlsOverlay(")
        assertTrue("MainScreen should wrap NavHost inside shared backdrop", navHostIdx > 0 && endBackdropIdx > navHostIdx)
        assertTrue(
            "AdaptiveBottomControlsOverlay must stay outside shared LayerBackdrop to prevent recursive capture",
            overlayCallIdx > endBackdropIdx
        )
    }

    @Test
    fun `startup crash prevention guards invalid sizes, detached coordinates, shader failures, and activity unwrapping`() {
        val root = resolveMainKotlinRoot()
        val drawBackdrop = File(root, "ui/backdrop/DrawBackdropModifier.kt").readText()
        val layerBackdrop = File(root, "ui/backdrop/backdrops/LayerBackdrop.kt").readText()
        val lens = File(root, "ui/backdrop/effects/Lens.kt").readText()
        val shaderCache = File(root, "ui/backdrop/RuntimeShaderCache.kt").readText()
        val highlightStyle = File(root, "ui/backdrop/highlight/HighlightStyle.kt").readText()
        val highlightModifier = File(root, "ui/backdrop/highlight/HighlightModifier.kt").readText()
        val shadowModifier = File(root, "ui/backdrop/shadow/ShadowModifier.kt").readText()
        val bottomNavBar = File(root, "ui/navigation/BottomNavBar.kt").readText()
        val themeKt = File(root, "ui/theme/Theme.kt").readText()
        val mainActivity = File(root, "MainActivity.kt").readText()

        assertTrue("DrawBackdropModifier must guard unspecified/zero sizes before draw & effects", drawBackdrop.contains("size.isSpecified") && drawBackdrop.contains("runCatching"))
        assertTrue("LayerBackdrop must check isAttached and graphicsLayer.isReleased before drawLayer", layerBackdrop.contains("isAttached") && layerBackdrop.contains("isReleased"))
        assertTrue("Lens must guard unspecified/zero sizes and use obtainRuntimeShaderOrNull", lens.contains("size.isSpecified") && lens.contains("obtainRuntimeShaderOrNull"))
        assertTrue("RuntimeShaderCache must cache and degrade safely on AGSL compilation errors", shaderCache.contains("obtainRuntimeShaderOrNull"))
        assertTrue("HighlightStyle must guard zero/unspecified sizes and catch shader errors", highlightStyle.contains("size.isSpecified") && highlightStyle.contains("obtainRuntimeShaderOrNull"))
        assertTrue("HighlightModifier and ShadowModifier must guard isReleased and finite positive size", highlightModifier.contains("!highlightLayer.isReleased") && shadowModifier.contains("!shadowLayer.isReleased"))
        assertFalse("BottomNavBar sliding pill must not create a parent-child exportedBackdrop cycle", bottomNavBar.contains("barExportBackdrop"))
        assertFalse("Theme must avoid unsafe raw view.context as Activity cast", themeKt.contains("view.context as Activity"))
        assertTrue("MainActivity must defer POST_NOTIFICATIONS launch after setContent", mainActivity.indexOf("setContent") < mainActivity.indexOf("notificationPermissionLauncher.launch"))
    }
}
