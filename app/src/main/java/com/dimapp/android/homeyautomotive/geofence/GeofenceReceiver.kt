package com.dimapp.android.homeyautomotive.geofence

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.car.app.notification.CarAppExtender
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.dimapp.android.homeyautomotive.BuildConfig
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.api.GeofenceEventRequest
import com.dimapp.android.homeyautomotive.api.HomeyCompanionApiClient
import com.dimapp.android.homeyautomotive.core.DependencyManager
import com.dimapp.android.homeyautomotive.repository.models.CAP_GARAGEDOOR
import com.dimapp.android.homeyautomotive.repository.models.DOOR_CLASSES
import com.dimapp.android.homeyautomotive.repository.models.HomeyDevice
import com.dimapp.android.homeyautomotive.repository.models.HomeyResult
import com.dimapp.android.homeyautomotive.storage.TokenStorage
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * BroadcastReceiver triggered by Google Play Services when entering or exiting the home geofence.
 */
class GeofenceReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "GeofenceReceiver"
        const val CHANNEL_ID = "home_proximity_alerts"
        const val NOTIF_ID_DEPARTURE = 1001
        const val NOTIF_ID_ARRIVAL = 1002
        const val NOTIF_ID_CONFIRMATION = 1003

        /**
         * Triggers an immediate mock arrival notification for Demo Mode / Play Store screenshots.
         *
         * Displays the heads-up notification with action button(s) to open the driveway gate and garage,
         * demonstrating the proximity alert feature without requiring GPS simulation.
         *
         * @public
         * @param context Application context.
         */
        fun postDemoArrivalNotification(context: Context) {
            val nm = NotificationManagerCompat.from(context)
            _ensureNotificationChannel(context, nm)

            val gateName = context.getString(R.string.demo_device_main_gate)
            val garageName = context.getString(R.string.demo_device_main_garage)
            val title = context.getString(R.string.geofence_notif_arrival_title)
            val text = context.getString(R.string.geofence_notif_arrival_single, gateName)

            val builder = _createNotificationBuilder(context, title, text, NOTIF_ID_ARRIVAL)

            val openGateLabel = context.getString(R.string.geofence_action_open, gateName)
            val gateIntent = _createActionPendingIntent(
                context = context,
                action = "open",
                deviceIds = "demo_gate_1",
                capabilityIds = CAP_GARAGEDOOR,
                deviceName = gateName,
                notifId = NOTIF_ID_ARRIVAL,
                requestCodeIndex = 0
            )
            builder.addAction(
                R.drawable.ic_tab_lock,
                openGateLabel,
                gateIntent
            )

            val openGarageLabel = context.getString(R.string.geofence_action_open, garageName)
            val garageIntent = _createActionPendingIntent(
                context = context,
                action = "open",
                deviceIds = "demo_garage_1",
                capabilityIds = CAP_GARAGEDOOR,
                deviceName = garageName,
                notifId = NOTIF_ID_ARRIVAL,
                requestCodeIndex = 1
            )
            builder.addAction(
                R.drawable.ic_tab_lock,
                openGarageLabel,
                garageIntent
            )

            try {
                nm.notify(NOTIF_ID_ARRIVAL, builder.build())
                Log.d(TAG, "[GeofenceReceiver:postDemoArrivalNotification] Demo arrival notification posted with Gate & Garage actions.")
            } catch (e: SecurityException) {
                Log.w(TAG, "[GeofenceReceiver:postDemoArrivalNotification] Notification permission not granted: ${e.message}")
            }
        }

        /**
         * Builds the base high-priority notification builder extended for AAOS display.
         *
         * @private
         * @param context Application context.
         * @param title Notification title text.
         * @param text Notification body text.
         * @param notifId Unique notification identifier.
         * @return Configured [NotificationCompat.Builder].
         * @example
         * ```kotlin
         * val builder = _createNotificationBuilder(context, "Near home", "Gate is closed", NOTIF_ID_ARRIVAL)
         * ```
         */
        private fun _createNotificationBuilder(
            context: Context,
            title: String,
            text: String,
            notifId: Int
        ): NotificationCompat.Builder {
            val contentIntent = PendingIntent.getActivity(
                context,
                notifId,
                Intent(context, androidx.car.app.activity.CarAppActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tab_lock)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setTimeoutAfter(20 * 60_000L) // 20 minutes
                .extend(
                    CarAppExtender.Builder()
                        .setImportance(NotificationManagerCompat.IMPORTANCE_HIGH)
                        .build()
                )
        }

        /**
         * Creates an immutable broadcast [PendingIntent] targeting [NotifActionReceiver]
         * for a notification quick action button.
         *
         * @private
         * @param context Application context.
         * @param action Action operation (`"open"` or `"close"`).
         * @param deviceIds Comma-separated target device UUIDs.
         * @param capabilityIds Comma-separated capability IDs aligned with [deviceIds].
         * @param deviceName Human-readable barrier name shown in feedback.
         * @param notifId Parent notification identifier to dismiss on tap.
         * @param requestCodeIndex Slot index ensuring unique request codes across actions.
         * @return Immutable broadcast [PendingIntent].
         * @example
         * ```kotlin
         * val pi = _createActionPendingIntent(context, "open", id, "garagedoor_closed", "Gate", NOTIF_ID_ARRIVAL, 0)
         * ```
         */
        private fun _createActionPendingIntent(
            context: Context,
            action: String,
            deviceIds: String,
            capabilityIds: String,
            deviceName: String,
            notifId: Int,
            requestCodeIndex: Int
        ): PendingIntent {
            val intent = Intent(context, NotifActionReceiver::class.java).apply {
                putExtra("op", action)
                putExtra("deviceIds", deviceIds)
                putExtra("capabilityIds", capabilityIds)
                putExtra("deviceName", deviceName)
                putExtra("notifId", notifId)
            }
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val uniqueRequestCode = notifId * 100 + requestCodeIndex
            return PendingIntent.getBroadcast(context, uniqueRequestCode, intent, flags)
        }

        /**
         * Ensures the high-importance proximity alert notification channel exists.
         *
         * @private
         * @param context Application context.
         * @param nm [NotificationManagerCompat] instance.
         * @example
         * ```kotlin
         * _ensureNotificationChannel(context, nm)
         * ```
         */
        private fun _ensureNotificationChannel(context: Context, nm: NotificationManagerCompat) {
            val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName(context.getString(R.string.geofence_channel_name))
                .setDescription(context.getString(R.string.geofence_channel_desc))
                .build()
            nm.createNotificationChannel(channel)
        }
    }

    /**
     * Handles incoming Google Play Services geofence transition broadcasts asynchronously.
     *
     * @public
     * @param context Application context.
     * @param intent Geofencing transition broadcast intent.
     * @example
     * ```kotlin
     * // Invoked by Android BroadcastReceiver framework on geofence enter/exit.
     * receiver.onReceive(context, intent)
     * ```
     */
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError()) {
            Log.e(TAG, "[GeofenceReceiver:onReceive] Geofencing error code: ${event.errorCode}")
            return
        }

        val transition = event.geofenceTransition
        val transitionName = when (transition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> "ENTER"
            Geofence.GEOFENCE_TRANSITION_EXIT -> "EXIT"
            else -> "UNKNOWN"
        }

        Log.d(TAG, "[GeofenceReceiver:onReceive] Geofence transition detected: $transitionName")

        val storage = DependencyManager.getTokenStorage(context)

        val timeStamp = java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.SHORT, java.text.DateFormat.SHORT
        ).format(java.util.Date())
        storage.setLastFenceEvent("$transitionName at $timeStamp")

        if (transition != Geofence.GEOFENCE_TRANSITION_ENTER && transition != Geofence.GEOFENCE_TRANSITION_EXIT) {
            return
        }

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                _handleTransition(context, transition, storage)
            } catch (e: Exception) {
                Log.e(TAG, "[GeofenceReceiver:onReceive] Error during transition processing: ${e.message}", e)
            } finally {
                pendingResult.finish()
            }
        }
    }

    // ── Private Methods ──────────────────────────────────────────────────────────────

    /**
     * Dispatches the Homey Flow trigger event and, when in-car alerts are enabled,
     * posts arrival or departure heads-up notifications for configured barriers.
     *
     * @private
     * @param context Application context.
     * @param transition [Geofence.GEOFENCE_TRANSITION_ENTER] or [Geofence.GEOFENCE_TRANSITION_EXIT].
     * @param storage Shared [TokenStorage] instance.
     * @example
     * ```kotlin
     * _handleTransition(context, Geofence.GEOFENCE_TRANSITION_ENTER, storage)
     * ```
     */
    private suspend fun _handleTransition(
        context: Context,
        transition: Int,
        storage: TokenStorage
    ) {
        // 1. Report transition event to Homey Pro Companion App to trigger in-car Flow Cards unconditionally
        _notifyHomeyGeofenceEvent(context, transition, storage)

        // 2. If in-car proximity alerts are disabled by the user, suppress UI notifications and return
        if (!storage.isGeofenceEnabled()) {
            Log.d(TAG, "[GeofenceReceiver:_handleTransition] In-car alerts disabled by user. Suppressing notification UI.")
            return
        }

        // 3. Silently refresh geofence configuration to pick up any recent changes from Homey companion app
        try {
            val authRepo = DependencyManager.getAuthRepository(context)
            authRepo.refreshHomeLocation()
        } catch (e: Exception) {
            Log.w(TAG, "[GeofenceReceiver:_handleTransition] Could not refresh geofence config: ${e.message}")
        }

        val deviceRepo = DependencyManager.getDeviceRepository(context)
        val result = deviceRepo.getDevices(forceRefresh = true)

        if (result !is HomeyResult.Success) {
            Log.w(TAG, "[GeofenceReceiver:_handleTransition] Could not retrieve devices from Homey.")
            return
        }

        val allowedBarrierIds = storage.getGeofenceDeviceIds()
        if (allowedBarrierIds.isEmpty()) {
            Log.d(TAG, "[GeofenceReceiver:_handleTransition] No barrier devices configured in settings. Skipping notification.")
            return
        }

        val barrierDevices = result.data.filter { device ->
            val clazz = device.deviceClass?.lowercase()
            clazz in DOOR_CLASSES && !device.isLight && !device.isHidden && device.isAvailable && device.id in allowedBarrierIds
        }

        if (barrierDevices.isEmpty()) {
            Log.d(TAG, "[GeofenceReceiver:_handleTransition] No matching active barrier devices found from configured IDs.")
            return
        }

        val nm = NotificationManagerCompat.from(context)
        _ensureNotificationChannel(context, nm)

        if (transition == Geofence.GEOFENCE_TRANSITION_EXIT) {
            _handleDeparture(context, nm, barrierDevices)
        } else if (transition == Geofence.GEOFENCE_TRANSITION_ENTER) {
            _handleArrival(context, nm, barrierDevices)
        }
    }

    /**
     * Posts a departure heads-up notification when any configured barrier remains open/unlocked.
     *
     * @private
     * @param context Application context.
     * @param nm [NotificationManagerCompat] instance.
     * @param barriers Active configured barrier devices.
     * @example
     * ```kotlin
     * _handleDeparture(context, nm, barriers)
     * ```
     */
    private fun _handleDeparture(
        context: Context,
        nm: NotificationManagerCompat,
        barriers: List<HomeyDevice>
    ) {
        nm.cancel(NOTIF_ID_ARRIVAL)

        // For locks and garagedoors, isActive == true means OPEN or UNLOCKED
        val openBarriers = barriers.filter { it.isActive }
        if (openBarriers.isEmpty()) {
            Log.d(TAG, "[GeofenceReceiver:_handleDeparture] All barrier devices are closed/locked.")
            return
        }

        Log.d(TAG, "[GeofenceReceiver:_handleDeparture] Found ${openBarriers.size} open barriers.")

        // Manual prompt notification
        val title = context.getString(R.string.geofence_notif_departure_title)
        val text = if (openBarriers.size == 1) {
            context.getString(R.string.geofence_notif_departure_single, openBarriers[0].name)
        } else {
            context.getString(R.string.geofence_notif_departure_multi, openBarriers.size)
        }

        val builder = _createNotificationBuilder(context, title, text, NOTIF_ID_DEPARTURE)

        // Dedicated action button per device (up to 3 for AAOS notification limit)
        val visibleTargets = openBarriers.take(3)
        visibleTargets.forEachIndexed { index, device ->
            val actionLabel = if (device.primaryCapability == "locked") {
                context.getString(R.string.geofence_action_lock, device.name)
            } else {
                context.getString(R.string.geofence_action_close, device.name)
            }
            builder.addAction(
                R.drawable.ic_tab_lock,
                actionLabel,
                _createActionPendingIntent(context, "close", device.id, device.primaryCapability, device.name, NOTIF_ID_DEPARTURE, index)
            )
        }

        try {
            nm.notify(NOTIF_ID_DEPARTURE, builder.build())
            Log.d(TAG, "[GeofenceReceiver:_handleDeparture] Departure notification posted with ${visibleTargets.size} actions.")
        } catch (e: SecurityException) {
            Log.w(TAG, "[GeofenceReceiver:_handleDeparture] Notification permission not granted: ${e.message}")
        }
    }

    /**
     * Posts an arrival heads-up notification when any configured barrier is closed/locked.
     *
     * @private
     * @param context Application context.
     * @param nm [NotificationManagerCompat] instance.
     * @param barriers Active configured barrier devices.
     * @example
     * ```kotlin
     * _handleArrival(context, nm, barriers)
     * ```
     */
    private fun _handleArrival(
        context: Context,
        nm: NotificationManagerCompat,
        barriers: List<HomeyDevice>
    ) {
        nm.cancel(NOTIF_ID_DEPARTURE)

        // For locks and garagedoors, isActive == false means CLOSED or LOCKED
        val closedBarriers = barriers.filter { !it.isActive }
        if (closedBarriers.isEmpty()) {
            Log.d(TAG, "[GeofenceReceiver:_handleArrival] All barrier devices are already open/unlocked.")
            return
        }

        Log.d(TAG, "[GeofenceReceiver:_handleArrival] Found ${closedBarriers.size} closed barriers.")

        val title = context.getString(R.string.geofence_notif_arrival_title)
        val text = if (closedBarriers.size == 1) {
            context.getString(R.string.geofence_notif_arrival_single, closedBarriers[0].name)
        } else {
            context.getString(R.string.geofence_notif_arrival_multi, closedBarriers.size)
        }

        val builder = _createNotificationBuilder(context, title, text, NOTIF_ID_ARRIVAL)

        // Dedicated action button per device (up to 3 for AAOS notification limit)
        val visibleTargets = closedBarriers.take(3)
        visibleTargets.forEachIndexed { index, device ->
            val actionLabel = if (device.primaryCapability == "locked") {
                context.getString(R.string.geofence_action_unlock, device.name)
            } else {
                context.getString(R.string.geofence_action_open, device.name)
            }
            builder.addAction(
                R.drawable.ic_tab_lock,
                actionLabel,
                _createActionPendingIntent(context, "open", device.id, device.primaryCapability, device.name, NOTIF_ID_ARRIVAL, index)
            )
        }

        try {
            nm.notify(NOTIF_ID_ARRIVAL, builder.build())
            Log.d(TAG, "[GeofenceReceiver:_handleArrival] Arrival notification posted with ${visibleTargets.size} actions.")
        } catch (e: SecurityException) {
            Log.w(TAG, "[GeofenceReceiver:_handleArrival] Notification permission not granted: ${e.message}")
        }
    }

    /**
     * Reports the geofence transition event to Homey Pro via the Companion App,
     * triggering in-car Flow Trigger Cards ("L'auto si sta avvicinando a casa" / "L'auto si è allontanata da casa").
     *
     * Private method.
     *
     * @param context Application context.
     * @param transition [Geofence.GEOFENCE_TRANSITION_ENTER] or [Geofence.GEOFENCE_TRANSITION_EXIT].
     * @param storage TokenStorage instance.
     */
    private suspend fun _notifyHomeyGeofenceEvent(
        context: Context,
        transition: Int,
        storage: TokenStorage
    ) {
        val targetId = storage.getSelectedHomeyId() ?: return
        if (targetId == "demo" || storage.isDemoMode()) {
            Log.d(TAG, "[GeofenceReceiver:_notifyHomeyGeofenceEvent] Demo mode active; skipping Homey trigger dispatch.")
            return
        }

        val eventStr = when (transition) {
            Geofence.GEOFENCE_TRANSITION_ENTER -> "enter"
            Geofence.GEOFENCE_TRANSITION_EXIT -> "exit"
            else -> return
        }

        try {
            val service = HomeyCompanionApiClient.create(targetId, BuildConfig.DEBUG)
            val response = service.postGeofenceEvent(GeofenceEventRequest(eventStr))
            Log.i(TAG, "[GeofenceReceiver:_notifyHomeyGeofenceEvent] Geofence event '$eventStr' reported to Homey: success=${response.success}, triggered=${response.triggered}")
        } catch (e: Exception) {
            Log.e(TAG, "[GeofenceReceiver:_notifyHomeyGeofenceEvent] Failed to send geofence event '$eventStr' to Homey: ${e.message}")
        }
    }
}
