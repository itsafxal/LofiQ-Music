package com.lofiq.feature.equalizer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.core.audio.dsp.DspMath
import com.lofiq.core.audio.dsp.ReplayGainMode
import com.lofiq.core.audio.pipeline.EffectAttachmentStatus
import com.lofiq.feature.equalizer.components.EqCurveVisualizer
import com.lofiq.feature.equalizer.components.RotaryKnob
import com.lofiq.feature.equalizer.components.VerticalEqFader
import com.lofiq.ui.components.glass.*
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.*
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerBottomSheet(
    effectsController: AudioEffectsController,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()
    val presetScrollState = rememberScrollState()
    val faderScrollState = rememberScrollState()
    val haptics = rememberHaptics()

    val neonCyan = Color(0xFF00E5FF)
    val neonPurple = Color(0xFF8C52FF)
    val telemetry by effectsController.dspTelemetrySnapshot.collectAsState()
    val minDbInt = (effectsController.minLevel / 100f).roundToInt()
    val maxDbInt = (effectsController.maxLevel / 100f).roundToInt()

    GlassBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column {
                        Text(
                            text = "Equalizer & DSP",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = AccentWhite,
                                fontSize = 19.sp
                            )
                        )
                        Text(
                            text = "${telemetry.backendMode.displayName} • ${telemetry.activeSlotName}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (effectsController.isEnabled) BrandTangerine else Color.White.copy(alpha = 0.2f)
                            )
                    )
                }

                GlassSwitch(
                    checked = effectsController.isEnabled,
                    onCheckedChange = {
                        haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                        effectsController.toggleEnabled(it)
                    },
                    activeColor = BrandTangerine,
                    contentDescription = "Enable Equalizer"
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(presetScrollState),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                effectsController.presets.forEachIndexed { index, preset ->
                    val isSelected = effectsController.selectedPresetIndex == index
                    GlassSurface(
                        preset = if (isSelected) GlassPreset.LIGHT else GlassPreset.SUBTLE,
                        shape = RoundedCornerShape(12.dp),
                        onClick = {
                            haptics.play(Haptic.Select)
                            effectsController.applyPreset(index)
                        },
                        hasGlow = isSelected,
                        glowColor = BrandTangerine,
                        modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = preset.name,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    color = if (isSelected) AccentWhite else TextSecondary,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    fontSize = 12.5.sp
                                )
                            )
                        }
                    }
                }
            }

            GlassCard(
                preset = GlassPreset.DARK,
                shape = RoundedCornerShape(20.dp),
                hasGlow = effectsController.isEnabled,
                glowColor = BrandTangerine,
                padding = PaddingValues(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    EqCurveVisualizer(
                        bandLevels = effectsController.bandLevels.toList(),
                        minLevel = effectsController.minLevel,
                        maxLevel = effectsController.maxLevel,
                        enabled = effectsController.isEnabled,
                        bandFrequencies = effectsController.bandFrequencies.toList(),
                        bassBoostStrength = effectsController.bassBoostStrength,
                        preampDb = effectsController.preampDb,
                        activeColor = neonCyan,
                        secondaryColor = neonPurple
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .height(175.dp)
                                .padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                            horizontalAlignment = Alignment.End
                        ) {
                            Text("+$maxDbInt", color = TextTertiary, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                            Text("0 dB", color = if (effectsController.isEnabled) neonCyan.copy(alpha = 0.8f) else TextTertiary, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                            Text("$minDbInt", color = TextTertiary, fontSize = 8.5.sp, fontWeight = FontWeight.Bold)
                        }

                        val bandsCount = effectsController.bandFrequencies.size
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(faderScrollState),
                            horizontalArrangement = if (bandsCount <= 5) Arrangement.SpaceBetween else Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            for (i in 0 until bandsCount) {
                                val freq = effectsController.bandFrequencies[i]
                                val freqLabel = if (freq >= 1000) {
                                    val khz = freq / 1000f
                                    if (khz % 1f == 0f) "${khz.toInt()}k" else "${khz}k"
                                } else "$freq"
                                val minVal = effectsController.minLevel.toFloat()
                                val maxVal = effectsController.maxLevel.toFloat()
                                val currentLevel = effectsController.bandLevels.getOrElse(i) { 0 }
                                val gainDb = (currentLevel / 100f).roundToInt()
                                val progress = if (maxVal > minVal) {
                                    ((currentLevel - minVal) / (maxVal - minVal)).coerceIn(0f, 1f)
                                } else 0.5f

                                VerticalEqFader(
                                    value = progress,
                                    onValueChange = { fraction ->
                                        val newLevel = (minVal + fraction * (maxVal - minVal)).roundToInt()
                                        effectsController.setBandLevel(i, newLevel)
                                    },
                                    freqLabel = freqLabel,
                                    gainDb = gainDb,
                                    enabled = effectsController.isEnabled,
                                    activeColor = neonCyan,
                                    secondaryColor = neonPurple,
                                    height = 175.dp
                                )
                            }
                        }
                    }

                    // Preamp & ReplayGain Quick Strip
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Preamp ${String.format(Locale.US, "%+.1f dB", effectsController.preampDb)}",
                            style = MaterialTheme.typography.labelSmall.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold)
                        )
                        Text(
                            text = effectsController.headroomEstimate.summaryLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary, fontSize = 10.5.sp)
                        )
                    }
                    Slider(
                        value = effectsController.preampDb,
                        onValueChange = { effectsController.setPreampDb((it * 2f).roundToInt() / 2f) },
                        valueRange = DspMath.MIN_PREAMP_DB..DspMath.MAX_PREAMP_DB,
                        enabled = effectsController.isEnabled
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "RG:",
                            style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary, fontWeight = FontWeight.Bold)
                        )
                        ReplayGainMode.entries.forEach { mode ->
                            val selected = effectsController.replayGainMode == mode
                            Text(
                                text = mode.displayName,
                                color = if (selected) BrandTangerine else TextSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (selected) BrandTangerine.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f))
                                    .clickable {
                                        haptics.play(Haptic.Select)
                                        effectsController.setReplayGainMode(mode)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                    Text(
                        text = effectsController.activeReplayGainEvaluation.statusLabel,
                        style = MaterialTheme.typography.labelSmall.copy(color = TextTertiary, fontSize = 10.5.sp)
                    )
                }
            }

            val stereoSupported = effectsController.virtualizerAttachmentStatus != EffectAttachmentStatus.UNSUPPORTED
            GlassCard(
                preset = GlassPreset.DARK,
                shape = RoundedCornerShape(20.dp),
                hasGlow = effectsController.isEnabled,
                glowColor = BrandTangerine,
                padding = PaddingValues(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RotaryKnob(
                        value = effectsController.bassBoostStrength,
                        onValueChange = { effectsController.setBassBoost(it) },
                        title = "Bass Boost",
                        subtitle = "${(effectsController.bassBoostStrength * 100).toInt()}%",
                        size = 115.dp,
                        enabled = effectsController.isEnabled,
                        activeColor = neonCyan,
                        secondaryColor = neonPurple
                    )

                    RotaryKnob(
                        value = effectsController.virtualizerStrength,
                        onValueChange = { effectsController.setVirtualizer(it) },
                        title = "Stereo Width",
                        subtitle = if (stereoSupported) "${(effectsController.virtualizerStrength * 100).toInt()}% (M/S)" else "Bypassed",
                        size = 115.dp,
                        enabled = effectsController.isEnabled && stereoSupported,
                        activeColor = neonPurple,
                        secondaryColor = neonCyan
                    )
                }
            }
        }
    }
}
