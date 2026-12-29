package com.lofiq.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.lofiq.core.common.AppVersionProvider
import com.lofiq.core.update.UpdateInfo
import com.lofiq.ui.components.glass.ApplyDialogWindowBackdropBlur
import com.lofiq.ui.components.glass.GlassButton
import com.lofiq.ui.components.glass.GlassPreset
import com.lofiq.ui.components.glass.GlassSurface
import com.lofiq.ui.components.glass.specularInnerSheen
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.LiquidGlassOptics
import com.lofiq.ui.theme.LocalAppBackdrop
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import com.lofiq.ui.theme.LocalReducedMotionEnabled
import com.lofiq.ui.theme.TextPrimary
import com.lofiq.ui.theme.TextSecondary
import com.lofiq.ui.theme.TextTertiary
import com.lofiq.ui.theme.isGlassRenderEffectSupported
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.isLiveBackdrop
import com.lofiq.ui.theme.liquidGlass

private enum class UpdateDialogStage {
    AVAILABLE,
    DOWNLOADING,
    INSTALLING
}

/**
 * Official LofiQ Black Liquid Glass Update Available modal.
 *
 * Uses the shared [LocalAppBackdrop] optical refraction pipeline (`Modifier.liquidGlass`) when
 * hosted inside the main Compose tree (`useHostOverlay = true`), and falls back cleanly to
 * `Dialog` + [ApplyDialogWindowBackdropBlur] if invoked from an isolated route.
 */
@Composable
fun UpdateAvailableDialog(
    updateInfo: UpdateInfo?,
    isDownloading: Boolean,
    downloadProgress: Float,
    isInstalling: Boolean = false,
    isPlaybackPlaying: Boolean = false,
    isPlayStoreInstall: Boolean = false,
    accentColor: Color = AccentWhite,
    useHostOverlay: Boolean = true,
    onUpdateClick: (UpdateInfo) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var retainedUpdate by remember { mutableStateOf(updateInfo) }
    if (updateInfo != null) {
        retainedUpdate = updateInfo
    }

    val reduceMotion = LocalReducedMotionEnabled.current || LocalPerformanceModeEnabled.current

    if (!useHostOverlay) {
        val current = updateInfo ?: return
        Dialog(
            onDismissRequest = {
                if (!isDownloading && !isInstalling) {
                    onDismiss()
                }
            },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            ApplyDialogWindowBackdropBlur(
                blurRadius = 26.dp,
                dimAmountWithBlur = 0.48f,
                dimAmountFallback = 0.76f
            )
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                UpdateAvailableCard(
                    update = current,
                    isDownloading = isDownloading,
                    downloadProgress = downloadProgress,
                    isInstalling = isInstalling,
                    isPlaybackPlaying = isPlaybackPlaying,
                    isPlayStoreInstall = isPlayStoreInstall,
                    accentColor = accentColor,
                    reduceMotion = reduceMotion,
                    useLiveOpticalBackdrop = false,
                    onUpdateClick = onUpdateClick,
                    onDismiss = onDismiss
                )
            }
        }
        return
    }

    val visible = updateInfo != null
    BackHandler(enabled = visible && !isDownloading && !isInstalling) {
        onDismiss()
    }

    AnimatedVisibility(
        visible = visible && retainedUpdate != null,
        enter = if (reduceMotion) {
            EnterTransition.None
        } else {
            fadeIn(tween(durationMillis = 200, easing = FastOutSlowInEasing)) +
                scaleIn(
                    initialScale = 0.94f,
                    animationSpec = spring(dampingRatio = 0.84f, stiffness = Spring.StiffnessMedium)
                )
        },
        exit = if (reduceMotion) {
            ExitTransition.None
        } else {
            fadeOut(tween(durationMillis = 160, easing = FastOutSlowInEasing)) +
                scaleOut(
                    targetScale = 0.96f,
                    animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing)
                )
        },
        modifier = modifier.fillMaxSize()
    ) {
        val activeUpdate = retainedUpdate ?: return@AnimatedVisibility
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f))
                .focusProperties { canFocus = false }
                .clickable(
                    interactionSource = scrimInteraction,
                    indication = null
                ) {
                    if (!isDownloading && !isInstalling) {
                        onDismiss()
                    }
                }
                .systemBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            UpdateAvailableCard(
                update = activeUpdate,
                isDownloading = isDownloading,
                downloadProgress = downloadProgress,
                isInstalling = isInstalling,
                isPlaybackPlaying = isPlaybackPlaying,
                isPlayStoreInstall = isPlayStoreInstall,
                accentColor = accentColor,
                reduceMotion = reduceMotion,
                useLiveOpticalBackdrop = true,
                onUpdateClick = onUpdateClick,
                onDismiss = onDismiss,
                modifier = Modifier
                    .focusProperties { canFocus = false }
                    .clickable(
                        interactionSource = cardInteraction,
                        indication = null
                    ) {}
            )
        }
    }
}

@Composable
private fun UpdateAvailableCard(
    update: UpdateInfo,
    isDownloading: Boolean,
    downloadProgress: Float,
    isInstalling: Boolean,
    isPlaybackPlaying: Boolean,
    isPlayStoreInstall: Boolean,
    accentColor: Color,
    reduceMotion: Boolean,
    useLiveOpticalBackdrop: Boolean,
    onUpdateClick: (UpdateInfo) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val installedVersion = remember(context) { AppVersionProvider.resolveVersion(context) }

    var whatsNewExpanded by remember(update.versionCode, update.versionName) { mutableStateOf(false) }
    LaunchedEffect(isDownloading, isInstalling) {
        if (isDownloading || isInstalling) {
            whatsNewExpanded = false
        }
    }

    val stage = when {
        isInstalling || (isDownloading && downloadProgress >= 0.995f) -> UpdateDialogStage.INSTALLING
        isDownloading -> UpdateDialogStage.DOWNLOADING
        else -> UpdateDialogStage.AVAILABLE
    }

    val cardShape = RoundedCornerShape(28.dp)
    val backdrop = LocalAppBackdrop.current
    val isGlass = isLiquidGlassActive()
    val canUseOpticalBackdrop = useLiveOpticalBackdrop &&
        isGlass &&
        isGlassRenderEffectSupported() &&
        backdrop.isLiveBackdrop()

    val sizeModifier = modifier
        .fillMaxWidth()
        .widthIn(max = 392.dp)
        .animateContentSize(
            animationSpec = if (reduceMotion) {
                snap()
            } else {
                spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessMediumLow)
            }
        )

    val cardContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
                .semantics(mergeDescendants = false) {}
        ) {
            // Compact Header: Official LofiQ Logo + Concise Version Info
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                GlassSurface(
                    preset = GlassPreset.SUBTLE,
                    shape = RoundedCornerShape(14.dp),
                    borderAlpha = 0.24f,
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        LofiQLogo(size = 26.dp, asBadge = false)
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when (stage) {
                            UpdateDialogStage.AVAILABLE -> "Update Available"
                            UpdateDialogStage.DOWNLOADING -> "Downloading Update"
                            UpdateDialogStage.INSTALLING -> "Preparing Installer"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(
                            color = TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            letterSpacing = (-0.3).sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    val versionMeta = buildString {
                        val currentVer = installedVersion.versionName.trim()
                        if (currentVer.isNotBlank()) {
                            append("v").append(currentVer).append("  →  ")
                        }
                        append("v").append(update.versionName)
                        if (update.apkSize.isNotBlank()) {
                            append("  •  ").append(update.apkSize)
                        }
                    }
                    Text(
                        text = versionMeta,
                        style = MaterialTheme.typography.bodySmall.copy(
                            color = TextSecondary,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Minimal playback pause notice only while active audio is playing
            AnimatedVisibility(
                visible = isPlaybackPlaying && stage == UpdateDialogStage.AVAILABLE,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(tween(150)),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut(tween(120))
            ) {
                Column {
                    Spacer(modifier = Modifier.height(12.dp))
                    GlassSurface(
                        preset = GlassPreset.SUBTLE,
                        shape = RoundedCornerShape(12.dp),
                        borderAlpha = 0.16f,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Info,
                                contentDescription = null,
                                tint = TextTertiary,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Playback pauses during installation",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = TextSecondary,
                                    fontSize = 11.5.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            // Compact Clickable "What's New" Glass Row (collapsed by default)
            AnimatedVisibility(
                visible = update.releaseNotes.isNotEmpty() && stage == UpdateDialogStage.AVAILABLE,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(tween(160)),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut(tween(120))
            ) {
                Column {
                    Spacer(modifier = Modifier.height(14.dp))
                    WhatsNewExpandableRow(
                        notes = update.releaseNotes,
                        expanded = whatsNewExpanded,
                        accentColor = accentColor,
                        reduceMotion = reduceMotion,
                        onToggle = {
                            haptics.play(Haptic.Tap)
                            whatsNewExpanded = !whatsNewExpanded
                        }
                    )
                }
            }

            // Black Liquid Glass Download Progress & Installer Handoff State
            AnimatedVisibility(
                visible = stage != UpdateDialogStage.AVAILABLE,
                enter = if (reduceMotion) EnterTransition.None else expandVertically() + fadeIn(tween(180)),
                exit = if (reduceMotion) ExitTransition.None else shrinkVertically() + fadeOut(tween(130))
            ) {
                Column {
                    Spacer(modifier = Modifier.height(14.dp))
                    UpdateProgressGlassCard(
                        stage = stage,
                        progress = downloadProgress,
                        accentColor = accentColor,
                        reduceMotion = reduceMotion
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // Official Liquid Glass Action Buttons
            val confirmContentColor = if (accentColor.luminance() > 0.5f) Color.Black else Color.White
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (stage == UpdateDialogStage.AVAILABLE) {
                    GlassButton(
                        onClick = {
                            haptics.play(Haptic.Tap)
                            onDismiss()
                        },
                        preset = GlassPreset.SUBTLE,
                        shape = RoundedCornerShape(16.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                    ) {
                        Text(
                            text = "Later",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.5.sp,
                            color = TextPrimary.copy(alpha = 0.82f),
                            maxLines = 1
                        )
                    }
                }

                GlassButton(
                    onClick = {
                        haptics.play(Haptic.Select)
                        onUpdateClick(update)
                    },
                    enabled = stage == UpdateDialogStage.AVAILABLE,
                    isPrimary = true,
                    accentColor = accentColor,
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                ) {
                    if (stage != UpdateDialogStage.AVAILABLE) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = confirmContentColor
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = when (stage) {
                            UpdateDialogStage.DOWNLOADING -> "Downloading…"
                            UpdateDialogStage.INSTALLING -> "Installing…"
                            UpdateDialogStage.AVAILABLE -> if (isPlayStoreInstall) "Update on Store" else "Update Now"
                        },
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.5.sp,
                        color = confirmContentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    if (canUseOpticalBackdrop) {
        Box(
            modifier = sizeModifier.liquidGlass(
                shape = cardShape,
                backdrop = backdrop,
                surfaceTint = GlassPreset.MODAL.baseSubstrate.copy(alpha = 0.78f),
                blurRadiusDp = 24f,
                enableLens = true,
                enableShadow = true,
                shadowElevationDp = 24f,
                highlightAlpha = 0.65f,
                rimColor = LiquidGlassOptics.RIM_STROKE_COLOR,
                classicSurfaceColor = GlassPreset.MODAL.baseSubstrate.copy(alpha = 0.98f)
            )
        ) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(specularInnerSheen(0.05f))
            )
            cardContent()
        }
    } else {
        GlassSurface(
            modifier = sizeModifier,
            preset = GlassPreset.MODAL,
            shape = cardShape,
            borderAlpha = 0.42f,
            hasGlow = true,
            glowColor = Color.Black
        ) {
            cardContent()
        }
    }
}

@Composable
private fun WhatsNewExpandableRow(
    notes: List<String>,
    expanded: Boolean,
    accentColor: Color,
    reduceMotion: Boolean,
    onToggle: () -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduceMotion) snap() else spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium),
        label = "WhatsNewChevronRotation"
    )

    GlassSurface(
        preset = GlassPreset.SUBTLE,
        shape = RoundedCornerShape(16.dp),
        borderAlpha = 0.22f,
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "What's New",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.5.sp
                    )
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) "Collapse What's New" else "Expand What's New",
                    tint = TextSecondary,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = chevronRotation }
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = if (reduceMotion) {
                    EnterTransition.None
                } else {
                    expandVertically(
                        animationSpec = spring(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)
                    ) + fadeIn(tween(150))
                },
                exit = if (reduceMotion) {
                    ExitTransition.None
                } else {
                    shrinkVertically(
                        animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing)
                    ) + fadeOut(tween(110))
                }
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = Color.White.copy(alpha = 0.10f),
                        modifier = Modifier.padding(horizontal = 14.dp)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        notes.forEach { rawNote ->
                            val cleanNote = rawNote.trimStart { it == '•' || it == '-' || it == '*' || it.isWhitespace() }
                            if (cleanNote.isNotBlank()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    Text(
                                        text = "•",
                                        color = accentColor.copy(alpha = 0.9f),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.5.sp,
                                        lineHeight = 18.sp,
                                        modifier = Modifier.padding(end = 8.dp)
                                    )
                                    Text(
                                        text = cleanNote,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            color = TextSecondary,
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp
                                        ),
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateProgressGlassCard(
    stage: UpdateDialogStage,
    progress: Float,
    accentColor: Color,
    reduceMotion: Boolean
) {
    val targetFraction = if (stage == UpdateDialogStage.INSTALLING) 1f else progress.coerceIn(0f, 1f)
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = if (reduceMotion) snap() else tween(durationMillis = 140, easing = FastOutSlowInEasing),
        label = "UpdateProgressFill"
    )
    val percent = (animatedFraction * 100f).toInt().coerceIn(0, 100)

    GlassSurface(
        preset = GlassPreset.SUBTLE,
        shape = RoundedCornerShape(16.dp),
        borderAlpha = 0.22f,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (stage == UpdateDialogStage.INSTALLING) {
                        "Verified • Opening installer…"
                    } else {
                        "Downloading update…"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = TextPrimary,
                        fontWeight = FontWeight.Medium,
                        fontSize = 12.5.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "$percent%",
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = TextSecondary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp
                    )
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.10f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(animatedFraction.coerceAtLeast(0.02f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    accentColor.copy(alpha = 0.78f),
                                    accentColor
                                )
                            )
                        )
                )
            }
        }
    }
}
