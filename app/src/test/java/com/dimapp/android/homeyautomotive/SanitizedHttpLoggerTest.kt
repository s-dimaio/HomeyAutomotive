package com.dimapp.android.homeyautomotive

import com.dimapp.android.homeyautomotive.api.SanitizedHttpLogger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests verifying ICU-safe PII and credential redaction in [SanitizedHttpLogger].
 */
class SanitizedHttpLoggerTest {

    @Test
    fun `sanitize masks Bearer authorization tokens`() {
        val input = "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.secretPayload.sig=="
        val result = SanitizedHttpLogger.sanitize(input)
        assertEquals("Authorization: Bearer ***MASKED***", result)
    }

    @Test
    fun `sanitize masks JSON credential fields without breaking JSON structure`() {
        val input = """{"session_token":"abc123SECRET","athom_refresh_token":"ref_999","password":"pw"}"""
        val result = SanitizedHttpLogger.sanitize(input)
        assertFalse(result.contains("abc123SECRET"))
        assertFalse(result.contains("ref_999"))
        assertFalse(result.contains("pw"))
        assertTrue(result.contains("\"session_token\":\"***MASKED***\""))
        assertTrue(result.contains("\"athom_refresh_token\":\"***MASKED***\""))
        assertTrue(result.contains("\"password\":\"***MASKED***\""))
    }

    @Test
    fun `sanitize masks emails and GPS coordinates`() {
        val input = """{"email":"driver@example.com","latitude":44.51234,"lng":10.89123}"""
        val result = SanitizedHttpLogger.sanitize(input)
        assertFalse(result.contains("driver@example.com"))
        assertFalse(result.contains("44.51234"))
        assertFalse(result.contains("10.89123"))
        assertTrue(result.contains("\"***@***.***\""))
        assertTrue(result.contains("\"latitude\":\"***\""))
        assertTrue(result.contains("\"lng\":\"***\""))
    }

    @Test
    fun `sanitize masks session query params, token params, and Athom hub IDs`() {
        val sessionId = "abcdef01" + "0".repeat(56)
        val input = "GET https://677c0a03023b9cf8cd156f27.connect.athom.com/api/app/com.dimapp.aaos/auth/poll?session=$sessionId&token=myRawToken123"
        val result = SanitizedHttpLogger.sanitize(input)
        assertTrue(result.contains("https://677c***6f27.connect.athom.com"))
        assertTrue(result.contains("?session=abcdef01...***"))
        assertTrue(result.contains("&token=***"))
        assertFalse(result.contains("myRawToken123"))
        assertFalse(result.contains("0".repeat(16)))
    }
}
