package com.lofiq.ui.components.splash

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.R
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.BackgroundBlack
import com.lofiq.ui.theme.LocalBrandColor
import kotlinx.coroutines.delay

/**
 * Premium Animated LofiQ Logo Splash Screen inspired by BitChord.
 *
 * Sequence of Events:
 * 1. Deep Midnight Backdrop with subtle radial atmospheric depth.
 * 2. Three Sound Waves revealed sequentially (Inner -> Mid -> Outer) with smooth scale/fade.
 * 3. Fluid Music Note entrance with subtle spring overshoot and rotation.
 * 4. Merging with luminous ambient glow of the brand color.
 * 5. Elegant typography reveal: "LofiQ" tracking expand + "Music without limits".
 * 6. Automatically finishes in ~1400ms or instantly on user tap.
 */
@Composable
fun LofiQAnimatedSplashScreen(
    onSplashFinished: () -> Unit,
    isDataReady: Boolean = true,
    modifier: Modifier = Modifier
) {
    val brandColor = LocalBrandColor.current
    var animationStage by remember { mutableIntStateOf(0) }
    var minAnimationFinished by remember { mutableStateOf(false) }

    // Sequential timing trigger for the aesthetic logo unfold (~1100ms)
    LaunchedEffect(Unit) {
        animationStage = 1 // Start inner wave
        delay(160)
        animationStage = 2 // Start mid wave
        delay(160)
        animationStage = 3 // Start outer wave
        delay(180)
        animationStage = 4 // Music note enters
        delay(220)
        animationStage = 5 // Glow & typography merge
        delay(380)
        minAnimationFinished = true
    }

    // Smart completion gate: finishes when minimum aesthetic animation has unfolded
    // AND data is ready from disk/cache
    LaunchedEffect(minAnimationFinished, isDataReady) {
        if (minAnimationFinished && isDataReady) {
            onSplashFinished()
        }
    }

    // Safety timeout: never block the user for more than 1600ms even on empty/cold cache
    LaunchedEffect(Unit) {
        delay(1600)
        onSplashFinished()
    }

    // Animation Transitions
    val wave1Progress by animateFloatAsState(
        targetValue = if (animationStage >= 1) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
        label = "Wave1Progress"
    )

    val wave2Progress by animateFloatAsState(
        targetValue = if (animationStage >= 2) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
        label = "Wave2Progress"
    )

    val wave3Progress by animateFloatAsState(
        targetValue = if (animationStage >= 3) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow),
        label = "Wave3Progress"
    )

    val noteTranslationY by animateFloatAsState(
        targetValue = if (animationStage >= 4) 0f else 32f,
        animationSpec = spring(dampingRatio = 0.70f, stiffness = Spring.StiffnessMediumLow),
        label = "NoteTranslationY"
    )

    val noteRotation by animateFloatAsState(
        targetValue = if (animationStage >= 4) 0f else -12f,
        animationSpec = spring(dampingRatio = 0.65f, stiffness = Spring.StiffnessLow),
        label = "NoteRotation"
    )

    val noteAlpha by animateFloatAsState(
        targetValue = if (animationStage >= 4) 1f else 0f,
        animationSpec = tween(durationMillis = 320, easing = FastOutSlowInEasing),
        label = "NoteAlpha"
    )

    val glowAlpha by animateFloatAsState(
        targetValue = if (animationStage >= 5) 1f else 0f,
        animationSpec = tween(durationMillis = 500, easing = FastOutSlowInEasing),
        label = "GlowAlpha"
    )

    val textAlpha by animateFloatAsState(
        targetValue = if (animationStage >= 5) 1f else 0f,
        animationSpec = tween(durationMillis = 400, easing = LinearOutSlowInEasing),
        label = "TextAlpha"
    )

    val textLetterSpacing by animateFloatAsState(
        targetValue = if (animationStage >= 5) 3.5f else 0.5f,
        animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
        label = "TextTracking"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(BackgroundBlack)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onSplashFinished
            ),
        contentAlignment = Alignment.Center
    ) {
        // Atmospheric Ambient Background Glow (Fluid brand pulse)
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (glowAlpha > 0f) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            brandColor.copy(alpha = 0.28f * glowAlpha),
                            brandColor.copy(alpha = 0.08f * glowAlpha),
                            Color.Transparent
                        ),
                        center = center,
                        radius = size.width * 0.75f
                    ),
                    radius = size.width * 0.75f,
                    center = center
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // LofiQ Sequential Symbol Animation Stage
            Box(
                modifier = Modifier
                    .size(130.dp),
                contentAlignment = Alignment.Center
            ) {
                // 1. Sequential Sound Wave Arcs Canvas
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeWidthPx = 3.6.dp.toPx()
                    val arcColor = AccentWhite

                    // Wave 1: Innermost Arc
                    if (wave1Progress > 0f) {
                        val r1 = 28.dp.toPx()
                        drawArc(
                            color = arcColor.copy(alpha = 0.90f * wave1Progress),
                            startAngle = 135f,
                            sweepAngle = 90f,
                            useCenter = false,
                            topLeft = Offset(center.x - r1 - 12.dp.toPx(), center.y - r1),
                            size = Size(r1 * 2, r1 * 2),
                            style = Stroke(width = strokeWidthPx, cap = StrokeCap.Round)
                        )
                    }

                    // Wave 2: Middle Arc
                    if (wave2Progress > 0f) {
                        val r2 = 42.dp.toPx()
                        drawArc(
                            color = arcColor.copy(alpha = 0.75f * wave2Progress),
                            startAngle = 135f,
                            sweepAngle = 90f,
                            useCenter = false,
                            topLeft = Offset(center.x - r2 - 12.dp.toPx(), center.y - r2),
                            size = Size(r2 * 2, r2 * 2),
                            style = Stroke(width = strokeWidthPx, cap = StrokeCap.Round)
                        )
                    }

                    // Wave 3: Outermost Arc
                    if (wave3Progress > 0f) {
                        val r3 = 56.dp.toPx()
                        drawArc(
                            color = arcColor.copy(alpha = 0.60f * wave3Progress),
                            startAngle = 135f,
                            sweepAngle = 90f,
                            useCenter = false,
                            topLeft = Offset(center.x - r3 - 12.dp.toPx(), center.y - r3),
                            size = Size(r3 * 2, r3 * 2),
                            style = Stroke(width = strokeWidthPx, cap = StrokeCap.Round)
                        )
                    }
                }

                // 2. Fluid Music Note Symbol
                Box(
                    modifier = Modifier
                        .offset(x = 10.dp, y = noteTranslationY.dp)
                        .rotate(noteRotation)
                        .alpha(noteAlpha)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.app_logo_transparent),
                        contentDescription = "LofiQ Music Glyph",
                        modifier = Modifier.size(68.dp),
                        colorFilter = ColorFilter.tint(AccentWhite)
                    )
                }

                // 3. Merged Glow Beacon
                if (glowAlpha > 0f) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    brandColor.copy(alpha = 0.40f * glowAlpha),
                                    Color.Transparent
                                ),
                                center = center,
                                radius = 60.dp.toPx()
                            ),
                            radius = 60.dp.toPx(),
                            center = center
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(24.dp))

            // 4. Elegant Brand Typography
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.alpha(textAlpha)
            ) {
                Text(
                    text = "LofiQ",
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontWeight = FontWeight.Bold,
                        color = AccentWhite,
                        fontSize = 32.sp,
                        letterSpacing = textLetterSpacing.sp
                    )
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Music without limits",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = Color.White.copy(alpha = 0.55f),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.8.sp
                    )
                )
            }
        }
    }
}
