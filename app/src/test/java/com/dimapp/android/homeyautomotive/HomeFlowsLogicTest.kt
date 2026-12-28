package com.dimapp.android.homeyautomotive

import com.dimapp.android.homeyautomotive.api.models.DashboardDto
import com.dimapp.android.homeyautomotive.api.models.UserMeDto
import com.dimapp.android.homeyautomotive.screens.helpers.MainTabRenderer
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests covering Home Flows DTO parsing and content-limit budget allocation.
 */
class HomeFlowsLogicTest {

    private val gson = Gson()

    @Test
    fun `UserMeDto parses favoriteFlows when present`() {
        val json = """
            {
              "id": "user-1",
              "name": "Driver",
              "properties": {
                "favoriteDevices": ["dev-1", "dev-2"],
                "favoriteFlows": ["flow-b", "flow-a"]
              }
            }
        """.trimIndent()

        val dto = gson.fromJson(json, UserMeDto::class.java)
        assertEquals(listOf("dev-1", "dev-2"), dto.properties?.favoriteDevices)
        assertEquals(listOf("flow-b", "flow-a"), dto.properties?.favoriteFlows)
    }

    @Test
    fun `UserMeDto defaults favoriteFlows to null when omitted`() {
        val json = """
            {
              "id": "user-1",
              "name": "Driver",
              "properties": {
                "favoriteDevices": ["dev-1"]
              }
            }
        """.trimIndent()

        val dto = gson.fromJson(json, UserMeDto::class.java)
        assertNull(dto.properties?.favoriteFlows)
    }

    @Test
    fun `DashboardDto parses both devices_custom and flows_custom widgets`() {
        val json = """
            {
              "id": "virtual-aaos-home",
              "columns": [
                {
                  "widgets": [
                    {
                      "type": "devices_custom",
                      "data": { "deviceIds": ["dev-1", "dev-2"] }
                    },
                    {
                      "type": "flows_custom",
                      "data": { "flowIds": ["flow-1"] }
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val dashboard = gson.fromJson(json, DashboardDto::class.java)
        val widgets = dashboard.columns.flatMap { it.widgets }
        val deviceIds = widgets.filter { it.type == "devices_custom" }.flatMap { it.data?.deviceIds ?: emptyList() }
        val flowIds = widgets.filter { it.type == "flows_custom" }.flatMap { it.data?.flowIds ?: emptyList() }

        assertEquals(listOf("dev-1", "dev-2"), deviceIds)
        assertEquals(listOf("flow-1"), flowIds)
    }

    @Test
    fun `allocateHomeBudget returns full counts when everything fits`() {
        val result = MainTabRenderer.allocateHomeBudget(
            locksCount = 3,
            lightsCount = 3,
            flowsCount = 2,
            maxItems = 12
        )
        assertEquals(Triple(3, 3, 2), result)
    }

    @Test
    fun `allocateHomeBudget reserves up to two flow slots when trimmed`() {
        val result = MainTabRenderer.allocateHomeBudget(
            locksCount = 3,
            lightsCount = 3,
            flowsCount = 4,
            maxItems = 6
        )
        assertEquals(Triple(3, 1, 2), result)
    }

    @Test
    fun `allocateHomeBudget gives all slots to flows when no devices exist`() {
        val result = MainTabRenderer.allocateHomeBudget(
            locksCount = 0,
            lightsCount = 0,
            flowsCount = 5,
            maxItems = 6
        )
        assertEquals(Triple(0, 0, 5), result)
    }

    @Test
    fun `allocateHomeBudget preserves locks first when limit is very small`() {
        val result = MainTabRenderer.allocateHomeBudget(
            locksCount = 2,
            lightsCount = 2,
            flowsCount = 2,
            maxItems = 3
        )
        assertEquals(Triple(2, 1, 0), result)
    }
}
