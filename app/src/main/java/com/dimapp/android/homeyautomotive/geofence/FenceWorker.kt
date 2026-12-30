package com.dimapp.android.homeyautomotive.geofence

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Background worker executing periodic verification and re-registration of active geofences.
 */
class FenceWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    private val TAG = "FenceWorker"

    /**
     * Executes periodic geofence verification and re-registration from stored preferences.
     *
     * @public
     * @return [Result.success] on completion, or [Result.retry] if an unexpected error occurs.
     * @example
     * ```kotlin
     * // Scheduled periodically via WorkManager by GeofenceManager.schedulePeriodicRefresh().
     * val result = worker.doWork()
     * ```
     */
    override suspend fun doWork(): Result {
        Log.d(TAG, "[FenceWorker:doWork] Periodic fence worker triggered.")
        try {
            GeofenceManager.reregisterFromStorage(applicationContext)
            return Result.success()
        } catch (e: Exception) {
            Log.e(TAG, "[FenceWorker:doWork] Error refreshing geofence: ${e.message}", e)
            return Result.retry()
        }
    }
}
