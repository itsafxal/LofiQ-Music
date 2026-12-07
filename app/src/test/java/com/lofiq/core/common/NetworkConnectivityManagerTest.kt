package com.lofiq.core.common

import com.lofiq.core.model.AudioQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkConnectivityManagerTest {

    @Test
    fun `offline state returned when no active network is present`() {
        val state = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = false,
                hasInternetCapability = false,
                isValidated = false
            )
        )
        assertEquals(NetworkConnectivityStatus.OFFLINE, state.status)
        assertEquals(NetworkTransportType.NONE, state.transport)
        assertTrue(state.isEffectivelyOffline)
        assertFalse(state.isOnlineAndValidated)
    }

    @Test
    fun `unvalidated or captive portal wifi maps to LIMITED_UNVALIDATED instead of online`() {
        val unvalidated = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = true,
                hasInternetCapability = true,
                isValidated = false,
                isWifiOrEthernet = true
            )
        )
        assertEquals(NetworkConnectivityStatus.LIMITED_UNVALIDATED, unvalidated.status)
        assertEquals(NetworkTransportType.WIFI, unvalidated.transport)
        assertTrue(unvalidated.isEffectivelyOffline)
        assertFalse(unvalidated.isOnlineAndValidated)

        val portal = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = true,
                hasInternetCapability = true,
                isValidated = true,
                isCaptivePortal = true,
                isWifiOrEthernet = true
            )
        )
        assertEquals(NetworkConnectivityStatus.LIMITED_UNVALIDATED, portal.status)
        assertTrue(portal.isCaptivePortal)
        assertFalse(portal.isOnlineAndValidated)
    }

    @Test
    fun `validated wifi and cellular connections map to ONLINE with appropriate quality tiers`() {
        val wifi = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = true,
                hasInternetCapability = true,
                isValidated = true,
                isWifiOrEthernet = true
            )
        )
        assertEquals(NetworkConnectivityStatus.ONLINE, wifi.status)
        assertEquals(NetworkTransportType.WIFI, wifi.transport)
        assertEquals(AudioQuality.HIGH, wifi.adaptiveQuality)
        assertTrue(wifi.isOnlineAndValidated)

        val slowCellular = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = true,
                hasInternetCapability = true,
                isValidated = true,
                isCellular = true,
                isMetered = true,
                downlinkKbps = 650
            )
        )
        assertEquals(NetworkConnectivityStatus.ONLINE, slowCellular.status)
        assertEquals(NetworkTransportType.MOBILE_DATA, slowCellular.transport)
        assertEquals(AudioQuality.DATA_SAVER, slowCellular.adaptiveQuality)

        val fastCellularWithDataSaver = ConnectivityEvaluator.evaluate(
            ConnectivityEvaluator.RawCapabilities(
                hasActiveNetwork = true,
                hasInternetCapability = true,
                isValidated = true,
                isCellular = true,
                isDataSaverEnabled = true,
                downlinkKbps = 25_000
            )
        )
        assertEquals(AudioQuality.DATA_SAVER, fastCellularWithDataSaver.adaptiveQuality)
    }
}
