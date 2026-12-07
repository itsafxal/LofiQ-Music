package com.lofiq.feature.equalizer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.core.audio.dsp.DspBackendMode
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
fun EqualizerScreen(
    effectsController: AudioEffectsController,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scrollState = rememberScrollState()
    val presetScrollState = rememberScrollState()
    val faderScrollState = rememberScrollState()
    val haptics = rememberHaptics()

    val neonCyan = Color(0xFF00E5FF)
    val neonPurple = Color(0xFF8C52FF)
    var showSavePresetDialog by remember { mutableStateOf(false) }
    var presetNameDraft by remember { mutableStateOf("") }

    val telemetry by effectsController.dspTelemetrySnapshot.collectAsState()
    val minDbInt = (effectsController.minLevel / 100f).roundToInt()
    val maxDbInt = (effectsController.maxLevel / 100f).roundToInt()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Equalizer & DSP",
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = FontWeight.Bold,
                                color = AccentWhite,
                                letterSpacing = 0.2.sp
                            )
                        )
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (effectsController.isEnabled) neonCyan else Color.White.copy(alpha = 0.2f)
                                )
                        )
                    }
                },
                navigationIcon = {
                    GlassIconButton(
                        onClick = onNavigateBack,
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = AccentWhite,
                        size = 42.dp,
                        iconSize = 20.dp
                    )
                },
                actions = {
                    GlassSwitch(
                        checked = effectsController.isEnabled,
                        onCheckedChange = {
                            haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                            effectsController.toggleEnabled(it)
                        },
                        activeColor = BrandTangerine,
                        contentDescription = "Enable Equalizer"
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent)
            )
        },
        containerColor = BackgroundBlack,
        modifier = modifier
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // ── 1. Backend Selector & Active Session Status ────────────────────
            GlassCard(
                preset = GlassPreset.SUBTLE,
                shape = RoundedCornerShape(16.dp),
                padding = PaddingValues(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "DSP ENGINE",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = TextSecondary,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp
                            )
                        )
                        Text(
                            text = "${telemetry.activeSlotName} • ${
                                if (telemetry.activeAudioSessionId > 0) "Session #${telemetry.activeAudioSessionId}" else "Awaiting Session"
                            }",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = neonCyan.copy(alpha = 0.85f),
                                fontSize = 11.sp
                            )
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DspBackendMode.entries.forEach { mode ->
                            val isSelected = effectsController.backendMode == mode
                            GlassSurface(
                                preset = if (isSelected) GlassPreset.LIGHT else GlassPreset.SUBTLE,
                                shape = RoundedCornerShape(10.dp),
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    effectsController.setBackendMode(mode)
                                },
                                hasGlow = isSelected,
                                glowColor = BrandTangerine,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.Tab
                                        this.selected = isSelected
                                    }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = if (mode == DspBackendMode.PRECISION_FLOAT_10_BAND) "10-Band Float32" else "Device Native",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = if (isSelected) AccentWhite else TextSecondary,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    )
                                }
                            }
                        }
                    }
                    effectsController.nativeHardwareUnavailableReason?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = Color(0xFFFFB74D),
                                fontSize = 11.sp
                            )
                        )
                    }
                }
            }

            // ── 2. Audio Presets Carousel + Save / Reset ──────────────────────
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "PRESETS (${effectsController.selectedPresetName})",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TextSecondary,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp
                        )
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Save Custom",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = neonCyan,
                                fontWeight = FontWeight.SemiBold
                            ),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    haptics.play(Haptic.Select)
                                    presetNameDraft = ""
                                    showSavePresetDialog = true
                                }
                                .padding(horizontal = 8.dp, vertical = 14.dp)
                        )
                        Text(
                            text = "Reset",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = BrandTangerine,
                                fontWeight = FontWeight.SemiBold
                            ),
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable {
                                    haptics.play(Haptic.Select)
                                    effectsController.resetAllDspToFlat()
                                }
                                .padding(horizontal = 8.dp, vertical = 14.dp)
                        )
                    }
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
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .semantics(mergeDescendants = true) {
                                    role = Role.Tab
                                    this.selected = isSelected
                                }
                        ) {
                            Row(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 48.dp)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.GraphicEq,
                                        contentDescription = null,
                                        tint = BrandTangerine,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        color = if (isSelected) AccentWhite else TextSecondary,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        fontSize = 13.sp
                                    )
                                )
                                if (preset.isCustomUserPreset) {
                                    IconButton(
                                        onClick = {
                                            haptics.play(Haptic.Select)
                                            effectsController.deleteCustomPreset(preset.name)
                                        },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = "Delete preset ${preset.name}",
                                            tint = TextTertiary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // ── 3. Multi-Band Studio Equalizer Rack ───────────────────────────
            GlassCard(
                preset = GlassPreset.DARK,
                shape = RoundedCornerShape(22.dp),
                hasGlow = effectsController.isEnabled,
                glowColor = BrandTangerine,
                padding = PaddingValues(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tune,
                                contentDescription = null,
                                tint = if (effectsController.isEnabled) neonCyan else TextTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "STUDIO EQUALIZER",
                                style = MaterialTheme.typography.titleMedium.copy(
                                    color = AccentWhite,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    letterSpacing = 1.sp
                                )
                            )
                        }

                        Text(
                            text = "${effectsController.bandFrequencies.size} BANDS • ${effectsController.eqAttachmentStatus.name}",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = if (effectsController.isEnabled) neonCyan else TextTertiary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 10.sp
                            )
                        )
                    }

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
                        // Dynamic dB Scale Reference Ticks matching actual backend bounds
                        Column(
                            modifier = Modifier
                                .height(190.dp)
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                            horizontalAlignment = Alignment.End
                        ) {
                            Text("+$maxDbInt", color = TextTertiary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "0 dB",
                                color = if (effectsController.isEnabled) neonCyan.copy(alpha = 0.8f) else TextTertiary,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text("$minDbInt", color = TextTertiary, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                        }

                        val bandsCount = effectsController.bandFrequencies.size
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(faderScrollState),
                            horizontalArrangement = if (bandsCount <= 5) Arrangement.SpaceEvenly else Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            for (i in 0 until bandsCount) {
                                val freq = effectsController.bandFrequencies[i]
                                val freqLabel = formatEqFreqLabel(freq)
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
                                    height = 190.dp
                                )
                            }
                        }
                    }
                }
            }

            // ── 4. Preamp & Headroom / Clipping Protection ────────────────────
            GlassCard(
                preset = GlassPreset.DARK,
                shape = RoundedCornerShape(22.dp),
                hasGlow = effectsController.isEnabled && kotlin.math.abs(effectsController.preampDb) > 0.1f,
                glowColor = neonCyan,
                padding = PaddingValues(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "PREAMP & HEADROOM",
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = AccentWhite,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                letterSpacing = 1.sp
                            )
                        )
                        Text(
                            text = String.format(Locale.US, "%+.1f dB", effectsController.preampDb),
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (effectsController.isEnabled) neonCyan else TextTertiary,
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }

                    Slider(
                        value = effectsController.preampDb,
                        onValueChange = { effectsController.setPreampDb((it * 2f).roundToInt() / 2f) },
                        valueRange = DspMath.MIN_PREAMP_DB..DspMath.MAX_PREAMP_DB,
                        enabled = effectsController.isEnabled,
                        modifier = Modifier.semantics {
                            contentDescription = "Equalizer Preamp Gain"
                            stateDescription = "${String.format(Locale.US, "%+.1f", effectsController.preampDb)} dB"
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = neonCyan,
                            activeTrackColor = neonCyan
                        )
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Soft-Knee Peak Guard",
                                style = MaterialTheme.typography.bodyMedium.copy(color = AccentWhite, fontWeight = FontWeight.SemiBold)
                            )
                            Text(
                                text = effectsController.headroomEstimate.summaryLabel,
                                style = MaterialTheme.typography.labelSmall.copy(color = TextSecondary, fontSize = 11.sp)
                            )
                        }
                        GlassSwitch(
                            checked = effectsController.limiterEnabled,
                            onCheckedChange = {
                                haptics.play(if (it) Haptic.ToggleOn else Haptic.ToggleOff)
                                effectsController.setLimiterEnabled(it)
                            },
                            activeColor = neonCyan,
                            contentDescription = "Soft-Knee Peak Guard"
                        )
                    }
                }
            }

            // ── 5. ReplayGain & Loudness Normalization ────────────────────────
            GlassCard(
                preset = GlassPreset.DARK,
                shape = RoundedCornerShape(22.dp),
                hasGlow = effectsController.replayGainMode != ReplayGainMode.OFF,
                glowColor = BrandTangerine,
                padding = PaddingValues(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "REPLAYGAIN NORMALIZATION",
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = AccentWhite,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                letterSpacing = 1.sp
                            )
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ReplayGainMode.entries.forEach { mode ->
                            val isSelected = effectsController.replayGainMode == mode
                            GlassSurface(
                                preset = if (isSelected) GlassPreset.LIGHT else GlassPreset.SUBTLE,
                                shape = RoundedCornerShape(10.dp),
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    effectsController.setReplayGainMode(mode)
                                },
                                hasGlow = isSelected,
                                glowColor = BrandTangerine,
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 48.dp)
                                    .semantics(mergeDescendants = true) {
                                        role = Role.RadioButton
                                        this.selected = isSelected
                                    }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .defaultMinSize(minHeight = 48.dp)
                                        .padding(horizontal = 8.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = mode.displayName,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = if (isSelected) AccentWhite else TextSecondary,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    )
                                }
                            }
                        }
                    }

                    Text(
                        text = "Current Track: ${effectsController.activeReplayGainEvaluation.statusLabel}",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = if (effectsController.activeReplayGainEvaluation.isAvailable) neonCyan else TextSecondary,
                            fontSize = 11.5.sp
                        )
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Peak-Aware Clip Prevention",
                                style = MaterialTheme.typography.bodyMedium.copy(color = AccentWhite)
                            )
                            Text(
                                text = "Respects REPLAYGAIN_*_PEAK tags before boosting",
                                style = MaterialTheme.typography.labelSmall.copy(color = TextTertiary, fontSize = 11.sp)
                            )
                        }
                        GlassSwitch(
                            checked = effectsController.replayGainPreventClipping,
                            onCheckedChange = { effectsController.setReplayGainPreventClipping(it) },
                            activeColor = BrandTangerine
                        )
                    }
                }
            }

            // ── 6. Acoustic Enhancements Rotary Knobs ─────────────────────────
            val stereoSupported = effectsController.virtualizerAttachmentStatus != EffectAttachmentStatus.UNSUPPORTED
            GlassCard(
                preset = GlassPreset.DARK,
                shape = RoundedCornerShape(22.dp),
                hasGlow = effectsController.isEnabled,
                glowColor = BrandTangerine,
                padding = PaddingValues(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SurroundSound,
                            contentDescription = null,
                            tint = if (effectsController.isEnabled) neonPurple else TextTertiary,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = "ACOUSTIC ENHANCEMENTS",
                            style = MaterialTheme.typography.titleMedium.copy(
                                color = AccentWhite,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                letterSpacing = 1.sp
                            )
                        )
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RotaryKnob(
                            value = effectsController.bassBoostStrength,
                            onValueChange = { effectsController.setBassBoost(it) },
                            title = "Bass Boost",
                            subtitle = "${(effectsController.bassBoostStrength * 100).toInt()}% (~85Hz)",
                            size = 122.dp,
                            enabled = effectsController.isEnabled &&
                                effectsController.bassBoostAttachmentStatus != EffectAttachmentStatus.UNSUPPORTED,
                            activeColor = neonCyan,
                            secondaryColor = neonPurple
                        )

                        RotaryKnob(
                            value = effectsController.virtualizerStrength,
                            onValueChange = { effectsController.setVirtualizer(it) },
                            title = "Stereo Width",
                            subtitle = if (stereoSupported) {
                                "${(effectsController.virtualizerStrength * 100).toInt()}% (M/S)"
                            } else {
                                telemetry.spatialModeLabel
                            },
                            size = 122.dp,
                            enabled = effectsController.isEnabled && stereoSupported,
                            activeColor = neonPurple,
                            secondaryColor = neonCyan
                        )
                    }

                    Text(
                        text = if (effectsController.backendMode == DspBackendMode.PRECISION_FLOAT_10_BAND) {
                            "${telemetry.spatialModeLabel} • Runs independently of system Spatial Audio / Dolby Atmos."
                        } else {
                            "Device Native Virtualizer status: ${effectsController.virtualizerAttachmentStatus.name}"
                        },
                        style = MaterialTheme.typography.labelSmall.copy(color = TextTertiary, fontSize = 11.sp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(120.dp))
        }
    }

    if (showSavePresetDialog) {
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            containerColor = Color(0xFF181820),
            title = { Text("Save Custom Preset", color = AccentWhite, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = presetNameDraft,
                    onValueChange = { presetNameDraft = it.take(30) },
                    label = { Text("Preset name (1-30 chars)") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (effectsController.saveCustomPreset(presetNameDraft)) {
                            showSavePresetDialog = false
                        }
                    }
                ) {
                    Text("Save", color = BrandTangerine)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) {
                    Text("Cancel", color = TextSecondary)
                }
            }
        )
    }
}

internal fun formatEqFreqLabel(freqHz: Int): String = if (freqHz >= 1000) {
    val khz = freqHz / 1000f
    if (khz % 1f == 0f) "${khz.toInt()} kHz" else "${khz} kHz"
} else {
    "$freqHz Hz"
}
