package com.lofiq.feature.player.pipeline

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lofiq.core.audio.pipeline.AudioPipelineInfo
import com.lofiq.ui.components.glass.ApplyDialogWindowBackdropBlur
import com.lofiq.ui.components.glass.specularGlassBorder
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.ArtworkAtmospherePalette
import com.lofiq.ui.theme.liquidGlassRim

internal data class PipelineStageSpec(
    val title: String,
    val icon: ImageVector,
    val rows: List<Pair<String, String>>
)

internal fun buildPipelineStageSpecs(info: AudioPipelineInfo): List<PipelineStageSpec> {
    val outputIcon = when {
        info.output.isBluetooth -> Icons.Rounded.BluetoothAudio
        info.output.isHeadphones -> Icons.Rounded.Headphones
        info.output.routeType.contains("USB", ignoreCase = true) -> Icons.Rounded.Usb
        else -> Icons.Rounded.Speaker
    }

    return listOf(
        PipelineStageSpec(
            title = "TRACK INFO",
            icon = Icons.Rounded.Description,
            rows = buildList {
                add("Source" to info.trackInfo.shortSourceName)
                add("Format" to info.trackInfo.codec)
                add("Container" to info.trackInfo.container)
                add("Compression" to info.trackInfo.compressionType)
                add("Bit Depth" to info.trackInfo.bitDepth)
                add("Sample Rate" to info.trackInfo.compactSampleRate)
                add("Bitrate" to info.trackInfo.formattedBitrate)
                if (info.trackInfo.requestedStreamQuality != "—") {
                    add("Requested" to info.trackInfo.requestedStreamQuality)
                }
                if (info.trackInfo.pcmDataRateBps > 0) {
                    add("PCM Data Rate" to info.trackInfo.formattedPcmDataRate)
                }
                add("Channels" to info.trackInfo.compactChannels)
            }
        ),
        PipelineStageSpec(
            title = "DECODER",
            icon = Icons.Rounded.Memory,
            rows = buildList {
                add("Active Slot" to info.activeSlotName)
                add("Decoder Name" to info.decoder.decoderName)
                add("Decoder Type" to info.decoder.decoderType)
                add("Format" to info.decoder.shortPcmFormat)
                add("PCM Rate" to info.decoder.compactSampleRate)
                if (info.decoder.initializationDurationMs >= 0L) {
                    add("Init Time" to info.decoder.formattedInitDuration)
                }
                add("Renderer State" to info.decoder.rendererState)
            }
        ),
        PipelineStageSpec(
            title = "RESAMPLER",
            icon = Icons.Rounded.Tune,
            rows = listOf(
                "I/O Rate" to info.resampler.formattedIoRate,
                "Type" to info.resampler.resamplerType,
                "Status" to info.resampler.statusText,
                "Channels" to info.resampler.channelConversionStatus,
                "Cutoff" to info.resampler.cutoffFrequency,
                "Quality" to info.resampler.qualityMode
            )
        ),
        PipelineStageSpec(
            title = "DSP",
            icon = Icons.Rounded.GraphicEq,
            rows = listOf(
                "DSP Engine" to info.dsp.backendLabel,
                "Session ID" to (if (info.dsp.audioSessionId > 0) "#${info.dsp.audioSessionId}" else "Unassigned"),
                "PCM Format" to info.dsp.pcmFormat,
                "Sample Rate" to info.dsp.compactSampleRate,
                "EQ Status" to info.dsp.eqPresetDisplay,
                "Preamp" to info.dsp.preampDisplay,
                "ReplayGain" to info.dsp.replayGainDisplay,
                "Bass Boost" to info.dsp.bassBoostDisplay,
                "Stereo Width" to info.dsp.stereoExpandDisplay,
                "Protection" to info.dsp.headroomProtectionDisplay,
                "Active FX" to info.dsp.activeEffectsSummary,
                "Gain" to info.dsp.gainDisplay,
                "Measured" to info.dsp.measuredGainDisplay,
                "Audio Buffer" to info.dsp.audioBufferInfo,
                "Output API" to info.dsp.outputApi,
                "Bit-Exact" to info.dsp.bitExactStatus
            )
        ),
        PipelineStageSpec(
            title = "OUTPUT DEVICE",
            icon = outputIcon,
            rows = buildList {
                add("Device" to info.output.deviceName)
                add("Route" to info.output.routeType)
                add("Preferred Route" to info.output.preferredRouteStatus)
                add("Transport" to info.output.transportLabel)
                if (info.output.isBluetooth) {
                    add("BT Codec" to info.output.bluetoothCodecName)
                    add("BT Config" to info.output.bluetoothCodecDetails)
                }
                add("Offload" to info.output.offloadStatus)
                add("Direct Output" to info.output.directSupportLabel)
                add("AudioTrack" to info.output.audioTrackSummary)
                add("Device Caps" to info.output.deviceCapabilitiesSummary)
            }
        )
    )
}

internal fun computePulseEnvelopeAlpha(progress: Float): Float {
    val clamped = progress.coerceIn(0f, 1f)
    return when {
        clamped < 0.08f -> (clamped / 0.08f).coerceIn(0f, 1f)
        clamped > 0.88f -> ((1f - clamped) / 0.12f).coerceIn(0f, 1f)
        else -> 1f
    }
}

private val PIPELINE_DIALOG_SHAPE = RoundedCornerShape(24.dp)

@Composable
fun AudioPipelineDialog(
    pipelineInfo: AudioPipelineInfo,
    onDismissRequest: () -> Unit,
    @Suppress("UNUSED_PARAMETER")
    onOpenEqualizer: (() -> Unit)? = null,
    extractedPalette: ArtworkAtmospherePalette? = null,
    modifier: Modifier = Modifier
) {
    val haptics = rememberHaptics()
    val scrollState = rememberScrollState()
    val stages = remember(pipelineInfo) { buildPipelineStageSpecs(pipelineInfo) }

    val isLiquidGlass = com.lofiq.ui.theme.isLiquidGlassActive()
    val isPerfMode = com.lofiq.ui.theme.LocalPerformanceModeEnabled.current
    val surfaceColors = remember(extractedPalette, isPerfMode) {
        val baseDark = Color(0xFF141115)
        val topAlpha = if (isPerfMode) 1.0f else 0.84f
        val midAlpha = if (isPerfMode) 1.0f else 0.88f
        val bottomAlpha = if (isPerfMode) 1.0f else 0.92f
        val topTint = if (extractedPalette != null) {
            lerp(baseDark, extractedPalette.dominant, 0.28f).copy(alpha = topAlpha)
        } else {
            Color(0xFF23191D).copy(alpha = topAlpha)
        }
        val midTint = if (extractedPalette != null) {
            lerp(baseDark, extractedPalette.darkMuted, 0.24f).copy(alpha = midAlpha)
        } else {
            Color(0xFF191216).copy(alpha = midAlpha)
        }
        val bottomTint = if (extractedPalette != null) {
            lerp(Color(0xFF0E0C0F), extractedPalette.darkMuted, 0.20f).copy(alpha = bottomAlpha)
        } else {
            Color(0xFF120E11).copy(alpha = bottomAlpha)
        }
        listOf(topTint, midTint, bottomTint)
    }

    val surfaceBrush = remember(surfaceColors) {
        Brush.verticalGradient(colors = surfaceColors)
    }
    val nodeCircleFill = remember(extractedPalette) {
        if (extractedPalette != null) {
            lerp(Color(0xFF1E1A1E), extractedPalette.dominant, 0.22f).copy(alpha = 0.94f)
        } else {
            Color(0xFF241D21).copy(alpha = 0.94f)
        }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true
        )
    ) {
        ApplyDialogWindowBackdropBlur(
            blurRadius = 26.dp,
            dimAmountWithBlur = 0.50f,
            dimAmountFallback = 0.78f
        )

        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = modifier
                    .fillMaxWidth(0.88f)
                    .widthIn(max = 380.dp)
                    .fillMaxHeight(0.75f)
                    .shadow(
                        elevation = 24.dp,
                        shape = PIPELINE_DIALOG_SHAPE,
                        spotColor = Color.Black.copy(alpha = 0.65f)
                    )
                    .clip(PIPELINE_DIALOG_SHAPE)
                    .background(surfaceBrush)
                    .then(
                        if (isLiquidGlass) {
                            Modifier.liquidGlassRim(
                                shape = PIPELINE_DIALOG_SHAPE,
                                highlightAlpha = 0.62f,
                                rimColor = Color.White.copy(alpha = 0.20f)
                            )
                        } else {
                            Modifier.border(
                                width = 1.dp,
                                color = Color.White.copy(alpha = 0.16f),
                                shape = PIPELINE_DIALOG_SHAPE
                            )
                        }
                    )
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Centered Header matching reference
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "Audio Pipeline",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 18.sp,
                                letterSpacing = (-0.2).sp
                            ),
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        Text(
                            text = "Live signal path, decoder to output",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = Color.White.copy(alpha = 0.62f),
                                fontSize = 12.5.sp
                            ),
                            textAlign = TextAlign.Center
                        )
                    }

                    // Vertically Scrollable Pipeline Content (spine, icons & pulse scroll together)
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(scrollState)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 18.dp, end = 20.dp, top = 6.dp, bottom = 18.dp)
                        ) {
                            // Vertical continuous signal spine + downward traveling pulse (Draw-phase only)
                            SignalFlowSpineCanvas(
                                isLiveActive = pipelineInfo.isLiveActive,
                                modifier = Modifier.matchParentSize()
                            )

                            // 5 Stages: TRACK INFO -> DECODER -> RESAMPLER -> DSP -> OUTPUT DEVICE
                            Column(modifier = Modifier.fillMaxWidth()) {
                                stages.forEachIndexed { index, stage ->
                                    PipelineStageSection(
                                        stage = stage,
                                        nodeCircleFill = nodeCircleFill,
                                        showBottomDivider = index < stages.lastIndex
                                    )
                                }
                            }
                        }
                    }

                    // Fixed Bottom Done Action matching reference
                    HorizontalDivider(
                        color = Color.White.copy(alpha = 0.12f),
                        thickness = 0.75.dp
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .clickable {
                                haptics.play(Haptic.Tap)
                                onDismissRequest()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Done",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }
    }
}

/**
 * Isolated Draw-phase Canvas rendering the vertical signal line and downward-traveling pulse.
 * Never recomposes the surrounding pipeline stage rows on animation frames.
 */
@Composable
private fun SignalFlowSpineCanvas(
    isLiveActive: Boolean,
    modifier: Modifier = Modifier
) {
    val reduceMotion = com.lofiq.ui.theme.LocalPerformanceModeEnabled.current ||
        com.lofiq.ui.theme.LocalReducedMotionEnabled.current
    val animatePulse = isLiveActive && !reduceMotion
    val activeFadeAlpha by animateFloatAsState(
        targetValue = if (animatePulse) 1f else 0f,
        animationSpec = if (reduceMotion) androidx.compose.animation.core.snap() else tween(durationMillis = 360),
        label = "pipelinePulseFade"
    )

    val pulseFractionState: State<Float> = if (animatePulse || activeFadeAlpha > 0.01f) {
        val infiniteTransition = rememberInfiniteTransition(label = "PipelineSignalPulse")
        infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2800, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "SignalFlowProgress"
        )
    } else {
        remember { mutableFloatStateOf(0f) }
    }

    Canvas(modifier = modifier) {
        // Exact center of the 30.dp circular stage icon column
        val lineX = 15.dp.toPx()
        val startY = 15.dp.toPx()
        val endY = (size.height - 26.dp.toPx()).coerceAtLeast(startY + 1f)
        val span = (endY - startY).coerceAtLeast(1f)

        // Subtle continuous vertical spine
        drawLine(
            color = Color.White.copy(alpha = 0.22f),
            start = Offset(lineX, startY),
            end = Offset(lineX, endY),
            strokeWidth = 1.5.dp.toPx()
        )

        val alpha = activeFadeAlpha
        if (alpha > 0.01f) {
            val progress = pulseFractionState.value
            val envelope = computePulseEnvelopeAlpha(progress) * alpha
            if (envelope > 0.01f) {
                val pulseY = startY + span * progress
                val glowHalfHeight = 32.dp.toPx()
                val coreHalfHeight = 16.dp.toPx()
                val glowWidth = 6.dp.toPx()

                // Soft elongated vertical aura traveling down the line
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.22f * envelope),
                            Color.White.copy(alpha = 0.58f * envelope),
                            Color.White.copy(alpha = 0.22f * envelope),
                            Color.Transparent
                        ),
                        startY = pulseY - glowHalfHeight,
                        endY = pulseY + glowHalfHeight
                    ),
                    topLeft = Offset(lineX - glowWidth / 2f, (pulseY - glowHalfHeight).coerceAtLeast(startY)),
                    size = Size(
                        width = glowWidth,
                        height = (glowHalfHeight * 2f).coerceAtMost(endY - (pulseY - glowHalfHeight).coerceAtLeast(startY))
                    )
                )

                // Crisp luminous central filament on the line
                drawLine(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            Color.White.copy(alpha = 0.94f * envelope),
                            Color.Transparent
                        ),
                        startY = pulseY - coreHalfHeight,
                        endY = pulseY + coreHalfHeight
                    ),
                    start = Offset(lineX, (pulseY - coreHalfHeight).coerceAtLeast(startY)),
                    end = Offset(lineX, (pulseY + coreHalfHeight).coerceAtMost(endY)),
                    strokeWidth = 2.2.dp.toPx()
                )

                // Bright central highlight node matching reference pulse glint
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.85f * envelope),
                            Color.White.copy(alpha = 0.28f * envelope),
                            Color.Transparent
                        ),
                        center = Offset(lineX, pulseY),
                        radius = 11.dp.toPx()
                    ),
                    radius = 11.dp.toPx(),
                    center = Offset(lineX, pulseY)
                )
                drawCircle(
                    color = Color.White.copy(alpha = 0.96f * envelope),
                    radius = 2.2.dp.toPx(),
                    center = Offset(lineX, pulseY)
                )
            }
        }
    }
}

@Composable
private fun PipelineStageSection(
    stage: PipelineStageSpec,
    nodeCircleFill: Color,
    showBottomDivider: Boolean
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        // Circular Stage Icon aligned directly on the vertical spine (30.dp circle)
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(CircleShape)
                .background(nodeCircleFill)
                .liquidGlassRim(
                    shape = CircleShape,
                    highlightAlpha = 0.55f,
                    rimColor = Color.White.copy(alpha = 0.16f)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = stage.icon,
                contentDescription = stage.title,
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size(15.dp)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stage.title,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = Color.White.copy(alpha = 0.54f),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.6.sp
                ),
                modifier = Modifier.padding(top = 6.dp, bottom = 10.dp)
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                stage.rows.forEach { (label, value) ->
                    PipelineDetailLine(label = label, value = value)
                }
            }

            if (showBottomDivider) {
                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 15.dp),
                    thickness = 0.75.dp,
                    color = Color.White.copy(alpha = 0.11f)
                )
            } else {
                Spacer(modifier = Modifier.height(6.dp))
            }
        }
    }
}

@Composable
private fun PipelineDetailLine(
    label: String,
    value: String
) {
    val lineText = remember(label, value) {
        buildAnnotatedString {
            withStyle(
                SpanStyle(
                    color = Color.White.copy(alpha = 0.94f),
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.5.sp
                )
            ) {
                append("$label: ")
            }
            withStyle(
                SpanStyle(
                    color = Color.White.copy(alpha = if (value == "—") 0.55f else 0.78f),
                    fontWeight = FontWeight.Normal,
                    fontSize = 13.5.sp
                )
            ) {
                append(value)
            }
        }
    }

    Text(
        text = lineText,
        lineHeight = 18.sp
    )
}
