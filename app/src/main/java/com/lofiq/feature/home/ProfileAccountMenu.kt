package com.lofiq.feature.home

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.ui.focus.focusProperties
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import com.lofiq.ui.components.glass.ApplyDialogWindowBackdropBlur
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.SubcomposeAsyncImage
import com.lofiq.R
import com.lofiq.auth.UserAccount
import com.lofiq.data.spotify.SpotifyAccount
import com.lofiq.ui.backdrop.Backdrop
import com.lofiq.ui.backdrop.backdrops.emptyBackdrop
import com.lofiq.ui.components.glass.GlassPreset
import com.lofiq.ui.components.glass.specularGlassBorder
import com.lofiq.ui.components.glass.specularInnerSheen
import com.lofiq.ui.haptics.Haptic
import com.lofiq.ui.haptics.rememberHaptics
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.BrandTangerine
import com.lofiq.ui.theme.LiquidGlassTokens
import com.lofiq.ui.theme.LocalPerformanceModeEnabled
import com.lofiq.ui.theme.SurfaceElevated
import com.lofiq.ui.theme.TextPrimary
import com.lofiq.ui.theme.TextSecondary
import com.lofiq.ui.theme.isGlassRenderEffectSupported
import com.lofiq.ui.theme.isLiquidGlassActive
import com.lofiq.ui.theme.isLiveBackdrop
import com.lofiq.ui.theme.liquidGlass

internal enum class ProfileMenuActionType {
    YOUTUBE_CONNECT,
    YOUTUBE_DISCONNECT,
    SPOTIFY_CONNECT,
    SPOTIFY_DISCONNECT,
    LIVE_ROOM,
    SETTINGS
}

internal fun resolveProfileMenuActions(
    isLoggedIn: Boolean,
    isSpotifyLoggedIn: Boolean = false
): List<ProfileMenuActionType> = listOf(
    if (isLoggedIn) ProfileMenuActionType.YOUTUBE_DISCONNECT else ProfileMenuActionType.YOUTUBE_CONNECT,
    if (isSpotifyLoggedIn) ProfileMenuActionType.SPOTIFY_DISCONNECT else ProfileMenuActionType.SPOTIFY_CONNECT,
    ProfileMenuActionType.LIVE_ROOM,
    ProfileMenuActionType.SETTINGS
)

internal fun computeProfileMenuWidthDp(screenWidthDp: Int): Float =
    (screenWidthDp * 0.74f).coerceIn(256f, 336f).coerceAtMost((screenWidthDp - 24f).coerceAtLeast(220f))

/**
 * Computes the adaptive backdrop blur radius for the floating profile menu.
 * Returns 0.dp on Android < 12 (API < 31) or when Performance Mode / non-glass mode is active.
 */
@Composable
internal fun rememberProfileMenuBlurRadius(
    transition: Transition<Boolean>
): Dp {
    val isGlass = isLiquidGlassActive()
    val supportsRealBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val blurRadius by transition.animateDp(
        transitionSpec = {
            if (targetState) tween(durationMillis = 220) else tween(durationMillis = 150)
        },
        label = "profileMenuBackdropBlur"
    ) { expanded ->
        if (expanded && isGlass && supportsRealBlur) 18.dp else 0.dp
    }
    return blurRadius
}

/**
 * Floating Liquid Glass Profile & Account Menu anchored directly beneath the top-right
 * HomeScreen Profile icon. Expands downward with spring scale + alpha from top-right
 * [TransformOrigin], letting blurred HomeScreen artwork colors shine through the panel.
 */
@Composable
internal fun ProfileAccountMenuOverlay(
    transition: Transition<Boolean>,
    userAccount: UserAccount,
    spotifyAccount: SpotifyAccount = SpotifyAccount.GUEST,
    backdrop: Backdrop = emptyBackdrop(),
    anchorBottomPx: Float?,
    anchorEndPaddingPx: Float?,
    onDismiss: () -> Unit,
    onConnectYouTube: () -> Unit,
    onRequestDisconnectYouTube: () -> Unit,
    onConnectSpotify: () -> Unit = {},
    onRequestDisconnectSpotify: () -> Unit = {},
    onOpenLiveRoom: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val haptics = rememberHaptics()
    val isGlass = isLiquidGlassActive()
    val isPerfMode = LocalPerformanceModeEnabled.current
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current

    BackHandler(enabled = transition.targetState) {
        onDismiss()
    }

    val scrimAlpha by transition.animateFloat(
        transitionSpec = {
            if (targetState) tween(durationMillis = 200) else tween(durationMillis = 150)
        },
        label = "profileMenuScrimAlpha"
    ) { expanded ->
        if (expanded) 0.24f else 0f
    }

    val panelScale by transition.animateFloat(
        transitionSpec = {
            if (isPerfMode) {
                tween(durationMillis = 120)
            } else if (targetState) {
                spring(
                    dampingRatio = 0.82f,
                    stiffness = Spring.StiffnessMediumLow
                )
            } else {
                tween(durationMillis = 160, easing = FastOutLinearInEasing)
            }
        },
        label = "profileMenuScale"
    ) { expanded ->
        if (expanded) 1f else if (isPerfMode) 0.94f else 0.72f
    }

    val panelAlpha by transition.animateFloat(
        transitionSpec = {
            if (targetState) tween(durationMillis = 180) else tween(durationMillis = 140)
        },
        label = "profileMenuAlpha"
    ) { expanded ->
        if (expanded) 1f else 0f
    }

    val panelOffsetY by transition.animateDp(
        transitionSpec = {
            if (isPerfMode) {
                tween(durationMillis = 120)
            } else if (targetState) {
                spring(
                    dampingRatio = 0.84f,
                    stiffness = Spring.StiffnessMediumLow
                )
            } else {
                tween(durationMillis = 160, easing = FastOutLinearInEasing)
            }
        },
        label = "profileMenuOffsetY"
    ) { expanded ->
        if (expanded) 0.dp else (-16).dp
    }

    val panelWidth = computeProfileMenuWidthDp(configuration.screenWidthDp).dp
    val maxPanelHeight = (configuration.screenHeightDp * 0.64f).dp.coerceAtLeast(280.dp)

    val topAnchorModifier = if (anchorBottomPx != null && anchorBottomPx > 0f) {
        val topDp = with(density) { anchorBottomPx.toDp() } + 8.dp
        Modifier.padding(top = topDp)
    } else {
        Modifier
            .statusBarsPadding()
            .padding(top = 68.dp)
    }

    val endAnchorDp = if (anchorEndPaddingPx != null && anchorEndPaddingPx >= 0f) {
        with(density) { anchorEndPaddingPx.toDp() }.coerceIn(12.dp, 26.dp)
    } else {
        16.dp
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // Light backdrop dimming & click-through barrier
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = scrimAlpha))
                .focusProperties { canFocus = false }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss
                )
        )

        val panelShape = RoundedCornerShape(24.dp)
        val hasLevelAGlass = isGlass && backdrop.isLiveBackdrop() && isGlassRenderEffectSupported() && panelAlpha > 0.01f
        val menuOffsetPx = with(density) { panelOffsetY.toPx() }
        val panelSurfaceModifier = if (hasLevelAGlass) {
            Modifier.liquidGlass(
                shape = panelShape,
                backdrop = backdrop,
                tintAlpha = 0.50f,
                enableShadow = true,
                shadowElevationDp = 24f,
                classicSurfaceColor = LiquidGlassTokens.ClassicSurfaceElevated.copy(alpha = 0.97f),
                layerBlock = {
                    scaleX = panelScale
                    scaleY = panelScale
                    alpha = panelAlpha
                    translationY = menuOffsetPx
                    transformOrigin = TransformOrigin(0.92f, 0.0f)
                }
            )
        } else if (isGlass) {
            Modifier
                .graphicsLayer {
                    scaleX = panelScale
                    scaleY = panelScale
                    alpha = panelAlpha
                    translationY = menuOffsetPx
                    transformOrigin = TransformOrigin(0.92f, 0.0f)
                }
                .shadow(
                    elevation = 24.dp,
                    shape = panelShape,
                    spotColor = Color.Black.copy(alpha = 0.55f),
                    ambientColor = Color.Black.copy(alpha = 0.32f)
                )
                .clip(panelShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF282834).copy(alpha = 0.40f),
                            Color(0xFF14141C).copy(alpha = 0.50f)
                        )
                    )
                )
                .border(
                    width = 1.dp,
                    brush = specularGlassBorder(0.52f),
                    shape = panelShape
                )
        } else {
            Modifier
                .graphicsLayer {
                    scaleX = panelScale
                    scaleY = panelScale
                    alpha = panelAlpha
                    translationY = menuOffsetPx
                    transformOrigin = TransformOrigin(0.92f, 0.0f)
                }
                .shadow(
                    elevation = 14.dp,
                    shape = panelShape,
                    spotColor = Color.Black.copy(alpha = 0.50f)
                )
                .clip(panelShape)
                .background(LiquidGlassTokens.ClassicSurfaceElevated)
                .border(
                    width = 1.dp,
                    color = Color.White.copy(alpha = 0.14f),
                    shape = panelShape
                )
        }

        // Floating glass panel anchored right below Profile icon
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .then(topAnchorModifier)
                .padding(end = endAnchorDp)
                .width(panelWidth)
                .heightIn(max = maxPanelHeight)
                .then(panelSurfaceModifier)
                .focusProperties { canFocus = false }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
        ) {
            if (isGlass && !hasLevelAGlass) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(specularInnerSheen(0.14f))
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 16.dp)
            ) {
                // Clean Title Header
                Text(
                    text = "Your account",
                    style = MaterialTheme.typography.titleLarge.copy(
                        color = AccentWhite,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        letterSpacing = (-0.3).sp
                    )
                )

                Spacer(modifier = Modifier.height(14.dp))

                // 1. Account Row (Clean borderless presentation matching reference)
                AccountSummaryRow(userAccount = userAccount)

                Spacer(modifier = Modifier.height(12.dp))
                ProfileGlassDivider(isGlass = isGlass)

                // 2. Connect/Disconnect YouTube -> 3. Connect/Disconnect Spotify -> 4. Live Room -> 5. Settings
                val actions = resolveProfileMenuActions(
                    isLoggedIn = userAccount.isLoggedIn,
                    isSpotifyLoggedIn = spotifyAccount.isLoggedIn
                )
                actions.forEachIndexed { index, action ->
                    if (index > 0) {
                        ProfileGlassDivider(isGlass = isGlass)
                    }

                    when (action) {
                        ProfileMenuActionType.YOUTUBE_DISCONNECT -> {
                            ProfileMenuActionRow(
                                icon = Icons.Rounded.LinkOff,
                                title = "Disconnect YouTube",
                                subtitle = null,
                                iconTint = AccentWhite.copy(alpha = 0.92f),
                                titleColor = AccentWhite,
                                showChevron = false,
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onRequestDisconnectYouTube()
                                }
                            )
                        }

                        ProfileMenuActionType.YOUTUBE_CONNECT -> {
                            ProfileMenuActionRow(
                                icon = Icons.Rounded.Link,
                                title = "Connect YouTube",
                                subtitle = "Sync playlists & liked songs",
                                iconTint = BrandTangerine,
                                titleColor = AccentWhite,
                                showChevron = true,
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onConnectYouTube()
                                }
                            )
                        }

                        ProfileMenuActionType.SPOTIFY_DISCONNECT -> {
                            ProfileMenuActionRow(
                                iconRes = R.drawable.ic_spotify,
                                title = "Disconnect Spotify",
                                subtitle = spotifyAccount.name.takeIf { it.isNotBlank() } ?: "Connected",
                                iconTint = Color(0xFF1DB954),
                                titleColor = AccentWhite,
                                showChevron = false,
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onRequestDisconnectSpotify()
                                }
                            )
                        }

                        ProfileMenuActionType.SPOTIFY_CONNECT -> {
                            ProfileMenuActionRow(
                                iconRes = R.drawable.ic_spotify,
                                title = "Connect Spotify",
                                subtitle = "Import playlists & liked songs",
                                iconTint = Color(0xFF1DB954),
                                titleColor = AccentWhite,
                                showChevron = true,
                                onClick = {
                                    haptics.play(Haptic.Select)
                                    onConnectSpotify()
                                }
                            )
                        }

                        ProfileMenuActionType.LIVE_ROOM -> {
                            ProfileMenuActionRow(
                                icon = Icons.Rounded.Podcasts,
                                title = "Live Room",
                                subtitle = "Listen together",
                                iconTint = AccentWhite.copy(alpha = 0.92f),
                                titleColor = AccentWhite,
                                showChevron = true,
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    onOpenLiveRoom()
                                }
                            )
                        }

                        ProfileMenuActionType.SETTINGS -> {
                            ProfileMenuActionRow(
                                icon = Icons.Rounded.Settings,
                                title = "Settings",
                                subtitle = null,
                                iconTint = AccentWhite.copy(alpha = 0.92f),
                                titleColor = AccentWhite,
                                showChevron = true,
                                onClick = {
                                    haptics.play(Haptic.Tap)
                                    onOpenSettings()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun resolveAccountSubtitle(userAccount: UserAccount): String = when {
    !userAccount.email.isNullOrBlank() -> userAccount.email
    !userAccount.channelId.isNullOrBlank() -> userAccount.channelId
    userAccount.isLoggedIn -> "YouTube Music Account"
    else -> "Connect YouTube to sync your library"
}

@Composable
private fun ProfileGlassDivider(isGlass: Boolean) {
    HorizontalDivider(
        color = Color.White.copy(alpha = if (isGlass) 0.14f else 0.08f),
        thickness = 0.6.dp
    )
}

@Composable
private fun AccountSummaryRow(
    userAccount: UserAccount
) {
    val secondaryIdentifier = remember(userAccount) {
        resolveAccountSubtitle(userAccount)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (userAccount.isLoggedIn && !userAccount.avatarUrl.isNullOrBlank()) {
            SubcomposeAsyncImage(
                model = userAccount.avatarUrl,
                contentDescription = userAccount.name,
                contentScale = ContentScale.Crop,
                loading = {
                    AccountAvatarFallback(isLoggedIn = true, size = 46.dp)
                },
                error = {
                    AccountAvatarFallback(isLoggedIn = true, size = 46.dp)
                },
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.25f), CircleShape)
            )
        } else {
            AccountAvatarFallback(isLoggedIn = userAccount.isLoggedIn, size = 46.dp)
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (userAccount.isLoggedIn) userAccount.name else "Not connected",
                style = MaterialTheme.typography.titleSmall.copy(
                    color = AccentWhite,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = secondaryIdentifier,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = TextSecondary.copy(alpha = 0.85f),
                    fontSize = 13.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (userAccount.isLoggedIn) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "YouTube Connected",
                tint = AccentWhite,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun AccountAvatarFallback(
    isLoggedIn: Boolean,
    size: Dp
) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.18f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = if (isLoggedIn) Icons.Rounded.Person else Icons.Rounded.AccountCircle,
            contentDescription = null,
            tint = if (isLoggedIn) AccentWhite else TextSecondary,
            modifier = Modifier.size(size * 0.56f)
        )
    }
}

@Composable
private fun ProfileMenuActionRow(
    icon: ImageVector? = null,
    iconRes: Int? = null,
    title: String,
    subtitle: String?,
    iconTint: Color,
    titleColor: Color,
    showChevron: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale = if (isPressed) 0.98f else 1f
    val rowShape = RoundedCornerShape(12.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(rowShape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = Color.White.copy(alpha = 0.20f)),
                onClick = onClick
            )
            .padding(vertical = 13.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier.width(26.dp),
            contentAlignment = Alignment.Center
        ) {
            if (iconRes != null) {
                Image(
                    painter = painterResource(id = iconRes),
                    contentDescription = title,
                    modifier = Modifier.size(21.dp)
                )
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(21.dp)
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = titleColor,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.5.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = TextSecondary.copy(alpha = 0.85f),
                        fontSize = 12.5.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (showChevron) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = AccentWhite.copy(alpha = 0.72f),
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

/**
 * Shared confirmation dialog before disconnecting a linked music service account.
 */
@Composable
private fun DisconnectServiceConfirmationDialog(
    serviceTitle: String,
    message: String,
    onDismiss: () -> Unit,
    onConfirmDisconnect: () -> Unit
) {
    val isGlass = isLiquidGlassActive()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = if (isGlass) GlassPreset.MODAL.baseSubstrate.copy(alpha = 0.94f) else SurfaceElevated,
        shape = RoundedCornerShape(24.dp),
        icon = {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFE53935).copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.LinkOff,
                    contentDescription = null,
                    tint = Color(0xFFFF7A70),
                    modifier = Modifier.size(22.dp)
                )
            }
        },
        title = {
            ApplyDialogWindowBackdropBlur()
            Text(
                text = "Disconnect $serviceTitle?",
                style = MaterialTheme.typography.titleLarge.copy(
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    fontSize = 19.sp
                )
            )
        },
        text = {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = TextSecondary,
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirmDisconnect,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFE53935),
                    contentColor = AccentWhite
                )
            ) {
                Text(
                    text = "Disconnect",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.5.sp
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = "Cancel",
                    color = TextSecondary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 13.5.sp
                )
            }
        }
    )
}

@Composable
internal fun DisconnectYouTubeConfirmationDialog(
    accountName: String,
    onDismiss: () -> Unit,
    onConfirmDisconnect: () -> Unit
) {
    DisconnectServiceConfirmationDialog(
        serviceTitle = "YouTube",
        message = "You'll disconnect $accountName from YouTube Music sync. Your local playlists, downloaded songs, and app settings will not be affected.",
        onDismiss = onDismiss,
        onConfirmDisconnect = onConfirmDisconnect
    )
}

@Composable
internal fun DisconnectSpotifyConfirmationDialog(
    accountName: String,
    onDismiss: () -> Unit,
    onConfirmDisconnect: () -> Unit
) {
    val label = accountName.takeIf { it.isNotBlank() } ?: "your Spotify account"
    DisconnectServiceConfirmationDialog(
        serviceTitle = "Spotify",
        message = "You'll disconnect $label from Spotify sync. Your YouTube connection, local playlists, and downloaded songs will remain safe.",
        onDismiss = onDismiss,
        onConfirmDisconnect = onConfirmDisconnect
    )
}
