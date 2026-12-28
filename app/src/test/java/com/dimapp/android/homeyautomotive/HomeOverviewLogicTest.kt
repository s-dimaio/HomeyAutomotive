package com.dimapp.android.homeyautomotive

import com.dimapp.android.homeyautomotive.api.HomeOverviewConfigDto
import com.dimapp.android.homeyautomotive.api.models.CapabilityDto
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
