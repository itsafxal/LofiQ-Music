package com.lofiq.core.common

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.lofiq.core.model.AudioQuality
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

enum class NetworkTransportType {
    WIFI,
    MOBILE_DATA,
    NONE
}

/**
 * Centralized, lifecycle-safe, event-driven network connectivity and quality controller.
 *
 * Uses ONE shared [ConnectivityManager.NetworkCallback] across the entire application
 * (zero per-screen callback duplication, zero background polling loops) and exposes
 * debounced, validated [ConnectivityState] via [connectivityState].
 */
@Singleton
class NetworkQualityMonitor @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateLock = Any()
    private val isReleased = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile
    private var registeredCallback: ConnectivityManager.NetworkCallback? = null

    private var offlineDebounceJob: Job? = null
    private var reconnectedSettleJob: Job? = null
    private var switchingTimeoutJob: Job? = null
    private var generationCounter = 0L
    private val initialOsState = evaluateCurrentOsState()
    private var hadOutageSinceLastOnline = initialOsState.isEffectivelyOffline

    private val _connectivityState = MutableStateFlow(initialOsState)
    val connectivityState: StateFlow<ConnectivityState> = _connectivityState.asStateFlow()

    val isOnlineFlow: Flow<Boolean> = _connectivityState
        .map { it.isOnlineAndValidated }
        .distinctUntilChanged()

    init {
        registerSharedCallback()
    }

    private fun registerSharedCallback() {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val snapshot = evaluateCurrentOsState(overrideNetwork = network)
                processNewOsState(snapshot, reason = "onAvailable")
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val snapshot = evaluateCapabilitiesObject(cm, networkCapabilities)
                processNewOsState(snapshot, reason = "onCapabilitiesChanged")
            }

            override fun onLost(network: Network) {
                // Active network lost; inspect remaining system default network while excluding the lost one.
                val current = _connectivityState.value
                val fallback = evaluateCurrentOsState(excludeNetwork = network)
                if (current.isOnlineAndValidated && !fallback.isOnlineAndValidated) {
                    // Enter brief SWITCHING grace window before settling to OFFLINE so Wi-Fi <-> Mobile transitions do not flicker.
                    emitSwitchingGrace(fallback)
                } else {
                    processNewOsState(fallback, reason = "onLost")
                }
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                val snapshot = evaluateCurrentOsState(overrideNetwork = network)
                processNewOsState(snapshot, reason = "onBlockedStatusChanged")
            }

            override fun onUnavailable() {
                processNewOsState(
                    ConnectivityEvaluator.evaluate(ConnectivityEvaluator.RawCapabilities(
                        hasActiveNetwork = false,
                        hasInternetCapability = false,
                        isValidated = false
                    )),
                    reason = "onUnavailable"
                )
            }
        }

        val registered = runCatching {
            cm.registerDefaultNetworkCallback(callback)
            registeredCallback = callback
            true
        }.getOrDefault(false)

        if (!registered) {
            LofiQLogger.w(LofiQLogger.Category.PLAYBACK, "[NETWORK] Could not register default NetworkCallback; using on-demand capability inspection")
        }
    }

    /**
     * Explicitly re-evaluates current ConnectivityManager state (e.g., on Activity onResume
     * after returning from the system Internet Settings panel, or when user taps "Try Again").
     */
    fun refreshConnectivityState(): ConnectivityState {
        val fresh = evaluateCurrentOsState()
        processNewOsState(fresh, reason = "explicitRefresh", immediateOffline = true)
        return _connectivityState.value
    }

    /**
     * Dismisses the transient RECONNECTED notice early if the user acknowledges it.
     */
    fun acknowledgeReconnectedNotice() {
        synchronized(stateLock) {
            reconnectedSettleJob?.cancel()
            val cur = _connectivityState.value
            if (cur.status == NetworkConnectivityStatus.RECONNECTED) {
                _connectivityState.value = cur.copy(
                    status = NetworkConnectivityStatus.ONLINE,
                    generation = ++generationCounter,
                    transitionTimestampMs = System.currentTimeMillis()
                )
            }
        }
    }

    fun isOnlineNow(): Boolean {
        val current = evaluateCurrentOsState()
        return current.isOnlineAndValidated
    }

    /**
     * Non-empty status token in production (ONLINE/OFFLINE/LIMITED_UNVALIDATED/SWITCHING/RECONNECTED).
     * Unstubbed relaxed mocks in legacy JVM tests return empty string "", allowing safe fallback.
     */
    fun connectivityToken(): String = _connectivityState.value.status.name

    fun checkOnlineOrNull(): Boolean? = isOnlineNow()

    private fun emitSwitchingGrace(targetOfflineState: ConnectivityState) {
        synchronized(stateLock) {
            offlineDebounceJob?.cancel()
            reconnectedSettleJob?.cancel()
            switchingTimeoutJob?.cancel()

            val cur = _connectivityState.value
            _connectivityState.value = cur.copy(
                status = NetworkConnectivityStatus.SWITCHING,
                transport = targetOfflineState.transport,
                generation = ++generationCounter,
                transitionTimestampMs = System.currentTimeMillis()
            )
            LofiQLogger.d(LofiQLogger.Category.PLAYBACK, "[NETWORK] Network transition detected -> SWITCHING grace window")

            offlineDebounceJob = scope.launch {
                delay(OFFLINE_TRANSITION_DEBOUNCE_MS)
                val rechecked = evaluateCurrentOsState()
                processNewOsState(rechecked, reason = "switchingGraceExpired", immediateOffline = true)
            }
        }
    }

    private fun processNewOsState(
        rawSnapshot: ConnectivityState,
        reason: String,
        immediateOffline: Boolean = false
    ) {
        synchronized(stateLock) {
            val prev = _connectivityState.value

            when (rawSnapshot.status) {
                NetworkConnectivityStatus.ONLINE -> {
                    offlineDebounceJob?.cancel()
                    switchingTimeoutJob?.cancel()
                    val wasOutage = hadOutageSinceLastOnline ||
                        prev.status == NetworkConnectivityStatus.OFFLINE ||
                        prev.status == NetworkConnectivityStatus.LIMITED_UNVALIDATED
                    hadOutageSinceLastOnline = false

                    val targetStatus = if (wasOutage) {
                        NetworkConnectivityStatus.RECONNECTED
                    } else {
                        NetworkConnectivityStatus.ONLINE
                    }

                    val next = rawSnapshot.copy(
                        status = targetStatus,
                        generation = ++generationCounter,
                        transitionTimestampMs = System.currentTimeMillis()
                    )

                    if (hasMeaningfulStateChange(prev, next)) {
                        _connectivityState.value = next
                        LofiQLogger.i(
                            LofiQLogger.Category.PLAYBACK,
                            "[NETWORK][$reason] ${prev.status} -> ${next.status} (transport=${next.transport}, quality=${next.adaptiveQuality})"
                        )
                    }

                    if (targetStatus == NetworkConnectivityStatus.RECONNECTED) {
                        reconnectedSettleJob?.cancel()
                        reconnectedSettleJob = scope.launch {
                            delay(RECONNECTED_BANNER_DURATION_MS)
                            synchronized(stateLock) {
                                val settledCur = _connectivityState.value
                                if (settledCur.status == NetworkConnectivityStatus.RECONNECTED) {
                                    _connectivityState.value = settledCur.copy(
                                        status = NetworkConnectivityStatus.ONLINE,
                                        generation = ++generationCounter,
                                        transitionTimestampMs = System.currentTimeMillis()
                                    )
                                }
                            }
                        }
                    }
                }

                NetworkConnectivityStatus.LIMITED_UNVALIDATED,
                NetworkConnectivityStatus.OFFLINE -> {
                    reconnectedSettleJob?.cancel()
                    if (!immediateOffline && prev.status == NetworkConnectivityStatus.ONLINE) {
                        offlineDebounceJob?.cancel()
                        offlineDebounceJob = scope.launch {
                            delay(OFFLINE_TRANSITION_DEBOUNCE_MS)
                            val rechecked = evaluateCurrentOsState()
                            processNewOsState(rechecked, reason = "debouncedDrop", immediateOffline = true)
                        }
                        return
                    }

                    hadOutageSinceLastOnline = true
                    val next = rawSnapshot.copy(
                        generation = ++generationCounter,
                        transitionTimestampMs = System.currentTimeMillis()
                    )
                    if (hasMeaningfulStateChange(prev, next)) {
                        _connectivityState.value = next
                        LofiQLogger.i(
                            LofiQLogger.Category.PLAYBACK,
                            "[NETWORK][$reason] ${prev.status} -> ${next.status} (validated=${next.isValidated}, portal=${next.isCaptivePortal})"
                        )
                    }
                }

                NetworkConnectivityStatus.SWITCHING,
                NetworkConnectivityStatus.RECONNECTED -> Unit
            }
        }
    }

    private fun hasMeaningfulStateChange(prev: ConnectivityState, next: ConnectivityState): Boolean {
        return prev.status != next.status ||
            prev.transport != next.transport ||
            prev.isValidated != next.isValidated ||
            prev.isCaptivePortal != next.isCaptivePortal ||
            prev.isMetered != next.isMetered ||
            prev.adaptiveQuality != next.adaptiveQuality
    }

    private fun evaluateCurrentOsState(
        overrideNetwork: Network? = null,
        excludeNetwork: Network? = null
    ): ConnectivityState {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return ConnectivityEvaluator.evaluate(
                ConnectivityEvaluator.RawCapabilities(
                    hasActiveNetwork = false,
                    hasInternetCapability = false,
                    isValidated = false
                )
            )
        val activeNetwork = cm.activeNetwork?.takeIf { it != excludeNetwork }
            ?: overrideNetwork?.takeIf { it != excludeNetwork }
        val capabilities = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        return evaluateCapabilitiesObject(cm, capabilities)
    }

    private fun evaluateCapabilitiesObject(
        cm: ConnectivityManager,
        capabilities: NetworkCapabilities?
    ): ConnectivityState {
        if (capabilities == null) {
            return ConnectivityEvaluator.evaluate(
                ConnectivityEvaluator.RawCapabilities(
                    hasActiveNetwork = false,
                    hasInternetCapability = false,
                    isValidated = false
                )
            )
        }
        val dataSaverEnabled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
            cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED

        val raw = ConnectivityEvaluator.RawCapabilities(
            hasActiveNetwork = true,
            hasInternetCapability = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            isValidated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            isNotRestricted = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED),
            isCaptivePortal = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            isWifiOrEthernet = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET),
            isCellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
            isVpn = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
            isMetered = cm.isActiveNetworkMetered,
            isDataSaverEnabled = dataSaverEnabled,
            downlinkKbps = capabilities.linkDownstreamBandwidthKbps
        )
        return ConnectivityEvaluator.evaluate(raw)
    }

    /**
     * Identifies the currently active transport category for Wi-Fi vs Mobile Data selection.
     */
    fun getActiveTransport(): NetworkTransportType {
        return evaluateCurrentOsState().transport
    }

    /**
     * Lifecycle-safe shared stream backed by the singleton callback (zero duplicate registrations).
     */
    fun observeActiveTransport(): Flow<NetworkTransportType> = _connectivityState
        .map { it.transport }
        .distinctUntilChanged()

    /**
     * Inspects current network capabilities (Wi-Fi, 5G/4G, 3G/2G, Metered, Data Saver)
     * and evaluates the optimal streaming audio quality.
     */
    fun determineNetworkQuality(): AudioQuality {
        return evaluateCurrentOsState().adaptiveQuality
    }

    /**
     * Resolves the effective concrete quality for the given preference.
     * If user chose AUTO, returns the network-adaptive quality; otherwise returns the explicit choice.
     */
    fun getEffectiveQuality(preference: AudioQuality): AudioQuality {
        return if (preference == AudioQuality.AUTO) {
            determineNetworkQuality()
        } else {
            preference
        }
    }

    /**
     * Selects the active preference for Wi-Fi or Mobile Data, resolving AUTO adaptively.
     */
    fun getEffectiveQuality(
        wifiPreference: AudioQuality,
        mobilePreference: AudioQuality,
        activeTransport: NetworkTransportType = getActiveTransport()
    ): AudioQuality {
        val selectedPreference = when (activeTransport) {
            NetworkTransportType.MOBILE_DATA -> mobilePreference
            NetworkTransportType.WIFI, NetworkTransportType.NONE -> wifiPreference
        }
        return getEffectiveQuality(selectedPreference)
    }

    fun release() {
        if (!isReleased.compareAndSet(false, true)) return
        synchronized(stateLock) {
            offlineDebounceJob?.cancel()
            reconnectedSettleJob?.cancel()
            switchingTimeoutJob?.cancel()
            offlineDebounceJob = null
            reconnectedSettleJob = null
            switchingTimeoutJob = null
        }
        val callback = registeredCallback
        registeredCallback = null
        if (callback != null) {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(callback) }
        }
        runCatching { scope.cancel() }
    }

    companion object {
        const val OFFLINE_TRANSITION_DEBOUNCE_MS = 850L
        const val RECONNECTED_BANNER_DURATION_MS = 3_200L
    }
}
