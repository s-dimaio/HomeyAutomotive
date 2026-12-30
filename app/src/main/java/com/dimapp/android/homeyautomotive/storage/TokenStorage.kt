package com.dimapp.android.homeyautomotive.storage

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.Keep
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken

private const val _TAG = "TokenStorage"
private const val PREFS_FILE_NAME = "homey_secure_prefs"

// Active hub and multi-hub tokens map
private const val KEY_HUB_TOKENS = "hub_tokens_json"
private const val KEY_ACTIVE_HOMEY_ID = "active_homey_id"
private const val KEY_ACTIVE_HOMEY_NAME = "active_homey_name"
private const val KEY_ACTIVE_HOMEY_API_URL = "active_homey_api_url"

// User profile (display name only)
private const val KEY_USER_NAME = "user_name"

// UI preferences
private const val KEY_HOME_SOURCE       = "home_source"
private const val KEY_HOME_DASHBOARD_ID = "home_dashboard_id"
private const val KEY_SYNC_INTERVAL     = "homey_sync_interval"

// Geofence & Proactive alerts preferences
private const val KEY_HOME_LAT            = "home_lat"
private const val KEY_HOME_LNG            = "home_lng"
private const val KEY_GEOFENCE_ENABLED    = "geofence_enabled"
private const val KEY_GEOFENCE_RADIUS     = "geofence_radius"
private const val KEY_LAST_FENCE_EVENT    = "last_fence_event"
private const val KEY_GEOFENCE_BARRIER_IDS = "geofence_barrier_ids"

// Demo mode
private const val KEY_IS_DEMO_MODE        = "is_demo_mode"

/**
 * Entry for a single authenticated Homey hub.
 */
@Keep
data class HubTokenEntry(
    @SerializedName("sessionToken") val sessionToken: String? = null,
    @SerializedName("refreshSecret") val refreshSecret: String? = null,
    @SerializedName("name") val name: String? = null,
    @SerializedName("apiUrl") val apiUrl: String? = null,
    @SerializedName("isReauthRequired") val isReauthRequired: Boolean = false,
    @SerializedName("reauthReason") val reauthReason: String? = null
)

/** Possible sources for the Home tab device list. */
@Keep
enum class HomeSource { FAVORITES, DASHBOARD }

/**
 * Secure encrypted storage for all Homey authentication and configuration data.
 *
 * Wraps [EncryptedSharedPreferences] backed by AES-256-GCM for value encryption
 * and AES-256-SIV for key encryption, using the Android Keystore as the master key.
 *
 * Stores:
 * - OAuth2 access token, refresh token, and expiry timestamp
 * - Temporary OAuth2 `state` parameter for CSRF protection
 * - Selected Homey hub ID, name, and API URL
 * - UI preferences (home source, dashboard ID, sync interval)
 *
 * Usage:
 * ```
 * val storage = TokenStorage(context)
 * if (storage.isConfigured()) {
 *     val apiUrl = storage.getSelectedHomeyApiUrl()
 *     val token  = storage.getHubSessionToken()
 * }
 * ```
 *
 * @property context The [Context] used to build the encrypted preferences file.
 * @constructor Creates a new [TokenStorage] instance for the given [context].
 */
class TokenStorage(private val context: Context) {

    /** Lazily initialised encrypted preferences instance. */
    private val prefs: SharedPreferences by lazy { _buildEncryptedPrefs() }

    private val gson = Gson()
    private val _cacheLock = Any()

    /** In-memory cache of the decrypted multi-hub token map to avoid repeated AES/Gson overhead. */
    @Volatile
    private var _hubTokensCache: Map<String, HubTokenEntry>? = null

    // ── Public Methods — Multi-Hub Token Management ───────────────────────────────

    /**
     * Clears all stored authentication data, active hub selection, and the in-memory token cache.
     *
     * @public
     * @example
     * ```kotlin
     * storage.clearAllAuth()
     * ```
     */
    fun clearAllAuth() {
        synchronized(_cacheLock) {
            _hubTokensCache = emptyMap()
        }
        prefs.edit()
            .remove(KEY_HUB_TOKENS)
            .remove(KEY_ACTIVE_HOMEY_ID)
            .remove(KEY_ACTIVE_HOMEY_NAME)
            .remove(KEY_ACTIVE_HOMEY_API_URL)
            .remove(KEY_USER_NAME)
            .remove(KEY_IS_DEMO_MODE)
            .remove("${KEY_HOME_LAT}_demo")
            .remove("${KEY_HOME_LNG}_demo")
            .remove("${KEY_HOME_LAT}_default")
            .remove("${KEY_HOME_LNG}_default")
            .remove(KEY_HOME_LAT)
            .remove(KEY_HOME_LNG)
            .apply()
    }

    /**
     * Retrieves the map of all authenticated hubs from the in-memory cache,
     * reading and decrypting from [EncryptedSharedPreferences] only on first access.
     *
     * @public
     * @return Immutable map of Homey ID to [HubTokenEntry].
     * @example
     * ```kotlin
     * val hubs = storage.getAllHubTokens()
     * ```
     */
    fun getAllHubTokens(): Map<String, HubTokenEntry> {
        _hubTokensCache?.let { return it }
        return synchronized(_cacheLock) {
            _hubTokensCache?.let { return it }
            val json = prefs.getString(KEY_HUB_TOKENS, null)
            val loaded = if (json == null) {
                emptyMap()
            } else {
                val type = object : TypeToken<Map<String, HubTokenEntry>>() {}.type
                try {
                    val map: Map<String, HubTokenEntry>? = gson.fromJson(json, type)
                    map?.filterValues { it.sessionToken != null && it.name != null && it.apiUrl != null } ?: emptyMap()
                } catch (e: Exception) {
                    Log.e(_TAG, "[TokenStorage:getAllHubTokens] Failed to parse stored hub tokens: ${e.message}")
                    emptyMap()
                }
            }
            _hubTokensCache = loaded
            loaded
        }
    }

    /**
     * Retrieves the token entry for a specific hub.
     *
     * @public
     * @param homeyId Target hub identifier.
     * @return The [HubTokenEntry] if present, or `null`.
     * @example
     * ```kotlin
     * val entry = storage.getHubToken(homeyId)
     * ```
     */
    fun getHubToken(homeyId: String): HubTokenEntry? {
        return getAllHubTokens()[homeyId]
    }

    /**
     * Returns `true` if the specified hub has tokens stored.
     *
     * @public
     * @param homeyId Target hub identifier.
     * @return `true` if authenticated tokens exist for [homeyId].
     * @example
     * ```kotlin
     * val authenticated = storage.isHubAuthenticated(homeyId)
     * ```
     */
    fun isHubAuthenticated(homeyId: String): Boolean {
        return getHubToken(homeyId) != null
    }

    /**
     * Removes a single hub's authentication data from storage.
     *
     * If the removed hub was the currently active one, automatically switches to the
     * first remaining hub in the map. If no hubs remain after removal, [clearAllAuth]
     * is called for a full reset.
     *
     * @public
     * @param homeyId The ID of the hub to disconnect.
     * @return `true` if at least one authenticated hub still exists after removal;
     *         `false` if all hubs have been removed (app must redirect to initial setup).
     * @example
     * ```
     * val hasMore = storage.removeHubToken(homeyId)
     * if (!hasMore) navigateToSetup() else invalidate()
     * ```
     */
    fun removeHubToken(homeyId: String): Boolean {
        val updatedMap = synchronized(_cacheLock) {
            val tokensMap = getAllHubTokens().toMutableMap()
            tokensMap.remove(homeyId)
            val snapshot = tokensMap.toMap()
            _hubTokensCache = snapshot
            snapshot
        }

        val editor = prefs.edit()
        editor.remove("${KEY_HOME_LAT}_$homeyId")
        editor.remove("${KEY_HOME_LNG}_$homeyId")
        editor.remove("${KEY_GEOFENCE_BARRIER_IDS}_$homeyId")
        editor.remove("${KEY_GEOFENCE_ENABLED}_$homeyId")
        editor.remove("${KEY_GEOFENCE_RADIUS}_$homeyId")
        editor.remove("${KEY_HOME_SOURCE}_$homeyId")
        editor.remove("${KEY_HOME_DASHBOARD_ID}_$homeyId")

        if (homeyId == "demo") {
            editor.remove(KEY_IS_DEMO_MODE)
        }

        if (updatedMap.isEmpty()) {
            editor.apply()
            clearAllAuth()
            return false
        }

        val wasActive = getSelectedHomeyId() == homeyId
        editor.putString(KEY_HUB_TOKENS, gson.toJson(updatedMap))

        if (wasActive) {
            // Auto-switch to the first remaining hub
            val (newId, newEntry) = updatedMap.entries.first()
            editor
                .putString(KEY_ACTIVE_HOMEY_ID, newId)
                .putString(KEY_ACTIVE_HOMEY_NAME, newEntry.name)
                .putString(KEY_ACTIVE_HOMEY_API_URL, newEntry.apiUrl)
        }

        editor.apply()
        return true
    }

    /**
     * Stores fresh tokens for a hub, optionally marking it as the active hub,
     * and clears any active re-authentication flags for that hub.
     *
     * @public
     * @param homeyId Target hub identifier.
     * @param name Display name of the hub.
     * @param sessionToken Scoped user session token.
     * @param refreshSecret Athom Cloud refresh token for silent rotation.
     * @param apiUrl Base REST API URL for the hub.
     * @param saveAsActive When `true`, also updates the active hub selection.
     * @example
     * ```kotlin
     * storage.saveHubToken(hubId, "Home", sessionToken, refreshToken, apiUrl, saveAsActive = true)
     * ```
     */
    fun saveHubToken(homeyId: String, name: String, sessionToken: String, refreshSecret: String, apiUrl: String, saveAsActive: Boolean = true) {
        val snapshot = synchronized(_cacheLock) {
            val tokensMap = getAllHubTokens().toMutableMap()
            tokensMap[homeyId] = HubTokenEntry(
                sessionToken = sessionToken,
                refreshSecret = refreshSecret,
                name = name,
                apiUrl = apiUrl,
                isReauthRequired = false,
                reauthReason = null
            )
            val copy = tokensMap.toMap()
            _hubTokensCache = copy
            copy
        }

        val editor = prefs.edit().putString(KEY_HUB_TOKENS, gson.toJson(snapshot))

        if (saveAsActive) {
            editor.putString(KEY_ACTIVE_HOMEY_ID, homeyId)
                .putString(KEY_ACTIVE_HOMEY_NAME, name)
                .putString(KEY_ACTIVE_HOMEY_API_URL, apiUrl)
        }

        editor.apply()
    }

    /**
     * Marks whether a specific hub requires user re-authentication, along with an optional reason.
     *
     * @public
     * @param homeyId The ID of the target hub.
     * @param required Whether re-authentication is required.
     * @param reason The diagnostic reason (e.g. `"COMPANION_UPDATED"` or `"EXPIRED"`).
     * @example
     * ```kotlin
     * storage.setReauthRequired(homeyId, true, "EXPIRED")
     * ```
     */
    fun setReauthRequired(homeyId: String, required: Boolean, reason: String? = null) {
        val snapshot = synchronized(_cacheLock) {
            val tokensMap = getAllHubTokens().toMutableMap()
            val entry = tokensMap[homeyId] ?: return
            tokensMap[homeyId] = entry.copy(isReauthRequired = required, reauthReason = if (required) reason else null)
            val copy = tokensMap.toMap()
            _hubTokensCache = copy
            copy
        }
        prefs.edit().putString(KEY_HUB_TOKENS, gson.toJson(snapshot)).apply()
    }

    /**
     * Checks if re-authentication is required for the specified hub (or currently active hub).
     *
     * @public
     * @param hubId Optional target hub ID. Defaults to active hub.
     * @return `true` if re-authentication is needed, `false` otherwise.
     */
    fun isReauthRequired(hubId: String? = null): Boolean {
        val targetId = hubId ?: getSelectedHomeyId() ?: return false
        return getHubToken(targetId)?.isReauthRequired == true
    }

    /**
     * Retrieves the re-authentication reason for the specified hub (or currently active hub).
     *
     * @public
     * @param hubId Optional target hub ID. Defaults to active hub.
     * @return The reason string (e.g. "COMPANION_UPDATED"), or `null`.
     */
    fun getReauthReason(hubId: String? = null): String? {
        val targetId = hubId ?: getSelectedHomeyId() ?: return null
        return getHubToken(targetId)?.reauthReason
    }

    /**
     * Updates the user-defined name of an existing hub in storage.
     *
     * Public method.
     * Updates the entry in [KEY_HUB_TOKENS] and also updates [KEY_ACTIVE_HOMEY_NAME]
     * if the updated hub is currently the selected/active one.
     *
     * @param homeyId The ID of the hub to update.
     * @param newName The updated display name (e.g., "Veggia", "Modena").
     * @return `true` if the hub was found and its name updated; `false` if the hub does not exist or input is invalid.
     * @example
     * ```kotlin
     * val updated = storage.updateHubName("677c0a03023b9cf8cd156f27", "Veggia")
     * ```
     */
    fun updateHubName(homeyId: String, newName: String): Boolean {
        if (homeyId == "demo" || newName.isBlank()) return false
        val snapshot = synchronized(_cacheLock) {
            val tokensMap = getAllHubTokens().toMutableMap()
            val entry = tokensMap[homeyId] ?: return false
            if (entry.name == newName) return false

            tokensMap[homeyId] = entry.copy(name = newName)
            val copy = tokensMap.toMap()
            _hubTokensCache = copy
            copy
        }
        val editor = prefs.edit().putString(KEY_HUB_TOKENS, gson.toJson(snapshot))
        if (getSelectedHomeyId() == homeyId) {
            editor.putString(KEY_ACTIVE_HOMEY_NAME, newName)
        }
        editor.apply()
        return true
    }

    // ── Public Methods — Active Homey Selection ───────────────────────────────

    /**
     * Switches the active Homey hub. The hub MUST already have tokens stored.
     *
     * @public
     * @param homeyId Target hub identifier.
     * @return `true` if the hub existed and was activated, `false` otherwise.
     * @example
     * ```kotlin
     * val switched = storage.switchActiveHomey(homeyId)
     * ```
     */
    fun switchActiveHomey(homeyId: String): Boolean {
        val entry = getHubToken(homeyId) ?: return false
        prefs.edit()
            .putString(KEY_ACTIVE_HOMEY_ID, homeyId)
            .putString(KEY_ACTIVE_HOMEY_NAME, entry.name)
            .putString(KEY_ACTIVE_HOMEY_API_URL, entry.apiUrl)
            .apply()
        return true
    }

    /**
     * Returns the currently selected Homey hub ID, or `null` if none is active.
     *
     * @public
     * @return Active hub ID string or `null`.
     * @example
     * ```kotlin
     * val hubId = storage.getSelectedHomeyId()
     * ```
     */
    fun getSelectedHomeyId(): String? = prefs.getString(KEY_ACTIVE_HOMEY_ID, null)

    /**
     * Returns the display name of the currently selected Homey hub, or `null`.
     *
     * @public
     * @return Active hub name string or `null`.
     * @example
     * ```kotlin
     * val name = storage.getSelectedHomeyName()
     * ```
     */
    fun getSelectedHomeyName(): String? = prefs.getString(KEY_ACTIVE_HOMEY_NAME, null)

    /**
     * Returns the base REST API URL of the currently selected Homey hub, or `null`.
     *
     * @public
     * @return Base API URL string or `null`.
     * @example
     * ```kotlin
     * val url = storage.getSelectedHomeyApiUrl()
     * ```
     */
    fun getSelectedHomeyApiUrl(): String? = prefs.getString(KEY_ACTIVE_HOMEY_API_URL, null)

    /**
     * Returns `true` when an active hub is selected and has authenticated tokens stored.
     *
     * @public
     * @return `true` if the app is configured and ready for API calls.
     * @example
     * ```kotlin
     * if (storage.isConfigured()) { /* proceed */ }
     * ```
     */
    fun isConfigured(): Boolean {
        val activeId = getSelectedHomeyId() ?: return false
        return isHubAuthenticated(activeId)
    }

    /**
     * Returns the base REST API URL for the active Homey hub (alias for [getSelectedHomeyApiUrl]).
     *
     * @public
     * @return Base API URL string or `null`.
     * @example
     * ```kotlin
     * val baseUrl = storage.getBaseUrl()
     * ```
     */
    fun getBaseUrl(): String? = getSelectedHomeyApiUrl()

    // ── Public Methods — Active Hub Session Tokens ─────────────────────────────

    /**
     * Retrieves the session token for the specified Homey hub, or the currently active hub if hubId is null.
     *
     * @public
     * @param hubId Optional target hub ID. Defaults to active hub.
     * @return The raw session token string, or `null` if not authenticated.
     */
    fun getHubSessionToken(hubId: String? = null): String? {
        val targetId = hubId ?: getSelectedHomeyId() ?: return null
        return getHubToken(targetId)?.sessionToken
    }

    /**
     * Retrieves the refresh secret for the specified Homey hub, or the currently active hub if hubId is null.
     *
     * @public
     * @param hubId Optional target hub ID. Defaults to active hub.
     * @return The refresh secret string, or `null` if not available.
     */
    fun getHubRefreshSecret(hubId: String? = null): String? {
        val targetId = hubId ?: getSelectedHomeyId() ?: return null
        return getHubToken(targetId)?.refreshSecret
    }

    /**
     * Overwrites the stored session token and refresh secret for the specified hub (or active hub).
     * Used during silent token rotation (`/auth/refresh`).
     *
     * @public
     * @param homeyId The target hub ID.
     * @param newSessionToken The updated session token.
     * @param newRefreshSecret The updated refresh secret.
     * @example
     * ```kotlin
     * storage.updateHubTokens(hubId, newToken, newRefresh)
     * ```
     */
    fun updateHubTokens(homeyId: String, newSessionToken: String, newRefreshSecret: String) {
        val entry = getHubToken(homeyId) ?: return
        val name = entry.name ?: (if (homeyId == getSelectedHomeyId()) getSelectedHomeyName() else null) ?: return
        val apiUrl = entry.apiUrl ?: (if (homeyId == getSelectedHomeyId()) getSelectedHomeyApiUrl() else null) ?: return
        val isCurrentlyActive = (homeyId == getSelectedHomeyId())
        saveHubToken(
            homeyId = homeyId,
            name = name,
            sessionToken = newSessionToken,
            refreshSecret = newRefreshSecret,
            apiUrl = apiUrl,
            saveAsActive = isCurrentlyActive
        )
    }

    // ── Public Methods — User Profile ────────────────────────────────────────

    /**
     * Saves the display name of the authenticated user.
     *
     * Only the user's display name is persisted. Email and user ID are not stored
     * as they are never displayed to the user in the current UI.
     *
     * @public
     * @param name The Athom account display name (e.g. "John Doe").
     * @example
     * ```kotlin
     * storage.saveUserProfile("John Doe")
     * ```
     */
    fun saveUserProfile(name: String?) {
        prefs.edit()
            .putString(KEY_USER_NAME, name ?: "Homey User")
            .apply()
    }



    // ── Public Methods — UI Preferences ────────────────────────────────────

    /**
     * Returns the current Home tab source selection.
     * Defaults to [HomeSource.FAVORITES] if not yet configured.
     *
     * @public
     * @return [HomeSource.FAVORITES] or [HomeSource.DASHBOARD].
     * @example val source = storage.getHomeSource()
     */
    fun getHomeSource(): HomeSource {
        val raw = prefs.getString(_getScopedKey(KEY_HOME_SOURCE), null)
        return if (raw == HomeSource.DASHBOARD.name) HomeSource.DASHBOARD else HomeSource.FAVORITES
    }

    /**
     * Persists the Home tab source selection.
     *
     * @public
     * @param source [HomeSource.FAVORITES] or [HomeSource.DASHBOARD].
     * @example storage.saveHomeSource(HomeSource.DASHBOARD)
     */
    fun saveHomeSource(source: HomeSource) {
        prefs.edit().putString(_getScopedKey(KEY_HOME_SOURCE), source.name).apply()
    }

    /**
     * Returns the UUID of the dashboard selected as the Home source, or `null` if not set.
     *
     * @public
     * @return Dashboard UUID string, or `null`.
     * @example val id = storage.getHomeDashboardId()
     */
    fun getHomeDashboardId(): String? = prefs.getString(_getScopedKey(KEY_HOME_DASHBOARD_ID), null)

    /**
     * Persists the UUID of the dashboard chosen as the Home tab source.
     *
     * @public
     * @param dashboardId UUID of the selected dashboard.
     * @example storage.saveHomeDashboardId("f3959433-a516-4600-a510-26fbda1bcbd1")
     */
    fun saveHomeDashboardId(dashboardId: String) {
        prefs.edit().putString(_getScopedKey(KEY_HOME_DASHBOARD_ID), dashboardId).apply()
    }

    /**
     * Saves the sync interval in seconds.
     *
     * @public
     * @param seconds Sync interval in seconds (e.g. 5, 10, 30).
     * @example storage.saveSyncInterval(10)
     */
    fun saveSyncInterval(seconds: Int) {
        prefs.edit().putInt(KEY_SYNC_INTERVAL, seconds).apply()
    }

    /**
     * Retrieves the sync interval in seconds, defaulting to 15 if not set.
     * Automatically migrates legacy 5-second default to 15 seconds to prevent cloud network congestion.
     *
     * @public
     * @return Sync interval in seconds.
     * @example val interval = storage.getSyncInterval()
     */
    fun getSyncInterval(): Int {
        val saved = prefs.getInt(KEY_SYNC_INTERVAL, 15)
        return if (saved == 5) {
            saveSyncInterval(15)
            15
        } else {
            saved
        }
    }

    // ── Public Methods — Geofencing ──────────────────────────────────────────

    /**
     * Saves the Homey hub geographical coordinates for geofence registration.
     */
    fun saveHomeLocation(lat: Double, lng: Double, hubId: String? = null) {
        val targetHub = hubId ?: getSelectedHomeyId() ?: return
        if (targetHub == "demo") return
        prefs.edit()
            .putString("${KEY_HOME_LAT}_$targetHub", lat.toString())
            .putString("${KEY_HOME_LNG}_$targetHub", lng.toString())
            .apply()
    }

    /**
     * Retrieves the saved Homey hub geographical coordinates.
     * Always returns null for demo mode to ensure no real or mock home coordinates are used.
     */
    fun getHomeLocation(hubId: String? = null): Pair<Double, Double>? {
        if (hubId == "demo" || (hubId == null && isDemoMode())) return null
        val targetHub = hubId ?: getSelectedHomeyId() ?: return null
        if (targetHub == "demo") return null
        val latStr = prefs.getString("${KEY_HOME_LAT}_$targetHub", null)
        val lngStr = prefs.getString("${KEY_HOME_LNG}_$targetHub", null)
        val lat = latStr?.toDoubleOrNull() ?: return null
        val lng = lngStr?.toDoubleOrNull() ?: return null
        return Pair(lat, lng)
    }

    /**
     * Clears the saved Homey hub geographical coordinates, deactivating home location features.
     *
     * @public
     * @param hubId Optional target hub ID. Defaults to active hub.
     * @example storage.clearHomeLocation()
     */
    fun clearHomeLocation(hubId: String? = null) {
        val targetHub = hubId ?: getSelectedHomeyId() ?: return
        prefs.edit()
            .remove("${KEY_HOME_LAT}_$targetHub")
            .remove("${KEY_HOME_LNG}_$targetHub")
            .apply()
    }

    /**
     * Checks if geofencing alerts are enabled for the specified hub (or active hub).
     *
     * @public
     * @param hubId Optional target hub ID. Defaults to active hub.
     * @return True if geofencing is enabled.
     */
    fun isGeofenceEnabled(hubId: String? = null): Boolean {
        val target = hubId ?: getSelectedHomeyId() ?: return false
        return prefs.getBoolean("${KEY_GEOFENCE_ENABLED}_$target", prefs.getBoolean(KEY_GEOFENCE_ENABLED, true))
    }

    /**
     * Sets whether geofencing alerts are enabled for the specified hub (or active hub).
     *
     * @public
     * @param enabled True to enable geofencing alerts.
     * @param hubId Optional target hub ID. Defaults to active hub.
     */
    fun setGeofenceEnabled(enabled: Boolean, hubId: String? = null) {
        val target = hubId ?: getSelectedHomeyId()
        val editor = prefs.edit().putBoolean(KEY_GEOFENCE_ENABLED, enabled)
        if (target != null) {
            editor.putBoolean("${KEY_GEOFENCE_ENABLED}_$target", enabled)
        }
        editor.apply()
    }

    /**
     * Retrieves the configured geofence radius in meters for the specified hub (or active hub).
     * Defaults to 300m if not configured.
     *
     * @public
     * @param hubId Optional target hub ID. Defaults to active hub.
     * @return Radius in meters.
     * @example
     * ```kotlin
     * val radius = storage.getGeofenceRadius()
     * ```
     */
    fun getGeofenceRadius(hubId: String? = null): Float {
        val target = hubId ?: getSelectedHomeyId() ?: return 300f
        return prefs.getFloat("${KEY_GEOFENCE_RADIUS}_$target", prefs.getFloat(KEY_GEOFENCE_RADIUS, 300f))
    }

    /**
     * Sets the geofence radius in meters for the specified hub (or active hub).
     *
     * @public
     * @param radius Radius in meters (e.g. 100f, 200f, 300f).
     * @param hubId Optional target hub ID. Defaults to active hub.
     * @example
     * ```kotlin
     * storage.setGeofenceRadius(200f)
     * ```
     */
    fun setGeofenceRadius(radius: Float, hubId: String? = null) {
        val target = hubId ?: getSelectedHomeyId()
        val editor = prefs.edit().putFloat(KEY_GEOFENCE_RADIUS, radius)
        if (target != null) {
            editor.putFloat("${KEY_GEOFENCE_RADIUS}_$target", radius)
        }
        editor.apply()
    }

    /**
     * Records a short timestamped summary for the last detected geofence event.
     *
     * @public
     * @param eventDescription Formatted event description (e.g. `"ENTER at 12:30"`).
     * @example
     * ```kotlin
     * storage.setLastFenceEvent("ENTER at 12:30")
     * ```
     */
    fun setLastFenceEvent(eventDescription: String) {
        prefs.edit().putString(KEY_LAST_FENCE_EVENT, eventDescription).apply()
    }

    /**
     * Saves the list of barrier device IDs configured for proximity alerts.
     *
     * @public
     * @param ids List of device IDs selected by the user in companion app.
     * @param hubId Optional target hub ID, defaults to currently active hub.
     */
    fun saveGeofenceDeviceIds(ids: List<String>, hubId: String? = null) {
        val targetHub = hubId ?: getSelectedHomeyId() ?: return
        prefs.edit()
            .putStringSet("${KEY_GEOFENCE_BARRIER_IDS}_$targetHub", ids.toSet())
            .apply()
    }

    /**
     * Retrieves the list of barrier device IDs configured for proximity alerts.
     *
     * @public
     * @param hubId Optional target hub ID, defaults to currently active hub.
     * @return List of configured barrier device IDs, or empty list if none selected.
     */
    fun getGeofenceDeviceIds(hubId: String? = null): List<String> {
        val targetHub = hubId ?: getSelectedHomeyId() ?: return emptyList()
        val set = prefs.getStringSet("${KEY_GEOFENCE_BARRIER_IDS}_$targetHub", null)
        return set?.toList() ?: emptyList()
    }

    // ── Public Methods — Demo Mode ───────────────────────────────────────────

    /**
     * Checks whether the app is currently running in mock Demo Mode.
     * Evaluates dynamically based on whether the active hub is `"demo"`.
     *
     * @public
     * @return `true` if in demo mode.
     * @example
     * ```kotlin
     * if (storage.isDemoMode()) { /* return mock data */ }
     * ```
     */
    fun isDemoMode(): Boolean = getSelectedHomeyId() == "demo"

    /**
     * Activates Demo Mode, registering a mock hub with sample configuration.
     * Note: Home coordinates are intentionally NOT configured in demo mode.
     *
     * @public
     * @example
     * ```kotlin
     * storage.enableDemoMode()
     * ```
     */
    fun enableDemoMode() {
        prefs.edit()
            .putBoolean(KEY_IS_DEMO_MODE, true)
            .remove("${KEY_HOME_LAT}_demo")
            .remove("${KEY_HOME_LNG}_demo")
            .remove("${KEY_HOME_LAT}_default")
            .remove("${KEY_HOME_LNG}_default")
            .remove(KEY_HOME_LAT)
            .remove(KEY_HOME_LNG)
            .apply()

        saveHubToken(
            homeyId = "demo",
            name = "Homey Demo",
            sessionToken = "demo_session_token",
            refreshSecret = "demo_refresh_secret",
            apiUrl = "https://demo.connect.athom.com",
            saveAsActive = true
        )
        saveGeofenceDeviceIds(listOf("demo_gate_1", "demo_garage_1", "demo_door_1"), "demo")
    }

    /**
     * Generates a preference key scoped to the currently active Homey hub.
     *
     * @private
     * @param baseKey The original setting key (e.g. `"home_source"`).
     * @return A scoped key (e.g. `"home_source_abc123"`) or [baseKey] if no hub is active.
     * @example
     * ```kotlin
     * val key = _getScopedKey("home_source")
     * ```
     */
    private fun _getScopedKey(baseKey: String): String {
        val activeId = getSelectedHomeyId() ?: return baseKey
        return "${baseKey}_$activeId"
    }

    /**
     * Builds and returns the [EncryptedSharedPreferences] instance.
     *
     * Creates the AES-256 master key in the Android Keystore on first call.
     *
     * @private
     * @return The [SharedPreferences] backed by encryption.
     * @example
     * ```kotlin
     * val encryptedPrefs = _buildEncryptedPrefs()
     * ```
     */
    private fun _buildEncryptedPrefs(): SharedPreferences {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        return EncryptedSharedPreferences.create(
            PREFS_FILE_NAME,
            masterKeyAlias,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }
}
