package com.dimapp.android.homeyautomotive.api

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Query

// ── Request / Response DTOs ───────────────────────────────────────────────────

/**
 * Request body for `POST /auth/start`.
 *
 * @property sessionId A 64-character hex string generated with [java.security.SecureRandom]
 *                     by the AAOS app. Used as a unique, unguessable session identifier.
 */
@Keep
data class StartAuthRequest(
    @field:SerializedName("sessionId") val sessionId: String
)

/**
 * Response body from `POST /auth/start`.
 *
 * @property authUrl The Athom authorization URL (with `redirect_uri=callback.athom.com/...`)
 *                   to be displayed as a QR code on the car screen.
 */
@Keep
data class StartAuthResponse(
    @field:SerializedName("authUrl") val authUrl: String
)

/**
 * Response body from `GET /auth/poll`.
 *
 * @property status   Current session state: `"pending"`, `"complete"`, or `"expired"`.
 * @property token    Token payload, present only when [status] is `"complete"`.
 */
@Keep
data class PollAuthResponse(
    @field:SerializedName("status") val status: String,
    @field:SerializedName("token") val token: CompanionToken? = null,
)

/**
 * Geographical coordinates of the Homey hub.
 */
@Keep
data class HomeLocationDto(
    @field:SerializedName("latitude") val latitude: Double,
    @field:SerializedName("longitude") val longitude: Double
)

/**
 * Barrier device IDs configured for near-home proximity notifications.
 */
@Keep
data class GeofenceConfigDto(
    @field:SerializedName("deviceIds") val deviceIds: List<String> = emptyList()
)

/**
 * Request body for `POST /geofence/event`.
 *
 * @property transition The geofence transition type: `"enter"` or `"exit"`.
 */
@Keep
data class GeofenceEventRequest(
    @field:SerializedName("transition") val transition: String
)

/**
 * Response body from `POST /geofence/event`.
 *
 * @property success Whether the flow card was successfully fired on Homey Pro.
 * @property triggered The identifier of the triggered flow card (e.g. `"geofence_enter"`).
 */
@Keep
data class GeofenceEventResponse(
    @field:SerializedName("success") val success: Boolean,
    @field:SerializedName("triggered") val triggered: String? = null
)

/**
 * Thermometer classification configuration mapping device ID to mode:
 * "indoor", "outdoor", or "ignored", with optional list of allowed climate classes.
 *
 * @property config Map of device UUID to mode ("indoor", "outdoor", "ignored").
 * @property allowedClasses List of allowed device classes for climate temperature calculation.
 */
@Keep
data class ThermometersConfigDto(
    @field:SerializedName("config") val config: Map<String, String> = emptyMap(),
    @field:SerializedName("allowed_classes") val allowedClasses: List<String>? = null
)

/**
 * Single custom device slot configured for the Home Overview row.
 *
 * Public data class.
 *
 * @property deviceId Homey device UUID to read from the already-fetched device registry.
 * @property capabilityId Capability identifier to display (e.g. `"homealarm_state"`, `"measure_power"`).
 * @property label Optional short display label overriding the device name.
 */
@Keep
data class HomeOverviewCustomDeviceDto(
    @field:SerializedName("deviceId") val deviceId: String = "",
    @field:SerializedName("capabilityId") val capabilityId: String = "",
    @field:SerializedName("label") val label: String = ""
)

/**
 * Configuration returned by `GET /overview` from the Homey AAOS Companion App.
 *
 * Public data class.
 *
 * @property showIndoorTemp Whether to display average indoor temperature.
 * @property showOutdoorTemp Whether to display average outdoor temperature.
 * @property showLocksStatus Whether to display global locks/barriers status.
 * @property showLightsStatus Whether to display global lights status.
 * @property showPresence Whether to display household presence count.
 * @property customDevices Up to 2 custom device slots to display in the overview row.
 * @property presentUsersCount Aggregate number of present users computed server-side by the Companion App (only when [showPresence] is `true`).
 * @property presentUsersNames Alphabetically sorted first names of present users computed server-side (only when [showPresence] is `true`).
 */
@Keep
data class HomeOverviewConfigDto(
    @field:SerializedName("showIndoorTemp") val showIndoorTemp: Boolean = true,
    @field:SerializedName("showOutdoorTemp") val showOutdoorTemp: Boolean = true,
    @field:SerializedName("showLocksStatus") val showLocksStatus: Boolean = true,
    @field:SerializedName("showLightsStatus") val showLightsStatus: Boolean = true,
    @field:SerializedName("showPresence") val showPresence: Boolean = false,
    @field:SerializedName("customDevices") val customDevices: List<HomeOverviewCustomDeviceDto> = emptyList(),
    @field:SerializedName("presentUsersCount") val presentUsersCount: Int? = null,
    @field:SerializedName("presentUsersNames") val presentUsersNames: List<String>? = null
)


/**
 * Token payload delivered by the Homey Companion App after successful authorization.
 *
 * Note: The Companion App is Hub-centric and does not have access to the list of other
 * Athom account hubs. Additional hubs must be added manually via Homey ID.
 *
 * @property session_token       The scoped user session token for the Hub.
 * @property homey_id            The Hub ID.
 * @property homey_name          The Hub display name.
 * @property homey_api_url       The Hub API URL.
 * @property athom_refresh_token The refresh secret for silent token rotation.
 * @property user                The user profile payload.
 * @property location            Geographical coordinates of the Homey hub.
 */
@Keep
data class CompanionToken(
    @field:SerializedName("session_token") val session_token: String,
    @field:SerializedName("homey_id") val homey_id: String?,
    @field:SerializedName("homey_name") val homey_name: String?,
    @field:SerializedName("homey_api_url") val homey_api_url: String?,
    @field:SerializedName("athom_refresh_token") val athom_refresh_token: String?,
    @field:SerializedName("user") val user: UserPayload?,
    @field:SerializedName("location") val location: HomeLocationDto? = null
)

/**
 * User profile payload from the companion app.
 */
@Keep
data class UserPayload(
    @field:SerializedName("id") val id: String?,
    @field:SerializedName("name") val name: String?,
    @field:SerializedName("email") val email: String?
)

/**
 * Generic Homey hub payload used locally to represent saved hubs.
 */
@Keep
data class HomeyPayload(
    @field:SerializedName("id") val id: String,
    @field:SerializedName("name") val name: String,
    @field:SerializedName("api_url") val api_url: String
)

/**
 * Request body for `POST /auth/refresh`.
 *
 * @property athom_refresh_token The refresh token obtained previously from the Athom Cloud.
 */
@Keep
data class RefreshAuthRequest(
    @field:SerializedName("athom_refresh_token") val athom_refresh_token: String
)

/**
 * Response body from `POST /auth/refresh`.
 *
 * @property session_token The renewed scoped user session token for the Hub.
 * @property athom_refresh_token The new refresh token to use for the next rotation.
 */
@Keep
data class RefreshAuthResponse(
    @field:SerializedName("session_token") val session_token: String,
    @field:SerializedName("athom_refresh_token") val athom_refresh_token: String
)

// ── Retrofit Service ──────────────────────────────────────────────────────────

/**
 * Retrofit interface for the endpoints exposed by the Homey AAOS Companion App.
 *
 * Authentication endpoints (`/auth/...`) are public (`"public": true`).
 * Protected endpoints (`/location`, `/geofence`, `/geofence/event`, `/thermometers`, `/overview`)
 * require a valid scoped user session token injected by [HomeyCompanionApiClient].
 *
 * Base URL: `https://{homeyId}.connect.athom.com/api/app/com.dimapp.aaos/`
 *
 * @see HomeyCompanionApiClient
 */
interface HomeyCompanionApiService {

    /**
     * Starts a new OAuth2 auth session on the Homey Companion App.
     *
     * The companion app calls `createOAuth2Callback` internally and returns the
     * Athom authorization URL (with `redirect_uri=callback.athom.com`).
     *
     * @public
     * @param body [StartAuthRequest] containing the AAOS-generated [StartAuthRequest.sessionId].
     * @return [StartAuthResponse] with the authorization URL to render as QR code.
     * @example
     * ```kotlin
     * val res = companionService.startAuth(StartAuthRequest(sessionId))
     * ```
     */
    @POST("auth/start")
    suspend fun startAuth(@Body body: StartAuthRequest): StartAuthResponse

    /**
     * Polls the Homey Companion App for the current status of an auth session.
     *
     * Should be called every ~3 seconds until [PollAuthResponse.status] is `"complete"`
     * or `"expired"`. When `"complete"`, the response includes [PollAuthResponse.token]
     * and the session is immediately deleted server-side (one-time delivery).
     *
     * @public
     * @param session The session identifier matching a previous [startAuth] call.
     * @return [PollAuthResponse] with the current session state.
     * @example
     * ```kotlin
     * val poll = companionService.pollAuth(sessionId)
     * ```
     */
    @GET("auth/poll")
    suspend fun pollAuth(@Query("session") session: String): PollAuthResponse

    /**
     * Attempts to refresh the Hub session token using the stored refresh token.
     *
     * Enables silent token rotation without requiring user intervention.
     *
     * @public
     * @param body [RefreshAuthRequest] containing the valid refresh token.
     * @return [RefreshAuthResponse] with the new session_token and refresh token.
     * @example
     * ```kotlin
     * val refreshed = companionService.refreshAuth(RefreshAuthRequest(refreshSecret))
     * ```
     */
    @POST("auth/refresh")
    suspend fun refreshAuth(@Body body: RefreshAuthRequest): RefreshAuthResponse

    /**
     * Retrieves the home coordinates configured on the Homey Pro hub.
     *
     * @public
     * @return [HomeLocationDto] containing latitude and longitude.
     * @example
     * ```kotlin
     * val location = companionService.getLocation()
     * ```
     */
    @GET("location")
    suspend fun getLocation(): HomeLocationDto

    /**
     * Retrieves the list of barrier device IDs configured for proximity alerts.
     *
     * @public
     * @return [GeofenceConfigDto] containing configured device IDs.
     * @example
     * ```kotlin
     * val config = companionService.getGeofenceConfig()
     * ```
     */
    @GET("geofence")
    suspend fun getGeofenceConfig(): GeofenceConfigDto

    /**
     * Reports a geofence transition event (arrival or departure) to the companion app,
     * triggering in-car Flow Trigger Cards on Homey Pro.
     *
     * @public
     * @param body [GeofenceEventRequest] specifying `"enter"` or `"exit"`.
     * @return [GeofenceEventResponse] indicating trigger status.
     * @example
     * ```kotlin
     * val response = companionService.postGeofenceEvent(GeofenceEventRequest("enter"))
     * ```
     */
    @POST("geofence/event")
    suspend fun postGeofenceEvent(@Body body: GeofenceEventRequest): GeofenceEventResponse

    /**
     * Retrieves the thermometer configuration mapping device IDs to classification modes.
     *
     * @public
     * @return [ThermometersConfigDto] containing map of device ID to mode ("indoor", "outdoor", "ignored").
     * @example
     * ```kotlin
     * val config = companionService.getThermometersConfig()
     * ```
     */
    @GET("thermometers")
    suspend fun getThermometersConfig(): ThermometersConfigDto

    /**
     * Retrieves the Home Overview customization configuration.
     *
     * @public
     * @return [HomeOverviewConfigDto] describing visible metrics and up to 2 custom device slots.
     * @example
     * ```kotlin
     * val overview = companionService.getOverviewConfig()
     * ```
     */
    @GET("overview")
    suspend fun getOverviewConfig(): HomeOverviewConfigDto
}
