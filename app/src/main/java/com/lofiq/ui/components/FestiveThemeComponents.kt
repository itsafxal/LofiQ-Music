package com.lofiq.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.core.theme.FestiveLogoOrnament
import com.lofiq.core.theme.FestiveParticleEffect
import com.lofiq.core.theme.FestivePreset
import com.lofiq.core.theme.FestiveThemeState
import com.lofiq.core.theme.LocalFestiveTheme
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.LiquidGlassTokens
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import com.lofiq.ui.theme.LocalReducedMotionEnabled
import com.lofiq.ui.theme.TextSecondary
import com.lofiq.ui.theme.isLiquidGlassActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private data class FestiveParticleSeed(
    val xFraction: Float,
    val yFraction: Float,
    val speedFactor: Float,
    val radiusDp: Float,
    val swayAmpDp: Float,
    val phaseOffset: Float,
    val alpha: Float,
    val isAccentTint: Boolean
)

/**
 * Lightweight, lifecycle-aware seasonal ambient backdrop layered inside MainScreen's backdrop
 * source. Automatically pauses animations when backgrounded, inside Full Player, or under
 * Performance Mode / Reduced Motion so frame pacing and battery life remain unaffected.
 */
@Composable
fun FestiveAtmosphereOverlay(
    festiveTheme: FestiveThemeState = LocalFestiveTheme.current,
    isActive: Boolean = true,
    glowAlphaScale: Float = 1f,
    particleAlphaScale: Float = 1f,
    modifier: Modifier = Modifier
) {
    if (!festiveTheme.isActive) return

    val reduceMotion = LocalPerformanceModeEnabled.current || LocalReducedMotionEnabled.current
    val shouldAnimate = isActive && !reduceMotion && festiveTheme.effect != FestiveParticleEffect.NONE

    val seeds = remember(festiveTheme.effect) {
        List(26) { index ->
            val f1 = ((index * 73 + 19) % 100) / 100f
            val f2 = ((index * 41 + 7) % 100) / 100f
            val f3 = ((index * 29 + 13) % 100) / 100f
            FestiveParticleSeed(
                xFraction = f1,
                yFraction = f2,
                speedFactor = 0.55f + (f3 * 0.75f),
                radiusDp = 1.6f + ((index % 4) * 0.9f),
                swayAmpDp = 6f + ((index % 5) * 3.5f),
                phaseOffset = (index * 0.618f) * 2f * PI.toFloat(),
                alpha = 0.22f + ((index % 5) * 0.11f),
                isAccentTint = index % 5 == 0
            )
        }
    }

    var elapsedMs by remember(shouldAnimate) { mutableLongStateOf(0L) }
    LaunchedEffect(shouldAnimate) {
        if (!shouldAnimate) return@LaunchedEffect
        val startFrameMs = withFrameMillis { it }
        while (true) {
            withFrameMillis { now ->
                elapsedMs = now - startFrameMs
            }
        }
    }

    Canvas(modifier = modifier.fillMaxSize()) {
        // Subtle ambient festive radial glow designed for Black Liquid Glass contrast
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    festiveTheme.primaryColor.copy(alpha = 0.16f * glowAlphaScale),
                    festiveTheme.primaryColor.copy(alpha = 0.04f * glowAlphaScale),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.86f, size.height * 0.12f),
                radius = size.width * 0.82f
            ),
            radius = size.width * 0.82f,
            center = Offset(size.width * 0.86f, size.height * 0.12f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    festiveTheme.secondaryColor.copy(alpha = 0.13f * glowAlphaScale),
                    festiveTheme.secondaryColor.copy(alpha = 0.03f * glowAlphaScale),
                    Color.Transparent
                ),
                center = Offset(size.width * 0.14f, size.height * 0.42f),
                radius = size.width * 0.72f
            ),
            radius = size.width * 0.72f,
            center = Offset(size.width * 0.14f, size.height * 0.42f)
        )

        // Delicate translucent crescent watermark on Eid even when animations are paused
        if (festiveTheme.effect == FestiveParticleEffect.CRESCENT_STARS) {
            val moonCenter = Offset(size.width * 0.84f, size.height * 0.13f)
            val moonRadius = 26.dp.toPx()
            drawCircle(
                color = festiveTheme.secondaryColor.copy(alpha = 0.16f),
                radius = moonRadius,
                center = moonCenter
            )
            drawCircle(
                color = Color(0xFF0A0A0C),
                radius = moonRadius * 0.82f,
                center = Offset(moonCenter.x + moonRadius * 0.36f, moonCenter.y - moonRadius * 0.18f)
            )
        }

        if (!shouldAnimate) return@Canvas

        val tSec = elapsedMs / 1000f
        when (festiveTheme.effect) {
            FestiveParticleEffect.SNOW -> {
                for (i in seeds.indices) {
                    val p = seeds[i]
                    val yProgress = (p.yFraction + tSec * 0.042f * p.speedFactor) % 1f
                    val y = yProgress * size.height
                    val sway = sin((tSec * 1.15f + p.phaseOffset).toDouble()).toFloat() * p.swayAmpDp.dp.toPx()
                    val x = (p.xFraction * size.width + sway).coerceIn(0f, size.width)
                    val r = p.radiusDp.dp.toPx()
                    val color = if (p.isAccentTint) {
                        Color(0xFFE0F2FE).copy(alpha = p.alpha * 0.9f * particleAlphaScale)
                    } else {
                        Color.White.copy(alpha = p.alpha * particleAlphaScale)
                    }
                    drawCircle(color = color, radius = r, center = Offset(x, y))
                    if (r >= 3.2.dp.toPx()) {
                        drawCircle(
                            color = Color.White.copy(alpha = p.alpha * 0.35f * particleAlphaScale),
                            radius = r * 1.65f,
                            center = Offset(x, y)
                        )
                    }
                }
            }

            FestiveParticleEffect.SPARKLES, FestiveParticleEffect.CRESCENT_STARS -> {
                for (i in seeds.indices) {
                    val p = seeds[i]
                    val twinkle = (0.35f + 0.65f * ((sin((tSec * 2.1f * p.speedFactor + p.phaseOffset).toDouble()).toFloat() + 1f) * 0.5f))
                    val x = p.xFraction * size.width
                    val y = p.yFraction * size.height * 0.78f
                    val r = p.radiusDp.dp.toPx() * (0.7f + 0.4f * twinkle)
                    val base = if (p.isAccentTint) festiveTheme.primaryColor else festiveTheme.secondaryColor
                    drawCircle(color = base.copy(alpha = p.alpha * twinkle * particleAlphaScale), radius = r, center = Offset(x, y))
                }
            }

            FestiveParticleEffect.PETALS -> {
                for (i in seeds.indices) {
                    val p = seeds[i]
                    val yProgress = (p.yFraction + tSec * 0.036f * p.speedFactor) % 1f
                    val y = yProgress * size.height
                    val sway = cos((tSec * 1.4f + p.phaseOffset).toDouble()).toFloat() * p.swayAmpDp.dp.toPx()
                    val x = (p.xFraction * size.width + sway).coerceIn(0f, size.width)
                    val petalColor = if (p.isAccentTint) festiveTheme.secondaryColor else festiveTheme.primaryColor
                    drawOval(
                        color = petalColor.copy(alpha = p.alpha * 0.85f * particleAlphaScale),
                        topLeft = Offset(x, y),
                        size = Size(p.radiusDp.dp.toPx() * 2.1f, p.radiusDp.dp.toPx() * 1.2f)
                    )
                }
            }

            FestiveParticleEffect.DIYA_GLOW -> {
                for (i in seeds.indices) {
                    val p = seeds[i]
                    val yProgress = (1f - ((p.yFraction + tSec * 0.038f * p.speedFactor) % 1f))
                    val y = yProgress * size.height
                    val sway = sin((tSec * 1.6f + p.phaseOffset).toDouble()).toFloat() * (p.swayAmpDp * 0.65f).dp.toPx()
                    val x = (p.xFraction * size.width + sway).coerceIn(0f, size.width)
                    val r = p.radiusDp.dp.toPx()
                    drawCircle(
                        color = festiveTheme.secondaryColor.copy(alpha = p.alpha * 0.85f * particleAlphaScale),
                        radius = r,
                        center = Offset(x, y)
                    )
                }
            }

            FestiveParticleEffect.NONE -> Unit
        }
    }
}

/**
 * Brand logo with an optional unobtrusive seasonal ornament (e.g., tilted crimson Santa hat
 * perched cleanly atop the LofiQ mark during Christmas).
 */
@Composable
fun FestiveBrandLogo(
    size: Dp = 34.dp,
    festiveTheme: FestiveThemeState = LocalFestiveTheme.current,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.CenterStart
    ) {
        LofiQLogo(size = size, asBadge = false)
        if (festiveTheme.isActive && festiveTheme.logoOrnament != FestiveLogoOrnament.NONE) {
            Canvas(
                modifier = Modifier
                    .size(22.dp)
                    .align(Alignment.TopEnd)
                    .offset(x = 7.dp, y = (-8).dp)
            ) {
                when (festiveTheme.logoOrnament) {
                    FestiveLogoOrnament.SANTA_HAT -> drawSantaHatOrnament()
                    FestiveLogoOrnament.CROWN -> drawCrownOrnament(festiveTheme.primaryColor)
                    FestiveLogoOrnament.CRESCENT -> drawCrescentOrnament(festiveTheme.secondaryColor)
                    FestiveLogoOrnament.POOKALAM -> drawPookalamOrnament(festiveTheme.primaryColor, festiveTheme.secondaryColor)
                    FestiveLogoOrnament.DIYA -> drawDiyaOrnament(festiveTheme.primaryColor, festiveTheme.secondaryColor)
                    FestiveLogoOrnament.HEART -> drawHeartOrnament(festiveTheme.primaryColor)
                    FestiveLogoOrnament.NONE -> Unit
                }
            }
        }
    }
}

/**
 * Minimal Liquid Glass seasonal pill shown beside the brand mark in the Home header.
 */
@Composable
fun FestiveHeaderPill(
    festiveTheme: FestiveThemeState = LocalFestiveTheme.current,
    modifier: Modifier = Modifier
) {
    if (!festiveTheme.isActive || festiveTheme.badgeLabel.isBlank()) return
    val isGlass = isLiquidGlassActive()

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = festiveTheme.primaryColor.copy(alpha = if (isGlass) 0.16f else 0.20f),
        border = BorderStroke(
            width = 0.8.dp,
            brush = Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.34f),
                    festiveTheme.primaryColor.copy(alpha = 0.45f)
                )
            )
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            FestiveMiniEmblem(
                preset = festiveTheme.preset,
                primary = festiveTheme.primaryColor,
                secondary = festiveTheme.secondaryColor,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = festiveTheme.badgeLabel,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = AccentWhite,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                    letterSpacing = 0.1.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Sleek dismissible Liquid Glass festive card rendered cleanly near the top of HomeScreen.
 * Shows a friendly Santa / festival emblem and automatically stays dismissed per eventId.
 */
@Composable
fun FestiveGreetingBanner(
    festiveTheme: FestiveThemeState = LocalFestiveTheme.current,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!festiveTheme.isActive || !festiveTheme.showGreetingBanner) return

    val haptics = rememberHaptics()
    val isLiquidGlass = isLiquidGlassActive()

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = if (isLiquidGlass) LiquidGlassTokens.CardGlassFill else Color(0xFF15151A),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(
            width = 1.dp,
            brush = Brush.linearGradient(
                listOf(
                    Color.White.copy(alpha = 0.24f),
                    festiveTheme.primaryColor.copy(alpha = 0.38f),
                    festiveTheme.secondaryColor.copy(alpha = 0.28f)
                )
            )
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            festiveTheme.primaryColor.copy(alpha = 0.14f),
                            festiveTheme.secondaryColor.copy(alpha = 0.08f),
                            Color.Transparent
                        )
                    )
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Festive Medallion Emblem (Santa Claus for Christmas, Crescent for Eid, etc.)
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    festiveTheme.primaryColor.copy(alpha = 0.30f),
                                    Color.White.copy(alpha = 0.06f)
                                )
                            )
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(32.dp)) {
                        when (festiveTheme.preset) {
                            FestivePreset.CHRISTMAS -> drawJollySantaFace()
                            FestivePreset.NEW_YEAR -> drawCrownOrnament(festiveTheme.primaryColor)
                            FestivePreset.EID -> drawCrescentOrnament(festiveTheme.secondaryColor)
                            FestivePreset.ONAM -> drawPookalamOrnament(festiveTheme.primaryColor, festiveTheme.secondaryColor)
                            FestivePreset.DIWALI -> drawDiyaOrnament(festiveTheme.primaryColor, festiveTheme.secondaryColor)
                            FestivePreset.VALENTINES -> drawHeartOrnament(festiveTheme.primaryColor)
                            FestivePreset.CUSTOM, FestivePreset.NONE -> drawCrownOrnament(festiveTheme.primaryColor)
                        }
                    }
                }

                Spacer(modifier = Modifier.width(14.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = festiveTheme.title,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            color = AccentWhite,
                            fontSize = 15.5.sp,
                            letterSpacing = (-0.2).sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (festiveTheme.subtitle.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = festiveTheme.subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = TextSecondary,
                                fontSize = 12.sp,
                                lineHeight = 16.sp
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(
                    onClick = {
                        haptics.play(Haptic.Tap)
                        onDismiss()
                    },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss festive banner",
                        tint = Color.White.copy(alpha = 0.50f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/**
 * Compact ornament canvas badge that can be placed delicately atop MiniPlayer artwork
 * or Player emblems without altering card sizing.
 */
@Composable
fun FestiveOrnamentBadge(
    festiveTheme: FestiveThemeState = LocalFestiveTheme.current,
    size: Dp = 18.dp,
    modifier: Modifier = Modifier
) {
    if (!festiveTheme.isActive || festiveTheme.logoOrnament == FestiveLogoOrnament.NONE) return
    Canvas(modifier = modifier.size(size)) {
        when (festiveTheme.logoOrnament) {
            FestiveLogoOrnament.SANTA_HAT -> drawSantaHatOrnament()
            FestiveLogoOrnament.CROWN -> drawCrownOrnament(festiveTheme.primaryColor)
            FestiveLogoOrnament.CRESCENT -> drawCrescentOrnament(festiveTheme.secondaryColor)
            FestiveLogoOrnament.POOKALAM -> drawPookalamOrnament(festiveTheme.primaryColor, festiveTheme.secondaryColor)
            FestiveLogoOrnament.DIYA -> drawDiyaOrnament(festiveTheme.primaryColor, festiveTheme.secondaryColor)
            FestiveLogoOrnament.HEART -> drawHeartOrnament(festiveTheme.primaryColor)
            FestiveLogoOrnament.NONE -> Unit
        }
    }
}

/**
 * Miniature vector emblem for inline headers (e.g. Full Player "NOW PLAYING").
 */
@Composable
fun FestiveMiniEmblem(
    festiveTheme: FestiveThemeState = LocalFestiveTheme.current,
    modifier: Modifier = Modifier
) {
    if (!festiveTheme.isActive) return
    FestiveMiniEmblem(
        preset = festiveTheme.preset,
        primary = festiveTheme.primaryColor,
        secondary = festiveTheme.secondaryColor,
        modifier = modifier
    )
}

@Composable
private fun FestiveMiniEmblem(
    preset: FestivePreset,
    primary: Color,
    secondary: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        when (preset) {
            FestivePreset.CHRISTMAS -> drawSnowflakeEmblem(Color.White)
            FestivePreset.EID -> drawCrescentOrnament(secondary)
            FestivePreset.ONAM -> drawPookalamOrnament(primary, secondary)
            FestivePreset.DIWALI -> drawDiyaOrnament(primary, secondary)
            FestivePreset.VALENTINES -> drawHeartOrnament(primary)
            FestivePreset.NEW_YEAR, FestivePreset.CUSTOM -> drawCrownOrnament(primary)
            FestivePreset.NONE -> Unit
        }
    }
}

private fun DrawScope.drawSantaHatOrnament() {
    val w = size.width
    val h = size.height
    rotate(degrees = 16f, pivot = Offset(w * 0.45f, h * 0.6f)) {
        val hatBody = Path().apply {
            moveTo(w * 0.14f, h * 0.72f)
            lineTo(w * 0.76f, h * 0.72f)
            quadraticTo(w * 0.70f, h * 0.25f, w * 0.42f, h * 0.16f)
            quadraticTo(w * 0.22f, h * 0.34f, w * 0.14f, h * 0.72f)
            close()
        }
        drawPath(hatBody, color = Color(0xFFD92B3A))

        // White fluffy fur cuff
        drawRoundRect(
            color = Color(0xFFF8FAFC),
            topLeft = Offset(w * 0.10f, h * 0.66f),
            size = Size(w * 0.70f, h * 0.20f),
            cornerRadius = CornerRadius(h * 0.10f, h * 0.10f)
        )
        // Fluffy white pom-pom at the tip
        drawCircle(
            color = Color(0xFFF8FAFC),
            radius = w * 0.11f,
            center = Offset(w * 0.40f, h * 0.17f)
        )
    }
}

private fun DrawScope.drawJollySantaFace() {
    val w = size.width
    val h = size.height
    // Red Santa cap
    val cap = Path().apply {
        moveTo(w * 0.20f, h * 0.45f)
        lineTo(w * 0.80f, h * 0.45f)
        quadraticTo(w * 0.76f, h * 0.12f, w * 0.48f, h * 0.10f)
        quadraticTo(w * 0.25f, h * 0.16f, w * 0.20f, h * 0.45f)
        close()
    }
    drawPath(cap, color = Color(0xFFD92B3A))
    drawCircle(color = Color.White, radius = w * 0.085f, center = Offset(w * 0.56f, h * 0.11f))

    // Warm face
    drawCircle(
        color = Color(0xFFFED7AA),
        radius = w * 0.24f,
        center = Offset(w * 0.50f, h * 0.54f)
    )
    // Rosy cheeks
    drawCircle(color = Color(0xFFF87171).copy(alpha = 0.65f), radius = w * 0.05f, center = Offset(w * 0.36f, h * 0.57f))
    drawCircle(color = Color(0xFFF87171).copy(alpha = 0.65f), radius = w * 0.05f, center = Offset(w * 0.64f, h * 0.57f))

    // White beard
    val beard = Path().apply {
        moveTo(w * 0.25f, h * 0.58f)
        quadraticTo(w * 0.50f, h * 0.96f, w * 0.75f, h * 0.58f)
        quadraticTo(w * 0.50f, h * 0.68f, w * 0.25f, h * 0.58f)
        close()
    }
    drawPath(beard, color = Color(0xFFF8FAFC))

    // Hat fur cuff
    drawRoundRect(
        color = Color(0xFFF8FAFC),
        topLeft = Offset(w * 0.18f, h * 0.39f),
        size = Size(w * 0.64f, h * 0.11f),
        cornerRadius = CornerRadius(h * 0.06f, h * 0.06f)
    )

    // Friendly eyes + nose
    drawCircle(color = Color(0xFF1F2937), radius = w * 0.032f, center = Offset(w * 0.41f, h * 0.53f))
    drawCircle(color = Color(0xFF1F2937), radius = w * 0.032f, center = Offset(w * 0.59f, h * 0.53f))
    drawCircle(color = Color(0xFFEF4444), radius = w * 0.042f, center = Offset(w * 0.50f, h * 0.57f))
}

private fun DrawScope.drawSnowflakeEmblem(color: Color) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val r = size.minDimension * 0.42f
    val stroke = 1.4.dp.toPx()
    for (angle in listOf(0f, 60f, 120f)) {
        val rad = Math.toRadians(angle.toDouble())
        val dx = (cos(rad) * r).toFloat()
        val dy = (sin(rad) * r).toFloat()
        drawLine(
            color = color,
            start = Offset(cx - dx, cy - dy),
            end = Offset(cx + dx, cy + dy),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

private fun DrawScope.drawCrownOrnament(color: Color) {
    val w = size.width
    val h = size.height
    val path = Path().apply {
        moveTo(w * 0.16f, h * 0.78f)
        lineTo(w * 0.16f, h * 0.36f)
        lineTo(w * 0.36f, h * 0.54f)
        lineTo(w * 0.50f, h * 0.24f)
        lineTo(w * 0.64f, h * 0.54f)
        lineTo(w * 0.84f, h * 0.36f)
        lineTo(w * 0.84f, h * 0.78f)
        close()
    }
    drawPath(path, color = color)
}

private fun DrawScope.drawCrescentOrnament(color: Color) {
    val cx = size.width * 0.48f
    val cy = size.height * 0.52f
    val r = size.minDimension * 0.36f
    drawCircle(color = color, radius = r, center = Offset(cx, cy))
    drawCircle(
        color = Color(0xFF101014),
        radius = r * 0.78f,
        center = Offset(cx + r * 0.36f, cy - r * 0.18f)
    )
    drawCircle(color = color, radius = r * 0.15f, center = Offset(cx + r * 0.65f, cy - r * 0.32f))
}

private fun DrawScope.drawPookalamOrnament(primary: Color, secondary: Color) {
    val cx = size.width / 2f
    val cy = size.height / 2f
    val r = size.minDimension * 0.38f
    drawCircle(color = secondary.copy(alpha = 0.85f), radius = r, center = Offset(cx, cy), style = Stroke(width = 2.dp.toPx()))
    drawCircle(color = primary, radius = r * 0.52f, center = Offset(cx, cy))
}

private fun DrawScope.drawDiyaOrnament(primary: Color, secondary: Color) {
    val w = size.width
    val h = size.height
    val flame = Path().apply {
        moveTo(w * 0.50f, h * 0.16f)
        quadraticTo(w * 0.68f, h * 0.42f, w * 0.50f, h * 0.56f)
        quadraticTo(w * 0.32f, h * 0.42f, w * 0.50f, h * 0.16f)
        close()
    }
    drawPath(flame, color = secondary)
    val bowl = Path().apply {
        moveTo(w * 0.18f, h * 0.58f)
        lineTo(w * 0.82f, h * 0.58f)
        quadraticTo(w * 0.70f, h * 0.86f, w * 0.30f, h * 0.86f)
        close()
    }
    drawPath(bowl, color = primary)
}

private fun DrawScope.drawHeartOrnament(color: Color) {
    val w = size.width
    val h = size.height
    val heart = Path().apply {
        moveTo(w * 0.50f, h * 0.82f)
        cubicTo(w * 0.10f, h * 0.56f, w * 0.14f, h * 0.22f, w * 0.50f, h * 0.38f)
        cubicTo(w * 0.86f, h * 0.22f, w * 0.90f, h * 0.56f, w * 0.50f, h * 0.82f)
        close()
    }
    drawPath(heart, color = color)
}
