package com.dimapp.android.homeyautomotive

import android.content.Intent
import android.util.Log
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import com.dimapp.android.homeyautomotive.core.DependencyManager
import com.dimapp.android.homeyautomotive.geofence.GeofenceReceiver
import com.dimapp.android.homeyautomotive.screens.HomeyIdSetupScreen
import com.dimapp.android.homeyautomotive.screens.HomeySelectionScreen
import com.dimapp.android.homeyautomotive.screens.MainTabScreen

/**
 * Entry point for the Homey Automotive Car App.
 *
 * Extends [CarAppService] and declares the IOT category in AndroidManifest.xml.
 * Validates all hosts for development; restrict to Volvo-signed hosts for production.
 *
 * @see <a href="https://developer.android.com/training/cars/apps/iot">IOT Car Apps</a>
 */
class HomeyCarAppService : CarAppService() {

    /**
     * Returns the host validator configured for the Car App Library.
     *
     * Employs a dual-mode validation strategy:
     * - In debug builds ([BuildConfig.DEBUG] is `true`), permits all hosts via [HostValidator.ALLOW_ALL_HOSTS_VALIDATOR].
     * - In release builds ([BuildConfig.DEBUG] is `false`), restricts host connections to validated
     *   Google Automotive Services (GAS) and approved OEM hosts via `hosts_allowlist_sample`.
     *
     * @public
     * @return A configured [HostValidator] instance appropriate for the current build variant.
     * @example
     * ```kotlin
     * val validator = service.createHostValidator()
     * ```
     */
    override fun createHostValidator(): HostValidator {
        return if (BuildConfig.DEBUG) {
            Log.d("HomeyCarAppService", "[HomeyCarAppService:createHostValidator] Allowing all hosts (DEBUG mode)")
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            Log.i("HomeyCarAppService", "[HomeyCarAppService:createHostValidator] Enforcing strict HostValidator with allowed hosts allowlist (RELEASE mode)")
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }
    }

    /**
     * Creates the single [Session] for this Car App.
     *
     * @public
     * @return A new [HomeySession] instance.
     * @example
     * ```kotlin
     * val session = service.onCreateSession()
     * ```
     */
    override fun onCreateSession(): Session {
        return HomeySession()
    }
}

/**
 * Manages the lifecycle of the Homey Automotive Car App session.
 *
 * Direct routing logic avoiding intermediate "ghost" screens:
 * - Active hub configured or Demo mode -> [MainTabScreen] directly as root.
 * - Hubs configured but none selected -> [HomeySelectionScreen]
 * - First run / no hubs configured -> [HomeyIdSetupScreen] directly as root.
 */
class HomeySession : Session() {

    /**
     * Called when the session is first created. Returns the initial screen.
     *
     * Reads authentication state directly from [com.dimapp.android.homeyautomotive.storage.TokenStorage]:
     * - Demo mode or active authenticated hub -> [MainTabScreen] directly as root.
     * - Saved hubs exist without active selection -> [HomeySelectionScreen].
     * - No hubs configured -> [HomeyIdSetupScreen] directly as root.
     *
     * @public
     * @param intent The intent that started the session.
     * @return The initial [Screen] to display.
     * @example
     * ```kotlin
     * val startScreen = session.onCreateScreen(intent)
     * ```
     */
    override fun onCreateScreen(intent: Intent): Screen {
        Log.i("HomeySession", "[HomeySession:onCreateScreen] Host validated successfully. Routing to initial screen.")
        val storage = DependencyManager.getTokenStorage(carContext)
        val selectedHubId = storage.getSelectedHomeyId()
        val allHubs = storage.getAllHubTokens()

        if (storage.isDemoMode()) {
            GeofenceReceiver.postDemoArrivalNotification(carContext)
            return MainTabScreen(carContext)
        }

        return if (!selectedHubId.isNullOrBlank() && allHubs.containsKey(selectedHubId)) {
            MainTabScreen(carContext)
        } else if (allHubs.isNotEmpty()) {
            HomeySelectionScreen(carContext, showBackButton = false)
        } else {
            HomeyIdSetupScreen(carContext, initialId = selectedHubId ?: "", isAddingHub = false)
        }
    }
}
