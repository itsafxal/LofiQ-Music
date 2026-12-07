package com.lofiq.core.common

import androidx.compose.runtime.Immutable
import com.lofiq.core.model.AudioQuality

/**
 * High-level network availability states exposed to playback, downloads, search,
 * feed refreshes, and Liquid Glass status indicators.
 */
enum class NetworkConnectivityStatus {
    /** Device has an active network transport with validated internet access. */
    ONLINE,

    /** Device has no active internet connection (Wi-Fi and mobile data off or unreachable). */
    OFFLINE,

    /**
     * Connected to an underlying network (e.g. captive portal, restricted Wi-Fi, or
     * incomplete handshake) where Android has not validated general internet reachability.
     */
    LIMITED_UNVALIDATED,

    /** Active transport is transitioning (e.g. Wi-Fi <-> Mobile Data handover). */
    SWITCHING,

    /** Network returned recently; transition notification shown briefly before settling to ONLINE. */
    RECONNECTED
}

/**
 * Snapshot of active OS network state produced by [NetworkQualityMonitor].
 * Annotated @Immutable for skippable Compose consumption without frame-level work.
 */
@Immutable
data class ConnectivityState(
    val status: NetworkConnectivityStatus = NetworkConnectivityStatus.ONLINE,
    val transport: NetworkTransportType = NetworkTransportType.WIFI,
    val hasInternetCapability: Boolean = true,
    val isValidated: Boolean = true,
    val isCaptivePortal: Boolean = false,
    val isMetered: Boolean = false,
    val isDataSaverRestricted: Boolean = false,
    val adaptiveQuality: AudioQuality = AudioQuality.HIGH,
    val generation: Long = 0L,
    val transitionTimestampMs: Long = 0L
) {
    val isOnlineAndValidated: Boolean
        get() = status == NetworkConnectivityStatus.ONLINE || status == NetworkConnectivityStatus.RECONNECTED

    val isEffectivelyOffline: Boolean
        get() = status == NetworkConnectivityStatus.OFFLINE || status == NetworkConnectivityStatus.LIMITED_UNVALIDATED
}

/**
 * Pure, JVM-testable capability evaluator classifying Android network capabilities into
 * LofiQ connectivity status, transport category, and adaptive quality tier.
 */
object ConnectivityEvaluator {
    data class RawCapabilities(
        val hasActiveNetwork: Boolean,
        val hasInternetCapability: Boolean,
        val isValidated: Boolean,
        val isNotRestricted: Boolean = true,
        val isCaptivePortal: Boolean = false,
        val isWifiOrEthernet: Boolean = false,
        val isCellular: Boolean = false,
        val isVpn: Boolean = false,
        val isMetered: Boolean = false,
        val isDataSaverEnabled: Boolean = false,
        val downlinkKbps: Int = -1
    )

    fun evaluate(raw: RawCapabilities): ConnectivityState {
        if (!raw.hasActiveNetwork) {
            return ConnectivityState(
                status = NetworkConnectivityStatus.OFFLINE,
                transport = NetworkTransportType.NONE,
                hasInternetCapability = false,
                isValidated = false,
                isCaptivePortal = false,
                isMetered = false,
                isDataSaverRestricted = raw.isDataSaverEnabled,
                adaptiveQuality = AudioQuality.DATA_SAVER
            )
        }

        val transport = when {
            raw.isWifiOrEthernet -> NetworkTransportType.WIFI
            raw.isCellular -> NetworkTransportType.MOBILE_DATA
            raw.hasInternetCapability && raw.isValidated -> NetworkTransportType.WIFI // VPN / USB / BT validated internet
            else -> NetworkTransportType.NONE
        }

        val status = when {
            !raw.hasInternetCapability -> NetworkConnectivityStatus.OFFLINE
            raw.isCaptivePortal || !raw.isValidated || !raw.isNotRestricted ->
                NetworkConnectivityStatus.LIMITED_UNVALIDATED
            else -> NetworkConnectivityStatus.ONLINE
        }

        val quality = when {
            raw.isDataSaverEnabled -> AudioQuality.DATA_SAVER
            raw.isWifiOrEthernet -> AudioQuality.HIGH
            raw.isCellular -> when {
                raw.downlinkKbps in 1..999 -> AudioQuality.DATA_SAVER
                raw.downlinkKbps in 1000..3000 -> AudioQuality.STANDARD
                raw.downlinkKbps > 3000 -> AudioQuality.HIGH
                raw.isMetered -> AudioQuality.STANDARD
                else -> AudioQuality.HIGH
            }
            else -> AudioQuality.HIGH
        }

        return ConnectivityState(
            status = status,
            transport = transport,
            hasInternetCapability = raw.hasInternetCapability,
            isValidated = raw.isValidated,
            isCaptivePortal = raw.isCaptivePortal,
            isMetered = raw.isMetered,
            isDataSaverRestricted = raw.isDataSaverEnabled,
            adaptiveQuality = quality
        )
    }
}
