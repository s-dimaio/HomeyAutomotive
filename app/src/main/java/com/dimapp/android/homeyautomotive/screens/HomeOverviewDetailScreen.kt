package com.dimapp.android.homeyautomotive.screens

import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.core.DependencyManager
import com.dimapp.android.homeyautomotive.repository.models.HomeOverviewFormatter
import com.dimapp.android.homeyautomotive.repository.models.HomeOverviewSnapshot
import com.dimapp.android.homeyautomotive.repository.models.HomeyDevice
import com.dimapp.android.homeyautomotive.repository.models.HomeyResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val TAG = "HomeOverviewDetail"

/**
 * Driving-safe detail [Screen] displaying expanded metrics for the Home Overview categories
 * enabled by the user in the Companion App.
 *
 * Uses a single-list [ListTemplate] with a fixed header title and fixed row titles per enabled
 * category so periodic and manual refreshes qualify as template refreshes (0 step increments)
 * and remain fully accessible while driving (max 6 rows with all categories enabled).
 *
 * Public class.
 *
 * @property carContext The [CarContext] provided by the Car App host.
 * @property initialDevices Snapshot of devices passed from [MainTabScreen] for instant first render.
 * @property onOpenDevicesTab Optional callback invoked before popping back when the driver taps
 *   the Locks or Lights row to jump directly to the Devices tab (`-1 step`).
 * @constructor Creates a [HomeOverviewDetailScreen] instance.
 * @example
 * screenManager.push(HomeOverviewDetailScreen(carContext, devices) { switchToDevicesTab() })
 */
class HomeOverviewDetailScreen(
    carContext: CarContext,
    initialDevices: List<HomeyDevice>,
    private val onOpenDevicesTab: (() -> Unit)? = null
) : Screen(carContext) {

    private val deviceRepository = DependencyManager.getDeviceRepository(carContext)
    private val storage = DependencyManager.getTokenStorage(carContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var devices: List<HomeyDevice> = initialDevices
    private var snapshot: HomeOverviewSnapshot = deviceRepository.getHomeOverviewSnapshot()
    private var syncJob: Job? = null
    private var refreshJob: Job? = null
    private var isManualRefreshing = false

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                devices = deviceRepository.getCachedDevicesSnapshot().ifEmpty { devices }
                snapshot = deviceRepository.getHomeOverviewSnapshot()
                _startPeriodicSync()
            }

            override fun onStop(owner: LifecycleOwner) {
                _stopPeriodicSync()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                _stopPeriodicSync()
                refreshJob?.cancel()
                scope.cancel()
            }
        })
    }

    /**
     * Builds the driving-safe [ListTemplate] for the Home Overview detail view.
     * Row count and row titles remain fixed for any given Companion App configuration so
     * refreshes never consume task flow steps.
     *
     * Public method.
     *
     * @public
     * @return [ListTemplate] with Back and Refresh header actions and enabled detail rows.
     */
    override fun onGetTemplate(): Template {
        val refreshAction = Action.Builder()
            .setIcon(
                CarIcon.Builder(
                    IconCompat.createWithResource(carContext, R.drawable.ic_refresh)
                ).build()
            )
            .setTitle(carContext.getString(R.string.overview_detail_action_refresh))
            .setOnClickListener { _refreshNow(isManual = true) }
            .build()

        val header = Header.Builder()
            .setTitle(carContext.getString(R.string.home_overview_title))
            .setStartHeaderAction(Action.BACK)
            .addEndHeaderAction(refreshAction)
            .build()

        val maxListItems = try {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        } catch (e: Exception) {
            Log.w(TAG, "[HomeOverviewDetailScreen:onGetTemplate] Failed to query list limit: ${e.message}")
            Int.MAX_VALUE
        }

        val listBuilder = ItemList.Builder()
        val cfg = snapshot.config
        var rowsAdded = 0

        // 1. Climate (compact single row with Indoor and Outdoor secondary lines -> stays <= 6 rows total)
        if ((cfg.showIndoorTemp || cfg.showOutdoorTemp) && rowsAdded < maxListItems) {
            listBuilder.addItem(_buildClimateRow())
            rowsAdded++
        }

        // 2. Locks / Barriers (browsable -> pops back to MainTabScreen Devices tab)
        if (cfg.showLocksStatus && rowsAdded < maxListItems) {
            listBuilder.addItem(_buildLocksRow())
            rowsAdded++
        }

        // 3. Lights (browsable -> pops back to MainTabScreen Devices tab)
        if (cfg.showLightsStatus && rowsAdded < maxListItems) {
            listBuilder.addItem(_buildLightsRow())
            rowsAdded++
        }

        // 4. Home Presence (first names from Companion App, fallback to aggregate count)
        if (cfg.showPresence && rowsAdded < maxListItems) {
            listBuilder.addItem(_buildPresenceRow())
            rowsAdded++
        }

        // 5. Custom Devices (up to 2 configured slots)
        val readingsBySlot = snapshot.customReadings.associateBy { "${it.deviceId}::${it.capabilityId}" }
        val devicesById = devices.associateBy { it.id }
        for (slot in cfg.customDevices.take(2)) {
            if (rowsAdded >= maxListItems) break
            val reading = readingsBySlot["${slot.deviceId}::${slot.capabilityId}"]
            val title = slot.label.trim()
                .ifEmpty { reading?.label ?: devicesById[slot.deviceId]?.name ?: slot.capabilityId }
            val valueText = reading?.formattedValue ?: carContext.getString(R.string.overview_detail_unavailable)

            listBuilder.addItem(
                Row.Builder()
                    .setTitle(title)
                    .addText(valueText)
                    .build()
            )
            rowsAdded++
        }

        if (rowsAdded == 0) {
            listBuilder.setNoItemsMessage(carContext.getString(R.string.overview_detail_empty))
        }

        return ListTemplate.Builder()
            .setHeader(header)
            .setSingleList(listBuilder.build())
            .build()
    }

    // ── Private Methods ───────────────────────────────────────────────────────

    /**
     * Builds the fixed Climate row combining average indoor and outdoor temperature/humidity.
     *
     * Private method.
     *
     * @private
     * @return [Row] summarizing enabled climate environments.
     */
    private fun _buildClimateRow(): Row {
        val cfg = snapshot.config
        val humidityFormat = carContext.getString(R.string.overview_detail_humidity)
        val rowBuilder = Row.Builder()
            .setTitle(carContext.getString(R.string.overview_detail_climate_title))

        var hasLine = false
        if (cfg.showIndoorTemp) {
            val indoorLine = HomeOverviewFormatter.formatClimateDetailLine(
                prefix = carContext.getString(R.string.home_overview_temp_indoor),
                tempCelsius = snapshot.avgIndoorTemperature,
                humidityPercent = snapshot.avgIndoorHumidity,
                humidityFormat = humidityFormat
            )
            if (indoorLine != null) {
                rowBuilder.addText(indoorLine)
                hasLine = true
            }
        }
        if (cfg.showOutdoorTemp) {
            val outdoorLine = HomeOverviewFormatter.formatClimateDetailLine(
                prefix = carContext.getString(R.string.home_overview_temp_outdoor),
                tempCelsius = snapshot.avgOutdoorTemperature,
                humidityPercent = snapshot.avgOutdoorHumidity,
                humidityFormat = humidityFormat
            )
            if (outdoorLine != null) {
                rowBuilder.addText(outdoorLine)
                hasLine = true
            }
        }
        if (!hasLine) {
            rowBuilder.addText(carContext.getString(R.string.overview_detail_unavailable))
        }
        return rowBuilder.build()
    }

    /**
     * Builds the fixed Locks/Barriers row listing open access points and linking back to Devices.
     *
     * Private method.
     *
     * @private
     * @return [Row] showing open barrier names or secure status.
     */
    private fun _buildLocksRow(): Row {
        val openNames = HomeOverviewFormatter.getActiveDeviceNames(devices, isLight = false)
        val statusText = if (openNames.isEmpty()) {
            carContext.getString(R.string.home_overview_all_secure)
        } else {
            carContext.getString(R.string.overview_detail_locks_open_list, openNames.size, openNames.joinToString(", "))
        }
        val builder = Row.Builder()
            .setTitle(carContext.getString(R.string.home_section_locks))
            .addText(statusText)

        if (onOpenDevicesTab != null) {
            builder.setBrowsable(true)
                .setOnClickListener { _openDevicesTab() }
        }
        return builder.build()
    }

    /**
     * Builds the fixed Lights row listing lights currently on and linking back to Devices.
     *
     * Private method.
     *
     * @private
     * @return [Row] showing active light names or all-off status.
     */
    private fun _buildLightsRow(): Row {
        val onNames = HomeOverviewFormatter.getActiveDeviceNames(devices, isLight = true)
        val statusText = if (onNames.isEmpty()) {
            carContext.getString(R.string.home_overview_lights_off)
        } else {
            carContext.getString(R.string.overview_detail_lights_on_list, onNames.size, onNames.joinToString(", "))
        }
        val builder = Row.Builder()
            .setTitle(carContext.getString(R.string.home_section_lights))
            .addText(statusText)

        if (onOpenDevicesTab != null) {
            builder.setBrowsable(true)
                .setOnClickListener { _openDevicesTab() }
        }
        return builder.build()
    }

    /**
     * Builds the fixed Home Presence row showing present users' first names (with count fallback).
     * Never logs user names.
     *
     * Private method.
     *
     * @private
     * @return [Row] summarizing current household presence.
     */
    private fun _buildPresenceRow(): Row {
        val presenceText = HomeOverviewFormatter.formatPresenceDetail(
            names = snapshot.presentUsersNames,
            count = snapshot.presentUsersCount,
            emptyLabel = carContext.getString(R.string.overview_presence_empty),
            singleCountLabel = carContext.getString(R.string.overview_presence_single),
            multiCountFormat = carContext.getString(R.string.overview_presence_count)
        ) ?: carContext.getString(R.string.overview_detail_unavailable)

        return Row.Builder()
            .setTitle(carContext.getString(R.string.overview_detail_presence_title))
            .addText(presenceText)
            .build()
    }

    /**
     * Switches [MainTabScreen] to the Devices tab and pops this screen (`-1 step`).
     *
     * Private method.
     *
     * @private
     */
    private fun _openDevicesTab() {
        Log.d(TAG, "[HomeOverviewDetailScreen:_openDevicesTab] Returning to MainTabScreen Devices tab.")
        onOpenDevicesTab?.invoke()
        screenManager.pop()
    }

    /**
     * Starts periodic synchronization using the user-configured app interval.
     *
     * Private method.
     *
     * @private
     */
    private fun _startPeriodicSync() {
        syncJob?.cancel()
        val initialInterval = storage.getSyncInterval()
        if (initialInterval <= 0) {
            Log.d(TAG, "[HomeOverviewDetailScreen:_startPeriodicSync] Polling disabled (interval=$initialInterval).")
            return
        }

        Log.d(TAG, "[HomeOverviewDetailScreen:_startPeriodicSync] Starting polling every ${initialInterval}s.")
        syncJob = scope.launch {
            while (isActive) {
                val currentInterval = storage.getSyncInterval()
                if (currentInterval <= 0) break
                delay(currentInterval * 1000L)
                _refreshNow(isManual = false)
            }
        }
    }

    /**
     * Cancels the active periodic synchronization loop.
     *
     * Private method.
     *
     * @private
     */
    private fun _stopPeriodicSync() {
        syncJob?.cancel()
        syncJob = null
    }

    /**
     * Executes a single state refresh (never toggling `setLoading(true)` so task steps remain at 0).
     * When triggered manually via the header button, also forces a fresh `GET /overview` config fetch
     * and shows a concise [CarToast] confirmation.
     *
     * Private method.
     *
     * @private
     * @param isManual `true` when triggered by tapping the header Refresh button.
     */
    private fun _refreshNow(isManual: Boolean) {
        if (isManual && isManualRefreshing) return
        if (!isManual && refreshJob?.isActive == true) return

        if (isManual) isManualRefreshing = true
        refreshJob?.cancel()
        refreshJob = scope.launch {
            try {
                Log.d(TAG, "[HomeOverviewDetailScreen:_refreshNow] Refreshing overview detail (manual=$isManual).")
                val result = deviceRepository.syncDeviceStates(
                    currentDevices = devices,
                    forceOverviewConfig = isManual
                )
                when (result) {
                    is HomeyResult.Success -> {
                        val freshDevices = result.data
                        val freshSnapshot = deviceRepository.getHomeOverviewSnapshot()
                        val changed = freshDevices != devices || freshSnapshot != snapshot
                        devices = freshDevices
                        snapshot = freshSnapshot
                        if (changed) {
                            Log.d(TAG, "[HomeOverviewDetailScreen:_refreshNow] Data changed, invalidating detail template.")
                            invalidate()
                        }
                        if (isManual) {
                            CarToast.makeText(
                                carContext,
                                carContext.getString(R.string.overview_detail_refreshed_toast),
                                CarToast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    is HomeyResult.Error -> {
                        Log.w(TAG, "[HomeOverviewDetailScreen:_refreshNow] Refresh failed: ${result.message}")
                        if (isManual) {
                            CarToast.makeText(
                                carContext,
                                carContext.getString(R.string.overview_detail_refresh_error_toast),
                                CarToast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } finally {
                if (isManual) isManualRefreshing = false
                refreshJob = null
            }
        }
    }
}
