package com.dimapp.android.homeyautomotive.repository.models

import android.content.Context
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.api.HomeOverviewConfigDto
import com.dimapp.android.homeyautomotive.api.models.CapabilityDto
import java.util.Locale

/**
 * Formatted live reading for a custom device slot displayed inside the Home Overview row.
 *
 * Public data class.
 *
 * @property label Short display label (custom user label or device name fallback).
 * @property formattedValue Human-readable live capability value.
 */
data class HomeOverviewCustomReading(
    val label: String,
    val formattedValue: String
)

/**
 * Aggregated snapshot passed to [com.dimapp.android.homeyautomotive.screens.helpers.MainTabRenderer]
 * to render the customizable Home Overview row consistently across Home (API 8+) and Devices (API <= 7).
 *
 * Public data class.
 *
 * @property config Effective overview configuration (or defaults if companion app is older).
 * @property avgIndoorTemperature Computed indoor average temperature in Celsius, or `null`.
 * @property avgOutdoorTemperature Computed outdoor average temperature in Celsius, or `null`.
 * @property presentUsersCount Number of users currently marked present on the hub, or `null`.
 * @property customReadings Live readings for configured custom devices (up to 2).
 */
data class HomeOverviewSnapshot(
    val config: HomeOverviewConfigDto = HomeOverviewConfigDto(),
    val avgIndoorTemperature: Double? = null,
    val avgOutdoorTemperature: Double? = null,
    val presentUsersCount: Int? = null,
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
}
