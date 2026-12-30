package com.dimapp.android.homeyautomotive.discovery

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.dimapp.android.homeyautomotive.api.SanitizedHttpLogger
import com.dimapp.android.homeyautomotive.core.DiagnosticLogManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val _TAG = "HomeyMdnsDiscovery"
private const val _SERVICE_TYPE = "_homey._tcp"
private const val _MULTICAST_LOCK_TAG = "HomeyMdnsLock"

/**
 * Data model representing a Homey Pro hub discovered via mDNS DNS-SD on the local Wi-Fi network.
 *
 * @property id      The 24-character hexadecimal Homey ID of the hub.
 * @property name    The user-configured display name (e.g. "Home", "Beach House").
 * @property model   Optional hardware model identifier (e.g. "homey5q").
 * @property version Optional Homey OS firmware version (e.g. "13.5.0").
 * @property host    Local IP address of the hub.
 * @property port    Port exposing HTTP services (typically 80).
 */
data class DiscoveredHomey(
    val id: String,
    val name: String,
    val model: String? = null,
    val version: String? = null,
    val host: String = "",
    val port: Int = 80
)

/**
 * Service handling local Wi-Fi discovery of Athom Homey Pro hubs on Android Automotive OS
 * using Android's native [NsdManager] (DNS-SD / mDNS `_homey._tcp`) and live Wi-Fi monitoring.
 *
 * Key AAOS adaptations compared to Wear OS:
 * - Tracks Wi-Fi connectivity via [ConnectivityManager.NetworkCallback] filtered on
 *   [NetworkCapabilities.TRANSPORT_WIFI], so Wi-Fi is detected even when the vehicle's
 *   cellular modem remains the default internet route.
 * - On Android 13+ (API 33+), explicitly binds [NsdManager.discoverServices] to the active
 *   Wi-Fi [Network] when available.
 * - On Android 14+ (API 34+), uses [NsdManager.registerServiceInfoCallback] instead of the
 *   deprecated `resolveService` API, while retaining a sequential resolution queue on API 29-33
 *   to avoid `FAILURE_ALREADY_ACTIVE`.
 * - Stops early after a short consolidation window once at least one hub has been resolved.
 *
 * @public
 * @param context Any Android [Context]; the application context is retained internally.
 * @example
 * ```kotlin
 * val discovery = HomeyMdnsDiscovery(carContext)
 * discovery.startWifiMonitoring()
 * discovery.startDiscovery { hubs ->
 *     // Handle discovered Homey hubs on the main thread
 * }
 * ```
 */
class HomeyMdnsDiscovery(context: Context) {

    private val _appContext = context.applicationContext
    private val _nsdManager = _appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val _wifiManager = _appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val _connectivityManager =
        _appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val _mainExecutor = ContextCompat.getMainExecutor(_appContext)

    private val _scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var _timeoutJob: Job? = null
    private var _consolidationJob: Job? = null

    private var _multicastLock: WifiManager.MulticastLock? = null
    private var _discoveryListener: NsdManager.DiscoveryListener? = null
    private var _networkCallback: ConnectivityManager.NetworkCallback? = null
    private var _onDiscoveryFinished: ((List<DiscoveredHomey>) -> Unit)? = null

    private val _wifiNetworksLock = Any()
    private val _wifiNetworks = linkedSetOf<Network>()

    private val _discoveredHubs = MutableStateFlow<List<DiscoveredHomey>>(emptyList())

    /** Live list of unique Homey Pro hubs discovered during the current or latest scan. */
    val discoveredHubs: StateFlow<List<DiscoveredHomey>> = _discoveredHubs.asStateFlow()

    private val _isSearching = MutableStateFlow(false)

    /** Indicates whether an mDNS scan is currently active. */
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _isWifiConnected = MutableStateFlow(false)

    /** Indicates whether the vehicle currently has an active Wi-Fi network connection. */
    val isWifiConnected: StateFlow<Boolean> = _isWifiConnected.asStateFlow()

    // Synchronization guard for service resolution callbacks and legacy sequential queue
    private val _resolveLock = Any()
    private val _pendingResolves = ArrayDeque<NsdServiceInfo>()
    private var _isResolving = false
    private val _activeServiceInfoCallbacks = mutableListOf<Any>()

    // -- Public Methods --------------------------------------------------------

    /**
     * Starts observing Wi-Fi transport availability via [ConnectivityManager.NetworkCallback].
     * Safe to call multiple times; duplicate registrations are ignored.
     *
     * @public
     * @example
     * ```kotlin
     * discovery.startWifiMonitoring()
     * ```
     */
    fun startWifiMonitoring() {
        val cm = _connectivityManager
        if (cm == null) {
            Log.w(_TAG, "[HomeyMdnsDiscovery:startWifiMonitoring] ConnectivityManager unavailable.")
            _isWifiConnected.value = false
            return
        }

        if (_networkCallback != null) {
            Log.d(_TAG, "[HomeyMdnsDiscovery:startWifiMonitoring] Wi-Fi monitoring already active.")
            return
        }

        // Seed initial state from activeNetwork while waiting for NetworkCallback events
        val initialActive = cm.activeNetwork
        val initialCaps = initialActive?.let { cm.getNetworkCapabilities(it) }
        val initiallyWifi = initialCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        synchronized(_wifiNetworksLock) {
            _wifiNetworks.clear()
            if (initiallyWifi) {
                initialActive?.let { _wifiNetworks.add(it) }
            }
            _isWifiConnected.value = _wifiNetworks.isNotEmpty()
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                synchronized(_wifiNetworksLock) {
                    _wifiNetworks.add(network)
                    _isWifiConnected.value = true
                }
                Log.d(_TAG, "[HomeyMdnsDiscovery:onAvailable] Wi-Fi network available.")
            }

            override fun onLost(network: Network) {
                val hasWifi = synchronized(_wifiNetworksLock) {
                    _wifiNetworks.remove(network)
                    _wifiNetworks.isNotEmpty()
                }
                _isWifiConnected.value = hasWifi
                Log.d(_TAG, "[HomeyMdnsDiscovery:onLost] Wi-Fi network lost (remaining=$hasWifi).")
            }

            override fun onUnavailable() {
                val hasWifi = synchronized(_wifiNetworksLock) { _wifiNetworks.isNotEmpty() }
                _isWifiConnected.value = hasWifi
                Log.d(_TAG, "[HomeyMdnsDiscovery:onUnavailable] Wi-Fi network unavailable.")
            }
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .build()

        try {
            cm.registerNetworkCallback(request, callback)
            _networkCallback = callback
            Log.d(_TAG, "[HomeyMdnsDiscovery:startWifiMonitoring] Registered Wi-Fi NetworkCallback (initial=$initiallyWifi).")
        } catch (e: Exception) {
            Log.e(_TAG, "[HomeyMdnsDiscovery:startWifiMonitoring] Failed to register NetworkCallback: ${e.message}", e)
            _isWifiConnected.value = initiallyWifi
        }
    }

    /**
     * Stops observing Wi-Fi transport availability and unregisters the active [ConnectivityManager.NetworkCallback].
     *
     * @public
     * @example
     * ```kotlin
     * discovery.stopWifiMonitoring()
     * ```
     */
    fun stopWifiMonitoring() {
        val callback = _networkCallback ?: return
        _networkCallback = null
        try {
            _connectivityManager?.unregisterNetworkCallback(callback)
            Log.d(_TAG, "[HomeyMdnsDiscovery:stopWifiMonitoring] Unregistered Wi-Fi NetworkCallback.")
        } catch (e: Exception) {
            Log.w(_TAG, "[HomeyMdnsDiscovery:stopWifiMonitoring] Failed to unregister NetworkCallback: ${e.message}")
        }
    }

    /**
     * Starts discovering Homey Pro hubs on the local Wi-Fi network.
     *
     * Automatically finishes after [timeoutMs] milliseconds, or [consolidationDelayMs]
     * milliseconds after the first valid hub is resolved (whichever comes first).
     * Calling [stopDiscovery] cancels the scan without invoking [onFinished].
     *
     * @public
     * @param timeoutMs            Maximum total discovery duration in milliseconds (default 12000ms).
     * @param consolidationDelayMs Extra wait after the first hub is resolved to catch sibling hubs (default 2500ms).
     * @param onFinished           Optional callback invoked on the main thread when discovery finishes naturally.
     * @example
     * ```kotlin
     * discovery.startDiscovery(timeoutMs = 12000L) { hubs ->
     *     Log.i("Setup", "Discovered ${hubs.size} hubs")
     * }
     * ```
     */
    fun startDiscovery(
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        consolidationDelayMs: Long = DEFAULT_CONSOLIDATION_DELAY_MS,
        onFinished: ((List<DiscoveredHomey>) -> Unit)? = null
    ) {
        if (_isSearching.value) {
            Log.d(_TAG, "[HomeyMdnsDiscovery:startDiscovery] Discovery is already active.")
            return
        }

        if (_nsdManager == null) {
            Log.w(_TAG, "[HomeyMdnsDiscovery:startDiscovery] NsdManager is unavailable on this device.")
            DiagnosticLogManager.record("Discovery", "NsdManager unavailable")
            onFinished?.invoke(emptyList())
            return
        }

        _discoveredHubs.value = emptyList()
        _onDiscoveryFinished = onFinished
        _isSearching.value = true

        synchronized(_resolveLock) {
            _pendingResolves.clear()
            _isResolving = false
        }

        DiagnosticLogManager.record("Discovery", "Start mDNS scan (wifi=${_isWifiConnected.value})")
        _acquireMulticastLock()
        _startNsdDiscovery(consolidationDelayMs)
        _scheduleTimeout(timeoutMs)
    }

    /**
     * Stops an active mDNS discovery session, unregisters any pending service callbacks,
     * and releases the Wi-Fi multicast lock without invoking the completion callback.
     *
     * @public
     * @example
     * ```kotlin
     * discovery.stopDiscovery()
     * ```
     */
    fun stopDiscovery() {
        _timeoutJob?.cancel()
        _timeoutJob = null
        _consolidationJob?.cancel()
        _consolidationJob = null
        _onDiscoveryFinished = null

        _safeStopDiscovery()
        _unregisterAllServiceInfoCallbacks()
        synchronized(_resolveLock) {
            _pendingResolves.clear()
            _isResolving = false
        }
        _releaseMulticastLock()

        _isSearching.value = false
    }

    /**
     * Releases all resources held by this instance: stops discovery, unregisters Wi-Fi
     * monitoring, and cancels internal coroutines.
     *
     * @public
     * @example
     * ```kotlin
     * override fun onDestroy(owner: LifecycleOwner) {
     *     discovery.destroy()
     * }
     * ```
     */
    fun destroy() {
        stopDiscovery()
        stopWifiMonitoring()
        _scope.cancel()
    }

    // -- Private Methods -------------------------------------------------------

    /**
     * Initiates DNS-SD service discovery, binding to the active Wi-Fi [Network] on API 33+.
     *
     * @private
     * @param consolidationDelayMs Delay after first resolved hub before finishing automatically.
     */
    private fun _startNsdDiscovery(consolidationDelayMs: Long) {
        if (_discoveryListener != null) {
            Log.d(_TAG, "[HomeyMdnsDiscovery:_startNsdDiscovery] Discovery listener already registered.")
            return
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) {
                Log.d(_TAG, "[HomeyMdnsDiscovery:onDiscoveryStarted] Started for $regType")
            }

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                Log.d(
                    _TAG,
                    "[HomeyMdnsDiscovery:onServiceFound] Found service type=${serviceInfo.serviceType}"
                )
                if (!_isSearching.value) return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    _registerServiceInfoCallbackApi34(serviceInfo, consolidationDelayMs)
                } else {
                    synchronized(_resolveLock) {
                        _pendingResolves.add(serviceInfo)
                        _processNextResolveLegacy(consolidationDelayMs)
                    }
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                Log.d(_TAG, "[HomeyMdnsDiscovery:onServiceLost] Service lost.")
            }

            override fun onDiscoveryStopped(serviceType: String) {
                Log.d(_TAG, "[HomeyMdnsDiscovery:onDiscoveryStopped] Stopped for $serviceType")
                _releaseMulticastLock()
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.e(_TAG, "[HomeyMdnsDiscovery:onStartDiscoveryFailed] Error code=$errorCode")
                DiagnosticLogManager.record("Discovery", "Start failed: code=$errorCode")
                _finishDiscovery()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(_TAG, "[HomeyMdnsDiscovery:onStopDiscoveryFailed] Error code=$errorCode")
            }
        }

        _discoveryListener = listener
        val wifiNetwork = synchronized(_wifiNetworksLock) { _wifiNetworks.firstOrNull() }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && wifiNetwork != null) {
                _nsdManager?.discoverServices(
                    _SERVICE_TYPE,
                    NsdManager.PROTOCOL_DNS_SD,
                    wifiNetwork,
                    _mainExecutor,
                    listener
                )
                Log.d(_TAG, "[HomeyMdnsDiscovery:_startNsdDiscovery] Bound discoverServices to Wi-Fi network (API 33+).")
            } else {
                _nsdManager?.discoverServices(_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
                Log.d(_TAG, "[HomeyMdnsDiscovery:_startNsdDiscovery] Started unbound discoverServices.")
            }
        } catch (e: Exception) {
            Log.e(_TAG, "[HomeyMdnsDiscovery:_startNsdDiscovery] Exception starting discovery: ${e.message}", e)
            DiagnosticLogManager.record("Discovery", "Exception: ${DiagnosticLogManager.classifyException(e)}")
            _finishDiscovery()
        }
    }

    /**
     * Resolves a discovered service on Android 14+ (API 34+) using [NsdManager.registerServiceInfoCallback].
     *
     * @private
     * @param serviceInfo          The discovered [NsdServiceInfo] stub.
     * @param consolidationDelayMs Delay after first resolved hub before finishing automatically.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun _registerServiceInfoCallbackApi34(
        serviceInfo: NsdServiceInfo,
        consolidationDelayMs: Long
    ) {
        val nsd = _nsdManager ?: return
        lateinit var callback: NsdManager.ServiceInfoCallback
        callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                Log.w(_TAG, "[HomeyMdnsDiscovery:onServiceInfoCallbackRegistrationFailed] code=$errorCode")
                synchronized(_resolveLock) {
                    _activeServiceInfoCallbacks.remove(callback)
                }
            }

            override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                val host = updatedInfo.hostAddresses.firstOrNull()?.hostAddress ?: ""
                val handled = _handleResolvedAttributes(
                    attributes = updatedInfo.attributes,
                    fallbackName = updatedInfo.serviceName ?: "",
                    host = host,
                    port = updatedInfo.port,
                    consolidationDelayMs = consolidationDelayMs
                )
                if (handled) {
                    _unregisterSingleServiceInfoCallback(callback)
                }
            }

            override fun onServiceLost() {
                Log.d(_TAG, "[HomeyMdnsDiscovery:onServiceLost] ServiceInfoCallback reported lost.")
            }

            override fun onServiceInfoCallbackUnregistered() {
                synchronized(_resolveLock) {
                    _activeServiceInfoCallbacks.remove(callback)
                }
            }
        }

        synchronized(_resolveLock) {
            _activeServiceInfoCallbacks.add(callback)
        }

        try {
            nsd.registerServiceInfoCallback(serviceInfo, _mainExecutor, callback)
        } catch (e: Exception) {
            Log.e(_TAG, "[HomeyMdnsDiscovery:_registerServiceInfoCallbackApi34] Failed: ${e.message}", e)
            synchronized(_resolveLock) {
                _activeServiceInfoCallbacks.remove(callback)
            }
        }
    }

    /**
     * Sequentially resolves discovered services on API 29-33 using the deprecated `resolveService` API
     * to prevent `FAILURE_ALREADY_ACTIVE` collisions.
     *
     * @private
     * @param consolidationDelayMs Delay after first resolved hub before finishing automatically.
     */
    @Suppress("DEPRECATION")
    private fun _processNextResolveLegacy(consolidationDelayMs: Long) {
        synchronized(_resolveLock) {
            if (!_isSearching.value || _isResolving || _pendingResolves.isEmpty()) return
            val nextService = _pendingResolves.removeFirst()
            _isResolving = true

            try {
                _nsdManager?.resolveService(nextService, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                        Log.w(_TAG, "[HomeyMdnsDiscovery:onResolveFailed] Legacy resolve failed: code=$errorCode")
                        synchronized(_resolveLock) {
                            _isResolving = false
                            _processNextResolveLegacy(consolidationDelayMs)
                        }
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo?) {
                        if (serviceInfo != null) {
                            _handleResolvedAttributes(
                                attributes = serviceInfo.attributes,
                                fallbackName = serviceInfo.serviceName ?: "",
                                host = serviceInfo.host?.hostAddress ?: "",
                                port = serviceInfo.port,
                                consolidationDelayMs = consolidationDelayMs
                            )
                        }
                        synchronized(_resolveLock) {
                            _isResolving = false
                            _processNextResolveLegacy(consolidationDelayMs)
                        }
                    }
                })
            } catch (e: Exception) {
                Log.e(_TAG, "[HomeyMdnsDiscovery:_processNextResolveLegacy] Exception resolving service: ${e.message}", e)
                _isResolving = false
                _processNextResolveLegacy(consolidationDelayMs)
            }
        }
    }

    /**
     * Parses TXT record attributes, merges any valid hub into [_discoveredHubs], and starts
     * the consolidation countdown after the first discovered hub.
     *
     * @private
     * @param attributes           Raw TXT record attribute map from [NsdServiceInfo].
     * @param fallbackName         Service name fallback when `name` TXT attribute is missing.
     * @param host                 Resolved IP address string.
     * @param port                 Resolved TCP port.
     * @param consolidationDelayMs Delay before auto-finishing once at least one hub is found.
     * @return `true` if a valid hub entry with non-blank ID was parsed, `false` otherwise.
     */
    private fun _handleResolvedAttributes(
        attributes: Map<String, ByteArray?>,
        fallbackName: String,
        host: String,
        port: Int,
        consolidationDelayMs: Long
    ): Boolean {
        return try {
            val discovered = parseTxtAttributes(
                attributes = attributes,
                fallbackName = fallbackName,
                host = host,
                port = port
            )
            if (discovered == null) {
                Log.w(_TAG, "[HomeyMdnsDiscovery:_handleResolvedAttributes] Service missing valid 'id' TXT record.")
                return false
            }

            val maskedId = SanitizedHttpLogger.maskId(discovered.id)
            val maskedHost = SanitizedHttpLogger.maskHost(discovered.host)
            Log.i(
                _TAG,
                "[HomeyMdnsDiscovery:_handleResolvedAttributes] Resolved Homey: name=${discovered.name}, id=$maskedId, host=$maskedHost:${discovered.port}"
            )

            val updated = mergeDiscoveredHub(_discoveredHubs.value, discovered)
            val wasEmpty = _discoveredHubs.value.isEmpty()
            _discoveredHubs.value = updated

            if (wasEmpty && updated.isNotEmpty() && _isSearching.value) {
                _scheduleConsolidation(consolidationDelayMs)
            }
            true
        } catch (e: Exception) {
            Log.e(_TAG, "[HomeyMdnsDiscovery:_handleResolvedAttributes] Error parsing service: ${e.message}", e)
            false
        }
    }

    /**
     * Schedules the global discovery timeout.
     *
     * @private
     * @param timeoutMs Maximum duration in milliseconds.
     */
    private fun _scheduleTimeout(timeoutMs: Long) {
        _timeoutJob?.cancel()
        _timeoutJob = _scope.launch {
            delay(timeoutMs)
            Log.d(_TAG, "[HomeyMdnsDiscovery:_scheduleTimeout] Global timeout reached (${timeoutMs}ms).")
            _finishDiscovery()
        }
    }

    /**
     * Schedules a short consolidation window once at least one hub has been found so the user
     * does not have to wait for the full timeout while still capturing sibling hubs on the LAN.
     *
     * @private
     * @param consolidationDelayMs Delay in milliseconds before concluding discovery.
     */
    private fun _scheduleConsolidation(consolidationDelayMs: Long) {
        _consolidationJob?.cancel()
        _consolidationJob = _scope.launch {
            delay(consolidationDelayMs)
            Log.d(
                _TAG,
                "[HomeyMdnsDiscovery:_scheduleConsolidation] Consolidation window elapsed (${consolidationDelayMs}ms)."
            )
            _finishDiscovery()
        }
    }

    /**
     * Stops discovery cleanly and delivers the final list of hubs to [_onDiscoveryFinished].
     *
     * @private
     */
    private fun _finishDiscovery() {
        val callback = _onDiscoveryFinished
        val results = _discoveredHubs.value
        stopDiscovery()
        DiagnosticLogManager.record("Discovery", "Finished mDNS scan: found=${results.size}")
        callback?.invoke(results)
    }

    /**
     * Safely unregisters the active [NsdManager.DiscoveryListener].
     *
     * @private
     */
    private fun _safeStopDiscovery() {
        val listener = _discoveryListener ?: return
        _discoveryListener = null
        try {
            _nsdManager?.stopServiceDiscovery(listener)
            Log.d(_TAG, "[HomeyMdnsDiscovery:_safeStopDiscovery] Requested stopServiceDiscovery.")
        } catch (e: Exception) {
            Log.d(_TAG, "[HomeyMdnsDiscovery:_safeStopDiscovery] Stop discovery suppressed: ${e.message}")
        }
    }

    /**
     * Unregisters a single API 34+ [NsdManager.ServiceInfoCallback].
     *
     * @private
     * @param callback Callback instance to remove.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun _unregisterSingleServiceInfoCallback(callback: NsdManager.ServiceInfoCallback) {
        synchronized(_resolveLock) {
            _activeServiceInfoCallbacks.remove(callback)
        }
        try {
            _nsdManager?.unregisterServiceInfoCallback(callback)
        } catch (e: Exception) {
            Log.d(_TAG, "[HomeyMdnsDiscovery:_unregisterSingleServiceInfoCallback] Suppressed: ${e.message}")
        }
    }

    /**
     * Unregisters all tracked API 34+ [NsdManager.ServiceInfoCallback] instances.
     *
     * @private
     */
    private fun _unregisterAllServiceInfoCallbacks() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val callbacks = synchronized(_resolveLock) {
            val copy = _activeServiceInfoCallbacks.toList()
            _activeServiceInfoCallbacks.clear()
            copy
        }
        callbacks.forEach { rawCallback ->
            try {
                _nsdManager?.unregisterServiceInfoCallback(rawCallback as NsdManager.ServiceInfoCallback)
            } catch (e: Exception) {
                Log.d(_TAG, "[HomeyMdnsDiscovery:_unregisterAllServiceInfoCallbacks] Suppressed: ${e.message}")
            }
        }
    }

    /**
     * Acquires the Wi-Fi multicast lock so the Wi-Fi chipset forwards mDNS packets.
     *
     * @private
     */
    private fun _acquireMulticastLock() {
        try {
            if (_multicastLock == null) {
                _multicastLock = _wifiManager?.createMulticastLock(_MULTICAST_LOCK_TAG)?.apply {
                    setReferenceCounted(false)
                }
            }
            if (_multicastLock?.isHeld == false) {
                _multicastLock?.acquire()
                Log.d(_TAG, "[HomeyMdnsDiscovery:_acquireMulticastLock] Multicast lock acquired.")
            }
        } catch (e: Exception) {
            Log.w(_TAG, "[HomeyMdnsDiscovery:_acquireMulticastLock] Failed to acquire lock: ${e.message}")
        }
    }

    /**
     * Releases the Wi-Fi multicast lock to save power.
     *
     * @private
     */
    private fun _releaseMulticastLock() {
        try {
            if (_multicastLock?.isHeld == true) {
                _multicastLock?.release()
                Log.d(_TAG, "[HomeyMdnsDiscovery:_releaseMulticastLock] Multicast lock released.")
            }
        } catch (e: Exception) {
            Log.w(_TAG, "[HomeyMdnsDiscovery:_releaseMulticastLock] Failed to release lock: ${e.message}")
        }
    }

    companion object {
        /** Default global discovery timeout in milliseconds. */
        const val DEFAULT_TIMEOUT_MS = 12_000L

        /** Default consolidation window after resolving the first valid hub. */
        const val DEFAULT_CONSOLIDATION_DELAY_MS = 2_500L

        /**
         * Parses DNS-SD TXT record attributes into a [DiscoveredHomey].
         *
         * Public pure helper suitable for JVM unit testing without Android framework dependencies.
         *
         * @public
         * @param attributes   Map of TXT record keys to UTF-8 byte arrays (nullable values allowed).
         * @param fallbackName Name used if the `name` TXT attribute is absent or blank.
         * @param host         Local IP address string of the resolved service.
         * @param port         TCP port of the resolved service.
         * @return A [DiscoveredHomey] instance, or `null` if the required `id`/`ID` attribute is missing or blank.
         * @example
         * ```kotlin
         * val hub = HomeyMdnsDiscovery.parseTxtAttributes(
         *     attributes = mapOf("id" to "677c0a03023b9cf8cd156f27".toByteArray(), "name" to "Home".toByteArray()),
         *     fallbackName = "homey",
         *     host = "192.168.1.42",
         *     port = 80
         * )
         * ```
         */
        fun parseTxtAttributes(
            attributes: Map<String, ByteArray?>,
            fallbackName: String,
            host: String = "",
            port: Int = 80
        ): DiscoveredHomey? {
            val id = (attributes["id"] ?: attributes["ID"])
                ?.let { String(it, Charsets.UTF_8).trim() }
            if (id.isNullOrBlank()) return null

            val name = attributes["name"]
                ?.let { String(it, Charsets.UTF_8).trim() }
                ?.takeIf { it.isNotEmpty() }
                ?: fallbackName.trim().ifEmpty { id }

            val model = attributes["model"]
                ?.let { String(it, Charsets.UTF_8).trim() }
                ?.takeIf { it.isNotEmpty() }

            val version = attributes["version"]
                ?.let { String(it, Charsets.UTF_8).trim() }
                ?.takeIf { it.isNotEmpty() }

            return DiscoveredHomey(
                id = id,
                name = name,
                model = model,
                version = version,
                host = host,
                port = port
            )
        }

        /**
         * Returns a new list containing [hub] only if no entry with the same [DiscoveredHomey.id]
         * is already present in [existing].
         *
         * Public pure helper suitable for JVM unit testing.
         *
         * @public
         * @param existing Current list of discovered hubs.
         * @param hub      Newly resolved hub candidate.
         * @return Deduplicated list preserving discovery order.
         * @example
         * ```kotlin
         * val list = HomeyMdnsDiscovery.mergeDiscoveredHub(emptyList(), hub)
         * ```
         */
        fun mergeDiscoveredHub(
            existing: List<DiscoveredHomey>,
            hub: DiscoveredHomey
        ): List<DiscoveredHomey> {
            return if (existing.any { it.id == hub.id }) {
                existing
            } else {
                existing + hub
            }
        }
    }
}
