package com.dimapp.android.homeyautomotive.repository.models

import android.content.Context
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.api.HomeOverviewConfigDto
import com.dimapp.android.homeyautomotive.api.models.CapabilityDto
import java.util.Locale

/**
 * Formatted live reading for a custom device slot displayed inside the Home Overview row and detail screen.
 *
 * Public data class.
 *
 * @property label Short display label (custom user label or device name fallback).
 * @property formattedValue Human-readable live capability value.
 * @property deviceId Source Homey device UUID used to match configured slots stably.
 * @property capabilityId Source Homey capability identifier.
 */
data class HomeOverviewCustomReading(
    val label: String,
    val formattedValue: String,
    val deviceId: String = "",
    val capabilityId: String = ""
)

/**
 * Aggregated snapshot passed to [com.dimapp.android.homeyautomotive.screens.helpers.MainTabRenderer]
 * and [com.dimapp.android.homeyautomotive.screens.HomeOverviewDetailScreen]
 * to render the customizable Home Overview consistently across Home (API 8+), Devices (API <= 7),
 * and the overview detail screen.
 *
 * Public data class.
 *
 * @property config Effective overview configuration (or defaults if companion app is older).
 * @property avgIndoorTemperature Computed indoor average temperature in Celsius, or `null`.
 * @property avgOutdoorTemperature Computed outdoor average temperature in Celsius, or `null`.
 * @property avgIndoorHumidity Computed indoor average relative humidity percentage, or `null`.
 * @property avgOutdoorHumidity Computed outdoor average relative humidity percentage, or `null`.
 * @property presentUsersCount Number of users currently marked present on the hub, or `null`.
 * @property presentUsersNames Alphabetically sorted first names of present users, or `null` if unavailable (e.g. older companion app).
 * @property customReadings Live readings for configured custom devices (up to 2).
 */
data class HomeOverviewSnapshot(
    val config: HomeOverviewConfigDto = HomeOverviewConfigDto(),
    val avgIndoorTemperature: Double? = null,
    val avgOutdoorTemperature: Double? = null,
    val avgIndoorHumidity: Double? = null,
    val avgOutdoorHumidity: Double? = null,
    val presentUsersCount: Int? = null,
    val presentUsersNames: List<String>? = null,
    val customReadings: List<HomeOverviewCustomReading> = emptyList()
)

/**
 * Utility formatting Homey capability values for compact automotive display inside the Home Overview row.
 *
 * Public object.
 */
object HomeOverviewFormatter {

    /**
     * Resolves a localized string from a Homey value that may be either a plain [String]
     * or a `Map<String, String>` keyed by language code (`"it"`, `"en"`).
     *
     * Private method.
     *
     * @private
     * @param raw Raw JSON-deserialized field.
     * @param languageCode Two-letter active locale language code (e.g. `"it"` or `"en"`).
     * @return Resolved non-blank string, or `null` if unavailable.
     */
    private fun _resolveLocalizedField(raw: Any?, languageCode: String): String? {
        if (raw is String) return raw.takeIf { it.isNotBlank() }
        if (raw is Map<*, *>) {
            val exact = raw[languageCode] as? String
            if (!exact.isNullOrBlank()) return exact
            val en = raw["en"] as? String
            if (!en.isNullOrBlank()) return en
            val it = raw["it"] as? String
            if (!it.isNullOrBlank()) return it
            return raw.values.firstOrNull { it is String && it.isNotBlank() } as? String
        }
        return null
    }

    /**
     * Formats a Homey capability object into a concise human-readable string using localized
     * enum labels from the driver when available, smart boolean labels, and numeric units.
     *
     * Public method.
     *
     * @param context Android context for localized fallback strings.
     * @param capabilityId Homey capability identifier (e.g. `"homealarm_state"`, `"measure_power"`).
     * @param capability The [CapabilityDto] fetched from Homey.
     * @return Concise formatted value string, or `null` if value is missing.
     * @example
     * val text = HomeOverviewFormatter.formatCapabilityValue(context, "measure_power", capDto)
     */
    fun formatCapabilityValue(
        context: Context,
        capabilityId: String,
        capability: CapabilityDto?
    ): String? {
        val rawValue = capability?.value ?: return null
        val lang = Locale.getDefault().language.lowercase(Locale.ROOT)
        val normalizedId = capabilityId.lowercase(Locale.ROOT)

        return when (rawValue) {
            is Boolean -> _formatBoolean(context, normalizedId, rawValue)
            is Number -> _formatNumber(rawValue.toDouble(), _resolveLocalizedField(capability.units, lang))
            is String -> {
                val enumTitle = capability.values
                    ?.firstOrNull { it.id == rawValue }
                    ?.let { _resolveLocalizedField(it.title, lang) }
                enumTitle ?: _formatKnownEnumFallback(context, normalizedId, rawValue)
            }
            else -> rawValue.toString()
        }
    }

    /**
     * Formats a boolean capability value using domain-appropriate localized labels.
     *
     * Private method.
     */
    private fun _formatBoolean(context: Context, capId: String, value: Boolean): String {
        return when {
            capId == "locked" -> {
                if (value) context.getString(R.string.overview_val_locked)
                else context.getString(R.string.overview_val_unlocked)
            }
            capId == "garagedoor_closed" -> {
                if (value) context.getString(R.string.device_state_closed)
                else context.getString(R.string.device_state_open)
            }
            capId == "alarm_contact" -> {
                if (value) context.getString(R.string.device_state_open)
                else context.getString(R.string.device_state_closed)
            }
            capId.startsWith("alarm_") -> {
                if (value) context.getString(R.string.overview_val_alarm_active)
                else context.getString(R.string.overview_val_ok)
            }
            else -> {
                if (value) context.getString(R.string.device_state_on)
                else context.getString(R.string.device_state_off)
            }
        }
    }

    /**
     * Formats a numeric capability value with optional units and sensible decimal precision.
     *
     * Private method.
     */
    private fun _formatNumber(value: Double, units: String?): String {
        if (value.isNaN() || value.isInfinite()) return "-"
        val cleanUnits = units?.trim().orEmpty()
        val formattedNumber = if (value % 1.0 == 0.0) {
            String.format(Locale.getDefault(), "%.0f", value)
        } else {
            String.format(Locale.getDefault(), "%.1f", value)
        }
        return if (cleanUnits.isEmpty()) {
            formattedNumber
        } else if (cleanUnits == "%" || cleanUnits == "°C" || cleanUnits == "°F") {
            "$formattedNumber$cleanUnits"
        } else {
            "$formattedNumber $cleanUnits"
        }
    }

    /**
     * Provides localized fallback labels for common Homey enum capability values
     * (such as `homealarm_state` when driver enum metadata is absent).
     *
     * Private method.
     */
    private fun _formatKnownEnumFallback(context: Context, capId: String, rawValue: String): String {
        val normVal = rawValue.lowercase(Locale.ROOT)
        if (capId == "homealarm_state") {
            return when (normVal) {
                "armed" -> context.getString(R.string.overview_val_armed)
                "disarmed" -> context.getString(R.string.overview_val_disarmed)
                "partially_armed" -> context.getString(R.string.overview_val_partially_armed)
                else -> rawValue
            }
        }
        return rawValue.replace('_', ' ').replaceFirstChar {
            if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString()
        }
    }

    /**
     * Formats a single climate detail line combining optional average temperature and
     * average relative humidity (e.g. `"Int. 19.7°C · Umidità 54%"`).
     *
     * Public method.
     *
     * @param prefix Localized environment prefix (e.g. `"Int. %s"` or `"Est. %s"`).
     * @param tempCelsius Average temperature in degrees Celsius, or `null`.
     * @param humidityPercent Average relative humidity in percent, or `null`.
     * @param humidityFormat Localized humidity format string containing `%s` (e.g. `"Humidity %s"`).
     * @param locale Locale used for decimal formatting.
     * @return Formatted line string, or `null` when both readings are absent.
     * @example
     * val line = HomeOverviewFormatter.formatClimateDetailLine("Int. %s", 19.7, 54.2, "Humidity %s")
     */
    fun formatClimateDetailLine(
        prefix: String,
        tempCelsius: Double?,
        humidityPercent: Double?,
        humidityFormat: String,
        locale: Locale = Locale.getDefault()
    ): String? {
        val parts = mutableListOf<String>()
        if (tempCelsius != null && !tempCelsius.isNaN() && !tempCelsius.isInfinite()) {
            val formattedTemp = String.format(locale, "%.1f°C", tempCelsius)
            parts.add(String.format(locale, prefix, formattedTemp))
        }
        if (humidityPercent != null && !humidityPercent.isNaN() && !humidityPercent.isInfinite()) {
            val formattedHum = String.format(locale, "%.0f%%", humidityPercent)
            val humLabel = String.format(locale, humidityFormat, formattedHum)
            if (parts.isEmpty()) {
                parts.add(String.format(locale, prefix, humLabel))
            } else {
                parts.add(humLabel)
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }

    /**
     * Returns an alphabetically sorted list of active visible device names matching the given category.
     *
     * Public method.
     *
     * @param devices All devices across the home.
     * @param isLight `true` to select lights currently on; `false` to select locks/barriers currently open.
     * @return Alphabetically sorted list of active visible device names.
     * @example
     * val openBarriers = HomeOverviewFormatter.getActiveDeviceNames(devices, isLight = false)
     */
    fun getActiveDeviceNames(devices: List<HomeyDevice>, isLight: Boolean): List<String> {
        return devices
            .filter { !it.isHidden && !it.isGroupMember && it.isLight == isLight && it.isActive }
            .map { it.name.trim() }
            .filter { it.isNotEmpty() }
            .sortedBy { it.lowercase(Locale.getDefault()) }
    }

    /**
     * Formats household presence detail text preferring first names when exposed by the companion app,
     * falling back safely to the aggregate count for older companion app versions.
     *
     * Public method.
     *
     * @param names Optional list of present users' first names from `GET /overview`.
     * @param count Optional aggregate count of present users.
     * @param emptyLabel Localized string when nobody is home.
     * @param singleCountLabel Localized string when exactly 1 user is home (count fallback).
     * @param multiCountFormat Localized format string containing `%d` (count fallback).
     * @return Display text, or `null` when presence data is completely unavailable.
     * @example
     * val text = HomeOverviewFormatter.formatPresenceDetail(listOf("Loretta", "Simone"), 2, "Nobody home", "1 at home", "%d at home")
     */
    fun formatPresenceDetail(
        names: List<String>?,
        count: Int?,
        emptyLabel: String,
        singleCountLabel: String,
        multiCountFormat: String
    ): String? {
        if (names != null) {
            val cleaned = names.map { it.trim() }.filter { it.isNotEmpty() }
            return if (cleaned.isEmpty()) emptyLabel else cleaned.joinToString(", ")
        }
        if (count != null) {
            return when {
                count <= 0 -> emptyLabel
                count == 1 -> singleCountLabel
                else -> String.format(Locale.getDefault(), multiCountFormat, count)
            }
        }
        return null
    }
}
