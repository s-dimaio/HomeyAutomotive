package com.dimapp.android.homeyautomotive.screens

import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.InputCallback
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Template
import androidx.car.app.model.signin.InputSignInMethod
import androidx.car.app.model.signin.SignInTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.dimapp.android.homeyautomotive.R
import com.dimapp.android.homeyautomotive.api.SanitizedHttpLogger
import com.dimapp.android.homeyautomotive.core.DependencyManager
import com.dimapp.android.homeyautomotive.discovery.DiscoveredHomey
import com.dimapp.android.homeyautomotive.discovery.HomeyMdnsDiscovery
import com.dimapp.android.homeyautomotive.geofence.GeofenceReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val _TAG = "HomeyIdSetupScreen"

/**
 * A parked-only [Screen] that prompts the user to enter their Homey Cloud ID manually
 * or discover it automatically on the local Wi-Fi network via mDNS (`_homey._tcp`).
 *
 * The scan button is placed in the [SignInTemplate] header [ActionStrip] to stay within
 * the 2-action body limit of [SignInTemplate] while keeping the input form layout intact.
 * Scanning runs in-place using [SignInTemplate.Builder.setLoading], adding zero navigation
 * steps to the AAOS task stack.
 *
 * This screen is shown:
 * - On first launch (when no hub is configured).
 * - When [isAddingHub] is `true`, to add an additional hub without losing existing ones.
 * - When all hubs are removed via [HomeySelectionScreen] (full re-setup flow).
 *
 * @public
 * @param carContext  The [CarContext] provided by the Car App framework.
 * @param initialId   Optional pre-filled value for the input field (e.g. when retrying).
 * @param isAddingHub If `true`, signals to [OAuthSignInScreen] that this is an "add hub"
 *                    operation (it will pop back after success instead of going to MainTabScreen).
 * @example
 * ```kotlin
 * screenManager.push(HomeyIdSetupScreen(carContext = carContext, isAddingHub = true))
 * ```
 */
class HomeyIdSetupScreen(
    carContext: CarContext,
    private val initialId: String = "",
    private val isAddingHub: Boolean = false,
) : Screen(carContext) {

    private val _discovery = HomeyMdnsDiscovery(carContext)
    private val _scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var _wifiObserverJob: Job? = null

    /** The current value typed or pre-filled in the input field. */
    private var _inputValue: String = if (initialId.isNotBlank()) {
        initialId
    } else if (!isAddingHub) {
        DependencyManager.getTokenStorage(carContext).getSelectedHomeyId() ?: ""
    } else {
        ""
    }

    /** Current error message to show below the input field (if any). */
    private var _errorMessage: String? = null

    /** Counter appending zero-width spaces to force the host to recreate the input field on updates. */
    private var _resetCount: Int = 0

    /** Live Wi-Fi connection status driving the ActionStrip icon and scan guard. */
    private var _isWifiConnected: Boolean = false

    /** Whether an in-place mDNS scan is currently in progress. */
    private var _isScanning: Boolean = false

    /** Hubs discovered during the most recent completed Wi-Fi scan. */
    private var _discoveredHubs: List<DiscoveredHomey> = emptyList()

    /** Index of the currently pre-filled hub when multiple hubs are discovered. */
    private var _selectedDiscoveredIndex: Int = 0

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                _discovery.startWifiMonitoring()
                _wifiObserverJob?.cancel()
                _wifiObserverJob = _scope.launch {
                    _discovery.isWifiConnected.collect { connected ->
                        if (_isWifiConnected != connected) {
                            _isWifiConnected = connected
                            Log.d(_TAG, "[HomeyIdSetupScreen:onStart] Wi-Fi connected state changed: $connected")
                            invalidate()
                        }
                    }
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                _wifiObserverJob?.cancel()
                _wifiObserverJob = null
                if (_isScanning) {
                    _isScanning = false
                    _discovery.stopDiscovery()
                }
                _discovery.stopWifiMonitoring()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                _discovery.destroy()
                _scope.cancel()
            }
        })
    }

    /**
     * Builds the [SignInTemplate] for either the in-place Wi-Fi scanning state or the
     * manual/pre-filled Homey ID entry form.
     *
     * @public
     * @return The [Template] to render for the current screen state.
     * @example
     * ```kotlin
     * val template = screen.onGetTemplate()
     * ```
     */
    override fun onGetTemplate(): Template {
        val showBack = isAddingHub || screenManager.stackSize > 1
        return if (_isScanning) {
            _buildScanningTemplate(showBack)
        } else {
            _buildInputTemplate(showBack)
        }
    }

    // -- Private Methods -------------------------------------------------------

    /**
     * Builds the loading [SignInTemplate] displayed while mDNS discovery is running.
     *
     * @private
     * @param showBack Whether the header action should be [Action.BACK] or [Action.APP_ICON].
     * @return A loading [SignInTemplate] with a cancel button in its [ActionStrip].
     */
    private fun _buildScanningTemplate(showBack: Boolean): Template {
        val placeholderMethod = InputSignInMethod.Builder(object : InputCallback {})
            .setHint(carContext.getString(R.string.homey_id_setup_hint))
            .build()

        val cancelStrip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.homey_id_setup_scan_cancel))
                    .setOnClickListener(ParkedOnlyOnClickListener.create { _cancelDiscovery() })
                    .build()
            )
            .build()

        return SignInTemplate.Builder(placeholderMethod)
            .setTitle(carContext.getString(R.string.homey_id_setup_title))
            .setHeaderAction(if (showBack) Action.BACK else Action.APP_ICON)
            .setInstructions(carContext.getString(R.string.homey_id_setup_scanning))
            .setAdditionalText(carContext.getString(R.string.homey_id_setup_additional))
            .setActionStrip(cancelStrip)
            .setLoading(true)
            .build()
    }

    /**
     * Builds the input [SignInTemplate] for entering or confirming the Homey Cloud ID.
     *
     * @private
     * @param showBack Whether the header action should be [Action.BACK] or [Action.APP_ICON].
     * @return A [SignInTemplate] containing the input box, Confirm/Clear actions, and Wi-Fi scan strip.
     */
    private fun _buildInputTemplate(showBack: Boolean): Template {
        val inputMethodBuilder = InputSignInMethod.Builder(object : InputCallback {
            override fun onInputTextChanged(text: String) {
                val manualEditChangedHub = _discoveredHubs.isNotEmpty() && text != _inputValue
                _inputValue = text
                var needsInvalidate = false

                if (_errorMessage != null) {
                    _errorMessage = null
                    needsInvalidate = true
                }
                if (manualEditChangedHub) {
                    _discoveredHubs = emptyList()
                    _selectedDiscoveredIndex = 0
                    needsInvalidate = true
                }
                if (needsInvalidate) {
                    invalidate()
                }
            }

            override fun onInputSubmitted(text: String) {
                _onConfirm(text.trim())
            }
        })
            // Append invisible zero-width spaces to force the host to recreate the input field
            .setHint(carContext.getString(R.string.homey_id_setup_hint) + "\u200B".repeat(_resetCount % 5))
            .setKeyboardType(InputSignInMethod.KEYBOARD_DEFAULT)
            .setShowKeyboardByDefault(true)

        if (_inputValue.isNotBlank()) {
            inputMethodBuilder.setDefaultValue(_inputValue)
        }

        _errorMessage?.let { inputMethodBuilder.setErrorMessage(it) }

        val instructions = if (_discoveredHubs.size > 1) {
            val activeHub = _discoveredHubs[_selectedDiscoveredIndex]
            carContext.getString(
                R.string.homey_id_setup_scan_found_multi_instructions,
                _discoveredHubs.size,
                activeHub.name,
                _selectedDiscoveredIndex + 1
            )
        } else {
            carContext.getString(R.string.homey_id_setup_instructions)
        }

        return SignInTemplate.Builder(inputMethodBuilder.build())
            .setTitle(carContext.getString(R.string.homey_id_setup_title))
            .setHeaderAction(if (showBack) Action.BACK else Action.APP_ICON)
            .setInstructions(instructions)
            .setAdditionalText(carContext.getString(R.string.homey_id_setup_additional))
            .setActionStrip(_buildInputActionStrip())
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.homey_id_setup_confirm))
                    .setOnClickListener(ParkedOnlyOnClickListener.create { _onConfirm(_inputValue) })
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.homey_id_setup_clear))
                    .setOnClickListener(ParkedOnlyOnClickListener.create {
                        _inputValue = ""
                        _errorMessage = null
                        _discoveredHubs = emptyList()
                        _selectedDiscoveredIndex = 0
                        _resetCount++
                        invalidate()
                    })
                    .build()
            )
            .build()
    }

    /**
     * Builds the header [ActionStrip] respecting [SignInTemplate]'s constraint of at most
     * 2 actions, where at most 1 action may contain a title.
     *
     * @private
     * @return Configured [ActionStrip] with the Wi-Fi scan button and optional multi-hub switcher.
     */
    private fun _buildInputActionStrip(): ActionStrip {
        val wifiIconRes = if (_isWifiConnected) R.drawable.ic_wifi else R.drawable.ic_wifi_off
        val wifiIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, wifiIconRes)
        ).build()

        val stripBuilder = ActionStrip.Builder()

        if (_discoveredHubs.size > 1) {
            stripBuilder.addAction(
                Action.Builder()
                    .setTitle(
                        carContext.getString(
                            R.string.homey_id_setup_scan_next_hub,
                            _selectedDiscoveredIndex + 1,
                            _discoveredHubs.size
                        )
                    )
                    .setOnClickListener(ParkedOnlyOnClickListener.create { _selectNextDiscoveredHub() })
                    .build()
            )
            stripBuilder.addAction(
                Action.Builder()
                    .setIcon(wifiIcon)
                    .setOnClickListener(ParkedOnlyOnClickListener.create { _onScanActionClicked() })
                    .build()
            )
        } else {
            stripBuilder.addAction(
                Action.Builder()
                    .setIcon(wifiIcon)
                    .setTitle(carContext.getString(R.string.homey_id_setup_scan))
                    .setOnClickListener(ParkedOnlyOnClickListener.create { _onScanActionClicked() })
                    .build()
            )
        }

        return stripBuilder.build()
    }

    /**
     * Handles taps on the Wi-Fi scan action.
     * Shows an explanatory [CarToast] when the vehicle is not connected to Wi-Fi,
     * otherwise launches local mDNS discovery.
     *
     * @private
     */
    private fun _onScanActionClicked() {
        if (!_isWifiConnected) {
            Log.d(_TAG, "[HomeyIdSetupScreen:_onScanActionClicked] Blocked scan: vehicle not connected to Wi-Fi.")
            CarToast.makeText(
                carContext,
                R.string.homey_id_setup_scan_wifi_required,
                CarToast.LENGTH_LONG
            ).show()
            return
        }
        _startDiscovery()
    }

    /**
     * Transitions to the in-place scanning state and starts [HomeyMdnsDiscovery].
     *
     * @private
     */
    private fun _startDiscovery() {
        Log.i(_TAG, "[HomeyIdSetupScreen:_startDiscovery] Starting local Wi-Fi mDNS scan for Homey Pro.")
        _errorMessage = null
        _discoveredHubs = emptyList()
        _selectedDiscoveredIndex = 0
        _isScanning = true
        invalidate()

        _discovery.startDiscovery { hubs ->
            _onDiscoveryFinished(hubs)
        }
    }

    /**
     * Cancels an active mDNS scan and returns to the manual input state.
     *
     * @private
     */
    private fun _cancelDiscovery() {
        Log.d(_TAG, "[HomeyIdSetupScreen:_cancelDiscovery] Discovery cancelled by user.")
        _discovery.stopDiscovery()
        _isScanning = false
        invalidate()
    }

    /**
     * Processes the completed mDNS discovery results and pre-fills the Homey ID field
     * when one or more hubs are found.
     *
     * @private
     * @param hubs Deduplicated list of discovered [DiscoveredHomey] hubs.
     */
    private fun _onDiscoveryFinished(hubs: List<DiscoveredHomey>) {
        _isScanning = false

        when (hubs.size) {
            0 -> {
                Log.i(_TAG, "[HomeyIdSetupScreen:_onDiscoveryFinished] No Homey hubs found on Wi-Fi.")
                CarToast.makeText(
                    carContext,
                    R.string.homey_id_setup_scan_not_found,
                    CarToast.LENGTH_LONG
                ).show()
            }
            1 -> {
                val hub = hubs.first()
                _discoveredHubs = hubs
                _selectedDiscoveredIndex = 0
                _inputValue = hub.id
                _errorMessage = null
                _resetCount++
                Log.i(
                    _TAG,
                    "[HomeyIdSetupScreen:_onDiscoveryFinished] Pre-filled single hub: name=${hub.name}, id=${SanitizedHttpLogger.maskId(hub.id)}"
                )
                CarToast.makeText(
                    carContext,
                    carContext.getString(R.string.homey_id_setup_scan_found_single, hub.name),
                    CarToast.LENGTH_SHORT
                ).show()
            }
            else -> {
                val firstHub = hubs.first()
                _discoveredHubs = hubs
                _selectedDiscoveredIndex = 0
                _inputValue = firstHub.id
                _errorMessage = null
                _resetCount++
                Log.i(
                    _TAG,
                    "[HomeyIdSetupScreen:_onDiscoveryFinished] Found ${hubs.size} hubs; pre-filled first: name=${firstHub.name}, id=${SanitizedHttpLogger.maskId(firstHub.id)}"
                )
                CarToast.makeText(
                    carContext,
                    carContext.getString(
                        R.string.homey_id_setup_scan_found_multi_toast,
                        hubs.size,
                        firstHub.name
                    ),
                    CarToast.LENGTH_LONG
                ).show()
            }
        }

        invalidate()
    }

    /**
     * Cycles the pre-filled Homey ID to the next discovered hub when multiple hubs exist on LAN.
     *
     * @private
     */
    private fun _selectNextDiscoveredHub() {
        if (_discoveredHubs.size <= 1) return
        _selectedDiscoveredIndex = (_selectedDiscoveredIndex + 1) % _discoveredHubs.size
        val selected = _discoveredHubs[_selectedDiscoveredIndex]
        _inputValue = selected.id
        _errorMessage = null
        _resetCount++
        Log.d(
            _TAG,
            "[HomeyIdSetupScreen:_selectNextDiscoveredHub] Selected hub ${_selectedDiscoveredIndex + 1}/${_discoveredHubs.size}: name=${selected.name}, id=${SanitizedHttpLogger.maskId(selected.id)}"
        )
        invalidate()
    }

    /**
     * Validates the entered Homey Cloud ID and directly navigates to [OAuthSignInScreen].
     *
     * No callbacks are involved: this method pushes [OAuthSignInScreen] with the
     * confirmed ID as a constructor parameter, completely avoiding lifecycle race conditions.
     *
     * @private
     * @param id The Homey Cloud ID entered or discovered. Must not be blank.
     */
    private fun _onConfirm(id: String) {
        // Remove all whitespace characters (spaces, tabs, newlines) from the ID.
        // This is especially useful for voice dictation which often inserts spaces during pauses.
        val cleanedId = id.replace("\\s".toRegex(), "")

        if (cleanedId.isBlank()) {
            Log.w(_TAG, "[HomeyIdSetupScreen:_onConfirm] User submitted empty Homey ID.")
            _errorMessage = carContext.getString(R.string.homey_id_setup_error_empty)
            invalidate()
            return
        }

        // Demo Mode bypass for Google Play Review & offline inspection
        if (cleanedId.equals("demo", ignoreCase = true)) {
            Log.d(_TAG, "[HomeyIdSetupScreen:_onConfirm] Demo ID confirmed — activating demo mode.")
            val storage = DependencyManager.getTokenStorage(carContext)
            storage.enableDemoMode()
            GeofenceReceiver.postDemoArrivalNotification(carContext)
            screenManager.popToRoot()
            screenManager.push(MainTabScreen(carContext))
            return
        }

        Log.d(
            _TAG,
            "[HomeyIdSetupScreen:_onConfirm] Confirmed Homey ID=${SanitizedHttpLogger.maskId(cleanedId)} (isAddingHub=$isAddingHub). Pushing OAuth screen."
        )
        screenManager.push(
            OAuthSignInScreen(
                carContext = carContext,
                targetHomeyId = cleanedId,
                isAddingHub = isAddingHub
            )
        )
    }
}
