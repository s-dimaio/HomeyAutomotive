package com.dimapp.android.homeyautomotive.api

import android.util.Log
import okhttp3.logging.HttpLoggingInterceptor

/**
 * Custom OkHttp [HttpLoggingInterceptor.Logger] and PII sanitization utility.
 *
 * Intercepts HTTP log output before it reaches Logcat, masking:
 * - Bearer authorization tokens
 * - Sensitive JSON credential fields (`session_token`, `athom_refresh_token`, `refresh_token`, `access_token`, `password`, `client_secret`, `token`)
 * - 24-character hexadecimal Athom/Homey ObjectIds (e.g., `677c0a03023b9cf8cd156f27` -> `677c***6f27`)
 * - 64-character hexadecimal session IDs in URL query parameters (e.g., `?session=abc...` -> `?session=abc12345...***`)
 * - Email addresses (`***@***.***`)
 * - Geolocation coordinates (`lat`/`latitude`/`lng`/`long`/`longitude`)
 *
 * All regex patterns strictly use capturing groups (no variable-length look-behinds)
 * to ensure full compatibility with Android's ICU regex engine.
 *
 * Also provides static helper methods [maskId], [maskHost], and [sanitize] for application-level logging.
 *
 * @public
 * @param tag The Logcat tag to use for OkHttp log output (defaults to `"OkHttpClient"`).
 * @example
 * ```kotlin
 * val logger = SanitizedHttpLogger("OkHttpClient")
 * logger.log("GET https://677c0a03023b9cf8cd156f27.connect.athom.com/api/app/com.dimapp.aaos/auth/poll?session=...")
 * ```
 */
class SanitizedHttpLogger(
    private val tag: String = "OkHttpClient"
) : HttpLoggingInterceptor.Logger {

    /**
     * Logs the given [message] after applying comprehensive PII and credential sanitization.
     *
     * @public
     * @param message Raw log line from OkHttp.
     * @example
     * ```kotlin
     * logger.log("Authorization: Bearer abc123")
     * ```
     */
    override fun log(message: String) {
        val sanitized = sanitize(message)
        Log.i(tag, sanitized)
    }

    companion object {
        private val BEARER_TOKEN_REGEX = Regex("\\bBearer\\s+[A-Za-z0-9\\-._~+/]+=*", RegexOption.IGNORE_CASE)
        private val CREDENTIAL_FIELD_REGEX = Regex(
            "(\"?\\b(?:password|client_secret|client_id|access_token|refresh_token|athom_refresh_token|id_token|session_token|session_id|sessionId|api_key|apiKey|token|secret|auth_code|authorization_code)\"?\\s*[:=]\\s*\"?)([^\"'\\s&,;}]{1,500})(\"?'?)",
            RegexOption.IGNORE_CASE
        )
        private val SESSION_PARAM_REGEX = Regex("([?&]session=)([0-9a-fA-F]{8})[0-9a-fA-F]{56}")
        private val TOKEN_PARAM_REGEX = Regex("([?&]token=)([^&\\s]+)")
        private val HOMEY_ID_URL_REGEX = Regex("(https://|/api/|x-homey-id:\\s*)([0-9a-fA-F]{4})[0-9a-fA-F]{16}([0-9a-fA-F]{4})")
        private val EMAIL_REGEX = Regex("\\b[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9.-]{1,255}\\.[A-Za-z]{2,10}\\b")
        private val LAT_REGEX = Regex("(\"?\\b(?:lat|latitude)\"?\\s*[:=]\\s*)\"?-?\\d+(?:\\.\\d+)?\"?", RegexOption.IGNORE_CASE)
        private val LNG_REGEX = Regex("(\"?\\b(?:lng|long|longitude)\"?\\s*[:=]\\s*)\"?-?\\d+(?:\\.\\d+)?\"?", RegexOption.IGNORE_CASE)

        /**
         * Sanitizes a single identifier (such as a Homey Hub ID) for safe logging.
         *
         * Public method.
         * Preserves the first 4 and last 4 characters if the ID is at least 8 characters long,
         * matching the pattern used by the Homey Companion App (`677c***6f27`).
         *
         * @param id The raw identifier to mask.
         * @return The masked identifier string, or `"null"` / `"demo"` if appropriate.
         * @example
         * ```kotlin
         * val masked = SanitizedHttpLogger.maskId("677c0a03023b9cf8cd156f27")
         * // Returns: "677c***6f27"
         * ```
         */
        fun maskId(id: String?): String {
            if (id == null) return "null"
            if (id == "demo") return "demo"
            return if (id.length >= 8) {
                "${id.take(4)}***${id.takeLast(4)}"
            } else {
                "***"
            }
        }

        /**
         * Masks a local IP address or hostname for safe diagnostic logging.
         *
         * Public method.
         * Preserves only the outer octets of IPv4 addresses (e.g. `192.***.***.42`)
         * or delegates longer hostnames / IPv6 addresses to [maskId].
         *
         * @param host Raw IP address or hostname to mask.
         * @return The masked host string, or `"null"` if absent or blank.
         * @example
         * ```kotlin
         * val masked = SanitizedHttpLogger.maskHost("192.168.1.42")
         * // Returns: "192.***.***.42"
         * ```
         */
        fun maskHost(host: String?): String {
            if (host.isNullOrBlank()) return "null"
            val parts = host.split(".")
            return if (parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }) {
                "${parts[0]}.***.***.${parts[3]}"
            } else {
                maskId(host)
            }
        }

        /**
         * Sanitizes a log line, masking Bearer tokens, JSON credential fields, query session tokens,
         * Athom IDs, email addresses, and GPS coordinates using ICU-safe regex capturing groups.
         *
         * @public
         * @param message Raw text message to sanitize.
         * @return Sanitized string safe for Logcat output.
         * @example
         * ```kotlin
         * val clean = SanitizedHttpLogger.sanitize("{\"session_token\":\"secret\",\"latitude\":45.12}")
         * // Returns: {"session_token":"***MASKED***","latitude":"***"}
         * ```
         */
        fun sanitize(message: String): String {
            var result = message

            // Mask Bearer tokens
            result = BEARER_TOKEN_REGEX.replace(result, "Bearer ***MASKED***")

            // Mask sensitive JSON/key-value credential fields
            result = CREDENTIAL_FIELD_REGEX.replace(result) { match ->
                "${match.groupValues[1]}***MASKED***${match.groupValues[3]}"
            }

            // Mask session IDs in query parameters: ?session=12345678...***
            result = SESSION_PARAM_REGEX.replace(result) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}...***"
            }

            // Mask tokens in query parameters: ?token=***
            result = TOKEN_PARAM_REGEX.replace(result) { match ->
                "${match.groupValues[1]}***"
            }

            // Mask 24-char hex Athom IDs in connect.athom.com URLs or headers
            result = HOMEY_ID_URL_REGEX.replace(result) { match ->
                "${match.groupValues[1]}${match.groupValues[2]}***${match.groupValues[3]}"
            }

            // Mask email addresses
            result = EMAIL_REGEX.replace(result, "***@***.***")

            // Mask GPS coordinates (preserving JSON syntax)
            result = LAT_REGEX.replace(result) { match ->
                "${match.groupValues[1]}\"***\""
            }
            result = LNG_REGEX.replace(result) { match ->
                "${match.groupValues[1]}\"***\""
            }

            return result
        }
    }
}
