package com.lofiq.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.lofiq.core.common.AppIconTheme
import kotlinx.coroutines.launch

val LocalAppIconTheme = compositionLocalOf { AppIconTheme.PURPLE }
val LocalBrandColor = compositionLocalOf { AccentWhite }
val LocalIsTvDevice = compositionLocalOf { false }

fun isTelevisionDevice(context: Context): Boolean {
    if (com.lofiq.BuildConfig.IS_TV_FLAVOR) return true
    val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
    if (uiMode == Configuration.UI_MODE_TYPE_TELEVISION) return true
    val pm = context.packageManager
    return pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
        !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
}

/**
 * Combined touch ripple + crisp high-contrast D-pad/TV focus outline.
 * On touch phones, FocusInteraction is not held during taps so touch UI remains identical;
 * on Android TV / D-pad / keyboard navigation, focused controls receive an unmistakable luminous frame.
 */
class LofiQFocusAndRippleIndication : IndicationNodeFactory {
    private val rippleDelegate = ripple()

    override fun create(interactionSource: InteractionSource): DelegatableNode {
        val rippleNode = rippleDelegate.create(interactionSource)
        return FocusHighlightNode(interactionSource, rippleNode)
    }

    override fun hashCode(): Int = rippleDelegate.hashCode() * 31 + 17

    override fun equals(other: Any?): Boolean = other is LofiQFocusAndRippleIndication

    private class FocusHighlightNode(
        private val interactionSource: InteractionSource,
        rippleNode: DelegatableNode
    ) : DelegatingNode(), DrawModifierNode {
        private var isFocused = false

        init {
            delegate(rippleNode)
        }

        override fun onAttach() {
            coroutineScope.launch {
                val activeFocus = mutableListOf<FocusInteraction.Focus>()
                interactionSource.interactions.collect { interaction ->
                    when (interaction) {
                        is FocusInteraction.Focus -> {
                            activeFocus.add(interaction)
                            if (!isFocused) {
                                isFocused = true
                                invalidateDraw()
                            }
                        }
                        is FocusInteraction.Unfocus -> {
                            activeFocus.remove(interaction.focus)
                            val nowFocused = activeFocus.isNotEmpty()
                            if (isFocused != nowFocused) {
                                isFocused = nowFocused
                                invalidateDraw()
                            }
                        }
                    }
                }
            }
        }

        override fun ContentDrawScope.draw() {
            drawContent()
            if (isFocused) {
                val strokeWidthPx = 2.5.dp.toPx()
                val halfStroke = strokeWidthPx / 2f
                val cornerRadiusPx = minOf(14.dp.toPx(), size.minDimension / 2f)
                val corner = CornerRadius(cornerRadiusPx, cornerRadiusPx)
                drawRoundRect(
                    color = AccentWhite.copy(alpha = 0.14f),
                    cornerRadius = corner
                )
                drawRoundRect(
                    color = AccentWhite.copy(alpha = 0.96f),
                    topLeft = Offset(halfStroke, halfStroke),
                    size = Size(
                        (size.width - strokeWidthPx).coerceAtLeast(0f),
                        (size.height - strokeWidthPx).coerceAtLeast(0f)
                    ),
                    cornerRadius = CornerRadius(
                        (cornerRadiusPx - halfStroke).coerceAtLeast(0f),
                        (cornerRadiusPx - halfStroke).coerceAtLeast(0f)
                    ),
                    style = Stroke(width = strokeWidthPx)
                )
            }
        }
    }
}

private val DarkColorScheme = darkColorScheme(
    primary = AccentWhite,
    onPrimary = BackgroundBlack,
    primaryContainer = SurfaceElevated,
    onPrimaryContainer = TextPrimary,
    secondary = AccentGray,
    onSecondary = TextPrimary,
    background = BackgroundBlack,
    onBackground = TextPrimary,
    surface = SurfaceBlack,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceCard,
    onSurfaceVariant = TextSecondary,
    outline = SurfaceBorder
)

@Composable
fun LofiQTheme(
    content: @Composable () -> Unit
) {
    val colorScheme = DarkColorScheme
    val view = LocalView.current
    val context = LocalContext.current
    val isTv = remember(context) { isTelevisionDevice(context) }
    val focusAndRippleIndication = remember { LofiQFocusAndRippleIndication() }
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            @Suppress("DEPRECATION")
            window.statusBarColor = BackgroundBlack.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = BackgroundBlack.toArgb()
            WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = false
            WindowCompat.getInsetsController(window, view).isAppearanceLightNavigationBars = false
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography
    ) {
        CompositionLocalProvider(
            LocalIsTvDevice provides isTv,
            LocalIndication provides focusAndRippleIndication,
            content = content
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
