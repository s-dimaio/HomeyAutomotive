package com.dimapp.android.homeyautomotive.screens

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.LongMessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Template
import androidx.core.content.pm.PackageInfoCompat
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.core.DependencyManager
import com.dimapp.android.homeyautomotive.core.DiagnosticLogManager

/**
 * Parked-only [Screen] displaying the in-memory diagnostic ring buffer and active connection metadata.
 *
 * Public class.
 * Allows users to inspect and photograph recent runtime checkpoints, Homey ID (in clear text),
 * active Home tab source, and vehicle network status directly from the car display.
 *
 * @property carContext The [CarContext] provided by the Car App framework.
 * @constructor Creates a [DiagnosticLogScreen] instance.
 * @example
 * screenManager.push(DiagnosticLogScreen(carContext))
 */
class DiagnosticLogScreen(carContext: CarContext) : Screen(carContext) {

    /**
     * Builds the [LongMessageTemplate] containing the current configuration summary and recent log entries.
     *
     * Public method.
     *
     * @public
     * @return [LongMessageTemplate] with scrollable diagnostic log content and Refresh/Clear actions.
     */
    override fun onGetTemplate(): Template {
        val storage = DependencyManager.getTokenStorage(carContext)
        val activeHubId = storage.getSelectedHomeyId()?.takeIf { it.isNotBlank() } ?: "None"
        val homeSource = storage.getHomeSource().name
        val netSummary = DiagnosticLogManager.getNetworkSummary(carContext)

        val packageInfo = carContext.packageManager.getPackageInfo(carContext.packageName, 0)
        val versionName = packageInfo.versionName ?: "N/A"
        val versionCode = PackageInfoCompat.getLongVersionCode(packageInfo)

        val entries = DiagnosticLogManager.getEntries()
        val bodyEntries = if (entries.isEmpty()) {
            carContext.getString(R.string.diag_screen_empty)
        } else {
            entries.joinToString("\n")
        }

        val fullMessage = buildString {
            appendLine("Homey ID: $activeHubId")
            appendLine("Home Source: $homeSource")
            appendLine("Network: $netSummary")
            appendLine("App: v$versionName ($versionCode)")
            appendLine()
            append(bodyEntries)
        }

        return LongMessageTemplate.Builder(fullMessage)
            .setTitle(carContext.getString(R.string.diag_screen_title))
            .setHeaderAction(Action.BACK)
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.diag_action_refresh))
                    .setOnClickListener(ParkedOnlyOnClickListener.create { invalidate() })
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.diag_action_clear))
                    .setOnClickListener(ParkedOnlyOnClickListener.create {
                        DiagnosticLogManager.clear()
                        invalidate()
                    })
                    .build()
            )
            .build()
    }
}
