package com.dimapp.android.homeyautomotive

import com.dimapp.android.homeyautomotive.api.HomeOverviewConfigDto
import com.dimapp.android.homeyautomotive.api.models.CapabilityDto
import com.dimapp.android.homeyautomotive.repository.models.HomeOverviewFormatter
import com.dimapp.android.homeyautomotive.repository.models.HomeyDevice
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Unit tests verifying Home Overview DTO parsing and safe defaults.
 */
class HomeOverviewLogicTest {

    private val gson = Gson()

    @Test
    fun `HomeOverviewConfigDto parses full configuration with custom devices`() {
        val json = """
            {
              "showIndoorTemp": true,
              "showOutdoorTemp": false,
              "showLocksStatus": true,
              "showLightsStatus": false,
              "showPresence": true,
              "customDevices": [
                { "deviceId": "alarm-1", "capabilityId": "homealarm_state", "label": "Allarme" },
                { "deviceId": "meter-1", "capabilityId": "measure_power", "label": "Consumo" }
              ]
            }
        """.trimIndent()

        val dto = gson.fromJson(json, HomeOverviewConfigDto::class.java)
        assertTrue(dto.showIndoorTemp)
        assertFalse(dto.showOutdoorTemp)
        assertTrue(dto.showLocksStatus)
        assertFalse(dto.showLightsStatus)
        assertTrue(dto.showPresence)
        assertEquals(2, dto.customDevices.size)
        assertEquals("homealarm_state", dto.customDevices[0].capabilityId)
        assertEquals("Allarme", dto.customDevices[0].label)
    }

    @Test
    fun `HomeOverviewConfigDto defaults preserve backward compatible behavior`() {
        val defaults = HomeOverviewConfigDto()
        assertTrue(defaults.showIndoorTemp)
        assertTrue(defaults.showOutdoorTemp)
        assertTrue(defaults.showLocksStatus)
        assertTrue(defaults.showLightsStatus)
        assertFalse(defaults.showPresence)
        assertTrue(defaults.customDevices.isEmpty())
    }

    @Test
    fun `CapabilityDto parses localized units and enum values`() {
        val json = """
            {
              "value": "armed",
              "type": "enum",
              "title": { "en": "Alarm state", "it": "Stato allarme" },
              "setable": true,
              "units": "W",
              "values": [
                { "id": "armed", "title": { "en": "Armed", "it": "Inserito" } },
                { "id": "disarmed", "title": { "en": "Disarmed", "it": "Disinserito" } }
              ]
            }
        """.trimIndent()

        val cap = gson.fromJson(json, CapabilityDto::class.java)
        assertEquals("armed", cap.value)
        assertEquals("W", cap.units)
        assertEquals(2, cap.values?.size)
        assertEquals("armed", cap.values?.get(0)?.id)
    }

    @Test
    fun `HomeOverviewConfigDto parses presentUsersNames and defaults to null when omitted`() {
        val withNames = gson.fromJson(
            """{ "showPresence": true, "presentUsersCount": 2, "presentUsersNames": ["Loretta", "Simone"] }""",
            HomeOverviewConfigDto::class.java
        )
        assertEquals(2, withNames.presentUsersCount)
        assertEquals(listOf("Loretta", "Simone"), withNames.presentUsersNames)

        val legacy = gson.fromJson(
            """{ "showPresence": true, "presentUsersCount": 1 }""",
            HomeOverviewConfigDto::class.java
        )
        assertEquals(1, legacy.presentUsersCount)
        assertNull(legacy.presentUsersNames)
    }

    @Test
    fun `formatClimateDetailLine combines temperature and humidity cleanly`() {
        val both = HomeOverviewFormatter.formatClimateDetailLine(
            prefix = "Int. %s",
            tempCelsius = 19.74,
            humidityPercent = 54.6,
            humidityFormat = "Humidity %s",
            locale = Locale.US
        )
        assertEquals("Int. 19.7°C · Humidity 55%", both)

        val tempOnly = HomeOverviewFormatter.formatClimateDetailLine(
            prefix = "Ext. %s",
            tempCelsius = 18.0,
            humidityPercent = null,
            humidityFormat = "Humidity %s",
            locale = Locale.US
        )
        assertEquals("Ext. 18.0°C", tempOnly)

        val humOnly = HomeOverviewFormatter.formatClimateDetailLine(
            prefix = "Int. %s",
            tempCelsius = null,
            humidityPercent = 60.0,
            humidityFormat = "Humidity %s",
            locale = Locale.US
        )
        assertEquals("Int. Humidity 60%", humOnly)

        assertNull(
            HomeOverviewFormatter.formatClimateDetailLine("Int. %s", null, null, "Humidity %s", Locale.US)
        )
    }

    @Test
    fun `getActiveDeviceNames filters hidden grouped and inactive devices sorted alphabetically`() {
        val devices = listOf(
            _device("1", "Luce Sala", isLight = true, isActive = true),
            _device("2", "Luce Cucina", isLight = true, isActive = true),
            _device("3", "Luce Ingresso", isLight = true, isActive = false),
            _device("4", "Luce Nascosta", isLight = true, isActive = true, isHidden = true),
            _device("5", "Luce Gruppo", isLight = true, isActive = true, isGroupMember = true),
            _device("6", "Garage", isLight = false, isActive = true),
            _device("7", "Cancello Auto", isLight = false, isActive = true),
            _device("8", "Porta", isLight = false, isActive = false)
        )

        assertEquals(listOf("Luce Cucina", "Luce Sala"), HomeOverviewFormatter.getActiveDeviceNames(devices, isLight = true))
        assertEquals(listOf("Cancello Auto", "Garage"), HomeOverviewFormatter.getActiveDeviceNames(devices, isLight = false))
    }

    @Test
    fun `formatPresenceDetail prefers first names and falls back to count`() {
        assertEquals(
            "Loretta, Simone",
            HomeOverviewFormatter.formatPresenceDetail(listOf("Loretta", "Simone"), 2, "Nobody home", "1 at home", "%d at home")
        )
        assertEquals(
            "Nobody home",
            HomeOverviewFormatter.formatPresenceDetail(emptyList(), 0, "Nobody home", "1 at home", "%d at home")
        )
        assertEquals(
            "1 at home",
            HomeOverviewFormatter.formatPresenceDetail(null, 1, "Nobody home", "1 at home", "%d at home")
        )
        assertEquals(
            "2 at home",
            HomeOverviewFormatter.formatPresenceDetail(null, 2, "Nobody home", "1 at home", "%d at home")
        )
        assertNull(
            HomeOverviewFormatter.formatPresenceDetail(null, null, "Nobody home", "1 at home", "%d at home")
        )
    }

    private fun _device(
        id: String,
        name: String,
        isLight: Boolean,
        isActive: Boolean,
        isHidden: Boolean = false,
        isGroupMember: Boolean = false
    ) = HomeyDevice(
        id = id,
        name = name,
        zoneName = "Zone",
        isActive = isActive,
        isAvailable = true,
        primaryCapability = if (isLight) "onoff" else "locked",
        deviceClass = if (isLight) "light" else "lock",
        iconUrl = null,
        isFavorite = false,
        isLight = isLight,
        isHidden = isHidden,
        isGroupMember = isGroupMember,
        zoneOrder = 0
    )
}
