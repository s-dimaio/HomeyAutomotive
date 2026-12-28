package com.dimapp.android.homeyautomotive.screens.helpers

import androidx.car.app.CarContext
import androidx.car.app.annotations.RequiresCarApi
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridSection
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.RowSection
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.SectionedItemTemplate
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.api.models.FlowDto
import com.dimapp.android.homeyautomotive.repository.models.HomeOverviewSnapshot
import com.dimapp.android.homeyautomotive.repository.models.HomeyDevice
import java.util.Locale

/**
 * Helper class responsible for building AAOS Templates for the Main Tab.
 * 
 * Separates the UI construction logic from state management.
 *
 * @param carContext The Car App context for resources.
 * @param iconManager Manager to retrieve icons for devices.
 * @param onToggleRequested Callback for device toggle actions.
 * @param onRetryRequested Callback for retry actions in error states.
 */
class MainTabRenderer(
    private val carContext: CarContext,
    private val iconManager: MainTabIconManager,
    private val onToggleRequested: (HomeyDevice) -> Unit,
    private val onRetryRequested: () -> Unit
) {

    companion object {
        /** Maximum number of flow slots reserved when host content limit trims a mixed Home view. */
        private const val RESERVED_FLOW_SLOTS_WHEN_TRIMMED = 2

        /**
         * Allocates the available host content limit across locks, lights, and flows in strict
         * priority order (`locks -> lights -> flows`).
         * When all items fit within [maxItems], no trimming occurs.
         * When trimming is required and both devices and flows are present (with `maxItems >= 4`),
         * reserves up to [RESERVED_FLOW_SLOTS_WHEN_TRIMMED] slots for flows so devices cannot
         * hide all Home flows while driving.
         *
         * Public method.
         *
         * @param locksCount Total available lock devices.
         * @param lightsCount Total available light devices.
         * @param flowsCount Total available Home flows.
         * @param maxItems Host-enforced content limit.
         * @return [Triple] containing `(locksToShow, lightsToShow, flowsToShow)`.
         * @example
         * val (locksLimit, lightsLimit, flowsLimit) = MainTabRenderer.allocateHomeBudget(3, 3, 2, 6)
         */
        fun allocateHomeBudget(
            locksCount: Int,
            lightsCount: Int,
            flowsCount: Int,
            maxItems: Int
        ): Triple<Int, Int, Int> {
            val safeLocks = locksCount.coerceAtLeast(0)
            val safeLights = lightsCount.coerceAtLeast(0)
            val safeFlows = flowsCount.coerceAtLeast(0)
            val safeMax = maxItems.coerceAtLeast(0)

            val total = safeLocks + safeLights + safeFlows
            if (total <= safeMax) {
                return Triple(safeLocks, safeLights, safeFlows)
            }

            val totalDevices = safeLocks + safeLights
            val reservedFlows = if (safeFlows > 0 && totalDevices > 0 && safeMax >= 4) {
                minOf(safeFlows, RESERVED_FLOW_SLOTS_WHEN_TRIMMED)
            } else {
                0
            }

            var deviceBudget = (safeMax - reservedFlows).coerceAtLeast(0)
            val locksToShow = minOf(safeLocks, deviceBudget)
            deviceBudget = (deviceBudget - locksToShow).coerceAtLeast(0)

            val lightsToShow = minOf(safeLights, deviceBudget)
            val remainingForFlows = (safeMax - locksToShow - lightsToShow).coerceAtLeast(0)
            val flowsToShow = minOf(safeFlows, remainingForFlows)

            return Triple(locksToShow, lightsToShow, flowsToShow)
        }
    }

    /**
     * Builds a list loading template (spinner) for list-based tabs.
     *
     * Public method.
     *
     * @return [Template] with list loading spinner.
     * @example
     * val template = renderer.buildLoadingTemplate()
     */
    fun buildLoadingTemplate(): Template {
        return ListTemplate.Builder()
            .setLoading(true)
            .build()
    }

    /**
     * Builds a loading template (spinner) for the Home tab.
     * Uses [SectionedItemTemplate] on Car App API Level 8+ and [GridTemplate] on Level <= 7
     * to keep template classes consistent across states and prevent in-motion lockouts.
     *
     * Public method.
     *
     * @return [Template] with a loading spinner matching the Home tab template class.
     * @example
     * val template = renderer.buildHomeGridLoadingTemplate()
     */
    fun buildHomeGridLoadingTemplate(): Template {
        return if (_useSectionedHome()) {
            SectionedItemTemplate.Builder()
                .setLoading(true)
                .build()
        } else {
            GridTemplate.Builder()
                .setLoading(true)
                .build()
        }
    }

    /**
     * Builds an in-place error template with an actionable retry tile for the Home tab.
     * Keeps template class consistent ([SectionedItemTemplate] on API 8+, [GridTemplate] on API <= 7)
     * to prevent driver distraction lockouts in motion.
     *
     * Public method.
     *
     * @param message The error message to display.
     * @return [Template] with error tile and retry action.
     * @example
     * val template = renderer.buildHomeGridErrorTemplate("Network error")
     */
    fun buildHomeGridErrorTemplate(message: String): Template {
        val retryItem = GridItem.Builder()
            .setTitle(carContext.getString(R.string.main_error_grid_title))
            .setText(carContext.getString(R.string.main_error_grid_desc))
            .setImage(
                CarIcon.Builder(
                    IconCompat.createWithResource(carContext, R.drawable.ic_settings)
                ).build()
            )
            .setOnClickListener { onRetryRequested() }
            .build()

        return if (_useSectionedHome()) {
            SectionedItemTemplate.Builder()
                .addSection(
                    GridSection.Builder()
                        .setItemSize(GridSection.ITEM_SIZE_LARGE)
                        .addItem(retryItem)
                        .build()
                )
                .build()
        } else {
            val itemBuilder = ItemList.Builder().addItem(retryItem)
            GridTemplate.Builder()
                .setSingleList(itemBuilder.build())
                .build()
        }
    }

    /**
     * Builds an in-place error list template with an actionable retry row for list-based tabs.
     * Does not change template class (ListTemplate), preventing driver distraction lockouts in motion.
     *
     * Public method.
     *
     * @param message The error message to display.
     * @return [Template] containing the error notice and retry row.
     * @example
     * val template = renderer.buildListErrorTemplate("Timeout")
     */
    fun buildListErrorTemplate(message: String): Template {
        val listBuilder = ItemList.Builder()
        listBuilder.addItem(
            Row.Builder()
                .setTitle(carContext.getString(R.string.main_error_load_devices, message))
                .addText(carContext.getString(R.string.main_error_tap_to_retry))
                .setOnClickListener { onRetryRequested() }
                .build()
        )
        return ListTemplate.Builder()
            .setSingleList(listBuilder.build())
            .build()
    }

    /**
     * Builds an in-place re-authentication template for the Home tab when the session is invalid
     * or the companion app was updated. Keeps template class consistent ([SectionedItemTemplate]
     * on API 8+, [GridTemplate] on API <= 7).
     *
     * Public method.
     *
     * @param isCompanionUpdated Whether the re-authentication was triggered specifically by a companion app security upgrade.
     * @param onReauthRequested Callback triggered when the driver taps the re-authentication tile.
     * @return [Template] with re-authentication tile and direct action.
     * @example
     * val template = renderer.buildHomeGridReauthTemplate(true) { navigateToReauth() }
     */
    fun buildHomeGridReauthTemplate(isCompanionUpdated: Boolean, onReauthRequested: () -> Unit): Template {
        val title = if (isCompanionUpdated) {
            carContext.getString(R.string.auth_reauth_grid_updated_title)
        } else {
            carContext.getString(R.string.auth_reauth_grid_title)
        }
        val desc = carContext.getString(R.string.auth_reauth_grid_desc)

        val reauthItem = GridItem.Builder()
            .setTitle(title)
            .setText(desc)
            .setImage(
                CarIcon.Builder(
                    IconCompat.createWithResource(carContext, R.drawable.ic_settings)
                ).build()
            )
            .setOnClickListener { onReauthRequested() }
            .build()

        return if (_useSectionedHome()) {
            SectionedItemTemplate.Builder()
                .addSection(
                    GridSection.Builder()
                        .setItemSize(GridSection.ITEM_SIZE_LARGE)
                        .addItem(reauthItem)
                        .build()
                )
                .build()
        } else {
            val itemBuilder = ItemList.Builder().addItem(reauthItem)
            GridTemplate.Builder()
                .setSingleList(itemBuilder.build())
                .build()
        }
    }

    /**
     * Builds an in-place re-authentication list template for list-based tabs when the session is invalid or companion app was updated.
     *
     * Public method.
     *
     * @param isCompanionUpdated Whether the re-authentication was triggered specifically by a companion app security upgrade.
     * @param onReauthRequested Callback triggered when the driver taps the re-authentication row.
     * @return [Template] (ListTemplate) with re-authentication row and direct action.
     * @example
     * val template = renderer.buildListReauthTemplate(true) { navigateToReauth() }
     */
    fun buildListReauthTemplate(isCompanionUpdated: Boolean, onReauthRequested: () -> Unit): Template {
        val title = if (isCompanionUpdated) {
            carContext.getString(R.string.auth_reauth_companion_updated_title)
        } else {
            carContext.getString(R.string.auth_reauth_expired_title)
        }
        val desc = if (isCompanionUpdated) {
            carContext.getString(R.string.auth_reauth_companion_updated_desc)
        } else {
            carContext.getString(R.string.auth_reauth_expired_desc)
        }

        val listBuilder = ItemList.Builder()
        listBuilder.addItem(
            Row.Builder()
                .setTitle(title)
                .addText(desc)
                .setOnClickListener { onReauthRequested() }
                .build()
        )
        return ListTemplate.Builder()
            .setSingleList(listBuilder.build())
            .build()
    }

    /**
     * Builds the Home/Dashboard tab content.
     * Uses [SectionedItemTemplate] on Car App API Level 8+ to group devices into typed sections
     * (Locks grid, Lights grid, and optional Flows row section), omitting empty sections completely.
     * Falls back to a flat [GridTemplate] on Car App API Level <= 7.
     *
     * Public method.
     *
     * @param devices The list of devices to display.
     * @param isDashboard Whether the source is a custom dashboard (`true`) or favorites (`false`).
     * @param homeFlows Optional list of flows to show in the Home Flows [RowSection].
     * @param triggeringFlowId UUID of the flow currently executing, or `null`.
     * @param onTriggerFlowRequested Callback invoked when the user taps a flow row.
     * @return [Template] displaying the Home tab content.
     * @example
     * val template = renderer.buildHomeGrid(favorites, isDashboard = false, homeFlows = emptyList())
     */
    fun buildHomeGrid(
        devices: List<HomeyDevice>,
        isDashboard: Boolean,
        homeFlows: List<FlowDto> = emptyList(),
        triggeringFlowId: String? = null,
        onTriggerFlowRequested: (FlowDto) -> Unit = {},
        allDevicesForOverview: List<HomeyDevice> = devices,
        overviewSnapshot: HomeOverviewSnapshot = HomeOverviewSnapshot(),
        onOverviewClicked: (() -> Unit)? = null
    ): Template {
        return if (_useSectionedHome()) {
            _buildHomeSectionedTemplate(
                devices = devices,
                isDashboard = isDashboard,
                homeFlows = homeFlows,
                triggeringFlowId = triggeringFlowId,
                onTriggerFlowRequested = onTriggerFlowRequested,
                allDevicesForOverview = allDevicesForOverview,
                overviewSnapshot = overviewSnapshot,
                onOverviewClicked = onOverviewClicked
            )
        } else {
            _buildLegacyHomeGridTemplate(
                devices = devices,
                isDashboard = isDashboard,
                homeFlows = homeFlows,
                triggeringFlowId = triggeringFlowId,
                onTriggerFlowRequested = onTriggerFlowRequested
            )
        }
    }

    /**
     * Builds a unified sectioned list of all devices grouped by zone for the Devices tab.
     *
     * On Car App API Level 8+, the Home Overview row has moved to the top of the Home tab
     * and is omitted here so it is never duplicated. On API Level <= 7 (where Home falls
     * back to a flat [GridTemplate]), the overview section remains at the top of Devices.
     *
     * Public method.
     *
     * @param devices The complete list of devices.
     * @param zoneTemperatures Map of zone name to computed average temperature in Celsius.
     * @param avgIndoorTemperature Computed average indoor temperature of the house in Celsius, or null.
     * @param avgOutdoorTemperature Computed average outdoor temperature of the house in Celsius, or null.
     * @param overviewSnapshot Optional full [HomeOverviewSnapshot] used for API <= 7 fallback rendering.
     * @return [Template] with the unified devices list.
     * @example
     * val template = renderer.buildDevicesUnifiedList(devices, zoneTemps, avgIndoor, avgOutdoor, snapshot)
     */
    fun buildDevicesUnifiedList(
        devices: List<HomeyDevice>,
        zoneTemperatures: Map<String, Double>,
        avgIndoorTemperature: Double? = null,
        avgOutdoorTemperature: Double? = null,
        overviewSnapshot: HomeOverviewSnapshot? = null
    ): Template {
        val templateBuilder = ListTemplate.Builder()
        val visibleDevices = devices.filter { !it.isHidden && !it.isGroupMember }

        if (visibleDevices.isEmpty()) {
            templateBuilder.setSingleList(
                ItemList.Builder()
                    .setNoItemsMessage(carContext.getString(R.string.main_no_devices))
                    .build()
            )
            return templateBuilder.build()
        }

        val maxListItems = try {
            carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        } catch (e: Exception) {
            Int.MAX_VALUE
        }

        var totalItemsAdded = 0

        // Include Home Overview inside Devices only on legacy API <= 7 hosts
        // (on API 8+, it is shown as a compact RowSection at the top of Home).
        if (!_useSectionedHome()) {
            val effectiveSnapshot = overviewSnapshot ?: HomeOverviewSnapshot(
                avgIndoorTemperature = avgIndoorTemperature,
                avgOutdoorTemperature = avgOutdoorTemperature
            )
            val overviewRow = _buildCompactHomeOverviewRow(
                visibleDevices = visibleDevices,
                snapshot = effectiveSnapshot,
                onClick = null
            )
            if (overviewRow != null) {
                val itemList = ItemList.Builder().addItem(overviewRow).build()
                val headerTitle = "\u2002" + carContext.getString(R.string.home_overview_title).uppercase()
                templateBuilder.addSectionedList(SectionedItemList.create(itemList, headerTitle))
                totalItemsAdded = 1
            }
        }

        // 2. Zone Sections grouped by room (Task 3.5 & 3.7)
        val groupedDevices = visibleDevices.groupBy { it.zoneName }
        val sortedGroups = groupedDevices.entries.sortedBy { entry ->
            entry.value.firstOrNull()?.zoneOrder ?: Int.MAX_VALUE
        }

        for ((zoneName, zoneDevices) in sortedGroups) {
            if (totalItemsAdded >= maxListItems) break

            val itemListBuilder = ItemList.Builder()
            var hitLimit = false

            for (device in zoneDevices) {
                if (totalItemsAdded >= maxListItems - 1 && visibleDevices.size > totalItemsAdded) {
                    itemListBuilder.addItem(
                        Row.Builder()
                            .setTitle(carContext.getString(R.string.main_driving_restriction_notice))
                            .build()
                    )
                    totalItemsAdded++
                    hitLimit = true
                    break
                }
                itemListBuilder.addItem(_buildDeviceRow(device))
                totalItemsAdded++
            }

            val headerTitle = _buildZoneHeaderTitle(
                zoneName = zoneName,
                zoneDevices = zoneDevices,
                avgTemp = zoneTemperatures[zoneName]
            )

            templateBuilder.addSectionedList(
                SectionedItemList.create(
                    itemListBuilder.build(),
                    headerTitle
                )
            )

            if (hitLimit) break
        }

        return templateBuilder.build()
    }

    /**
     * Builds a list template displaying all triggerable Homey Flows grouped by folder.
     *
     * Public method.
     * Incorporates safe Unicode En-Space indentation (`\u2002`) for section headers,
     * transient running state feedback on the targeted row, and in-place retry actions.
     *
     * @param flows The list of triggerable flows to render.
     * @param triggeringFlowId UUID of the flow currently in execution, or null.
     * @param onTriggerRequested Callback invoked when the user taps a flow to trigger it.
     * @param onRetryRequested Callback invoked when retrying after a load failure.
     * @param errorMessage Optional error message if flow loading failed.
     * @return [Template] containing the flows sectioned list.
     * @example
     * val template = renderer.buildFlowsList(flows, activeId, { trigger(it) }, { retry() })
     */
    fun buildFlowsList(
        flows: List<FlowDto>,
        triggeringFlowId: String?,
        onTriggerRequested: (FlowDto) -> Unit,
        onRetryRequested: () -> Unit,
        errorMessage: String? = null
    ): Template {
        val templateBuilder = ListTemplate.Builder()

        if (errorMessage != null) {
            val itemList = ItemList.Builder()
                .addItem(
                    Row.Builder()
                        .setTitle(carContext.getString(R.string.flows_error_title))
                        .addText(errorMessage)
                        .setOnClickListener { onRetryRequested() }
                        .build()
                )
                .build()
            return templateBuilder.setSingleList(itemList).build()
        }

        if (flows.isEmpty()) {
            templateBuilder.setSingleList(
                ItemList.Builder()
                    .setNoItemsMessage(carContext.getString(R.string.flows_empty_message))
                    .build()
            )
            return templateBuilder.build()
        }

        val maxListItems = try {
            carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        } catch (e: Exception) {
            Int.MAX_VALUE
        }

        var totalItemsAdded = 0
        val noFolderTitle = carContext.getString(R.string.flows_general_folder)

        // 1. Partition flows into: flows without a folder (rendered at the top) and flows with a folder
        val (flowsWithoutFolder, flowsWithFolder) = flows.partition { it.folderName == null }

        // 2. If there are flows without a folder, add them in the first section at the very top
        if (flowsWithoutFolder.isNotEmpty() && totalItemsAdded < maxListItems) {
            val itemListBuilder = ItemList.Builder()
            val sortedWithoutFolder = flowsWithoutFolder.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            var hitLimit = false

            for (flow in sortedWithoutFolder) {
                if (totalItemsAdded >= maxListItems - 1 && flows.size > totalItemsAdded) {
                    itemListBuilder.addItem(
                        Row.Builder()
                            .setTitle(carContext.getString(R.string.main_driving_restriction_notice))
                            .build()
                    )
                    totalItemsAdded++
                    hitLimit = true
                    break
                }
                itemListBuilder.addItem(
                    _buildFlowRow(
                        flow = flow,
                        isTriggering = (triggeringFlowId == flow.id),
                        onTriggerRequested = onTriggerRequested
                    )
                )
                totalItemsAdded++
            }

            val safeTitle = "\u2002" + noFolderTitle.uppercase()
            templateBuilder.addSectionedList(
                SectionedItemList.create(
                    itemListBuilder.build(),
                    safeTitle
                )
            )

            if (hitLimit) return templateBuilder.build()
        }

        // 3. Group remaining flows by folder and sort folders alphabetically (case-insensitive)
        val groupedFlows = flowsWithFolder.groupBy { it.folderName ?: noFolderTitle }
        val sortedGroups = groupedFlows.entries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.key })

        for ((folderName, folderFlows) in sortedGroups) {
            if (totalItemsAdded >= maxListItems) break

            val itemListBuilder = ItemList.Builder()
            val sortedFlows = folderFlows.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            var hitLimit = false

            for (flow in sortedFlows) {
                if (totalItemsAdded >= maxListItems - 1 && flows.size > totalItemsAdded) {
                    itemListBuilder.addItem(
                        Row.Builder()
                            .setTitle(carContext.getString(R.string.main_driving_restriction_notice))
                            .build()
                    )
                    totalItemsAdded++
                    hitLimit = true
                    break
                }
                itemListBuilder.addItem(
                    _buildFlowRow(
                        flow = flow,
                        isTriggering = (triggeringFlowId == flow.id),
                        onTriggerRequested = onTriggerRequested
                    )
                )
                totalItemsAdded++
            }

            val safeFolderTitle = "\u2002" + folderName.uppercase()
            templateBuilder.addSectionedList(
                SectionedItemList.create(
                    itemListBuilder.build(),
                    safeFolderTitle
                )
            )

            if (hitLimit) break
        }

        return templateBuilder.build()
    }

    /**
     * Builds a sectioned list of devices grouped by zone for category tabs (Locks/Lights).
     *
     * Public method.
     *
     * @param filteredDevices Pre-filtered device list for the category.
     * @param emptyMessage Message displayed when no devices are present.
     * @return [Template] containing the category list.
     * @example
     * val template = renderer.buildCategoryList(lights, "No lights found")
     */
    fun buildCategoryList(filteredDevices: List<HomeyDevice>, emptyMessage: String): Template {
        val templateBuilder = ListTemplate.Builder()

        if (filteredDevices.isEmpty()) {
            templateBuilder.setSingleList(
                ItemList.Builder()
                    .setNoItemsMessage(emptyMessage)
                    .build()
            )
            return templateBuilder.build()
        }

        val groupedDevices = filteredDevices.groupBy { it.zoneName }
        val sortedGroups = groupedDevices.entries.sortedBy { entry ->
            entry.value.firstOrNull()?.zoneOrder ?: Int.MAX_VALUE
        }

        sortedGroups.forEach { (zone, zoneDevices) ->
            val itemListBuilder = ItemList.Builder()
            zoneDevices.forEach { device ->
                itemListBuilder.addItem(_buildDeviceRow(device))
            }

            // Apply safe Unicode En-Space indentation to category headers as well
            val safeZoneTitle = "\u2002" + zone.uppercase()

            templateBuilder.addSectionedList(
                SectionedItemList.create(
                    itemListBuilder.build(),
                    safeZoneTitle
                )
            )
        }

        return templateBuilder.build()
    }

    // ── Private Item & Section Builders ───────────────────────────────────────

    /**
     * Returns whether the connected Car App Host supports [SectionedItemTemplate] (API Level 8+).
     *
     * Private method.
     *
     * @private
     * @return `true` if `carAppApiLevel >= 8`, `false` otherwise.
     * @example
     * if (_useSectionedHome()) { /* use SectionedItemTemplate */ }
     */
    private fun _useSectionedHome(): Boolean {
        return carContext.carAppApiLevel >= 8
    }

    /**
     * Builds the Home tab using [SectionedItemTemplate] (Car App API Level 8+).
     * Groups devices into Locks and Lights [GridSection] blocks and appends a Flows [RowSection]
     * when present. Empty categories are completely omitted (neither section nor title rendered).
     * Enforces [ConstraintManager.CONTENT_LIMIT_TYPE_GRID] with priority order: Locks -> Lights -> Flows.
     *
     * Private method.
     *
     * @private
     * @param devices The list of Home devices to display.
     * @param isDashboard Whether the source is a custom dashboard (`true`) or favorites (`false`).
     * @param homeFlows Optional list of flows to display in the Flows [RowSection].
     * @param triggeringFlowId UUID of the flow currently executing, or `null`.
     * @param onTriggerFlowRequested Callback invoked when the user taps a flow row.
     * @return [SectionedItemTemplate] containing non-empty Home sections.
     * @example
     * val template = _buildHomeSectionedTemplate(devices, false, demoFlows, null) { trigger(it) }
     */
    @RequiresCarApi(8)
    private fun _buildHomeSectionedTemplate(
        devices: List<HomeyDevice>,
        isDashboard: Boolean,
        homeFlows: List<FlowDto>,
        triggeringFlowId: String?,
        onTriggerFlowRequested: (FlowDto) -> Unit,
        allDevicesForOverview: List<HomeyDevice>,
        overviewSnapshot: HomeOverviewSnapshot,
        onOverviewClicked: (() -> Unit)?
    ): Template {
        val templateBuilder = SectionedItemTemplate.Builder()

        val maxGridItems = try {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        } catch (e: Exception) {
            Int.MAX_VALUE
        }

        val visibleAllDevices = allDevicesForOverview.filter { !it.isHidden && !it.isGroupMember }
        val overviewRow = if (visibleAllDevices.isNotEmpty() || overviewSnapshot.customReadings.isNotEmpty() || overviewSnapshot.presentUsersCount != null) {
            _buildCompactHomeOverviewRow(
                visibleDevices = visibleAllDevices,
                snapshot = overviewSnapshot,
                onClick = onOverviewClicked
            )
        } else {
            null
        }

        val itemBudget = if (overviewRow != null && maxGridItems != Int.MAX_VALUE) {
            (maxGridItems - 1).coerceAtLeast(1)
        } else {
            maxGridItems
        }

        val allLocks = devices.filter { !it.isLight }
        val allLights = devices.filter { it.isLight }
        val (locksCount, lightsCount, flowsCount) = allocateHomeBudget(
            locksCount = allLocks.size,
            lightsCount = allLights.size,
            flowsCount = homeFlows.size,
            maxItems = itemBudget
        )

        val locks = allLocks.take(locksCount)
        val lights = allLights.take(lightsCount)
        val visibleFlows = homeFlows.take(flowsCount)

        if (overviewRow != null) {
            templateBuilder.addSection(
                RowSection.Builder()
                    .addItem(overviewRow)
                    .build()
            )
        }

        if (locks.isEmpty() && lights.isEmpty() && visibleFlows.isEmpty()) {
            if (overviewRow == null) {
                val msg = if (isDashboard) carContext.getString(R.string.main_no_dashboard_devices)
                          else carContext.getString(R.string.main_no_favorites)
                templateBuilder.addSection(
                    GridSection.Builder()
                        .setNoItemsMessage(msg)
                        .build()
                )
            }
            return templateBuilder.build()
        }

        val locksTitle = buildString {
            append(carContext.getString(R.string.home_section_locks))
            val openCount = locks.count { it.isActive }
            if (openCount > 0) append(" ($openCount)")
        }
        if (locks.isNotEmpty()) {
            val locksSection = GridSection.Builder()
                .setTitle(locksTitle)
                .setItemSize(GridSection.ITEM_SIZE_LARGE)
            locks.forEach { device ->
                locksSection.addItem(_buildDeviceGridItem(device))
            }
            templateBuilder.addSection(locksSection.build())
        }

        val lightsTitle = buildString {
            append(carContext.getString(R.string.home_section_lights))
            val onCount = lights.count { it.isActive }
            if (onCount > 0) append(" ($onCount)")
        }
        if (lights.isNotEmpty()) {
            val lightsSection = GridSection.Builder()
                .setTitle(lightsTitle)
                .setItemSize(GridSection.ITEM_SIZE_LARGE)
            lights.forEach { device ->
                lightsSection.addItem(_buildDeviceGridItem(device))
            }
            templateBuilder.addSection(lightsSection.build())
        }

        if (visibleFlows.isNotEmpty()) {
            val flowsSection = RowSection.Builder()
                .setTitle(carContext.getString(R.string.home_section_flows))
            visibleFlows.forEach { flow ->
                flowsSection.addItem(
                    _buildFlowRow(
                        flow = flow,
                        isTriggering = (triggeringFlowId == flow.id),
                        onTriggerRequested = onTriggerFlowRequested
                    )
                )
            }
            templateBuilder.addSection(flowsSection.build())
        }

        return templateBuilder.build()
    }

    /**
     * Fallback builder using a flat [GridTemplate] for Car App API Level <= 7 hosts.
     * Renders items in a single flat grid with deterministic ordering for both Favorites
     * and Dashboard sources: Locks (if any) -> Lights (if any) -> Flows (if any).
     *
     * Private method.
     *
     * @private
     * @param devices The list of Home devices to display.
     * @param isDashboard Whether the source is a custom dashboard (`true`) or favorites (`false`).
     * @param homeFlows Optional list of Home flows to append after lights.
     * @param triggeringFlowId UUID of the flow currently executing, or `null`.
     * @param onTriggerFlowRequested Callback invoked when the user taps a flow tile.
     * @return [GridTemplate] containing the flat grid of devices and flows.
     * @example
     * val template = _buildLegacyHomeGridTemplate(devices, false, homeFlows, null) { trigger(it) }
     */
    private fun _buildLegacyHomeGridTemplate(
        devices: List<HomeyDevice>,
        isDashboard: Boolean,
        homeFlows: List<FlowDto>,
        triggeringFlowId: String?,
        onTriggerFlowRequested: (FlowDto) -> Unit
    ): Template {
        val itemBuilder = ItemList.Builder()

        val maxGridItems = try {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)
        } catch (e: Exception) {
            Int.MAX_VALUE
        }

        val allLocks = devices.filter { !it.isLight }
        val allLights = devices.filter { it.isLight }
        val (locksCount, lightsCount, flowsCount) = allocateHomeBudget(
            locksCount = allLocks.size,
            lightsCount = allLights.size,
            flowsCount = homeFlows.size,
            maxItems = maxGridItems
        )

        val displayLocks = allLocks.take(locksCount)
        val displayLights = allLights.take(lightsCount)
        val displayFlows = homeFlows.take(flowsCount)

        if (displayLocks.isEmpty() && displayLights.isEmpty() && displayFlows.isEmpty()) {
            val msg = if (isDashboard) carContext.getString(R.string.main_no_dashboard_devices)
                      else carContext.getString(R.string.main_no_favorites)
            itemBuilder.setNoItemsMessage(msg)
        } else {
            displayLocks.forEach { device ->
                itemBuilder.addItem(_buildDeviceGridItem(device))
            }
            displayLights.forEach { device ->
                itemBuilder.addItem(_buildDeviceGridItem(device))
            }
            displayFlows.forEach { flow ->
                itemBuilder.addItem(
                    _buildFlowGridItem(
                        flow = flow,
                        isTriggering = (triggeringFlowId == flow.id),
                        onTriggerRequested = onTriggerFlowRequested
                    )
                )
            }
        }

        return GridTemplate.Builder()
            .setSingleList(itemBuilder.build())
            .build()
    }

    /**
     * Constructs a compact Home Overview [Row] honoring all Companion App visibility toggles
     * (indoor/outdoor temperatures, presence, global locks & lights status, and up to 2 custom devices).
     * Uses the clean Home icon without an alert dot to avoid ambiguous states with custom sensors.
     *
     * Private method.
     *
     * @private
     * @param visibleDevices All visible devices across the whole house.
     * @param snapshot Aggregated [HomeOverviewSnapshot] containing config and live values.
     * @param onClick Optional click callback (e.g. jump to the Devices tab).
     * @return Compact [Row], or `null` when every metric is disabled or unavailable.
     * @example
     * val row = _buildCompactHomeOverviewRow(allDevices, snapshot) { switchToDevices() }
     */
    private fun _buildCompactHomeOverviewRow(
        visibleDevices: List<HomeyDevice>,
        snapshot: HomeOverviewSnapshot,
        onClick: (() -> Unit)?
    ): Row? {
        val cfg = snapshot.config

        val titleParts = mutableListOf<String>()
        if (cfg.showIndoorTemp && snapshot.avgIndoorTemperature != null) {
            val formatted = String.format(Locale.getDefault(), "%.1f°C", snapshot.avgIndoorTemperature)
            titleParts.add(carContext.getString(R.string.home_overview_temp_indoor, formatted))
        }
        if (cfg.showOutdoorTemp && snapshot.avgOutdoorTemperature != null) {
            val formatted = String.format(Locale.getDefault(), "%.1f°C", snapshot.avgOutdoorTemperature)
            titleParts.add(carContext.getString(R.string.home_overview_temp_outdoor, formatted))
        }

        val statusParts = mutableListOf<String>()
        if (cfg.showLocksStatus && visibleDevices.isNotEmpty()) {
            val openBarriersCount = visibleDevices.count { !it.isLight && it.isActive }
            statusParts.add(
                when (openBarriersCount) {
                    1 -> carContext.getString(R.string.home_overview_open_single)
                    in 2..Int.MAX_VALUE -> carContext.getString(R.string.home_overview_open_count, openBarriersCount)
                    else -> carContext.getString(R.string.home_overview_all_secure)
                }
            )
        }
        if (cfg.showLightsStatus && visibleDevices.isNotEmpty()) {
            val activeLightsCount = visibleDevices.count { it.isLight && it.isActive }
            statusParts.add(
                when (activeLightsCount) {
                    1 -> carContext.getString(R.string.home_overview_lights_on_single)
                    in 2..Int.MAX_VALUE -> carContext.getString(R.string.home_overview_lights_on_count, activeLightsCount)
                    else -> carContext.getString(R.string.home_overview_lights_off)
                }
            )
        }
        if (cfg.showPresence && snapshot.presentUsersCount != null) {
            val presenceText = when (snapshot.presentUsersCount) {
                0 -> carContext.getString(R.string.overview_presence_empty)
                1 -> carContext.getString(R.string.overview_presence_single)
                else -> carContext.getString(R.string.overview_presence_count, snapshot.presentUsersCount)
            }
            statusParts.add(presenceText)
        }

        val customParts = snapshot.customReadings.take(2).map { "${it.label}: ${it.formattedValue}" }

        if (titleParts.isEmpty() && statusParts.isEmpty() && customParts.isEmpty()) {
            return null
        }

        val rowTitle = if (titleParts.isNotEmpty()) {
            titleParts.joinToString(" · ")
        } else {
            carContext.getString(R.string.home_overview_title)
        }

        val rowBuilder = Row.Builder()
            .setTitle(rowTitle)
            .setImage(iconManager.getHomeOverviewIcon(hasAlert = false), Row.IMAGE_TYPE_LARGE)

        if (statusParts.isNotEmpty()) {
            rowBuilder.addText(statusParts.joinToString(" · "))
        }
        if (customParts.isNotEmpty()) {
            rowBuilder.addText(customParts.joinToString(" · "))
        }

        if (onClick != null) {
            rowBuilder.setOnClickListener { onClick() }
        }

        return rowBuilder.build()
    }

    /**
     * Builds an enriched room header title incorporating safe Unicode En-Space indentation (`\u2002`),
     * the active zone presence indicator (` ●`), and room average temperature if available.
     *
     * Private method.
     *
     * @private
     * @param zoneName The room or zone name.
     * @param zoneDevices The devices belonging to this room.
     * @param avgTemp The average temperature of the room in Celsius, if available.
     * @return [CharSequence] formatted text for section display.
     */
    private fun _buildZoneHeaderTitle(
        zoneName: String,
        zoneDevices: List<HomeyDevice>,
        avgTemp: Double?
    ): CharSequence {
        val isZoneActive = zoneDevices.any { it.isZoneActive }
        val prefix = "\u2002"
        val name = zoneName.uppercase()
        val presence = if (isZoneActive) " ●" else ""
        val tempText = if (avgTemp != null) {
            " (" + String.format(Locale.getDefault(), "%.1f°C", avgTemp) + ")"
        } else ""

        return prefix + name + presence + tempText
    }

    private fun _buildDeviceGridItem(device: HomeyDevice): GridItem {
        return GridItem.Builder()
            .setTitle(device.name)
            .setText(_getStateLabel(device))
            .setImage(iconManager.getIcon(device, showBadge = true))
            .setOnClickListener { onToggleRequested(device) }
            .build()
    }

    /**
     * Builds a [GridItem] representation for a triggerable Homey Flow on the legacy
     * flat [GridTemplate] (Car App API Level <= 7), styled with the same rounded white card
     * background as device tiles.
     *
     * Private method.
     *
     * @private
     * @param flow The Homey flow data transfer object.
     * @param isTriggering Whether this flow is currently awaiting dispatch confirmation.
     * @param onTriggerRequested Callback invoked when the driver taps the tile.
     * @return [GridItem] ready to be appended to the legacy Home grid.
     * @example
     * val item = _buildFlowGridItem(flow, isTriggering = false) { target -> _triggerFlow(target) }
     */
    private fun _buildFlowGridItem(
        flow: FlowDto,
        isTriggering: Boolean,
        onTriggerRequested: (FlowDto) -> Unit
    ): GridItem {
        val subtitle = if (isTriggering) {
            carContext.getString(R.string.flows_running)
        } else {
            carContext.getString(R.string.home_flow_grid_subtitle)
        }

        val itemBuilder = GridItem.Builder()
            .setTitle(flow.name)
            .setText(subtitle)
            .setImage(iconManager.getFlowCardIcon(flow.isAdvanced))

        if (!isTriggering) {
            itemBuilder.setOnClickListener { onTriggerRequested(flow) }
        }

        return itemBuilder.build()
    }

    private fun _buildDeviceRow(device: HomeyDevice): Row {
        return Row.Builder()
            .setTitle(device.name)
            .addText(_getStateLabel(device))
            .setImage(iconManager.getIcon(device, showBadge = true), Row.IMAGE_TYPE_LARGE)
            .setOnClickListener { onToggleRequested(device) }
            .build()
    }

    private fun _getStateLabel(device: HomeyDevice): String {
        return when {
            !device.isAvailable -> carContext.getString(R.string.device_state_unavailable)
            device.isLight -> if (device.isActive) carContext.getString(R.string.device_state_on) else carContext.getString(R.string.device_state_off)
            else -> if (device.isActive) carContext.getString(R.string.device_state_open) else carContext.getString(R.string.device_state_closed)
        }
    }

    /**
     * Builds an AAOS Row representation for a single triggerable Homey Flow.
     *
     * Private method.
     * Displays a play action icon, the flow name, and shows a transient execution
     * indicator if the flow is currently awaiting server dispatch confirmation.
     *
     * @param flow The Homey flow data transfer object.
     * @param isTriggering True if this flow is currently awaiting dispatch confirmation.
     * @param onTriggerRequested Callback invoked when the user clicks the row.
     * @return [Row] ready to be added to the flow sectioned item list.
     * @example
     * val row = _buildFlowRow(flow, isTriggering = false) { flow -> onTrigger(flow) }
     */
    private fun _buildFlowRow(
        flow: FlowDto,
        isTriggering: Boolean,
        onTriggerRequested: (FlowDto) -> Unit
    ): Row {
        val iconRes = if (flow.isAdvanced) {
            R.drawable.ic_flow_advanced
        } else {
            R.drawable.ic_flow_standard
        }

        val rowBuilder = Row.Builder()
            .setTitle(flow.name)
            .setImage(
                CarIcon.Builder(
                    IconCompat.createWithResource(carContext, iconRes)
                ).build(),
                Row.IMAGE_TYPE_ICON
            )

        if (isTriggering) {
            rowBuilder.addText(carContext.getString(R.string.flows_running))
        } else {
            rowBuilder.setOnClickListener {
                onTriggerRequested(flow)
            }
        }

        return rowBuilder.build()
    }
}

