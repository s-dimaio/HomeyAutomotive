package com.dimapp.android.homeyautomotive.api.models

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName

/**
 * DTO for a single Dashboard returned by the Homey AAOS Companion App.
 *
 * Current endpoint: `app/com.dimapp.aaos/dashboards`
 * This structure mirrors the Companion App Dashboard schema but is populated with custom data
 * from the companion app settings.
 *
 * Public data class.
 *
 * @property id Unique dashboard UUID.
 * @property name Human-readable dashboard name.
 * @property columns Ordered list of column containers, each holding widgets.
 */
@Keep
data class DashboardDto(
    @SerializedName("id")      val id: String,
    @SerializedName("name")    val name: String? = null,
    @SerializedName("columns") val columns: List<DashboardColumnDto> = emptyList()
)

/**
 * DTO for a column inside a [DashboardDto].
 *
 * Public data class.
 *
 * @property id Unique column UUID.
 * @property widgets Ordered list of widget items inside this column.
 */
@Keep
data class DashboardColumnDto(
    @SerializedName("id")      val id: String,
    @SerializedName("widgets") val widgets: List<DashboardWidgetDto> = emptyList()
)

/**
 * DTO for a single widget inside a [DashboardColumnDto].
 *
 * - "Dispositivi Preferiti" (always first): filters by [HomeyDevice.isFavorite].
 * - One row for each Virtual Dashboard found via the Companion App API.
 *
 * @property id Unique widget UUID.
 * @property type Widget type identifier (e.g. `"devices_custom"`, `"flows_custom"`).
 * @property data Widget data payload containing device IDs and/or flow IDs.
 */
@Keep
data class DashboardWidgetDto(
    @SerializedName("id")   val id: String,
    @SerializedName("type") val type: String?,
    @SerializedName("data") val data: DashboardWidgetDataDto?
)

/**
 * DTO for the `data` block of `"devices_custom"` or `"flows_custom"` widgets.
 *
 * Public data class.
 *
 * @property deviceIds List of Homey device UUIDs explicitly added to this widget.
 * @property flowIds List of Homey flow UUIDs explicitly added to this widget.
 */
@Keep
data class DashboardWidgetDataDto(
    @SerializedName("deviceIds") val deviceIds: List<String> = emptyList(),
    @SerializedName("flowIds")   val flowIds: List<String> = emptyList()
)
