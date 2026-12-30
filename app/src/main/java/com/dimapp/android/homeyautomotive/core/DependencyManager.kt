package com.dimapp.android.homeyautomotive.core

import android.content.Context
import android.util.Log
import com.dimapp.android.homeyautomotive.BuildConfig
import com.dimapp.android.homeyautomotive.api.HomeyApiClient
import com.dimapp.android.homeyautomotive.api.HomeyApiService
import com.dimapp.android.homeyautomotive.api.HomeyCompanionApiClient
import com.dimapp.android.homeyautomotive.api.SanitizedHttpLogger
import com.dimapp.android.homeyautomotive.auth.HomeyAuthRepository
import com.dimapp.android.homeyautomotive.repository.DashboardRepository
import com.dimapp.android.homeyautomotive.repository.DeviceRepository
import com.dimapp.android.homeyautomotive.repository.FlowRepository
import com.dimapp.android.homeyautomotive.storage.TokenStorage
import okhttp3.OkHttpClient

/**
 * Service Locator for managing shared application dependencies.
 *
 * This singleton ensures that heavy resources like [OkHttpClient], [Retrofit] instances,
 * and Repositories are instantiated only once and shared across screens, reducing 
 * memory usage and connection overhead.
 */
object DependencyManager {
    private const val TAG = "DependencyManager"

    private var _storage: TokenStorage? = null
    private var _okHttpClient: OkHttpClient? = null
    private var _authRepository: HomeyAuthRepository? = null
    
    private var _deviceRepository: DeviceRepository? = null
    private var _dashboardRepository: DashboardRepository? = null
    private var _flowRepository: FlowRepository? = null

    private var _apiService: HomeyApiService? = null
    private var _lastBaseUrl: String? = null

    /**
     * Gets or creates the shared [TokenStorage] and wires [HomeyCompanionApiClient.tokenProvider]
     * and [HomeyCompanionApiClient.tokenRefresher].
     *
     * @public
     * @param context Application context.
     * @return The singleton [TokenStorage] instance.
     * @example
     * ```kotlin
     * val storage = DependencyManager.getTokenStorage(carContext)
     * ```
     */
    @Synchronized
    fun getTokenStorage(context: Context): TokenStorage {
        if (_storage == null) {
            val appContext = context.applicationContext
            _storage = TokenStorage(appContext)
            HomeyCompanionApiClient.tokenProvider = { hubId ->
                _storage?.getHubSessionToken(hubId)
            }
            HomeyCompanionApiClient.tokenRefresher = { failedBearer, hubId ->
                getAuthRepository(appContext).refreshHubSessionToken(failedBearer, hubId)
            }
        }
        return _storage!!
    }

    /**
     * Gets or creates the shared [HomeyAuthRepository].
     *
     * @public
     * @param context Application context.
     * @return The singleton [HomeyAuthRepository] instance.
     * @example
     * ```kotlin
     * val authRepo = DependencyManager.getAuthRepository(carContext)
     * ```
     */
    @Synchronized
    fun getAuthRepository(context: Context): HomeyAuthRepository {
        if (_authRepository == null) {
            _authRepository = HomeyAuthRepository(
                context.applicationContext,
                getTokenStorage(context)
            )
        }
        return _authRepository!!
    }

    /**
     * Gets or creates a shared [OkHttpClient] used for all Homey API calls.
     *
     * @public
     * @param context Application context.
     * @return The singleton [OkHttpClient] equipped with token injection.
     * @example
     * ```kotlin
     * val client = DependencyManager.getOkHttpClient(carContext)
     * ```
     */
    @Synchronized
    fun getOkHttpClient(context: Context): OkHttpClient {
        if (_okHttpClient == null) {
            val authRepo = getAuthRepository(context)
            _okHttpClient = HomeyApiClient.buildSharedOkHttpClient(authRepo, BuildConfig.DEBUG)
            Log.d(TAG, "[DependencyManager:getOkHttpClient] Shared OkHttpClient initialized.")
        }
        return _okHttpClient!!
    }

    /**
     * Returns a [HomeyApiService] instance pointed at the currently selected Homey Hub.
     *
     * Rebuilds the Retrofit service automatically if the Base URL has changed
     * (e.g. after switching hubs in settings).
     *
     * @public
     * @param context Application context.
     * @return The [HomeyApiService] instance, or `null` if no hub is selected.
     * @example
     * ```kotlin
     * val api = DependencyManager.getApiService(carContext)
     * ```
     */
    @Synchronized
    fun getApiService(context: Context): HomeyApiService? {
        val storage = getTokenStorage(context)
        val baseUrl = storage.getBaseUrl() ?: return null

        if (_apiService == null || baseUrl != _lastBaseUrl) {
            Log.d(TAG, "[DependencyManager:getApiService] Building HomeyApiService for URL: ${SanitizedHttpLogger.sanitize(baseUrl)}")
            val client = getOkHttpClient(context)
            _apiService = HomeyApiClient.createWithClient(baseUrl, client)
            _lastBaseUrl = baseUrl
        }
        return _apiService
    }

    /**
     * Singleton accessor for [DeviceRepository].
     *
     * @public
     * @param context Application context.
     * @return The singleton [DeviceRepository] instance.
     * @example
     * ```kotlin
     * val deviceRepo = DependencyManager.getDeviceRepository(carContext)
     * ```
     */
    @Synchronized
    fun getDeviceRepository(context: Context): DeviceRepository {
        if (_deviceRepository == null) {
            _deviceRepository = DeviceRepository(
                context.applicationContext,
                getTokenStorage(context),
                getAuthRepository(context)
            )
        }
        return _deviceRepository!!
    }

    /**
     * Singleton accessor for [DashboardRepository].
     *
     * @public
     * @param context Application context.
     * @return The singleton [DashboardRepository] instance.
     * @example
     * ```kotlin
     * val dashboardRepo = DependencyManager.getDashboardRepository(carContext)
     * ```
     */
    @Synchronized
    fun getDashboardRepository(context: Context): DashboardRepository {
        if (_dashboardRepository == null) {
            _dashboardRepository = DashboardRepository(
                context.applicationContext,
                getTokenStorage(context),
                getAuthRepository(context)
            )
        }
        return _dashboardRepository!!
    }

    /**
     * Singleton accessor for [FlowRepository].
     *
     * @public
     * @param context Application context.
     * @return The singleton [FlowRepository] instance.
     * @example
     * ```kotlin
     * val flowRepo = DependencyManager.getFlowRepository(carContext)
     * ```
     */
    @Synchronized
    fun getFlowRepository(context: Context): FlowRepository {
        if (_flowRepository == null) {
            _flowRepository = FlowRepository(
                context.applicationContext,
                getTokenStorage(context),
                getAuthRepository(context)
            )
        }
        return _flowRepository!!
    }
}
