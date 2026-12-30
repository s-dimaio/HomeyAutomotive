package com.dimapp.android.homeyautomotive.geofence

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * BroadcastReceiver restoring geofence perimeters after vehicle reboot or app upgrade.
 */
class BootReceiver : BroadcastReceiver() {

    private val TAG = "BootReceiver"

    /**
     * Re-registers saved geofences after device reboot or app package replacement.
     *
     * @public
     * @param context Application context.
     * @param intent System broadcast intent (`ACTION_BOOT_COMPLETED` or `ACTION_MY_PACKAGE_REPLACED`).
     * @example
     * ```kotlin
     * // Invoked automatically by Android after boot or app upgrade.
     * bootReceiver.onReceive(context, intent)
     * ```
     */
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        Log.d(TAG, "[BootReceiver:onReceive] Received broadcast action: $action")
        when (action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                GeofenceManager.reregisterFromStorage(context)
            }
        }
    }
}
