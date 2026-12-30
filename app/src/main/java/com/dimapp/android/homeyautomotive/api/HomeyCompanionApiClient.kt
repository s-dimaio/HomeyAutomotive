package com.dimapp.android.homeyautomotive.api

import android.util.Log
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Factory for creating [HomeyCompanionApiService] Retrofit instances.
 *
 * Authentication endpoints (`/auth/...`) are public (no bearer token required).
 * Protected endpoints automatically receive `Authorization: Bearer <token>` and `?token=<token>`
 * via [tokenProvider], and automatically retry once after silent token rotation via [tokenRefresher]
 * when HTTP 401 is returned.
 *
 * The base URL is dynamic because it depends on the user's Homey ID:
 * `https://{homeyId}.connect.athom.com/api/app/com.dimapp.aaos/`
 *
 * Service instances are cached thread-safely by Homey ID using [ConcurrentHashMap] to reuse
 * the shared [OkHttpClient] connection pool across polling ticks and background workers.
 *
 * @public
 * @example
 * ```kotlin
 * val service = HomeyCompanionApiClient.create(
 *     homeyId = storage.getSelectedHomeyId()!!,
 *     debug   = BuildConfig.DEBUG
 * )
 * val response = service.startAuth(StartAuthRequest(sessionId))
 * ```
 */
object HomeyCompanionApiClient {

    // ── Private constants ──────────────────────────────────────────────────────

    private const val TIMEOUT_SECONDS = 30L

    /** App ID of the Homey Companion App as registered in the Homey App Store. */
    private const val COMPANION_APP_ID = "com.dimapp.aaos"

    // ── Private state ─────────────────────────────────────────────────────────

    /**
     * Shared [OkHttpClient] reused across all service instances.
     * Initialized once (with or without debug logging, based on the first call).
     */
    @Volatile
    private var sharedOkHttpClient: OkHttpClient? = null

    /**
     * Thread-safe cache of [HomeyCompanionApiService] instances keyed by Homey ID.
     * Prevents redundant object creation during frequent polling cycles and background workers.
     */
    private val serviceCache = ConcurrentHashMap<String, HomeyCompanionApiService>()

    /**
     * Optional provider lambda returning the active session token for a given hubId.
     * When present, non-`/auth/` requests will have `Authorization: Bearer <token>` attached
     * unless an Authorization header is already set.
     */
    @Volatile
    var tokenProvider: ((hubId: String?) -> String?)? = null

    /**
     * Optional suspending refresher lambda invoked when a protected companion endpoint
     * returns HTTP 401. Returns `true` if a fresh token was stored and the request should be retried.
     */
    @Volatile
    var tokenRefresher: (suspend (failedBearer: String?, hubId: String?) -> Boolean)? = null

    // ── Public Methods ─────────────────────────────────────────────────────────

    /**
     * Returns (or creates and caches) a [HomeyCompanionApiService] for the given Homey instance.
     *
     * The base URL is built as:
     * `https://{homeyId}.connect.athom.com/api/app/com.dimapp.aaos/`
     *
     * Subsequent calls with the same [homeyId] return the cached instance without allocating
     * new objects, making this safe to call during high-frequency polling loops.
     *
     * @public
     * @param homeyId The Homey instance ID (e.g. `"abc123"`), used to build the base URL.
     * @param debug   If `true`, enables HTTP BASIC-level logging (applied only on first creation).
     * @return A ready-to-use [HomeyCompanionApiService] instance.
     * @example
     * ```kotlin
     * val service = HomeyCompanionApiClient.create(homeyId = "abc123")
     * ```
     */
    fun create(homeyId: String, debug: Boolean = false): HomeyCompanionApiService {
        serviceCache[homeyId]?.let { return it }

        val baseUrl = "https://$homeyId.connect.athom.com/api/app/$COMPANION_APP_ID/"
        val client  = _getOrBuildOkHttpClient(debug)

        val created = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(HomeyCompanionApiService::class.java)

        return serviceCache.putIfAbsent(homeyId, created) ?: created
    }

    // ── Private Methods ────────────────────────────────────────────────────────

    /**
     * Returns the shared [OkHttpClient], creating it thread-safely on first use.
     *
     * The client is not recreated on subsequent calls, regardless of the [debug] flag value.
     * This is intentional: the client is built once and shared across all Homey ID instances
     * to maximise TCP connection pool reuse during polling.
     *
     * @private
     * @param debug If `true` and the client has not been created yet, enables BASIC-level logging.
     * @return The shared [OkHttpClient] instance.
     * @example
     * ```kotlin
     * val client = _getOrBuildOkHttpClient(debug = false)
     * ```
     */
    private fun _getOrBuildOkHttpClient(debug: Boolean): OkHttpClient {
        return sharedOkHttpClient ?: synchronized(this) {
            sharedOkHttpClient ?: _buildOkHttpClient(debug).also { sharedOkHttpClient = it }
        }
    }

    /**
     * Builds a shared [OkHttpClient] with timeouts, token injection, automatic HTTP 401
     * silent refresh retry for protected endpoints, and sanitized error logging.
     *
     * @private
     * @param debug If `true`, adds a BASIC-level [HttpLoggingInterceptor] with redacted headers.
     * @return Configured [OkHttpClient].
     * @example
     * ```kotlin
     * val client = _buildOkHttpClient(debug = BuildConfig.DEBUG)
     * ```
     */
    private fun _buildOkHttpClient(debug: Boolean): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val originalRequest = chain.request()
                val path = originalRequest.url.encodedPath
                val isAuthEndpoint = path.contains("/auth/")
                val host = originalRequest.url.host
                val hubId = if (host.contains(".connect.athom.com")) {
                    host.substringBefore(".connect.athom.com")
                } else {
                    null
                }

                val token = if (!isAuthEndpoint) tokenProvider?.invoke(hubId) else null
                val requestBuilder = originalRequest.newBuilder()
                if (!isAuthEndpoint && !token.isNullOrBlank()) {
                    if (originalRequest.header("Authorization") == null) {
                        requestBuilder.header("Authorization", "Bearer $token")
                    }
                    val urlWithToken = originalRequest.url.newBuilder()
                        .setQueryParameter("token", token)
                        .build()
                    requestBuilder.url(urlWithToken)
                }

                val response = chain.proceed(requestBuilder.build())

                // Attempt one silent refresh + retry when a protected companion endpoint returns 401
                if (!isAuthEndpoint && response.code == 401 && tokenRefresher != null) {
                    val failedBearer = if (!token.isNullOrBlank()) "Bearer $token" else null
                    val isRefreshed = runBlocking {
                        try {
                            tokenRefresher?.invoke(failedBearer, hubId) == true
                        } catch (e: Exception) {
                            Log.e("HomeyCompanionApiClient", "[HomeyCompanionApiClient:intercept] Silent token refresh failed: ${e.message}")
                            false
                        }
                    }
                    if (isRefreshed) {
                        val newToken = tokenProvider?.invoke(hubId)
                        if (!newToken.isNullOrBlank()) {
                            response.close()
                            val retryBuilder = originalRequest.newBuilder()
                                .header("Authorization", "Bearer $newToken")
                            val retryUrl = originalRequest.url.newBuilder()
                                .setQueryParameter("token", newToken)
                                .build()
                            retryBuilder.url(retryUrl)
                            return@addInterceptor chain.proceed(retryBuilder.build())
                        }
                    }
                }

                response
            }
            .addInterceptor { chain ->
                val request = chain.request()
                val response = chain.proceed(request)
                if (!response.isSuccessful) {
                    val peekBody = try { response.peekBody(2048).string() } catch (_: Exception) { "<unavailable>" }
                    Log.e("HomeyCompanionApiClient", "[HomeyCompanionApiClient:intercept] [${request.method}] ${request.url.encodedPath} failed with HTTP ${response.code}: ${SanitizedHttpLogger.sanitize(peekBody)}")
                }
                response
            }

        if (debug) {
            val loggingInterceptor = HttpLoggingInterceptor(SanitizedHttpLogger("OkHttpClient.Companion")).apply {
                level = HttpLoggingInterceptor.Level.BASIC
                redactHeader("Authorization")
                redactHeader("x-homey-id")
            }
            builder.addInterceptor(loggingInterceptor)
        }

        return builder.build()
    }
}
