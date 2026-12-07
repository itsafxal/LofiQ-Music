package com.lofiq.ui

import android.os.Build
import com.lofiq.ui.components.glass.GlassPreset
import com.lofiq.ui.components.glass.resolveModalBackdropSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GlassModalBackdropTest {

    private fun resolveGlassComponentsFile(): File {
        val candidates = listOf(
            File("src/main/java/com/lofiq/ui/components/glass/GlassComponents.kt"),
            File("app/src/main/java/com/lofiq/ui/components/glass/GlassComponents.kt")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate GlassComponents.kt from ${File(".").absolutePath}")
    }

    @Test
    fun `android 12 plus enables cross-window blur behind popup with balanced dim tint`() {
        val spec = resolveModalBackdropSpec(
            sdkInt = Build.VERSION_CODES.S,
            crossWindowBlurEnabled = true,
            isPerformanceMode = false
        )

        assertTrue(spec.enableBlurBehind)
        assertTrue(spec.blurRadiusDp >= 20)
        assertEquals(0.48f, spec.dimAmount, 0.001f)
    }

    @Test
    fun `pre-android 12 and performance mode disable hardware blur and strengthen dim fallback`() {
        val preS = resolveModalBackdropSpec(
            sdkInt = Build.VERSION_CODES.R,
            crossWindowBlurEnabled = true,
            isPerformanceMode = false
        )
        assertFalse(preS.enableBlurBehind)
        assertEquals(0, preS.blurRadiusDp)
        assertEquals(0.76f, preS.dimAmount, 0.001f)

        val perfMode = resolveModalBackdropSpec(
            sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            crossWindowBlurEnabled = true,
            isPerformanceMode = true
        )
        assertFalse(perfMode.enableBlurBehind)
        assertEquals(0, perfMode.blurRadiusDp)
        assertEquals(0.76f, perfMode.dimAmount, 0.001f)

        val oemDisabled = resolveModalBackdropSpec(
            sdkInt = Build.VERSION_CODES.S,
            crossWindowBlurEnabled = false,
            isPerformanceMode = false
        )
        assertFalse(oemDisabled.enableBlurBehind)
        assertEquals(0, oemDisabled.blurRadiusDp)
        assertEquals(0.76f, oemDisabled.dimAmount, 0.001f)
    }

    @Test
    fun `modal glass preset and dialog surfaces avoid excessive top transparency`() {
        assertTrue(
            "GlassPreset.MODAL bgAlpha must stay >= 0.90f to keep popup foreground content sharp",
            GlassPreset.MODAL.bgAlpha >= 0.90f
        )

        val source = resolveGlassComponentsFile().readText()
        assertTrue(
            "GlassSurface must differentiate GlassPreset.MODAL top stop instead of 0.08f white",
            source.contains("preset == GlassPreset.MODAL")
        )
        assertTrue(
            "GlassDialog must apply window backdrop blur behind modal dialogs",
            source.contains("ApplyDialogWindowBackdropBlur()")
        )
    }
}
