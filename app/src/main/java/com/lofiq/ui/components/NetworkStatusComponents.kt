package com.lofiq.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SignalWifiConnectedNoInternet4
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.core.common.NetworkConnectivityStatus
import com.lofiq.ui.components.glass.GlassButton
import com.lofiq.ui.components.glass.GlassDialog
import com.lofiq.ui.components.glass.GlassPreset
import com.lofiq.ui.components.glass.GlassSurface
import com.lofiq.ui.theme.*

/**
 * Compact, refined Liquid Glass notification banner displaying immediate "No Internet Connection"
 * alerts, waiting-for-recovery states, and brief "Back Online" confirmations.
 */
@Composable
fun NetworkConnectivityBanner(
    visible: Boolean,
    status: NetworkConnectivityStatus,
    isWaitingForPlaybackRecovery: Boolean,
    onRetry: () -> Unit,
    onListenOffline: () -> Unit,
    onOpenInternetSettings: () -> Unit,
    onDismiss: (() -> Unit)? = null,
    floatingLevelA: Boolean = true,
    compactMode: Boolean = true,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
        modifier = modifier
    ) {
        val isReconnected = status == NetworkConnectivityStatus.RECONNECTED
        val isLimited = status == NetworkConnectivityStatus.LIMITED_UNVALIDATED
        val isSwitching = status == NetworkConnectivityStatus.SWITCHING

        val accentTint = when {
            isReconnected -> Color(0xFF34D399)
            isWaitingForPlaybackRecovery || isLimited || isSwitching -> Color(0xFFFBBF24)
            else -> BrandTangerine
        }

        val icon: ImageVector = when {
            isReconnected -> Icons.Rounded.CheckCircle
            isWaitingForPlaybackRecovery -> Icons.Rounded.CloudSync
            isLimited -> Icons.Rounded.SignalWifiConnectedNoInternet4
            isSwitching -> Icons.Rounded.CloudSync
            else -> Icons.Rounded.WifiOff
        }

        val title = when {
            isReconnected -> "Back Online"
            isSwitching -> "Updating Connection"
            else -> "No Internet Connection"
        }

        val subtitle = when {
            isReconnected -> "Internet connection restored."
            isWaitingForPlaybackRecovery -> "Waiting for connection… Downloaded and local music remain available."
            isLimited -> "Limited connectivity. Downloaded and local music remain available."
            isSwitching -> "Switching network seamlessly…"
            else -> "You're offline. Downloaded and local music remain available."
        }

        GlassSurface(
            preset = if (floatingLevelA) GlassPreset.FLOATING else GlassPreset.DARK,
            shape = RoundedCornerShape(20.dp),
            borderAlpha = if (isReconnected) 0.44f else 0.34f,
            hasGlow = isReconnected,
            glowColor = accentTint,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onDismiss != null) Modifier.clickable(onClick = onDismiss) else Modifier)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(if (compactMode || isReconnected || isSwitching) 0.dp else 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(accentTint.copy(alpha = 0.18f))
                            .border(1.dp, accentTint.copy(alpha = 0.36f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = title,
                            tint = accentTint,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                color = AccentWhite,
                                fontSize = 13.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = Color.White.copy(alpha = 0.78f),
                                fontSize = 11.5.sp,
                                lineHeight = 15.sp
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (onDismiss != null) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss",
                                tint = Color.White.copy(alpha = 0.55f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                if (!compactMode && !isReconnected && !isSwitching) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BannerActionChip(
                            label = "Try Again",
                            icon = Icons.Rounded.Refresh,
                            highlighted = true,
                            accentColor = accentTint,
                            onClick = onRetry,
                            modifier = Modifier.weight(1f)
                        )
                        BannerActionChip(
                            label = "Listen Offline",
                            icon = Icons.Rounded.DownloadDone,
                            highlighted = false,
                            accentColor = accentTint,
                            onClick = onListenOffline,
                            modifier = Modifier.weight(1f)
                        )
                        BannerActionChip(
                            label = "Settings",
                            icon = Icons.Rounded.Settings,
                            highlighted = false,
                            accentColor = accentTint,
                            onClick = onOpenInternetSettings
                        )
                    }
                }
            }
        }
    }
}

/**
 * Subtle persistent Liquid Glass status pill shown discreetly while the device remains offline
 * after the transient toast dismisses, without obstructing controls or navigation.
 */
@Composable
fun PersistentOfflineIndicatorPill(
    visible: Boolean,
    isWaitingForPlaybackRecovery: Boolean,
    onClick: () -> Unit,
    floatingLevelA: Boolean = true,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn() + expandVertically(expandFrom = Alignment.Top),
        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Top),
        modifier = modifier
    ) {
        val accentTint = if (isWaitingForPlaybackRecovery) Color(0xFFFBBF24) else BrandTangerine
        GlassSurface(
            preset = if (floatingLevelA) GlassPreset.FLOATING else GlassPreset.DARK,
            shape = CircleShape,
            borderAlpha = 0.30f,
            hasGlow = false,
            modifier = Modifier.clickable(onClick = onClick)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = if (isWaitingForPlaybackRecovery) Icons.Rounded.CloudSync else Icons.Rounded.WifiOff,
                    contentDescription = if (isWaitingForPlaybackRecovery) "Waiting for connection" else "Offline mode",
                    tint = accentTint,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = if (isWaitingForPlaybackRecovery) "Waiting for connection… • Retry" else "Offline • Downloads available",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = AccentWhite.copy(alpha = 0.90f),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun BannerActionChip(
    label: String,
    icon: ImageVector,
    highlighted: Boolean,
    accentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (highlighted) {
        accentColor.copy(alpha = 0.22f)
    } else {
        Color.White.copy(alpha = 0.08f)
    }
    val borderColor = if (highlighted) {
        accentColor.copy(alpha = 0.45f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }
    val fgColor = if (highlighted) accentColor else AccentWhite

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier.height(34.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fgColor,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    color = AccentWhite,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.5.sp
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * GlassDialog displayed when the user attempts an online-only action (such as tapping an
 * un-downloaded streaming song or online feature) while offline or unvalidated.
 */
@Composable
fun OfflineActionDialog(
    title: String = "No internet connection",
    message: String,
    accentColor: Color = BrandTangerine,
    onDismiss: () -> Unit,
    onTryAgain: () -> Unit,
    onListenOffline: () -> Unit,
    onOpenInternetSettings: () -> Unit
) {
    val primaryContentColor = if (accentColor.luminance() > 0.5f) Color.Black else Color.White

    GlassDialog(
        onDismissRequest = onDismiss,
        icon = Icons.Rounded.WifiOff,
        title = title,
        confirmButton = {
            GlassButton(
                onClick = onOpenInternetSettings,
                isPrimary = true,
                accentColor = accentColor,
                modifier = Modifier.height(42.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = primaryContentColor
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Internet Settings",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = primaryContentColor
                )
            }
        },
        dismissButton = {
            GlassButton(
                onClick = onListenOffline,
                modifier = Modifier.height(42.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.DownloadDone,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = AccentWhite
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "Listen Offline",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = AccentWhite
                )
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = Color.White.copy(alpha = 0.80f),
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp
                )
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
                    .clickable(onClick = onTryAgain)
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Try Again",
                    style = MaterialTheme.typography.labelLarge.copy(
                        color = AccentWhite,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                )
            }
        }
    }
}

/**
 * Clean offline empty-state card displayed when no cached feed/content is available yet
 * (e.g. fresh install offline launch), avoiding endless skeleton shimmer loops.
 */
@Composable
fun OfflineEmptyStateCard(
    title: String = "You're offline",
    subtitle: String = "Connect to Wi-Fi or mobile data to load online recommendations, or play your downloaded and local tracks.",
    onRetry: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenLocalMusic: () -> Unit,
    onOpenInternetSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    GlassSurface(
        preset = GlassPreset.DARK,
        shape = RoundedCornerShape(24.dp),
        borderAlpha = 0.30f,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(BrandTangerine.copy(alpha = 0.16f))
                    .border(1.dp, BrandTangerine.copy(alpha = 0.34f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.CloudOff,
                    contentDescription = null,
                    tint = BrandTangerine,
                    modifier = Modifier.size(26.dp)
                )
            }

            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    color = AccentWhite,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            )

            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                ),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassButton(
                    onClick = onRetry,
                    isPrimary = true,
                    accentColor = BrandTangerine,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Try Again", fontSize = 12.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                }

                GlassButton(
                    onClick = onOpenInternetSettings,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = AccentWhite,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Internet", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = AccentWhite)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GlassButton(
                    onClick = onOpenDownloads,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DownloadDone,
                        contentDescription = null,
                        tint = AccentWhite,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Downloads", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = AccentWhite)
                }

                GlassButton(
                    onClick = onOpenLocalMusic,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LibraryMusic,
                        contentDescription = null,
                        tint = AccentWhite,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Local Music", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = AccentWhite)
                }
            }
        }
    }
}
