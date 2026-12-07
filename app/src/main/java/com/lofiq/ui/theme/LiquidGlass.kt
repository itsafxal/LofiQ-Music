package com.lofiq.ui.theme

import android.content.Context
import android.os.Build
import android.provider.Settings
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.lofiq.ui.backdrop.Backdrop
import com.lofiq.ui.backdrop.backdrops.emptyBackdrop
import com.lofiq.ui.backdrop.backdrops.LayerBackdrop
import com.lofiq.ui.backdrop.drawBackdrop
import com.lofiq.ui.backdrop.effects.blur
import com.lofiq.ui.backdrop.effects.colorControls
import com.lofiq.ui.backdrop.effects.lens
import com.lofiq.ui.backdrop.highlight.Highlight
import com.lofiq.ui.backdrop.highlight.HighlightElement
import com.lofiq.ui.backdrop.highlight.HighlightStyle
import com.lofiq.ui.backdrop.internal.ShapeProvider
import com.lofiq.ui.backdrop.isRenderEffectSupported
import com.lofiq.ui.backdrop.isRuntimeShaderSupported
import com.lofiq.ui.backdrop.shadow.InnerShadow
import com.lofiq.ui.backdrop.shadow.Shadow

/**
 * Global CompositionLocal indicating whether iOS-style Liquid Glass UI is enabled.
 * Default is TRUE when Performance Mode is OFF.
 */
val LocalLiquidGlassEnabled = compositionLocalOf { true }

/**
 * Global CompositionLocal indicating whether Full-Screen Artwork is enabled in Now Playing.
 * Default is FALSE (Floating rounded square poster card on blurred dynamic backdrop).
 * When TRUE: Displays full-bleed edge-to-edge dissolving hero artwork.
 */
val LocalFullScreenArtworkEnabled = compositionLocalOf { false }

/**
 * Global CompositionLocal providing the active SeekbarStyle throughout the player UI hierarchy.
 * Default is SeekbarStyle.LOFIQ_WAVE.
 */
val LocalSeekbarStyle = compositionLocalOf { com.lofiq.core.model.SeekbarStyle.LOFIQ_WAVE }

/**
 * Global CompositionLocal indicating whether Performance Mode is enabled.
 * When TRUE: Disables heavy GPU Gaussian blurs, rendering lightweight, hardware-accelerated
 * ambient gradients and solid cards for silky-smooth 60 FPS playback on low-spec devices.
 */
val LocalPerformanceModeEnabled = compositionLocalOf { false }

/**
 * Global CompositionLocal indicating whether Android Reduced Motion ("Remove animations")
 * is active (`Settings.Global.ANIMATOR_DURATION_SCALE == 0f`).
 */
val LocalReducedMotionEnabled = compositionLocalOf { false }

/**
 * Safely reads Android's global animation duration scale (`ANIMATOR_DURATION_SCALE`) via
 * [Settings.Global.getString] so unset keys and JVM stub environments safely default to `false`.
 */
fun isReducedMotionPreferred(context: Context): Boolean {
    return runCatching {
        val raw = Settings.Global.getString(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE
        )
        val parsed = raw?.trim()?.toFloatOrNull() ?: return@runCatching false
        parsed <= 0f
    }.getOrDefault(false)
}

/**
 * Shared screen-level backdrop recorded once per frame for Level A Liquid Glass surfaces.
 * Defaults to [EmptyBackdrop] in isolated previews/tests so glass components degrade safely.
 */
val LocalAppBackdrop = staticCompositionLocalOf<Backdrop> { emptyBackdrop() }

fun Backdrop.isLiveBackdrop(): Boolean = this !== emptyBackdrop()

/**
 * Optional frost preference CompositionLocal when full edge refraction should yield to pure frost.
 */
val LocalLiquidGlassFrostMode = compositionLocalOf { false }

/**
 * Convenience helper returning whether liquid glass styling should be visually active.
 * Automatically disabled if Performance Mode is enabled.
 */
@Composable
fun isLiquidGlassActive(): Boolean {
    return LocalLiquidGlassEnabled.current && !LocalPerformanceModeEnabled.current
}

@ChecksSdkIntAtLeast(Build.VERSION_CODES.S)
fun isGlassRenderEffectSupported(): Boolean = isRenderEffectSupported()

@ChecksSdkIntAtLeast(Build.VERSION_CODES.TIRAMISU)
fun isGlassLensSupported(): Boolean = isRuntimeShaderSupported()

enum class LiquidGlassTier {
    FULL_REFRACTIVE,
    FULL_FROST,
    LIGHTWEIGHT,
    CLASSIC_FALLBACK
}

internal data class LiquidGlassRenderSpec(
    val tier: LiquidGlassTier,
    val blurRadiusDp: Float,
    val resolutionScale: Float,
    val useLensRefraction: Boolean,
    val useDirectionalHighlight: Boolean,
    val surfaceTintAlpha: Float,
    val vibrancySaturation: Float
)

internal object LiquidGlassOptics {
    const val BLUR_RADIUS_DP = 10f
    const val RESOLUTION_SCALE = 0.33f
    const val FROST_BLUR_RADIUS_DP = 16f
    const val FROST_RESOLUTION_SCALE = 0.25f
    const val LENS_HEIGHT_FRACTION = 0.5f
    const val LENS_AMOUNT_FRACTION = 0.5f
    const val LENS_MAX_DP = 48f
    const val DEFAULT_SURFACE_OPACITY = 0.40f
    const val DEFAULT_VIBRANCY_SATURATION = 1.55f
    val RIM_STROKE_WIDTH: Dp = 0.5.dp
    val RIM_STROKE_COLOR: Color = Color.White.copy(alpha = 0.16f)
}

internal fun resolveLiquidGlassRenderSpec(
    sdkInt: Int,
    isLiquidGlassEnabled: Boolean,
    isPerformanceMode: Boolean,
    hasLiveBackdrop: Boolean,
    preferFrost: Boolean = false,
    requestedBlurRadiusDp: Float = LiquidGlassOptics.BLUR_RADIUS_DP,
    requestedTintAlpha: Float = LiquidGlassOptics.DEFAULT_SURFACE_OPACITY
): LiquidGlassRenderSpec {
    if (!isLiquidGlassEnabled || isPerformanceMode) {
        return LiquidGlassRenderSpec(
            tier = LiquidGlassTier.CLASSIC_FALLBACK,
            blurRadiusDp = 0f,
            resolutionScale = 1f,
            useLensRefraction = false,
            useDirectionalHighlight = false,
            surfaceTintAlpha = 0.96f,
            vibrancySaturation = 1f
        )
    }

    if (!hasLiveBackdrop || sdkInt < Build.VERSION_CODES.S) {
        return LiquidGlassRenderSpec(
            tier = LiquidGlassTier.LIGHTWEIGHT,
            blurRadiusDp = 0f,
            resolutionScale = 1f,
            useLensRefraction = false,
            useDirectionalHighlight = true,
            surfaceTintAlpha = requestedTintAlpha.coerceAtLeast(0.54f),
            vibrancySaturation = 1f
        )
    }

    val useFrost = preferFrost || sdkInt < Build.VERSION_CODES.TIRAMISU
    return if (useFrost) {
        LiquidGlassRenderSpec(
            tier = LiquidGlassTier.FULL_FROST,
            blurRadiusDp = LiquidGlassOptics.FROST_BLUR_RADIUS_DP,
            resolutionScale = LiquidGlassOptics.FROST_RESOLUTION_SCALE,
            useLensRefraction = false,
            useDirectionalHighlight = true,
            surfaceTintAlpha = requestedTintAlpha,
            vibrancySaturation = LiquidGlassOptics.DEFAULT_VIBRANCY_SATURATION
        )
    } else {
        LiquidGlassRenderSpec(
            tier = LiquidGlassTier.FULL_REFRACTIVE,
            blurRadiusDp = requestedBlurRadiusDp,
            resolutionScale = LiquidGlassOptics.RESOLUTION_SCALE,
            useLensRefraction = true,
            useDirectionalHighlight = true,
            surfaceTintAlpha = requestedTintAlpha,
            vibrancySaturation = LiquidGlassOptics.DEFAULT_VIBRANCY_SATURATION
        )
    }
}

/**
 * Design tokens and helpers for iOS / BitChord-grade Liquid Glass material vs Classic Dark theme.
 */
object LiquidGlassTokens {
    // Glass Fills (Translucent frosted glass with ambient backdrop glow)
    val GlassSurface = Color(0xFF101016).copy(alpha = 0.62f)
    val GlassSurfaceElevated = Color(0xFF181822).copy(alpha = 0.72f)
    val GlassCard = Color(0xFF161620).copy(alpha = 0.58f)
    val GlassCardSubtle = Color.White.copy(alpha = 0.06f)
    val GlassPill = Color.White.copy(alpha = 0.10f)
    val GlassPillActive = Color.White.copy(alpha = 0.22f)
    // Aliases
    val PillGlassFill = GlassPill
    val CardGlassFill = GlassCard
    val CardGlassElevatedFill = GlassSurfaceElevated

    // Adaptive optical glass tints
    val OpticalDarkSurfaceBase = Color(0xFF121218)
    val OpticalLightSurfaceBase = Color(0xFFFAFAFA)

    // Classic Fills (Opaque / Solid dark theme for Performance Mode)
    val ClassicSurface = Color(0xFF141418)
    val ClassicSurfaceElevated = Color(0xFF1C1C20)
    val ClassicCard = Color(0xFF16161A)
    val ClassicBorderColor = Color.White.copy(alpha = 0.08f)

    /**
     * Top-down specular reflection border gradient - the signature hallmark of iOS fluid glass.
     */
    fun specularBorder(alpha: Float = 0.28f): Brush {
        return Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = alpha),
                Color.White.copy(alpha = alpha * 0.35f),
                Color.White.copy(alpha = alpha * 0.06f)
            )
        )
    }

    /**
     * Returns a BorderStroke with specular highlight gradient for iOS liquid glass surfaces.
     */
    fun specularBorderStroke(alpha: Float = 0.28f): BorderStroke {
        return BorderStroke(1.dp, specularBorder(alpha))
    }

    /**
     * Standard classic border for non-glass / performance mode.
     */
    fun classicBorder(alpha: Float = 0.08f): BorderStroke {
        return BorderStroke(1.dp, Color.White.copy(alpha = alpha))
    }

    /**
     * Inner specular sheen brush for fluid glass panels.
     */
    fun specularSheen(alpha: Float = 0.10f): Brush {
        return Brush.verticalGradient(
            colors = listOf(
                Color.White.copy(alpha = alpha),
                Color.White.copy(alpha = alpha * 0.25f),
                Color.Transparent
            )
        )
    }
}

/**
 * Level A — Full Optical Liquid Glass.
 *
 * Samples [backdrop] via scaled hardware layer capture + saturation vibrancy + Gaussian [blur]
 * + AGSL edge [lens] refraction with dispersion (API 33+), theme-adaptive translucent surface tint,
 * directional optical rim highlight, and optional restrained depth shadow.
 *
 * Automatically degrades to frosted RenderEffect blur on Android 12 (API 31–32), lightweight
 * specular glass on Android 8–11, or classic opaque dark styling when Liquid Glass is disabled
 * or Performance Mode is active.
 */
@Composable
fun Modifier.liquidGlass(
    shape: CornerBasedShape,
    backdrop: Backdrop = LocalAppBackdrop.current,
    surfaceTint: Color? = null,
    tintAlpha: Float = LiquidGlassOptics.DEFAULT_SURFACE_OPACITY,
    blurRadiusDp: Float = LiquidGlassOptics.BLUR_RADIUS_DP,
    enableLens: Boolean = true,
    enableShadow: Boolean = true,
    shadowElevationDp: Float = 18f,
    highlightAlpha: Float = 0.70f,
    rimColor: Color = LiquidGlassOptics.RIM_STROKE_COLOR,
    classicSurfaceColor: Color = LiquidGlassTokens.ClassicSurfaceElevated,
    classicBorderColor: Color = LiquidGlassTokens.ClassicBorderColor,
    exportedBackdrop: LayerBackdrop? = null,
    layerBlock: (GraphicsLayerScope.() -> Unit)? = null
): Modifier {
    val glassEnabled = LocalLiquidGlassEnabled.current
    val perfMode = LocalPerformanceModeEnabled.current
    val frostPref = LocalLiquidGlassFrostMode.current
    val hasLiveBackdrop = backdrop.isLiveBackdrop()
    val spec = resolveLiquidGlassRenderSpec(
        sdkInt = Build.VERSION.SDK_INT,
        isLiquidGlassEnabled = glassEnabled,
        isPerformanceMode = perfMode,
        hasLiveBackdrop = hasLiveBackdrop,
        preferFrost = frostPref || !enableLens,
        requestedBlurRadiusDp = blurRadiusDp,
        requestedTintAlpha = tintAlpha
    )

    if (spec.tier == LiquidGlassTier.CLASSIC_FALLBACK) {
        val baseShadow = if (enableShadow && shadowElevationDp > 0f) {
            this.shadow(
                elevation = (shadowElevationDp * 0.4f).coerceAtMost(8f).dp,
                shape = shape,
                spotColor = Color.Black.copy(alpha = 0.45f)
            )
        } else {
            this
        }
        return baseShadow
            .clip(shape)
            .background(classicSurfaceColor)
            .border(1.dp, classicBorderColor, shape)
    }

    if (spec.tier == LiquidGlassTier.LIGHTWEIGHT) {
        return this.lightweightLiquidGlass(
            shape = shape,
            surfaceTint = surfaceTint,
            tintAlpha = spec.surfaceTintAlpha,
            rimAlpha = 0.28f,
            enableShadow = enableShadow,
            shadowElevationDp = shadowElevationDp,
            classicSurfaceColor = classicSurfaceColor,
            classicBorderColor = classicBorderColor
        )
    }

    val density = LocalDensity.current
    val scale = spec.resolutionScale
    val blurPx = remember(density, spec.blurRadiusDp, scale) {
        with(density) { spec.blurRadiusDp.dp.toPx() } * scale
    }
    val lensHeightPx = remember(density, scale) {
        with(density) { (LiquidGlassOptics.LENS_HEIGHT_FRACTION * LiquidGlassOptics.LENS_MAX_DP).dp.toPx() } * scale
    }
    val lensAmountPx = remember(density, scale) {
        with(density) { (LiquidGlassOptics.LENS_AMOUNT_FRACTION * LiquidGlassOptics.LENS_MAX_DP).dp.toPx() } * scale
    }
    val isLightSurface = androidx.compose.material3.MaterialTheme.colorScheme.surface.luminance() > 0.5f
    val resolvedSurfaceTint = remember(surfaceTint, isLightSurface, spec.surfaceTintAlpha) {
        val defaultTintBase = if (isLightSurface) {
            LiquidGlassTokens.OpticalLightSurfaceBase
        } else {
            LiquidGlassTokens.OpticalDarkSurfaceBase
        }
        surfaceTint ?: defaultTintBase.copy(alpha = spec.surfaceTintAlpha)
    }
    val resolvedHighlight = remember(highlightAlpha, isLightSurface) {
        Highlight(
            width = LiquidGlassOptics.RIM_STROKE_WIDTH,
            alpha = highlightAlpha,
            style = HighlightStyle.Default(
                color = if (isLightSurface) Color.White.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.60f),
                angle = 45f,
                falloff = 1.15f
            )
        )
    }
    val resolvedInnerShadow = remember(enableLens, isLightSurface) {
        if (enableLens && isGlassLensSupported()) {
            InnerShadow(
                radius = 1.5.dp,
                offset = DpOffset(0.dp, 0.75.dp),
                color = if (isLightSurface) Color.White.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.14f)
            )
        } else {
            null
        }
    }
    val resolvedShadow = remember(enableShadow, shadowElevationDp) {
        if (enableShadow && shadowElevationDp > 0f) {
            Shadow(
                radius = shadowElevationDp.dp,
                offset = DpOffset(0.dp, (shadowElevationDp / 5f).dp),
                color = Color.Black.copy(alpha = 0.30f)
            )
        } else {
            null
        }
    }

    return drawBackdrop(
        backdrop = backdrop,
        shape = { shape },
        effects = {
            colorControls(saturation = spec.vibrancySaturation)
            blur(blurPx)
            if (spec.useLensRefraction && isGlassLensSupported()) {
                lens(
                    refractionHeight = lensHeightPx,
                    refractionAmount = lensAmountPx,
                    depthEffect = true,
                    chromaticAberration = true
                )
            }
        },
        highlight = { resolvedHighlight },
        shadow = { resolvedShadow },
        innerShadow = { resolvedInnerShadow },
        layerBlock = layerBlock,
        onDrawSurface = {
            drawRect(color = resolvedSurfaceTint, size = size)
        },
        exportedBackdrop = exportedBackdrop,
        backdropScale = scale
    ).border(LiquidGlassOptics.RIM_STROKE_WIDTH, rimColor, shape)
}

/**
 * Level B — Lightweight Liquid Glass without backdrop capture/blur/refraction shaders.
 *
 * Uses directional optical rim highlighting + adaptive translucent surface fill + restrained hairline edge.
 * Zero offscreen layer capture cost. Ideal for interactive pills, search bars, switches, and secondary controls.
 */
@Composable
fun Modifier.lightweightLiquidGlass(
    shape: CornerBasedShape,
    surfaceTint: Color? = null,
    tintAlpha: Float = 0.58f,
    rimAlpha: Float = 0.24f,
    highlightAlpha: Float = 0.65f,
    enableShadow: Boolean = false,
    shadowElevationDp: Float = 10f,
    classicSurfaceColor: Color = LiquidGlassTokens.ClassicCard,
    classicBorderColor: Color = LiquidGlassTokens.ClassicBorderColor
): Modifier {
    val isGlass = isLiquidGlassActive()
    if (!isGlass) {
        return this
            .clip(shape)
            .background(classicSurfaceColor)
            .border(1.dp, classicBorderColor, shape)
    }

    val shapeProvider = remember(shape) { ShapeProvider { shape } }
    val fillBrush = remember(surfaceTint, tintAlpha) {
        if (surfaceTint != null) {
            Brush.verticalGradient(
                listOf(
                    surfaceTint.copy(alpha = (surfaceTint.alpha * 0.92f).coerceIn(0f, 1f)),
                    surfaceTint
                )
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    Color(0xFF22222E).copy(alpha = (tintAlpha * 0.92f).coerceIn(0.18f, 0.95f)),
                    Color(0xFF111118).copy(alpha = tintAlpha.coerceIn(0.22f, 0.96f))
                )
            )
        }
    }

    val shadowed = if (enableShadow && shadowElevationDp > 0f) {
        this.shadow(
            elevation = shadowElevationDp.dp,
            shape = shape,
            spotColor = Color.Black.copy(alpha = 0.45f),
            ambientColor = Color.Black.copy(alpha = 0.24f)
        )
    } else {
        this
    }

    return shadowed
        .clip(shape)
        .background(fillBrush)
        .then(
            HighlightElement(
                shapeProvider = shapeProvider,
                highlight = {
                    Highlight(
                        width = LiquidGlassOptics.RIM_STROKE_WIDTH,
                        alpha = highlightAlpha,
                        style = if (isGlassLensSupported()) {
                            HighlightStyle.Default(color = Color.White.copy(alpha = 0.46f))
                        } else {
                            HighlightStyle.Plain(color = Color.White.copy(alpha = 0.24f))
                        }
                    )
                }
            )
        )
        .border(
            width = LiquidGlassOptics.RIM_STROKE_WIDTH,
            brush = LiquidGlassTokens.specularBorder(rimAlpha),
            shape = shape
        )
}

/**
 * Level C — Directional Glass Rim.
 *
 * Adds only a crisp 0.5.dp directional light rim along an existing container edge with zero fill
 * override and zero backdrop capture. Ideal for restrained cards and containers over flat lists.
 */
@Composable
fun Modifier.liquidGlassRim(
    shape: CornerBasedShape,
    highlightAlpha: Float = 0.48f,
    rimColor: Color = LiquidGlassOptics.RIM_STROKE_COLOR
): Modifier {
    if (!isLiquidGlassActive()) return this
    val shapeProvider = remember(shape) { ShapeProvider { shape } }
    return this
        .then(
            HighlightElement(
                shapeProvider = shapeProvider,
                highlight = {
                    Highlight(
                        width = LiquidGlassOptics.RIM_STROKE_WIDTH,
                        alpha = highlightAlpha,
                        style = if (isGlassLensSupported()) {
                            HighlightStyle.Default(color = Color.White.copy(alpha = 0.40f))
                        } else {
                            HighlightStyle.Plain(color = Color.White.copy(alpha = 0.20f))
                        }
                    )
                }
            )
        )
        .border(LiquidGlassOptics.RIM_STROKE_WIDTH, rimColor, shape)
}

/**
 * Convenience accessor for adaptive card background color based on active theme mode.
 * Falls back to solid opaque color when Performance Mode is active.
 */
@Composable
fun liquidGlassCardColor(isElevated: Boolean = false): Color {
    val isGlass = isLiquidGlassActive()
    return if (isGlass) {
        if (isElevated) LiquidGlassTokens.GlassSurfaceElevated else LiquidGlassTokens.GlassCard
    } else {
        if (isElevated) LiquidGlassTokens.ClassicSurfaceElevated else LiquidGlassTokens.ClassicCard
    }
}

/**
 * Convenience accessor for adaptive border stroke based on active theme mode.
 */
@Composable
fun liquidGlassBorder(alpha: Float = 0.28f): BorderStroke {
    val isGlass = isLiquidGlassActive()
    return if (isGlass) {
        BorderStroke(1.dp, LiquidGlassTokens.specularBorder(alpha))
    } else {
        BorderStroke(1.dp, Color.White.copy(alpha = 0.08f))
    }
}

/**
 * Modifier applying iOS-style Liquid Glass when enabled, or classic dark card when disabled.
 */
@Composable
fun Modifier.liquidGlassSurface(
    shape: Shape = RoundedCornerShape(18.dp),
    isElevated: Boolean = false,
    borderAlpha: Float = 0.28f
): Modifier {
    val isGlass = isLiquidGlassActive()
    if (!isGlass) {
        return this
            .clip(shape)
            .background(if (isElevated) LiquidGlassTokens.ClassicSurfaceElevated else LiquidGlassTokens.ClassicCard)
            .border(
                width = 1.dp,
                color = LiquidGlassTokens.ClassicBorderColor,
                shape = shape
            )
    }
    return if (shape is CornerBasedShape) {
        this.lightweightLiquidGlass(
            shape = shape,
            tintAlpha = if (isElevated) 0.68f else 0.56f,
            rimAlpha = borderAlpha
        )
    } else {
        this
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (isElevated) 0.12f else 0.07f),
                        Color(0xFF101018).copy(alpha = if (isElevated) 0.70f else 0.58f)
                    )
                )
            )
            .border(
                width = 1.dp,
                brush = LiquidGlassTokens.specularBorder(alpha = borderAlpha),
                shape = shape
            )
    }
}

/**
 * Reusable surface container that seamlessly switches between Liquid Glass (iOS)
 * and Classic Dark theme based on the user's Settings toggle and device capability.
 */
@Composable
fun LiquidGlassContainer(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(18.dp),
    isElevated: Boolean = false,
    borderAlpha: Float = 0.28f,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val isGlass = isLiquidGlassActive()
    val surfaceColor = if (isGlass) {
        if (isElevated) LiquidGlassTokens.GlassSurfaceElevated else LiquidGlassTokens.GlassCard
    } else {
        if (isElevated) LiquidGlassTokens.ClassicSurfaceElevated else LiquidGlassTokens.ClassicCard
    }

    val borderStroke = if (isGlass) {
        BorderStroke(1.dp, LiquidGlassTokens.specularBorder(borderAlpha))
    } else {
        BorderStroke(1.dp, LiquidGlassTokens.ClassicBorderColor)
    }

    val rimMod = if (isGlass && shape is CornerBasedShape) {
        Modifier.liquidGlassRim(shape = shape, highlightAlpha = 0.42f)
    } else {
        Modifier
    }

    Surface(
        onClick = onClick ?: {},
        enabled = onClick != null,
        modifier = modifier
            .then(rimMod)
            .clip(shape)
            .border(borderStroke, shape),
        shape = shape,
        color = surfaceColor
    ) {
        content()
    }
}
