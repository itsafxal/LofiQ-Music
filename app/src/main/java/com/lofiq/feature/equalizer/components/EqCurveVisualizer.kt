package com.lofiq.feature.equalizer.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.core.audio.dsp.DspMath
import com.lofiq.ui.theme.TextTertiary
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Filter target response visualizer for the equalizer.
 * When [bandFrequencies] are supplied, plots the analytical combined biquad magnitude
 * response across log-frequency (20 Hz - 20 kHz) alongside band center nodes.
 */
@Composable
fun EqCurveVisualizer(
    bandLevels: List<Int>, // in millibels
    minLevel: Int,
    maxLevel: Int,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    bandFrequencies: List<Int> = emptyList(),
    bassBoostStrength: Float = 0f,
    preampDb: Float = 0f,
    activeColor: Color = Color(0xFF00E5FF),
    secondaryColor: Color = Color(0xFF7C4DFF)
) {
    val minDb = (minLevel / 100f).roundToInt()
    val maxDb = (maxLevel / 100f).roundToInt()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(114.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF0A0A0D))
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val width = size.width
            val height = size.height
            val midY = height / 2f
            val curveAlpha = if (enabled) 1f else 0.25f

            val gridColor = Color.White.copy(alpha = 0.06f * curveAlpha)
            val centerGridColor = Color.White.copy(alpha = 0.15f * curveAlpha)

            drawLine(gridColor, Offset(0f, height * 0.15f), Offset(width, height * 0.15f), 1.dp.toPx())
            drawLine(centerGridColor, Offset(0f, midY), Offset(width, midY), 1.2.dp.toPx())
            drawLine(gridColor, Offset(0f, height * 0.85f), Offset(width, height * 0.85f), 1.dp.toPx())

            val useAnalyticalBiquad = bandFrequencies.isNotEmpty() && bandFrequencies.size == bandLevels.size
            val path = Path()
            val fillPath = Path()
            val minRangeDb = (minLevel / 100f).coerceAtMost(-1f)
            val maxRangeDb = (maxLevel / 100f).coerceAtLeast(1f)

            fun dbToY(db: Float): Float {
                val norm = 1f - ((db - minRangeDb) / (maxRangeDb - minRangeDb)).coerceIn(0f, 1f)
                return norm * (height * 0.7f) + (height * 0.15f)
            }

            if (useAnalyticalBiquad) {
                val minLogF = ln(20.0)
                val maxLogF = ln(20_000.0)
                val bandGainsDb = bandLevels.map { DspMath.millibelsToDb(it) }
                val sampleCount = 64

                fillPath.moveTo(0f, height)
                for (step in 0..sampleCount) {
                    val t = step.toFloat() / sampleCount.toFloat()
                    val freq = exp(minLogF + t * (maxLogF - minLogF))
                    val magDb = DspMath.evaluateResponseMagnitudeDb(
                        freqHz = freq,
                        sampleRateHz = 48_000.0,
                        bandFreqsHz = bandFrequencies,
                        bandGainsDb = bandGainsDb,
                        bassBoostStrength = if (enabled) bassBoostStrength else 0f,
                        preampDb = if (enabled) preampDb else 0f
                    )
                    val x = t * width
                    val y = dbToY(magDb)
                    if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    fillPath.lineTo(x, y)
                }
                fillPath.lineTo(width, height)
                fillPath.close()

                if (enabled) {
                    drawPath(
                        path = fillPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                activeColor.copy(alpha = 0.25f),
                                secondaryColor.copy(alpha = 0.08f),
                                Color.Transparent
                            ),
                            startY = 0f,
                            endY = height
                        )
                    )
                }
                drawPath(
                    path = path,
                    brush = Brush.horizontalGradient(
                        colors = if (enabled) listOf(activeColor, secondaryColor, activeColor)
                        else listOf(Color.White.copy(alpha = 0.25f), Color.White.copy(alpha = 0.25f))
                    ),
                    style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                )

                for (i in bandFrequencies.indices) {
                    val f = bandFrequencies[i].toDouble().coerceIn(20.0, 20_000.0)
                    val t = ((ln(f) - minLogF) / (maxLogF - minLogF)).toFloat().coerceIn(0f, 1f)
                    val x = t * width
                    val y = dbToY(bandGainsDb[i])
                    val pt = Offset(x, y)
                    drawCircle(
                        color = if (enabled) activeColor else Color.White.copy(alpha = 0.3f),
                        radius = 3.6.dp.toPx(),
                        center = pt
                    )
                    if (enabled) {
                        drawCircle(color = Color(0xFF0A0A0D), radius = 1.8.dp.toPx(), center = pt)
                    }
                }
            } else {
                val numBands = bandLevels.size.coerceAtLeast(1)
                val points = mutableListOf<Offset>()
                val firstLevel = bandLevels.firstOrNull() ?: 0
                val firstNorm = if (maxLevel > minLevel) {
                    1f - ((firstLevel - minLevel).toFloat() / (maxLevel - minLevel)).coerceIn(0f, 1f)
                } else 0.5f
                points.add(Offset(0f, firstNorm * (height * 0.7f) + (height * 0.15f)))

                for (i in 0 until numBands) {
                    val level = bandLevels.getOrElse(i) { 0 }
                    val norm = if (maxLevel > minLevel) {
                        1f - ((level - minLevel).toFloat() / (maxLevel - minLevel)).coerceIn(0f, 1f)
                    } else 0.5f
                    val x = (i + 0.5f) * (width / numBands)
                    val y = norm * (height * 0.7f) + (height * 0.15f)
                    points.add(Offset(x, y))
                }

                val lastLevel = bandLevels.lastOrNull() ?: 0
                val lastNorm = if (maxLevel > minLevel) {
                    1f - ((lastLevel - minLevel).toFloat() / (maxLevel - minLevel)).coerceIn(0f, 1f)
                } else 0.5f
                points.add(Offset(width, lastNorm * (height * 0.7f) + (height * 0.15f)))

                if (points.isNotEmpty()) {
                    path.moveTo(points.first().x, points.first().y)
                    fillPath.moveTo(0f, height)
                    fillPath.lineTo(points.first().x, points.first().y)
                    for (i in 0 until points.size - 1) {
                        val p0 = if (i > 0) points[i - 1] else points[i]
                        val p1 = points[i]
                        val p2 = points[i + 1]
                        val p3 = if (i + 2 < points.size) points[i + 2] else p2
                        val cp1x = p1.x + (p2.x - p0.x) / 6f
                        val cp1y = p1.y + (p2.y - p0.y) / 6f
                        val cp2x = p2.x - (p3.x - p1.x) / 6f
                        val cp2y = p2.y - (p3.y - p1.y) / 6f
                        path.cubicTo(cp1x, cp1y, cp2x, cp2y, p2.x, p2.y)
                        fillPath.cubicTo(cp1x, cp1y, cp2x, cp2y, p2.x, p2.y)
                    }
                    fillPath.lineTo(width, height)
                    fillPath.close()

                    if (enabled) {
                        drawPath(
                            path = fillPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    activeColor.copy(alpha = 0.25f),
                                    secondaryColor.copy(alpha = 0.08f),
                                    Color.Transparent
                                ),
                                startY = 0f,
                                endY = height
                            )
                        )
                    }
                    drawPath(
                        path = path,
                        brush = Brush.horizontalGradient(
                            colors = if (enabled) listOf(activeColor, secondaryColor, activeColor)
                            else listOf(Color.White.copy(alpha = 0.25f), Color.White.copy(alpha = 0.25f))
                        ),
                        style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round)
                    )
                    for (i in 1..numBands) {
                        val pt = points[i]
                        drawCircle(
                            color = if (enabled) activeColor else Color.White.copy(alpha = 0.3f),
                            radius = 3.6.dp.toPx(),
                            center = pt
                        )
                        if (enabled) {
                            drawCircle(color = Color(0xFF0A0A0D), radius = 1.8.dp.toPx(), center = pt)
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Text(
                text = if (bandFrequencies.isNotEmpty()) "FILTER TARGET CURVE" else "CONFIGURED BAND GAIN",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (enabled) activeColor.copy(alpha = 0.78f) else TextTertiary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 9.sp,
                    letterSpacing = 1.sp
                )
            )
            Text(
                text = "+$maxDb dB / $minDb dB",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = TextTertiary,
                    fontSize = 9.sp
                )
            )
        }
    }
}
