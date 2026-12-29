package com.lofiq.feature.player.pipeline

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.ui.backdrop.backdrops.LayerBackdrop
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import com.lofiq.ui.theme.LocalReducedMotionEnabled
import com.lofiq.ui.theme.isGlassRenderEffectSupported
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.liquidGlass
import kotlin.math.PI
import kotlin.math.sin

/**
 * Compact Liquid Glass audio quality capsule opening the five-stage Audio Pipeline inspector.
 *
 * Renders:
 *  - Lifecycle-aware animated 3-bar audio signal icon (animates strictly while playing & visible)
 *  - Actual quality indicator and verified sample rate (e.g. "HQ · 48 kHz"), never hardcoded
 *  - Subtle navigation chevron without bright gold fills or heavy borders
 */
@Composable
fun AudioPipelineBadge(
    badgeLabel: String,
    badgeColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = true,
    sampleRateText: String? = null,
    isVisible: Boolean = true,
    adaptiveAccent: Color? = null,
    backdrop: LayerBackdrop? = null
) {
    val haptics = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val isPerfMode = LocalPerformanceModeEnabled.current
    val isReducedMotion = LocalReducedMotionEnabled.current
    val isLiquidGlass = isLiquidGlassActive()

    val scale by animateFloatAsState(
        targetValue = if (isPressed && !isPerfMode && !isReducedMotion) 0.95f else 1.0f,
        animationSpec = if (isReducedMotion) androidx.compose.animation.core.snap() else spring(stiffness = Spring.StiffnessMediumLow),
        label = "PipelineCapsuleScale"
    )

    val shouldAnimateSignal = isPlaying && isVisible && !isPerfMode && !isReducedMotion
    val signalPhaseState: State<Float> = if (shouldAnimateSignal) {
        val infiniteTransition = rememberInfiniteTransition(label = "PipelineSignalPhase")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = (2f * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "SignalBarPhase"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    val subtleShimmerState: State<Float> = if (shouldAnimateSignal) {
        val infiniteTransition = rememberInfiniteTransition(label = "PipelineRimGlow")
        infiniteTransition.animateFloat(
            initialValue = 0.16f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "RimAlpha"
        )
    } else {
        remember { mutableFloatStateOf(0.18f) }
    }

    // Subtle adaptive tint blending extracted album color with badge accent without loud gold fills.
    val baseAccent = adaptiveAccent ?: badgeColor
    val signalTint = remember(baseAccent, badgeColor) {
        lerp(Color.White, lerp(baseAccent, badgeColor, 0.35f), 0.38f)
    }

    val displayText = remember(badgeLabel, sampleRateText) {
        val cleanRate = sampleRateText?.takeIf { it.isNotBlank() && it != "—" }
        if (cleanRate != null) "$badgeLabel · $cleanRate" else badgeLabel
    }

    val pillShape = RoundedCornerShape(50)
    val useLiveGlass = isLiquidGlass && !isPerfMode && backdrop != null && isGlassRenderEffectSupported()

    val containerModifier = if (useLiveGlass) {
        modifier
            .graphicsLayer {
                val s = scale
                scaleX = s
                scaleY = s
            }
            .liquidGlass(
                shape = pillShape,
                backdrop = backdrop,
                tintAlpha = 0.26f,
                enableShadow = false,
                highlightAlpha = 0.50f,
                rimColor = signalTint.copy(alpha = 0.24f),
                classicSurfaceColor = Color.White.copy(alpha = 0.10f),
                classicBorderColor = Color.Transparent
            )
    } else {
        modifier
            .graphicsLayer {
                val s = scale
                scaleX = s
                scaleY = s
            }
            .clip(pillShape)
            .background(
                Brush.horizontalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.13f),
                        signalTint.copy(alpha = 0.10f)
                    )
                )
            )
            .drawBehind {
                val rimAlpha = subtleShimmerState.value
                val radiusPx = size.height / 2f
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.White.copy(alpha = rimAlpha + 0.08f),
                            signalTint.copy(alpha = rimAlpha * 0.65f)
                        )
                    ),
                    cornerRadius = CornerRadius(radiusPx, radiusPx),
                    style = Stroke(width = 0.8.dp.toPx())
                )
            }
    }

    Box(
        modifier = containerModifier
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onClick()
                }
            )
            .semantics {
                role = Role.Button
                contentDescription = "Audio Pipeline: $displayText. Tap to open signal path inspector."
            }
            .padding(start = 9.dp, end = 6.dp, top = 4.5.dp, bottom = 4.5.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            // Draw-phase 3-bar audio signal icon (zero recomposition while playing)
            Canvas(modifier = Modifier.size(width = 11.dp, height = 10.dp)) {
                val barCount = 3
                val barWidth = 2.dp.toPx()
                val gap = (size.width - barCount * barWidth) / (barCount - 1)
                val maxH = size.height
                val phase = signalPhaseState.value
                val active = shouldAnimateSignal

                val staticHeights = floatArrayOf(0.48f, 0.85f, 0.58f)
                val phaseOffsets = floatArrayOf(0f, 1.35f, 2.7f)

                for (i in 0 until barCount) {
                    val fraction = if (active) {
                        0.32f + 0.62f * ((sin((phase + phaseOffsets[i]).toDouble()).toFloat() + 1f) * 0.5f)
                    } else {
                        staticHeights[i]
                    }
                    val barH = (maxH * fraction).coerceAtLeast(2.2.dp.toPx())
                    val x = i * (barWidth + gap)
                    val y = (maxH - barH) / 2f
                    drawRoundRect(
                        color = signalTint.copy(alpha = if (isPlaying) 0.95f else 0.70f),
                        topLeft = Offset(x, y),
                        size = Size(barWidth, barH),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                    )
                }
            }

            Text(
                text = displayText,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.SansSerif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                    letterSpacing = 0.2.sp,
                    color = AccentWhite.copy(alpha = 0.92f)
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = AccentWhite.copy(alpha = 0.55f),
                modifier = Modifier.size(13.dp)
            )
        }
    }
}
