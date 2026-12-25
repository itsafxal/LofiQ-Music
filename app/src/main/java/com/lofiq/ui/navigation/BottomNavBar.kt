package com.lofiq.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.LiquidGlassOptics
import com.lofiq.ui.theme.LiquidGlassTokens
import com.lofiq.ui.theme.LocalAppBackdrop
import com.lofiq.ui.theme.LocalBrandColor
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import com.lofiq.ui.theme.LocalReducedMotionEnabled
import com.lofiq.ui.theme.isGlassRenderEffectSupported
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.isLiveBackdrop
import com.lofiq.ui.theme.liquidGlass
import com.lofiq.ui.theme.lightweightLiquidGlass

enum class NavScreen(val route: String, val title: String, val icon: ImageVector) {
    HOME("home", "Home", Icons.Rounded.Home),
    LIBRARY("library", "Library", Icons.AutoMirrored.Rounded.QueueMusic),
    SEARCH("search", "Search", Icons.Rounded.Search),
    PROFILE("profile", "Profile", Icons.Rounded.Person)
}

internal val COMPACT_HOME_BUTTON_SIZE: Dp = 64.dp
internal val COMPACT_NAV_GAP: Dp = 10.dp
internal val EXPANDED_NAV_HEIGHT: Dp = 68.dp
private val EXPANDED_NAV_SHAPE = RoundedCornerShape(34.dp)

/**
 * LofiQ Adaptive Floating Liquid Glass Navigation Bar.
 *
 * Smoothly morphs between:
 * - Expanded Mode (`compactFraction = 0f`): 3-slot frosted glass pill (Home | Library | Search).
 * - Compact Mode (`compactFraction = 1f`): Single 64.dp circular Liquid Glass Home button on bottom-left
 *   showing only the Home icon (no text label), ready to sit beside the compact MiniPlayer capsule.
 */
@Composable
fun BottomNavBar(
    currentRoute: String,
    onNavigate: (NavScreen) -> Unit,
    userAvatarUrl: String? = null,
    isLoggedIn: Boolean = false,
    compactFraction: Float = 0f,
    compactTarget: NavScreen = NavScreen.HOME,
    onCompactHomeClick: (() -> Unit)? = null,
    availableWidth: Dp? = null,
    applyOuterPadding: Boolean = true,
    modifier: Modifier = Modifier
) {
    val haptics = rememberHaptics()
    val isLiquidGlass = isLiquidGlassActive()
    val isPerfMode = LocalPerformanceModeEnabled.current
    val isReducedMotion = LocalReducedMotionEnabled.current
    val reduceMotion = isPerfMode || isReducedMotion
    val brandColor = LocalBrandColor.current
    val festiveTheme = com.lofiq.core.theme.LocalFestiveTheme.current
    val density = LocalDensity.current

    val clampedCompact = compactFraction.coerceIn(0f, 1f)
    val isCompactMode = clampedCompact >= 0.65f
    val expandedTabsAlpha = (1f - clampedCompact * 1.95f).coerceIn(0f, 1f)
    val compactIconAlpha = ((clampedCompact - 0.30f) / 0.70f).coerceIn(0f, 1f)

    val bottomScreens = remember { listOf(NavScreen.HOME, NavScreen.LIBRARY, NavScreen.SEARCH) }
    val selectedIndex = bottomScreens.indexOfFirst { it.route == currentRoute }.let { if (it >= 0) it else 0 }

    val wrapperModifier = if (applyOuterPadding) {
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    } else {
        modifier
    }

    Box(
        modifier = wrapperModifier,
        contentAlignment = Alignment.BottomStart
    ) {
        val containerHeight = lerp(EXPANDED_NAV_HEIGHT, COMPACT_HOME_BUTTON_SIZE, clampedCompact)
        val capsuleShape = when {
            clampedCompact >= 0.98f -> CircleShape
            clampedCompact <= 0.02f -> EXPANDED_NAV_SHAPE
            else -> RoundedCornerShape(lerp(34.dp, COMPACT_HOME_BUTTON_SIZE / 2, clampedCompact))
        }
        val navBorderBrush = remember(isLiquidGlass, festiveTheme.isActive, festiveTheme.primaryColor, festiveTheme.secondaryColor) {
            when {
                festiveTheme.isActive -> Brush.horizontalGradient(
                    colors = listOf(
                        festiveTheme.primaryColor.copy(alpha = 0.44f),
                        Color.White.copy(alpha = 0.34f),
                        festiveTheme.secondaryColor.copy(alpha = 0.40f)
                    )
                )
                isLiquidGlass -> LiquidGlassTokens.specularBorder(0.42f)
                else -> Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.22f),
                        Color.White.copy(alpha = 0.06f)
                    )
                )
            }
        }
        val navBackgroundBrush = remember(isLiquidGlass) {
            if (isLiquidGlass) {
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF1E1E26).copy(alpha = 0.88f),
                        Color(0xFF101016).copy(alpha = 0.94f)
                    )
                )
            } else {
                // Opaque obsidian gradient prevents unblurred list text from bleeding through in Performance Mode
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF1B1B22),
                        Color(0xFF121218)
                    )
                )
            }
        }

        BoxWithConstraints(
            modifier = if (availableWidth != null) {
                Modifier
                    .width(lerp(availableWidth, COMPACT_HOME_BUTTON_SIZE, clampedCompact))
                    .height(containerHeight)
            } else {
                Modifier
                    .fillMaxWidth()
                    .height(containerHeight)
            }
        ) {
            val capsuleWidth = maxWidth
            val backdrop = LocalAppBackdrop.current
            val hasFullLevelAGlass = isLiquidGlass && isGlassRenderEffectSupported() && backdrop.isLiveBackdrop()
            val settledShadowEnabled = clampedCompact !in 0.02f..0.98f

            val containerSurfaceModifier = if (hasFullLevelAGlass) {
                Modifier
                    .fillMaxSize()
                    .liquidGlass(
                        shape = capsuleShape,
                        backdrop = backdrop,
                        tintAlpha = LiquidGlassOptics.DEFAULT_SURFACE_OPACITY,
                        enableShadow = settledShadowEnabled,
                        shadowElevationDp = 16f,
                        classicSurfaceColor = Color(0xFF141418)
                    )
                    .then(
                        if (festiveTheme.isActive) {
                            Modifier.border(width = 1.dp, brush = navBorderBrush, shape = capsuleShape)
                        } else {
                            Modifier
                        }
                    )
            } else {
                val settledShadowElevation = when {
                    !settledShadowEnabled -> 0.dp
                    isLiquidGlass -> 8.dp
                    else -> 6.dp
                }
                Modifier
                    .fillMaxSize()
                    .shadow(
                        elevation = settledShadowElevation,
                        shape = capsuleShape,
                        spotColor = Color.Black.copy(alpha = if (isLiquidGlass) 0.56f else 0.42f)
                    )
                    .border(
                        width = 1.dp,
                        brush = navBorderBrush,
                        shape = capsuleShape
                    )
                    .clip(capsuleShape)
                    .background(navBackgroundBrush)
            }

            Surface(
                modifier = containerSurfaceModifier,
                color = Color.Transparent
            ) {
                Box(
                    modifier = Modifier.fillMaxSize()
                ) {
                    // Expanded 3-tab layout (fades out cleanly as bar contracts leftward)
                    if (expandedTabsAlpha > 0.01f) {
                        val innerWidth = (capsuleWidth - 16.dp).coerceAtLeast(120.dp)
                        val slotWidth = innerWidth / bottomScreens.size
                        val pillWidth = (slotWidth - 8.dp).coerceAtLeast(44.dp)
                        val targetXPx = with(density) { (slotWidth * selectedIndex + (slotWidth - pillWidth) / 2).toPx() }

                        val animatedXPx by animateFloatAsState(
                            targetValue = targetXPx,
                            animationSpec = when {
                                isReducedMotion -> snap()
                                isPerfMode -> spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessHigh)
                                else -> spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)
                            },
                            label = "liquidTabX"
                        )

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 8.dp, vertical = 10.dp)
                                .graphicsLayer { alpha = expandedTabsAlpha },
                            contentAlignment = Alignment.CenterStart
                        ) {
                            // Liquid Sliding Indicator Pill: Level B lightweight frosted lens + specular rim
                            // so it never forms a parent-child exportedBackdrop cycle with the outer capsule.
                            val pillShape = RoundedCornerShape(24.dp)
                            val pillModifier = if (isLiquidGlass) {
                                Modifier
                                    .graphicsLayer { translationX = animatedXPx }
                                    .width(pillWidth)
                                    .height(48.dp)
                                    .lightweightLiquidGlass(
                                        shape = pillShape,
                                        surfaceTint = Color.White.copy(alpha = 0.16f),
                                        tintAlpha = 0.22f,
                                        rimAlpha = 0.42f,
                                        highlightAlpha = 0.65f,
                                        classicSurfaceColor = brandColor.copy(alpha = 0.18f)
                                    )
                            } else {
                                Modifier
                                    .graphicsLayer { translationX = animatedXPx }
                                    .width(pillWidth)
                                    .height(48.dp)
                                    .clip(pillShape)
                                    .background(brandColor.copy(alpha = 0.16f))
                                    .border(
                                        width = 1.dp,
                                        brush = Brush.verticalGradient(
                                            listOf(brandColor.copy(alpha = 0.40f), brandColor.copy(alpha = 0.20f))
                                        ),
                                        shape = pillShape
                                    )
                            }
                            Box(modifier = pillModifier)

                            Row(
                                modifier = Modifier.fillMaxSize(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                bottomScreens.forEachIndexed { index, screen ->
                                    val isSelected = currentRoute == screen.route

                                    val animatedIconTint by animateColorAsState(
                                        targetValue = if (isSelected) brandColor else Color.White.copy(alpha = 0.50f),
                                        animationSpec = if (isReducedMotion) snap() else spring(stiffness = Spring.StiffnessMediumLow),
                                        label = "tabTint_$index"
                                    )

                                    val animatedIconScale by animateFloatAsState(
                                        targetValue = if (isSelected && !reduceMotion) 1.10f else 1.0f,
                                        animationSpec = if (isReducedMotion) snap() else spring(
                                            dampingRatio = Spring.DampingRatioLowBouncy,
                                            stiffness = Spring.StiffnessMediumLow
                                        ),
                                        label = "tabIconScale_$index"
                                    )

                                    val tabInteractionSource = remember { MutableInteractionSource() }

                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .clip(RoundedCornerShape(24.dp))
                                            .semantics(mergeDescendants = true) {
                                                role = Role.Tab
                                                selected = isSelected
                                                contentDescription = screen.title
                                            }
                                            .clickable(
                                                enabled = !isCompactMode,
                                                interactionSource = tabInteractionSource,
                                                indication = null
                                            ) {
                                                haptics.play(Haptic.Select)
                                                onNavigate(screen)
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.Center
                                        ) {
                                            if (screen == NavScreen.PROFILE && isLoggedIn && !userAvatarUrl.isNullOrBlank()) {
                                                AsyncImage(
                                                    model = userAvatarUrl,
                                                    contentDescription = screen.title,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier
                                                        .size(24.dp)
                                                        .graphicsLayer {
                                                            val s = animatedIconScale
                                                            scaleX = s
                                                            scaleY = s
                                                        }
                                                        .clip(CircleShape)
                                                        .border(
                                                            width = if (isSelected) 1.5.dp else 1.dp,
                                                            color = if (isSelected) brandColor else Color.White.copy(alpha = 0.4f),
                                                            shape = CircleShape
                                                        )
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = screen.icon,
                                                    contentDescription = screen.title,
                                                    tint = animatedIconTint,
                                                    modifier = Modifier
                                                        .size(24.dp)
                                                        .graphicsLayer {
                                                            val s = animatedIconScale
                                                            scaleX = s
                                                            scaleY = s
                                                        }
                                                )
                                            }

                                            AnimatedVisibility(
                                                visible = isSelected,
                                                enter = if (isPerfMode) {
                                                    fadeIn(spring(stiffness = Spring.StiffnessHigh))
                                                } else {
                                                    fadeIn(tween(180)) + expandHorizontally(
                                                        animationSpec = spring(
                                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                                            stiffness = Spring.StiffnessMediumLow
                                                        )
                                                    )
                                                },
                                                exit = if (isPerfMode) {
                                                    fadeOut(spring(stiffness = Spring.StiffnessHigh))
                                                } else {
                                                    fadeOut(tween(140)) + shrinkHorizontally(
                                                        animationSpec = spring(
                                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                                            stiffness = Spring.StiffnessMedium
                                                        )
                                                    )
                                                }
                                            ) {
                                                Row {
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text(
                                                        text = screen.title,
                                                        style = MaterialTheme.typography.labelLarge.copy(
                                                            fontWeight = FontWeight.Bold,
                                                            color = brandColor,
                                                            fontSize = 13.sp
                                                        ),
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Compact circular contextual button (Home or Library for Library child screens)
                    if (compactIconAlpha > 0.01f) {
                        val compactInteraction = remember { MutableInteractionSource() }
                        val compactLabel = compactTarget.title
                        val compactIcon = compactTarget.icon
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = compactIconAlpha
                                    val s = 0.85f + 0.15f * compactIconAlpha
                                    scaleX = s
                                    scaleY = s
                                }
                                .semantics {
                                    contentDescription = compactLabel
                                }
                                .clickable(
                                    enabled = isCompactMode,
                                    role = Role.Button,
                                    interactionSource = compactInteraction,
                                    indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.24f))
                                ) {
                                    haptics.play(Haptic.Select)
                                    (onCompactHomeClick ?: { onNavigate(compactTarget) }).invoke()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = compactIcon,
                                contentDescription = compactLabel,
                                tint = AccentWhite,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CompactSearchNavButton(
    compactFraction: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val clampedCompact = compactFraction.coerceIn(0f, 1f)
    val compactIconAlpha = ((clampedCompact - 0.30f) / 0.70f).coerceIn(0f, 1f)
    if (compactIconAlpha <= 0.01f) return

    val haptics = rememberHaptics()
    val isLiquidGlass = isLiquidGlassActive()
    val isCompactMode = clampedCompact >= 0.65f
    val interactionSource = remember { MutableInteractionSource() }

    val borderBrush = remember(isLiquidGlass) {
        if (isLiquidGlass) {
            LiquidGlassTokens.specularBorder(0.42f)
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color.White.copy(alpha = 0.22f),
                    Color.White.copy(alpha = 0.06f)
                )
            )
        }
    }
    val backgroundBrush = remember(isLiquidGlass) {
        if (isLiquidGlass) {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF1E1E26).copy(alpha = 0.88f),
                    Color(0xFF101016).copy(alpha = 0.94f)
                )
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFF1A1A20).copy(alpha = 0.96f),
                    Color(0xFF141418).copy(alpha = 0.98f)
                )
            )
        }
    }
    val settledShadowEnabled = clampedCompact >= 0.98f
    val backdrop = LocalAppBackdrop.current
    val hasFullLevelAGlass = isLiquidGlass && isGlassRenderEffectSupported() && backdrop.isLiveBackdrop()

    val searchSurfaceModifier = if (hasFullLevelAGlass) {
        modifier
            .size(COMPACT_HOME_BUTTON_SIZE)
            .graphicsLayer {
                alpha = compactIconAlpha
                val s = 0.85f + 0.15f * compactIconAlpha
                scaleX = s
                scaleY = s
            }
            .liquidGlass(
                shape = CircleShape,
                backdrop = backdrop,
                tintAlpha = LiquidGlassOptics.DEFAULT_SURFACE_OPACITY,
                enableShadow = settledShadowEnabled,
                shadowElevationDp = 16f,
                classicSurfaceColor = Color(0xFF141418)
            )
    } else {
        val settledShadowElevation = when {
            clampedCompact < 0.98f -> 0.dp
            isLiquidGlass -> 8.dp
            else -> 6.dp
        }
        modifier
            .size(COMPACT_HOME_BUTTON_SIZE)
            .graphicsLayer {
                alpha = compactIconAlpha
                val s = 0.85f + 0.15f * compactIconAlpha
                scaleX = s
                scaleY = s
            }
            .shadow(
                elevation = settledShadowElevation,
                shape = CircleShape,
                spotColor = Color.Black.copy(alpha = if (isLiquidGlass) 0.56f else 0.42f)
            )
            .border(
                width = 1.dp,
                brush = borderBrush,
                shape = CircleShape
            )
            .clip(CircleShape)
            .background(backgroundBrush)
    }

    Surface(
        modifier = searchSurfaceModifier,
        color = Color.Transparent
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = NavScreen.SEARCH.title
                }
                .clickable(
                    enabled = isCompactMode,
                    role = Role.Button,
                    interactionSource = interactionSource,
                    indication = ripple(bounded = true, color = Color.White.copy(alpha = 0.24f))
                ) {
                    haptics.play(Haptic.Select)
                    onClick()
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = NavScreen.SEARCH.icon,
                contentDescription = NavScreen.SEARCH.title,
                tint = AccentWhite,
                modifier = Modifier.size(26.dp)
            )
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0A0A0E, widthDp = 390, heightDp = 180)
@Composable
private fun AdaptiveBottomNavExpandedPreview() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A0E))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.BottomStart
    ) {
        androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            com.lofiq.feature.miniplayer.MiniPlayer(
                currentSong = com.lofiq.core.model.Song(
                    id = "preview_1",
                    title = "Kambam",
                    artist = "Arkeez",
                    providerId = "youtube"
                ),
                isPlaying = false,
                onPlayPauseClick = {},
                onNextClick = {},
                onClick = {},
                onDismiss = {},
                compactFraction = 0f,
                horizontalMargin = 0.dp,
                verticalMargin = 0.dp
            )
            BottomNavBar(
                currentRoute = NavScreen.HOME.route,
                onNavigate = {},
                compactFraction = 0f,
                applyOuterPadding = false
            )
        }
    }
}

@Preview(showBackground = true, backgroundColor = 0xFF0A0A0E, widthDp = 390, heightDp = 100)
@Composable
private fun AdaptiveBottomNavCompactPreview() {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A0E))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.BottomStart
    ) {
        val totalWidth = maxWidth
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(COMPACT_NAV_GAP)
        ) {
            BottomNavBar(
                currentRoute = NavScreen.HOME.route,
                onNavigate = {},
                compactFraction = 1f,
                availableWidth = totalWidth,
                applyOuterPadding = false
            )
            com.lofiq.feature.miniplayer.MiniPlayer(
                currentSong = com.lofiq.core.model.Song(
                    id = "preview_1",
                    title = "Kambam",
                    artist = "Arkeez",
                    providerId = "youtube"
                ),
                isPlaying = false,
                onPlayPauseClick = {},
                onNextClick = {},
                onClick = {},
                onDismiss = {},
                compactFraction = 1f,
                horizontalMargin = 0.dp,
                verticalMargin = 0.dp,
                modifier = Modifier.weight(1f)
            )
            CompactSearchNavButton(
                compactFraction = 1f,
                onClick = {}
            )
        }
    }
}
