package com.dimapp.android.homeyautomotive.repository

import android.content.Context
import com.dimapp.android.homeyautomotive.BuildConfig
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.api.HomeOverviewConfigDto
import com.dimapp.android.homeyautomotive.api.HomeyCompanionApiClient
import com.dimapp.android.homeyautomotive.api.SanitizedHttpLogger
import com.dimapp.android.homeyautomotive.api.models.DeviceDto
import com.dimapp.android.homeyautomotive.api.models.SetCapabilityBody
import com.dimapp.android.homeyautomotive.api.models.ZoneDto
import com.dimapp.android.homeyautomotive.repository.models.CAP_GARAGEDOOR
import com.dimapp.android.homeyautomotive.repository.models.CAP_ONOFF
import com.dimapp.android.homeyautomotive.repository.models.CLIMATE_CLASSES
import com.dimapp.android.homeyautomotive.repository.models.DOOR_CLASSES
import com.dimapp.android.homeyautomotive.repository.models.LIGHT_CLASSES
import com.dimapp.android.homeyautomotive.repository.models.HomeOverviewCustomReading
import com.dimapp.android.homeyautomotive.repository.models.HomeOverviewFormatter
import com.dimapp.android.homeyautomotive.repository.models.HomeOverviewSnapshot
import com.dimapp.android.homeyautomotive.repository.models.HomeyDevice
import com.dimapp.android.homeyautomotive.repository.models.HomeyResult
import com.dimapp.android.homeyautomotive.auth.HomeyAuthRepository
import com.dimapp.android.homeyautomotive.core.DiagnosticLogManager
import com.dimapp.android.homeyautomotive.storage.TokenStorage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.util.Log

/**
 * Repository handling device-related operations (fetching, toggling, syncing).
 */
class DeviceRepository(
    context: Context,
    storage: TokenStorage,
    authRepo: HomeyAuthRepository
) : HomeyBaseRepository(context, storage, authRepo) {
 
    private val TAG = "DeviceRepository"
    private val cacheMutex = Mutex()
    private var cachedDevices: List<HomeyDevice>? = null
    private var cachedZones: Map<String, ZoneDto>? = null
    private var cachedHubId: String? = null
    private var cachedZoneTemperatures: Map<String, Double> = emptyMap()
    private var cachedIndoorTemperature: Double? = null
    private var cachedOutdoorTemperature: Double? = null
    private var cachedIndoorHumidity: Double? = null
    private var cachedOutdoorHumidity: Double? = null
    private var cachedThermometersConfig: Map<String, String>? = null
    private var cachedAllowedClimateClasses: Set<String>? = null
    private var cachedFavoriteFlowIds: Set<String> = emptySet()
    private var cachedOverviewConfig: HomeOverviewConfigDto = HomeOverviewConfigDto()
    private var hasLoadedOverviewConfig: Boolean = false
    private var cachedOverviewCustomReadings: List<HomeOverviewCustomReading> = emptyList()
    private var cachedPresentUsersCount: Int? = null
    private var cachedPresentUsersNames: List<String>? = null
    private var demoDevices: MutableList<HomeyDevice>? = null

    /**
     * Returns the latest aggregated [HomeOverviewSnapshot] containing effective configuration,
     * temperatures, average humidity, presence data, and formatted readings for custom overview devices.
     *
     * Public method.
     *
     * @return Latest [HomeOverviewSnapshot].
     * @example
     * val snapshot = repo.getHomeOverviewSnapshot()
     */
    fun getHomeOverviewSnapshot(): HomeOverviewSnapshot {
        return HomeOverviewSnapshot(
            config = cachedOverviewConfig,
            avgIndoorTemperature = cachedIndoorTemperature,
            avgOutdoorTemperature = cachedOutdoorTemperature,
            avgIndoorHumidity = cachedIndoorHumidity,
            avgOutdoorHumidity = cachedOutdoorHumidity,
            presentUsersCount = cachedPresentUsersCount,
            presentUsersNames = cachedPresentUsersNames,
            customReadings = cachedOverviewCustomReadings
        )
    }

    /**
     * Returns a snapshot of the currently cached device list without performing network I/O.
     *
     * Public method.
     *
     * @return List of cached [HomeyDevice] objects, or empty list if cache is uninitialized.
     * @example
     * val snapshot = repo.getCachedDevicesSnapshot()
     */
    fun getCachedDevicesSnapshot(): List<HomeyDevice> {
        return cachedDevices ?: demoDevices?.toList() ?: emptyList()
    }

    /**
     * Returns the latest cached set of favorite flow UUIDs retrieved from `GET /manager/users/user/me`.
     *
     * Public method.
     *
     * @return Set of favorite flow UUIDs, or a preview subset in Demo Mode.
     * @example
     * val favoriteFlowIds = repo.getFavoriteFlowIds()
     */
    fun getFavoriteFlowIds(): Set<String> {
        return if (storage.isDemoMode()) {
            setOf("demo_flow_1", "demo_flow_2")
        } else {
            cachedFavoriteFlowIds
        }
    }

    /**
     * Returns the latest computed average temperatures mapped by zone name.
     *
     * Public method.
     *
     * @return Map of zone name to average temperature in degrees Celsius.
     * @example
     * val temps = repo.getZoneTemperatures()
     */
    fun getZoneTemperatures(): Map<String, Double> {
        return cachedZoneTemperatures
    }

    /**
     * Returns the latest computed average indoor temperature across indoor-configured thermometers.
     *
     * Public method.
     *
     * @return Average indoor temperature in degrees Celsius, or `null` if none available.
     * @example
     * val avgIndoor = repo.getAverageIndoorTemperature()
     */
    fun getAverageIndoorTemperature(): Double? {
        return cachedIndoorTemperature
    }

    /**
     * Returns the latest computed average outdoor temperature across outdoor-configured thermometers.
     *
     * @public
     * @return Average outdoor temperature in degrees Celsius, or `null` if none available.
     * @example
     * ```kotlin
     * val avgOutdoor = repo.getAverageOutdoorTemperature()
     * ```
     */
    fun getAverageOutdoorTemperature(): Double? {
        return cachedOutdoorTemperature
    }

    /**
     * Silently fetches the latest thermometer classification configuration from the companion app.
     *
     * @private
     * @param hubId The ID of the currently selected Homey hub.
     */
    private suspend fun _syncThermometersConfig(hubId: String) {
        try {
            val companionService = HomeyCompanionApiClient.create(hubId, BuildConfig.DEBUG)
            val response = companionService.getThermometersConfig()
            cachedThermometersConfig = response.config
            if (!response.allowedClasses.isNullOrEmpty()) {
                cachedAllowedClimateClasses = response.allowedClasses.map { it.lowercase() }.toSet()
            }
            Log.d(TAG, "[DeviceRepository:_syncThermometersConfig] Loaded ${cachedThermometersConfig?.size ?: 0} thermometer configurations, ${cachedAllowedClimateClasses?.size ?: CLIMATE_CLASSES.size} allowed climate classes.")
            DiagnosticLogManager.record("Climate", "OK: config=${cachedThermometersConfig?.size ?: 0}, classes=${cachedAllowedClimateClasses?.size ?: CLIMATE_CLASSES.size}")
        } catch (e: Exception) {
            Log.w(TAG, "[DeviceRepository:_syncThermometersConfig] Failed to fetch thermometer configuration: ${e.message}")
            DiagnosticLogManager.record("Climate", "FAILED: ${DiagnosticLogManager.classifyException(e)}")
            if (cachedThermometersConfig == null) {
                cachedThermometersConfig = emptyMap()
            }
        }
    }

    /**
     * Silently fetches the Home Overview customization configuration from the companion app.
     * Gracefully keeps default settings if the endpoint is unavailable (e.g. older companion app).
     *
     * Private method.
     *
     * @private
     * @param hubId Identifier of the currently selected Homey hub.
     */
    private suspend fun _syncOverviewConfig(hubId: String) {
        try {
            val companionService = HomeyCompanionApiClient.create(hubId, BuildConfig.DEBUG)
            cachedOverviewConfig = companionService.getOverviewConfig()
            cachedPresentUsersCount = if (cachedOverviewConfig.showPresence) {
                cachedOverviewConfig.presentUsersCount
            } else {
                null
            }
            cachedPresentUsersNames = if (cachedOverviewConfig.showPresence) {
                cachedOverviewConfig.presentUsersNames
            } else {
                null
            }
            hasLoadedOverviewConfig = true
            Log.d(
                TAG,
                "[DeviceRepository:_syncOverviewConfig] Loaded overview config: indoor=${cachedOverviewConfig.showIndoorTemp}, outdoor=${cachedOverviewConfig.showOutdoorTemp}, locks=${cachedOverviewConfig.showLocksStatus}, lights=${cachedOverviewConfig.showLightsStatus}, presence=${cachedOverviewConfig.showPresence}, presentCount=$cachedPresentUsersCount, custom=${cachedOverviewConfig.customDevices.size}"
            )
            DiagnosticLogManager.record("Overview", "OK: custom=${cachedOverviewConfig.customDevices.size}, presence=${cachedOverviewConfig.showPresence}")
        } catch (e: Exception) {
            Log.w(TAG, "[DeviceRepository:_syncOverviewConfig] Falling back to default overview config: ${e.message}")
            DiagnosticLogManager.record("Overview", "FALLBACK: ${DiagnosticLogManager.classifyException(e)}")
            hasLoadedOverviewConfig = true
        }
    }

    /**
     * Extracts formatted live readings for up to 2 configured custom overview devices
     * directly from the already-fetched Homey device registry (zero extra HTTP calls).
     *
     * Private method.
     *
     * @private
     * @param networkDevices Raw map of device UUID -> [DeviceDto].
     */
    private fun _computeOverviewCustomReadings(networkDevices: Map<String, DeviceDto>) {
        val slots = cachedOverviewConfig.customDevices.take(2)
        if (slots.isEmpty()) {
            cachedOverviewCustomReadings = emptyList()
            return
        }

        val readings = mutableListOf<HomeOverviewCustomReading>()
        for (slot in slots) {
            val device = networkDevices[slot.deviceId] ?: continue
            val cap = device.capabilitiesObj?.get(slot.capabilityId) ?: continue
            val formattedValue = HomeOverviewFormatter.formatCapabilityValue(context, slot.capabilityId, cap) ?: continue
            val label = slot.label.trim().ifEmpty { device.name }
            readings.add(
                HomeOverviewCustomReading(
                    label = label,
                    formattedValue = formattedValue,
                    deviceId = slot.deviceId,
                    capabilityId = slot.capabilityId
                )
            )
        }
        cachedOverviewCustomReadings = readings
    }

    /**
     * Refreshes the aggregate household presence count via the Companion App when `showPresence` is enabled.
     *
     * Private method.
     *
     * @private
     * @param hubId Identifier of the currently selected Homey hub.
     */
    private suspend fun _refreshPresenceCountIfEnabled(hubId: String) {
        if (!cachedOverviewConfig.showPresence) {
            cachedPresentUsersCount = null
            cachedPresentUsersNames = null
            return
        }
        try {
            val companionService = HomeyCompanionApiClient.create(hubId, BuildConfig.DEBUG)
            val fresh = companionService.getOverviewConfig()
            cachedOverviewConfig = fresh
            cachedPresentUsersCount = if (fresh.showPresence) fresh.presentUsersCount else null
            cachedPresentUsersNames = if (fresh.showPresence) fresh.presentUsersNames else null
            Log.d(TAG, "[DeviceRepository:_refreshPresenceCountIfEnabled] Present users count: $cachedPresentUsersCount")
        } catch (e: Exception) {
            Log.w(TAG, "[DeviceRepository:_refreshPresenceCountIfEnabled] Failed to refresh overview presence: ${e.message}")
        }
    }

    /**
     * Calculates room temperatures and overall indoor/outdoor home averages from raw device DTOs,
     * respecting Homey's native climate exclusions, device classes, and the companion app's thermometer classifications.
     *
     * Devices marked with `climate_exclude: true`, set to ignored, or whose effective class is not
     * recognized as an environmental/climate class (e.g. smart ovens) are excluded from all temperature aggregations.
     *
     * @private
     * @param devices The map of raw [DeviceDto] objects.
     * @param zones The map of [ZoneDto] objects.
     */
    private fun _computeTemperatures(
        devices: Map<String, DeviceDto>,
        zones: Map<String, ZoneDto>
    ) {
        val zoneTempReadings = mutableMapOf<String, MutableList<Double>>()
        val indoorReadings = mutableListOf<Double>()
        val outdoorReadings = mutableListOf<Double>()
        val indoorHumidityReadings = mutableListOf<Double>()
        val outdoorHumidityReadings = mutableListOf<Double>()

        val allowedClasses = cachedAllowedClimateClasses ?: CLIMATE_CLASSES

        for (dto in devices.values) {
            // Respect Homey native climate exclusion (advanced device settings or climate tab) and hidden devices
            if (dto.settings?.climateExclude == true || dto.hidden == true) {
                continue
            }

            // Exclude devices that are not part of the climate domain (e.g. smart ovens, kettles, coffee machines, cars)
            val effectiveClass = dto.effectiveClass?.lowercase()
            if (effectiveClass == null || effectiveClass !in allowedClasses) {
                continue
            }

            val caps = dto.capabilitiesObj ?: continue
            val mode = cachedThermometersConfig?.get(dto.id) ?: "indoor"
            if (mode == "ignored") {
                // Legacy setting: excluded from room average and from home indoor/outdoor
                continue
            }

            val tempVal = (caps["measure_temperature"]?.value as? Number)?.toDouble()
            if (tempVal != null && !tempVal.isNaN()) {
                if (mode == "outdoor") {
                    outdoorReadings.add(tempVal)
                } else {
                    indoorReadings.add(tempVal)
                }
                val zoneId = dto.zone
                if (zoneId != null) {
                    zoneTempReadings.getOrPut(zoneId) { mutableListOf() }.add(tempVal)
                }
            }

            val humVal = (caps["measure_humidity"]?.value as? Number)?.toDouble()
            if (humVal != null && !humVal.isNaN()) {
                if (mode == "outdoor") {
                    outdoorHumidityReadings.add(humVal)
                } else {
                    indoorHumidityReadings.add(humVal)
                }
            }
        }

        val computedTemps = mutableMapOf<String, Double>()
        for ((zId, readings) in zoneTempReadings) {
            if (readings.isNotEmpty()) {
                val zonePathName = _buildZonePathName(zId, zones)
                computedTemps[zonePathName] = readings.average()
            }
        }
        cachedZoneTemperatures = computedTemps
        cachedIndoorTemperature = if (indoorReadings.isNotEmpty()) indoorReadings.average() else null
        cachedOutdoorTemperature = if (outdoorReadings.isNotEmpty()) outdoorReadings.average() else null
        cachedIndoorHumidity = if (indoorHumidityReadings.isNotEmpty()) indoorHumidityReadings.average() else null
        cachedOutdoorHumidity = if (outdoorHumidityReadings.isNotEmpty()) outdoorHumidityReadings.average() else null
        Log.d(
            TAG,
            "[DeviceRepository:_computeTemperatures] Indoor: $cachedIndoorTemperature ($cachedIndoorHumidity%), Outdoor: $cachedOutdoorTemperature ($cachedOutdoorHumidity%), Zones: ${computedTemps.size}"
        )
    }


    /**
     * Returns all supported devices, using an in-memory cache for structure to improve performance.
     *
     * The cache is automatically invalidated if the active hub ID changes.
     * To force a network refresh, set [forceRefresh] to true.
     */
    suspend fun getDevices(forceRefresh: Boolean = false): HomeyResult<List<HomeyDevice>> = cacheMutex.withLock {
        // Handle Demo Mode directly without network interaction
        if (storage.isDemoMode()) {
            cachedZoneTemperatures = mapOf(
                context.getString(R.string.demo_zone_ground_floor) to 21.5,
                context.getString(R.string.demo_zone_outside) to 18.0
            )
            cachedIndoorTemperature = 21.5
            cachedOutdoorTemperature = 18.0
            cachedIndoorHumidity = 52.0
            cachedOutdoorHumidity = 68.0
            cachedOverviewConfig = HomeOverviewConfigDto(showPresence = true)
            cachedPresentUsersCount = 2
            cachedPresentUsersNames = listOf("Alex", "Sam")
            if (demoDevices == null || forceRefresh) {
                demoDevices = _createDemoDevices().toMutableList()
                Log.d(TAG, "Initialized demo devices list with ${demoDevices?.size} mock devices.")
            }
            return HomeyResult.Success(demoDevices!!.toList())
        }

        val currentHubId = storage.getSelectedHomeyId() ?: return HomeyResult.Error(context.getString(R.string.repo_error_not_configured))
        
        // 1. Check if we have valid cached data for the current hub
        // If forceRefresh is true, we skip the cache and go straight to network.
        if (!forceRefresh && cachedHubId == currentHubId && cachedDevices != null) {
            Log.d(TAG, "Returning ${cachedDevices?.size} devices from in-memory cache.")
            return HomeyResult.Success(cachedDevices!!)
        }

        // 2. Fetch from network if cache is missing, stale, or forced
        val reason = when {
            forceRefresh -> "Forced refresh"
            cachedHubId != currentHubId -> "Hub changed (${SanitizedHttpLogger.maskId(cachedHubId)} -> ${SanitizedHttpLogger.maskId(currentHubId)})"
            else -> "Cache empty"
        }
        Log.d(TAG, "[DeviceRepository:getDevices] $reason. Fetching from network...")

        val service = _buildService()
        if (service == null) {
            Log.e(TAG, "[DeviceRepository:getDevices] Cannot fetch devices: HomeyApiService is null.")
            return HomeyResult.Error(context.getString(R.string.repo_error_not_configured))
        }

        return try {
            coroutineScope {
                val devicesDeferred = async { service.getDevices() }
                val zonesDeferred = async { service.getZones() }
                val userDeferred = async { service.getUserMe() }
                val thermometersDeferred = if (forceRefresh || cachedThermometersConfig == null) {
                    async { _syncThermometersConfig(currentHubId) }
                } else {
                    null
                }
                val overviewDeferred = if (forceRefresh || !hasLoadedOverviewConfig) {
                    async { _syncOverviewConfig(currentHubId) }
                } else {
                    null
                }

                val devicesResponse = devicesDeferred.await()
                if (!devicesResponse.isSuccessful) {
                    val errorBody = devicesResponse.errorBody()?.string()
                    Log.e(TAG, "[DeviceRepository:getDevices] Devices fetch failed: HTTP ${devicesResponse.code()} - $errorBody")
                    DiagnosticLogManager.record("Devices", "FAILED: HTTP ${devicesResponse.code()}")
                    if (devicesResponse.code() == 401 && currentHubId.isNotBlank()) {
                        storage.setReauthRequired(currentHubId, true, "EXPIRED")
                    }
                    zonesDeferred.cancel()
                    userDeferred.cancel()
                    thermometersDeferred?.cancel()
                    overviewDeferred?.cancel()
                    return@coroutineScope HomeyResult.Error(context.getString(R.string.repo_error_devices_http, devicesResponse.code()))
                }

                val zonesResponse = zonesDeferred.await()
                if (!zonesResponse.isSuccessful) {
                    val errorBody = zonesResponse.errorBody()?.string()
                    Log.e(TAG, "[DeviceRepository:getDevices] Zones fetch failed: HTTP ${zonesResponse.code()} - $errorBody")
                    DiagnosticLogManager.record("Zones", "FAILED: HTTP ${zonesResponse.code()}")
                    if (zonesResponse.code() == 401 && currentHubId.isNotBlank()) {
                        storage.setReauthRequired(currentHubId, true, "EXPIRED")
                    }
                    userDeferred.cancel()
                    thermometersDeferred?.cancel()
                    overviewDeferred?.cancel()
                    return@coroutineScope HomeyResult.Error(context.getString(R.string.repo_error_zones_http, zonesResponse.code()))
                }

                val userResponse = userDeferred.await()
                if (!userResponse.isSuccessful) {
                    DiagnosticLogManager.record("UserMe", "FAILED: HTTP ${userResponse.code()}")
                }

                thermometersDeferred?.await()
                overviewDeferred?.await()

                val devices = devicesResponse.body() ?: emptyMap()
                val zones = zonesResponse.body() ?: emptyMap()
                val userProps = userResponse.body()?.properties
                val favoritesList = userProps?.favoriteDevices ?: emptyList()
                val favoriteFlowsSet = userProps?.favoriteFlows?.toSet() ?: emptySet()

                _computeTemperatures(devices, zones)
                _computeOverviewCustomReadings(devices)

                val excludedIds = devices.values
                    .flatMap { it.settings?.deviceIds ?: emptyList() }
                    .toSet()

                val globalZoneOrder = _computeGlobalZoneOrder(zones)

                val mappedDevices = devices.values
                    .filter { device -> _isSupportedDevice(device) }
                    .map { device -> _toHomeyDevice(device, zones, favoritesList, excludedIds, globalZoneOrder) }
                    .sortedBy { it.name }

                val matchedFavs = mappedDevices.count { it.isFavorite }
                DiagnosticLogManager.record(
                    "Devices",
                    "OK: raw=${devices.size}, supported=${mappedDevices.size}, rawFavs=${favoritesList.size}, matchedFavs=$matchedFavs, rawFavFlows=${favoriteFlowsSet.size}, zones=${zones.size}"
                )

                // 3. Update cache
                cachedDevices = mappedDevices
                cachedZones = zones
                cachedHubId = currentHubId
                cachedFavoriteFlowIds = favoriteFlowsSet

                Log.d(TAG, "[DeviceRepository:getDevices] Fetched ${mappedDevices.size} devices from network and saved to cache.")
                HomeyResult.Success(mappedDevices)
            }
        } catch (e: Exception) {
            Log.e(TAG, "[DeviceRepository:getDevices] Exception during getDevices: ${e.message}", e)
            DiagnosticLogManager.record("Devices", "EXCEPTION: ${DiagnosticLogManager.classifyException(e)}")
            HomeyResult.Error(context.getString(R.string.repo_error_conn_failed, e.message ?: "Unknown error"))
        }
    }

    /**
     * Clears the in-memory device cache, forcing the next [getDevices] call to fetch from network.
     * Use this for manual refresh flows or after significant configuration changes.
     */
    fun invalidateCache() {
        Log.d(TAG, "[DeviceRepository:invalidateCache] Device cache invalidated.")
        cachedDevices = null
        cachedZones = null
        cachedHubId = null
        cachedZoneTemperatures = emptyMap()
        cachedIndoorTemperature = null
        cachedOutdoorTemperature = null
        cachedIndoorHumidity = null
        cachedOutdoorHumidity = null
        cachedThermometersConfig = null
        cachedFavoriteFlowIds = emptySet()
        cachedOverviewConfig = HomeOverviewConfigDto()
        hasLoadedOverviewConfig = false
        cachedOverviewCustomReadings = emptyList()
        cachedPresentUsersCount = null
        cachedPresentUsersNames = null
        demoDevices = null
    }

    /**
     * Checks if the in-memory cache is currently empty.
     */
    fun isCacheEmpty(): Boolean {
        return cachedDevices == null
    }



    /**
     * Toggles a device (door/light) by setting its primary capability.
     */
    suspend fun toggleDeviceState(
        deviceId: String,
        capabilityId: String,
        makeActive: Boolean
    ): HomeyResult<String> {
        // Handle Demo Mode optimistic state toggle
        if (storage.isDemoMode()) {
            val list = demoDevices ?: _createDemoDevices().toMutableList()
            val index = list.indexOfFirst { it.id == deviceId }
            if (index != -1) {
                list[index] = list[index].copy(isActive = makeActive)
                demoDevices = list
                Log.d(TAG, "Toggled demo device $deviceId to isActive=$makeActive")
            }
            return HomeyResult.Success(context.getString(R.string.repo_success_toggle))
        }

        val service = _buildService() ?: return HomeyResult.Error(context.getString(R.string.repo_error_not_configured))

        val value: Any = when (capabilityId) {
            CAP_GARAGEDOOR -> !makeActive  
            "locked"       -> !makeActive  
            else           -> makeActive   
        }

        return try {
            val response = service.setCapability(
                deviceId = deviceId,
                capabilityId = capabilityId,
                body = SetCapabilityBody(value = value)
            )

            if (response.isSuccessful) {
                HomeyResult.Success(context.getString(R.string.repo_success_toggle))
            } else {
                HomeyResult.Error(context.getString(R.string.repo_error_toggle_http, response.code()))
            }
        } catch (e: Exception) {
            HomeyResult.Error(context.getString(R.string.repo_error_network, e.message ?: "Unknown error"))
        }
    }

    /**
     * Synchronizes device states using a single bulk request to Homey API (`GET /manager/devices/device`).
     * Optionally forces a refresh of the Companion App overview configuration as well (used by the
     * manual refresh button on the Home Overview Detail screen).
     *
     * Public method.
     *
     * @public
     * @param currentDevices The list of [HomeyDevice] objects to update with fresh states.
     * @param forceOverviewConfig When `true`, reloads `GET /overview` even if `showPresence` is disabled.
     * @return [HomeyResult.Success] containing updated devices, or [HomeyResult.Error] on failure.
     * @example
     * val result = deviceRepository.syncDeviceStates(devices, forceOverviewConfig = true)
     */
    suspend fun syncDeviceStates(
        currentDevices: List<HomeyDevice>,
        forceOverviewConfig: Boolean = false
    ): HomeyResult<List<HomeyDevice>> {
        if (currentDevices.isEmpty() && !forceOverviewConfig) return HomeyResult.Success(emptyList())

        // Handle Demo Mode
        if (storage.isDemoMode()) {
            val list = demoDevices ?: _createDemoDevices().toMutableList()
            demoDevices = list
            val demoMap = list.associateBy { it.id }
            val updated = currentDevices.map { demoMap[it.id] ?: it }
            return HomeyResult.Success(updated)
        }

        val service = _buildService() ?: return HomeyResult.Error(context.getString(R.string.repo_error_not_configured))

        return try {
            val response = service.getDevices()
            if (!response.isSuccessful) {
                Log.e(TAG, "[DeviceRepository:syncDeviceStates] Bulk sync failed with HTTP ${response.code()}")
                return HomeyResult.Error(context.getString(R.string.repo_error_devices_http, response.code()))
            }

            val networkDevices = response.body() ?: emptyMap()

            // Update overview config first when explicitly forced so custom readings use the fresh slots immediately
            val currentHubId = storage.getSelectedHomeyId()
            if (forceOverviewConfig && currentHubId != null) {
                _syncOverviewConfig(currentHubId)
            }
            cachedZones?.let { zones ->
                if ((forceOverviewConfig || cachedThermometersConfig == null) && currentHubId != null) {
                    _syncThermometersConfig(currentHubId)
                }
                _computeTemperatures(networkDevices, zones)
            }
            _computeOverviewCustomReadings(networkDevices)
            if (!forceOverviewConfig && currentHubId != null) {
                _refreshPresenceCountIfEnabled(currentHubId)
            }

            val updatedDevices = currentDevices.map { device ->
                val dto = networkDevices[device.id]
                if (dto != null) {
                    val caps = dto.capabilitiesObj ?: emptyMap()
                    val rawValue = caps[device.primaryCapability]?.value as? Boolean
                    val newIsActive = when (device.primaryCapability) {
                        CAP_GARAGEDOOR -> rawValue == false
                        "locked"       -> rawValue == false
                        else           -> rawValue == true
                    }
                    val isAvail = dto.available != false
                    device.copy(isActive = newIsActive, isAvailable = isAvail)
                } else {
                    device
                }
            }

            // Keep in-memory cache synchronized as well
            cacheMutex.withLock {
                cachedDevices = cachedDevices?.map { cached ->
                    val fresh = networkDevices[cached.id]
                    if (fresh != null) {
                        val caps = fresh.capabilitiesObj ?: emptyMap()
                        val rawValue = caps[cached.primaryCapability]?.value as? Boolean
                        val newIsActive = when (cached.primaryCapability) {
                            CAP_GARAGEDOOR -> rawValue == false
                            "locked"       -> rawValue == false
                            else           -> rawValue == true
                        }
                        cached.copy(isActive = newIsActive, isAvailable = fresh.available != false)
                    } else {
                        cached
                    }
                }
            }

            Log.d(TAG, "[DeviceRepository:syncDeviceStates] Bulk sync succeeded for ${updatedDevices.size} devices via single HTTP call.")
            HomeyResult.Success(updatedDevices)
        } catch (e: Exception) {
            Log.e(TAG, "[DeviceRepository:syncDeviceStates] Exception during bulk sync: ${e.message}", e)
            HomeyResult.Error(context.getString(R.string.repo_error_sync_failed, e.message ?: "Unknown error"))
        }
    }

    // ── Private Methods ───────────────────────────────────────────────────────

    /**
     * Checks whether the given raw Homey device belongs to a supported door or light class.
     *
     * @private
     * @param device Raw [DeviceDto] from Homey REST API.
     * @return `true` if supported by the app UI, `false` otherwise.
     * @example
     * ```kotlin
     * val supported = _isSupportedDevice(dto)
     * ```
     */
    private fun _isSupportedDevice(device: DeviceDto): Boolean {
        val clazz = device.effectiveClass?.lowercase()
        return clazz in DOOR_CLASSES || clazz in LIGHT_CLASSES
    }

    /**
     * Maps a raw [DeviceDto] to the UI-ready domain model [HomeyDevice].
     *
     * @private
     * @param device Raw [DeviceDto] from Homey REST API.
     * @param zones Full map of zone UUID to [ZoneDto].
     * @param favoritesList Favorite device UUIDs from `user/me`.
     * @param excludedIds Set of device UUIDs belonging to a device group.
     * @param globalZoneOrder Precomputed DFS display order index per zone UUID.
     * @return Mapped [HomeyDevice] instance.
     * @example
     * ```kotlin
     * val model = _toHomeyDevice(dto, zones, favs, groupedIds, zoneOrder)
     * ```
     */
    private fun _toHomeyDevice(
        device: DeviceDto,
        zones: Map<String, ZoneDto>,
        favoritesList: List<String>,
        excludedIds: Set<String>,
        globalZoneOrder: Map<String, Int>
    ): HomeyDevice {
        val caps = device.capabilitiesObj ?: emptyMap()

        val primaryCap = when {
            caps.containsKey(CAP_GARAGEDOOR) -> CAP_GARAGEDOOR
            caps.containsKey("locked")       -> "locked"
            else                             -> CAP_ONOFF
        }

        val rawValue = caps[primaryCap]?.value as? Boolean
        val isActive = when (primaryCap) {
            CAP_GARAGEDOOR -> rawValue == false
            "locked"       -> rawValue == false
            else           -> rawValue == true
        }

        val zoneName = _buildZonePathName(device.zone, zones)
        val zoneOrder = device.zone?.let { globalZoneOrder[it] } ?: Int.MAX_VALUE

        val isZoneActive = device.zone?.let { zones[it]?.active } == true

        return HomeyDevice(
            id = device.id,
            name = device.name,
            zoneName = zoneName,
            isActive = isActive,
            isAvailable = device.available != false,
            primaryCapability = primaryCap,
            deviceClass = device.effectiveClass,
            iconUrl = if (!device.iconOverride.isNullOrBlank()) {
                "https://my.homey.app/img/devices/${device.iconOverride}.svg"
            } else {
                device.iconObj?.url
            },
            isFavorite = favoritesList.contains(device.id),
            isLight = (device.effectiveClass?.lowercase() in LIGHT_CLASSES),
            isHidden = device.hidden == true,
            isGroupMember = excludedIds.contains(device.id),
            zoneOrder = zoneOrder,
            zoneId = device.zone,
            isZoneActive = isZoneActive
        )
    }

    /**
     * Computes a flattened depth-first ordering index for all zones based on parent hierarchy
     * and Homey `sortIndex` (with alphabetical fallback).
     *
     * @private
     * @param zones Map of zone UUID to [ZoneDto].
     * @return Map of zone UUID to sequential integer order index.
     * @example
     * ```kotlin
     * val order = _computeGlobalZoneOrder(zones)
     * ```
     */
    private fun _computeGlobalZoneOrder(zones: Map<String, ZoneDto>): Map<String, Int> {
        val childrenMap = mutableMapOf<String?, MutableList<ZoneDto>>()
        zones.values.forEach { zone ->
            val list = childrenMap.getOrPut(zone.parent) { mutableListOf() }
            list.add(zone)
        }

        childrenMap.values.forEach { list ->
            list.sortWith(
                compareBy<ZoneDto, Int?>(nullsLast()) { it.sortIndex }
                    .thenBy { it.name }
            )
        }

        val flattenedOrder = mutableMapOf<String, Int>()
        var currentIndex = 0

        fun _dfs(parentId: String?) {
            val children = childrenMap[parentId] ?: return
            for (child in children) {
                flattenedOrder[child.id] = currentIndex++
                _dfs(child.id)
            }
        }

        _dfs(null)
        return flattenedOrder
    }

    /**
     * Builds the display label for a zone including ancestor non-root zones joined by `" - "`.
     *
     * @private
     * @param zoneId Target zone UUID, or `null`.
     * @param zones Full map of zone UUID to [ZoneDto].
     * @return Human-readable zone path label.
     * @example
     * ```kotlin
     * val label = _buildZonePathName(device.zone, zones)
     * ```
     */
    private fun _buildZonePathName(zoneId: String?, zones: Map<String, ZoneDto>): String {
        if (zoneId == null) return context.getString(R.string.repo_zone_unknown)

        val path = mutableListOf<String>()
        var current: ZoneDto? = zones[zoneId]

        while (current != null) {
            if (current.parent != null) {
                path.add(current.name)
            }
            current = current.parent?.let { zones[it] }
        }

        if (path.isEmpty()) {
            return zones[zoneId]?.name ?: context.getString(R.string.repo_zone_unknown)
        }

        return path.reversed().joinToString(" - ")
    }

    /**
     * Creates a predefined list of mock devices for Demo Mode / Google Play Store review.
     *
     * @private
     * @return List of mock [HomeyDevice] instances.
     * @example
     * ```kotlin
     * val mocks = _createDemoDevices()
     * ```
     */
    private fun _createDemoDevices(): List<HomeyDevice> {
        return listOf(
            HomeyDevice(
                id = "demo_gate_1",
                name = context.getString(R.string.demo_device_main_gate),
                zoneName = context.getString(R.string.demo_zone_outside),
                isActive = false, // false for garagedoor = closed
                isAvailable = true,
                primaryCapability = CAP_GARAGEDOOR,
                deviceClass = "garagedoor",
                iconUrl = null,
                isFavorite = true,
                isLight = false,
                isHidden = false,
                isGroupMember = false,
                zoneOrder = 2,
                zoneId = "demo_zone_outside",
                isZoneActive = false
            ),
            HomeyDevice(
                id = "demo_garage_1",
                name = context.getString(R.string.demo_device_main_garage),
                zoneName = context.getString(R.string.demo_zone_outside),
                isActive = false, // false for garagedoor = closed
                isAvailable = true,
                primaryCapability = CAP_GARAGEDOOR,
                deviceClass = "garagedoor",
                iconUrl = null,
                isFavorite = true,
                isLight = false,
                isHidden = false,
                isGroupMember = false,
                zoneOrder = 2,
                zoneId = "demo_zone_outside",
                isZoneActive = false
            ),
            HomeyDevice(
                id = "demo_door_1",
                name = context.getString(R.string.demo_device_front_door),
                zoneName = context.getString(R.string.demo_zone_ground_floor),
                isActive = false, // false for lock = locked / closed
                isAvailable = true,
                primaryCapability = "locked",
                deviceClass = "lock",
                iconUrl = null,
                isFavorite = true,
                isLight = false,
                isHidden = false,
                isGroupMember = false,
                zoneOrder = 1,
                zoneId = "demo_zone_ground_floor",
                isZoneActive = true
            ),
            HomeyDevice(
                id = "demo_light_1",
                name = context.getString(R.string.demo_device_living_light),
                zoneName = context.getString(R.string.demo_zone_ground_floor),
                isActive = true,
                isAvailable = true,
                primaryCapability = CAP_ONOFF,
                deviceClass = "light",
                iconUrl = null,
                isFavorite = true,
                isLight = true,
                isHidden = false,
                isGroupMember = false,
                zoneOrder = 1,
                zoneId = "demo_zone_ground_floor",
                isZoneActive = true
            ),
            HomeyDevice(
                id = "demo_light_2",
                name = context.getString(R.string.demo_device_kitchen_light),
                zoneName = context.getString(R.string.demo_zone_ground_floor),
                isActive = false,
                isAvailable = true,
                primaryCapability = CAP_ONOFF,
                deviceClass = "light",
                iconUrl = null,
                isFavorite = true,
                isLight = true,
                isHidden = false,
                isGroupMember = false,
                zoneOrder = 1,
                zoneId = "demo_zone_ground_floor",
                isZoneActive = true
            ),
            HomeyDevice(
                id = "demo_light_3",
                name = context.getString(R.string.demo_device_garden_light),
                zoneName = context.getString(R.string.demo_zone_outside),
                isActive = false,
                isAvailable = true,
                primaryCapability = CAP_ONOFF,
                deviceClass = "light",
                iconUrl = null,
                isFavorite = false,
                isLight = true,
                isHidden = false,
                isGroupMember = false,
                zoneOrder = 2,
                zoneId = "demo_zone_outside",
                isZoneActive = false
            )
        )
    }
}
