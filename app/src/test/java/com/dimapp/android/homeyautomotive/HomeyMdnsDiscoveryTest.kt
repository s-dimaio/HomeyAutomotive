package com.dimapp.android.homeyautomotive

import com.dimapp.android.homeyautomotive.api.SanitizedHttpLogger
import com.dimapp.android.homeyautomotive.discovery.DiscoveredHomey
import com.dimapp.android.homeyautomotive.discovery.HomeyMdnsDiscovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests covering mDNS TXT attribute parsing, hub deduplication, and host masking.
 */
class HomeyMdnsDiscoveryTest {

    @Test
    fun `parseTxtAttributes parses full valid TXT record`() {
        val attrs = mapOf(
            "id" to "677c0a03023b9cf8cd156f27".toByteArray(Charsets.UTF_8),
            "name" to "  Veggia  ".toByteArray(Charsets.UTF_8),
            "model" to "homey5q".toByteArray(Charsets.UTF_8),
            "version" to "13.5.0".toByteArray(Charsets.UTF_8)
        )

        val result = HomeyMdnsDiscovery.parseTxtAttributes(
            attributes = attrs,
            fallbackName = "fallback",
            host = "192.168.1.42",
            port = 80
        )

        assertEquals(
            DiscoveredHomey(
                id = "677c0a03023b9cf8cd156f27",
                name = "Veggia",
                model = "homey5q",
                version = "13.5.0",
                host = "192.168.1.42",
                port = 80
            ),
            result
        )
    }

    @Test
    fun `parseTxtAttributes supports uppercase ID key and fallback name`() {
        val attrs = mapOf(
            "ID" to "abcdef0123456789abcdef01".toByteArray(Charsets.UTF_8)
        )

        val result = HomeyMdnsDiscovery.parseTxtAttributes(
            attributes = attrs,
            fallbackName = "Homey Pro",
            host = "10.0.0.12",
            port = 8080
        )

        assertEquals("abcdef0123456789abcdef01", result?.id)
        assertEquals("Homey Pro", result?.name)
        assertNull(result?.model)
        assertNull(result?.version)
        assertEquals("10.0.0.12", result?.host)
        assertEquals(8080, result?.port)
    }

    @Test
    fun `parseTxtAttributes returns null when id is missing or blank`() {
        val missingId = mapOf("name" to "Home".toByteArray(Charsets.UTF_8))
        val blankId = mapOf("id" to "   ".toByteArray(Charsets.UTF_8))

        assertNull(HomeyMdnsDiscovery.parseTxtAttributes(missingId, "Home"))
        assertNull(HomeyMdnsDiscovery.parseTxtAttributes(blankId, "Home"))
    }

    @Test
    fun `mergeDiscoveredHub deduplicates hubs with same id preserving order`() {
        val first = DiscoveredHomey(id = "id-1", name = "First")
        val second = DiscoveredHomey(id = "id-2", name = "Second")
        val duplicate = DiscoveredHomey(id = "id-1", name = "First Updated")

        val merged1 = HomeyMdnsDiscovery.mergeDiscoveredHub(emptyList(), first)
        val merged2 = HomeyMdnsDiscovery.mergeDiscoveredHub(merged1, second)
        val merged3 = HomeyMdnsDiscovery.mergeDiscoveredHub(merged2, duplicate)

        assertEquals(listOf(first, second), merged3)
    }

    @Test
    fun `maskHost hides inner octets of IPv4 and handles invalid or empty inputs`() {
        assertEquals("192.***.***.42", SanitizedHttpLogger.maskHost("192.168.1.42"))
        assertEquals("home***ocal", SanitizedHttpLogger.maskHost("homey-hub.local"))
        assertEquals("null", SanitizedHttpLogger.maskHost(null))
        assertEquals("null", SanitizedHttpLogger.maskHost("   "))
    }
}
