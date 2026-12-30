package com.dimapp.android.homeyautomotive.screens

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.Header
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.core.DependencyManager
import com.dimapp.android.homeyautomotive.storage.HomeSource
import com.dimapp.android.homeyautomotive.storage.TokenStorage

/**
 * Screen for selecting the data source of the Home tab.
 *
 * Accessible only from [SettingsScreen] (never directly from the main tab bar).
 * Presents two options in a [ListTemplate]:
 * - Favorite Devices (filters by `HomeyDevice.isFavorite`).
 * - Dashboard Devices (virtual dashboard configured in the Companion App).
 *
 * Selecting any row immediately persists the choice via [TokenStorage] and pops back
 * to [SettingsScreen], showing a confirmation toast.
 *
 * @public
 * @param carContext The [CarContext] provided by the Car App framework.
 * @example
 * ```kotlin
 * screenManager.push(HomeSourceSelectionScreen(carContext))
 * ```
 */
class HomeSourceSelectionScreen(carContext: CarContext) : Screen(carContext) {

    private val storage = DependencyManager.getTokenStorage(carContext)

    // The Dashboard ID is fixed as we use the Virtual Dashboard from the Companion App
    private val VIRTUAL_DASHBOARD_ID = "virtual-aaos-home"

    /**
     * Builds the [ListTemplate] offering Favorite Devices or Virtual Dashboard.
     *
     * @public
     * @return [ListTemplate] with selectable Home source rows.
     * @example
     * ```kotlin
     * val template = screen.onGetTemplate()
     * ```
     */
    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
        val currentSource = storage.getHomeSource()
        val currentDashboardId = storage.getHomeDashboardId()

        // 1. Row: Favorite Devices
        val isFavSelected = currentSource == HomeSource.FAVORITES
        val favRowBuilder = Row.Builder()
            .setTitle(carContext.getString(R.string.source_favorites_title))
        
        if (isFavSelected) {
            favRowBuilder.addText(carContext.getString(R.string.source_selected_label))
        }

        listBuilder.addItem(
            favRowBuilder
                .setOnClickListener { _selectFavorites() }
                .build()
        )

        // 2. Row: Dashboard (Virtual)
        val isDashSelected = currentSource == HomeSource.DASHBOARD && currentDashboardId == VIRTUAL_DASHBOARD_ID
        val dashRowBuilder = Row.Builder()
            .setTitle(carContext.getString(R.string.source_dashboard_title))
        
        if (isDashSelected) {
            dashRowBuilder.addText(carContext.getString(R.string.source_selected_label))
        }

        listBuilder.addItem(
            dashRowBuilder
                .setOnClickListener { _selectDashboard() }
                .build()
        )

        return ListTemplate.Builder()
            .setHeader(
                Header.Builder()
                    .setTitle(carContext.getString(R.string.source_header_title))
                    .setStartHeaderAction(Action.BACK)
                    .build()
            )
            .setSingleList(listBuilder.build())
            .build()
    }

    // ── Private Methods ────────────────────────────────────────────────────────────

    /**
     * Persists [HomeSource.FAVORITES] as the active Home tab source and pops back.
     *
     * @private
     * @example
     * ```kotlin
     * _selectFavorites()
     * ```
     */
    private fun _selectFavorites() {
        storage.saveHomeSource(HomeSource.FAVORITES)
        CarToast.makeText(carContext, carContext.getString(R.string.source_toast_favorites), CarToast.LENGTH_SHORT).show()
        screenManager.pop()
    }

    /**
     * Persists [HomeSource.DASHBOARD] with the virtual dashboard ID and pops back.
     *
     * @private
     * @example
     * ```kotlin
     * _selectDashboard()
     * ```
     */
    private fun _selectDashboard() {
        storage.saveHomeSource(HomeSource.DASHBOARD)
        storage.saveHomeDashboardId(VIRTUAL_DASHBOARD_ID)
        CarToast.makeText(carContext, carContext.getString(R.string.source_toast_dashboard, carContext.getString(R.string.source_dashboard_title)), CarToast.LENGTH_SHORT).show()
        screenManager.pop()
    }
}
