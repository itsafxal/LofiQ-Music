package com.lofiq.ui.performance

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.View
import android.view.Window
import com.lofiq.core.common.LofiQLogger
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_PERFORMANCE_REFRESH_RATE = 50
private const val MAX_REASONABLE_REFRESH_RATE = 240

/** Refresh rates the current display can actually select, normalized for UI labels. */
fun Display?.supportedPerformanceRefreshRates(): List<Int> {
    val fallback = this?.refreshRate?.roundToInt()?.coerceAtLeast(MIN_PERFORMANCE_REFRESH_RATE) ?: 60
    return this?.supportedModes
        ?.asSequence()
        ?.map { it.refreshRate.roundToInt() }
        ?.filter { it in MIN_PERFORMANCE_REFRESH_RATE..MAX_REASONABLE_REFRESH_RATE }
        ?.distinct()
        ?.sorted()
        ?.toList()
        ?.ifEmpty { listOf(fallback) }
        ?: listOf(fallback)
}

/** Maps a saved preference to a real mode, including preferences restored on another device. */
fun Display?.resolvePerformanceRefreshRate(preferred: Int): Int =
    supportedPerformanceRefreshRates().minBy { abs(it - preferred) }

/** Finds the display mode with the highest refresh rate (90Hz, 120Hz, 144Hz) */
fun Display?.findPeakDisplayMode(): Display.Mode? {
    return this?.supportedModes
        ?.filter { it.refreshRate in MIN_PERFORMANCE_REFRESH_RATE.toFloat()..MAX_REASONABLE_REFRESH_RATE.toFloat() }
        ?.maxByOrNull { it.refreshRate }
}

/** Reliably resolves the active Display across all Android API versions */
fun Context.resolveActiveDisplay(): Display? {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        try {
            display
        } catch (_: Exception) {
            (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
        }
    } else {
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
    }
}

/**
 * Enforces peak refresh rate (90Hz / 120Hz / 144Hz) on the Window and View hierarchy.
 * Sets preferredDisplayModeId + preferredRefreshRate + Choreographer frame rate hints.
 */
fun Window.enforceHighRefreshRate(context: Context, composeView: View? = null): Float {
    return try {
        val display = context.resolveActiveDisplay() ?: composeView?.display ?: decorView.display
        val peakMode = display.findPeakDisplayMode()
        val targetRefreshRate = peakMode?.refreshRate ?: display?.refreshRate ?: 60f

        val curAttrs = attributes
        val modeDiffers = peakMode != null && curAttrs.preferredDisplayModeId != peakMode.modeId
        val rateDiffers = abs(curAttrs.preferredRefreshRate - targetRefreshRate) > 0.5f

        if (modeDiffers || rateDiffers) {
            attributes = curAttrs.apply {
                if (peakMode != null) {
                    preferredDisplayModeId = peakMode.modeId
                }
                preferredRefreshRate = targetRefreshRate
            }

            val viewToHint = composeView ?: decorView

            // Android 15 (API 35): Disable power-savings balanced throttle and request high frame rate
            if (Build.VERSION.SDK_INT >= 35) {
                runCatching {
                    setFrameRatePowerSavingsBalanced(false)
                    viewToHint.requestedFrameRate = targetRefreshRate
                }
            }

            LofiQLogger.i(
                LofiQLogger.Category.APP,
                "Enforced display mode: ${targetRefreshRate.roundToInt()}Hz (modeId: ${peakMode?.modeId})"
            )
        }
        targetRefreshRate
    } catch (e: Exception) {
        LofiQLogger.w(LofiQLogger.Category.APP, "Failed to enforce high refresh rate: ${e.message}")
        60f
    }
}
