package com.dimapp.android.homeyautomotive.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import retrofit2.HttpException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.SSLException

/**
 * In-memory ring buffer and diagnostic helper for Android Automotive OS troubleshooting.
 *
 * Public singleton.
 * Stores up to [MAX_ENTRIES] recent operational checkpoints and network/HTTP errors in RAM
 * so drivers can inspect or photograph diagnostic details directly from the car display
 * without requiring disk storage or ADB logcat access.
 *
 * By design, entered Homey IDs are preserved in clear text to verify spelling, while
 * bearer tokens, refresh secrets, GPS coordinates, and emails must never be recorded here.
 *
 * @example
 * ```kotlin
 * DiagnosticLogManager.record("Devices", "OK: raw=38, supported=14")
 * val summary = DiagnosticLogManager.getNetworkSummary(context)
 * ```
 */
object DiagnosticLogManager {

    private const val MAX_ENTRIES = 25
    private val entries = ArrayDeque<String>(MAX_ENTRIES)

    /**
     * Appends a timestamped diagnostic event to the in-memory ring buffer.
     *
     * Public method.
     * Thread-safe. Oldest entries are automatically evicted once [MAX_ENTRIES] is reached.
     *
     * @public
     * @param category Short subsystem tag (e.g. `"Auth"`, `"Devices"`, `"Dashboard"`, `"Flows"`).
     * @param message  Concise diagnostic description (must not contain tokens or PII).
     * @example
     * DiagnosticLogManager.record("Auth", "startAuth OK: hub=677c0a03023b9cf8cd156f27")
     */
    @Synchronized
    fun record(category: String, message: String) {
        val time = _formatCurrentTime()
        if (entries.size >= MAX_ENTRIES) {
            entries.removeFirst()
        }
        entries.addLast("[$time] [$category] $message")
    }

    /**
     * Returns all recorded diagnostic entries ordered from newest to oldest.
     *
     * Public method.
     *
     * @public
     * @return Immutable [List] of formatted diagnostic lines, newest first.
     * @example
     * val lines = DiagnosticLogManager.getEntries()
     */
    @Synchronized
    fun getEntries(): List<String> = entries.toList().asReversed()

    /**
     * Clears all entries from the in-memory ring buffer.
     *
     * Public method.
     *
     * @public
     * @example
     * DiagnosticLogManager.clear()
     */
    @Synchronized
    fun clear() {
        entries.clear()
    }

    /**
     * Queries Android [ConnectivityManager] to produce a compact summary of the vehicle's
     * current network transport and internet validation state.
     *
     * Public method.
     *
     * @public
     * @param context Application or [androidx.car.app.CarContext].
     * @return Compact string such as `"WIFI (VALIDATED)"`, `"CELLULAR (UNVALIDATED)"`, or `"OFFLINE"`.
     * @example
     * val net = DiagnosticLogManager.getNetworkSummary(carContext)
     */
    fun getNetworkSummary(context: Context): String {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return "UNKNOWN"
            val network = cm.activeNetwork ?: return "OFFLINE"
            val caps = cm.getNetworkCapabilities(network) ?: return "OFFLINE"

            val transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WIFI"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "CELLULAR"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ETHERNET"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
                else -> "OTHER"
            }

            val validation = when {
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> "VALIDATED"
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> "UNVALIDATED"
                else -> "NO_INTERNET"
            }

            "$transport ($validation)"
        } catch (_: Exception) {
            "UNKNOWN"
        }
    }

    /**
     * Classifies a thrown exception (and optional HTTP error response body) into a compact,
     * human-readable diagnostic code suitable for display on vehicle screens.
     *
     * Public method.
     *
     * @public
     * @param e         The caught [Throwable].
     * @param errorBody Optional HTTP error body string (for [HttpException] responses).
     * @return Classified diagnostic label (e.g. `"ERR_HTTP_404 (not_found)"`, `"ERR_DNS (UnknownHostException)"`).
     * @example
     * val diag = DiagnosticLogManager.classifyException(exception, errorBody)
     */
    fun classifyException(e: Throwable, errorBody: String? = null): String {
        return when (e) {
            is HttpException -> {
                val code = e.code()
                val detail = _extractHttpErrorTag(errorBody)
                if (detail != null) "ERR_HTTP_$code ($detail)" else "ERR_HTTP_$code"
            }
            is UnknownHostException -> "ERR_DNS (UnknownHostException)"
            is SocketTimeoutException -> "ERR_TIMEOUT"
            is SSLException -> "ERR_SSL (${e::class.java.simpleName})"
            is ConnectException -> "ERR_CONNECT"
            is JsonParseException -> "ERR_JSON_PARSE"
            is IllegalArgumentException -> "ERR_INVALID_URL"
            else -> "ERR_${e::class.java.simpleName}"
        }
    }

    // ── Private Methods ───────────────────────────────────────────────────────

    /**
     * Formats the current local wall-clock time as `HH:mm:ss`.
     *
     * @private
     * @return Formatted timestamp string.
     */
    private fun _formatCurrentTime(): String {
        val formatter = SimpleDateFormat("HH:mm:ss", Locale.US)
        return formatter.format(Date())
    }

    /**
     * Extracts a short, non-sensitive error identifier (`code` or `error`) from an HTTP JSON error body.
     *
     * @private
     * @param errorBody Raw response error body text, or `null`.
     * @return Short identifier string (max 40 chars), or `null` if none found.
     */
    private fun _extractHttpErrorTag(errorBody: String?): String? {
        if (errorBody.isNullOrBlank()) return null
        return try {
            val element = JsonParser.parseString(errorBody)
            if (element.isJsonObject) {
                val obj = element.asJsonObject
                val codeVal = when {
                    obj.has("code") && obj.get("code").isJsonPrimitive -> obj.get("code").asString
                    obj.has("error") && obj.get("error").isJsonPrimitive -> obj.get("error").asString
                    else -> null
                }
                codeVal?.trim()?.take(40)?.takeIf { it.isNotEmpty() }
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}
