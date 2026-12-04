/*
 *
 *  * Copyright (C) ${YEAR} Gauthier Le Bartz Lyan (Tritbool)
 *  * euc_ble_library — version 1.3.0 — licence GPL-3.0
 *  * https://github.com/Tritbool/euc_ble_library
 *
 */

package io.github.tritbool.euc.ble

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresPermission
import io.github.tritbool.euc.ble.battery.BatteryEstimationMode
import io.github.tritbool.euc.ble.core.AndroidLogger
import io.github.tritbool.euc.ble.core.BLEConstants
import io.github.tritbool.euc.ble.core.BLEManager
import io.github.tritbool.euc.ble.core.ConnectionCallback
import io.github.tritbool.euc.ble.core.DataCallback
import io.github.tritbool.euc.ble.core.ErrorCallback
import io.github.tritbool.euc.ble.core.Logger
import io.github.tritbool.euc.ble.core.ProtocolSelectionMode
import io.github.tritbool.euc.ble.core.QueryTraceEvent
import io.github.tritbool.euc.ble.core.TrafficEvent
import io.github.tritbool.euc.ble.models.BMSData
import io.github.tritbool.euc.ble.models.DiagnosticLogTransfer
import io.github.tritbool.euc.ble.models.EUCDevice
import io.github.tritbool.euc.ble.models.WheelSecurityState
import io.github.tritbool.euc.ble.models.WheelSecurityEvent
import io.github.tritbool.euc.ble.protocols.CommandSupport
import io.github.tritbool.euc.ble.protocols.CommandDescriptor
import io.github.tritbool.euc.ble.protocols.CommandType
import io.github.tritbool.euc.ble.protocols.CommandValue
import io.github.tritbool.euc.ble.protocols.EUCProtocol
import io.github.tritbool.euc.ble.protocols.ExtremeBullProtocol
import io.github.tritbool.euc.ble.protocols.GotwayProtocol
import io.github.tritbool.euc.ble.protocols.InMotionProtocol
import io.github.tritbool.euc.ble.protocols.KingsongProtocol
import io.github.tritbool.euc.ble.protocols.LeaperkimProtocol
import io.github.tritbool.euc.ble.protocols.NinebotProtocol
import io.github.tritbool.euc.ble.protocols.NinebotZProtocol
import io.github.tritbool.euc.ble.protocols.NosfetProtocol
import io.github.tritbool.euc.ble.protocols.PasswordChangeRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Main public entry point for EUC BLE discovery, connection and telemetry.
 *
 * Protocol registration is fully managed internally; client applications should not register
 * brand-specific protocols, but may inspect and manually select from the registered protocols
 * using [getRegisteredProtocols].
 *
 * When a caller scope is supplied, this client creates child jobs and cancels only those jobs
 * during [cleanup], leaving the supplied scope and unrelated work active.
 */
class EucBleClient(
    context: Context,
    val logger: Logger = AndroidLogger(),
    coroutineScope: CoroutineScope? = null
) {
    private val clientJob = SupervisorJob(coroutineScope?.coroutineContext?.get(Job))
    private val clientContext = coroutineScope?.coroutineContext ?: Dispatchers.IO
    private val clientScope = CoroutineScope(clientContext + clientJob)
    internal val bleManager = BLEManager(context, logger, clientScope)

    init {
        registerBuiltInProtocols(clientScope)
    }

    fun initialize() {
        bleManager.initialize()
    }

    @RequiresApi(Build.VERSION_CODES.M)
    @RequiresPermission(Manifest.permission.BLUETOOTH_SCAN)
    fun startScan() {
        bleManager.startScan()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_SCAN)
    fun stopScan() {
        bleManager.stopScan()
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connect(device: EUCDevice) {
        bleManager.connect(device)
    }

    /**
     * Connect an Android device discovered by the application, without a library scan.
     * Pass the advertised name when available, since it can affect protocol selection.
     * An RSSI of zero means that the signal strength was not supplied.
     */
    @JvmOverloads
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun connectExternalDevice(device: BluetoothDevice, advertisedName: String? = null, rssi: Int = 0) {
        bleManager.connectExternalDevice(device, advertisedName, rssi)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun disconnect() {
        bleManager.disconnect()
    }

    /**
     * Tune how the next connection is established: background (auto) connect, connect
     * timeout in milliseconds, and automatic reconnection. Used by clients that need to
     * attach to a link owned by another app of the same phone.
     */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun setConnectInBackground(enabled: Boolean) {
        bleManager.setConnectInBackground(enabled)
    }

    fun setConnectionTimeout(timeout: Long) {
        bleManager.setConnectionTimeout(timeout)
    }

    fun setAutoReconnect(enabled: Boolean) {
        bleManager.setAutoReconnect(enabled)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun sendCommand(commandType: CommandType, value: Any = Unit) {
        bleManager.sendCommand(commandType, value)
    }

    fun getCommandSupport(commandType: CommandType): CommandSupport {
        return bleManager.getCommandSupport(commandType)
    }

    /** Refresh after protocol identification, model updates or reconnects; not a wheel safety guarantee. */
    fun getCommandDescriptors(): List<CommandDescriptor> = bleManager.getCommandDescriptors()

    /** Validates against the current contract; rejected inputs are reported through ErrorCallback. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun sendCommand(commandId: String, value: CommandValue = CommandValue.None) {
        bleManager.sendCommand(commandId, value)
    }

    /** Latest wheel-confirmed security state. Null when unavailable; collect for client PIN UI. */
    val securityStateFlow: StateFlow<WheelSecurityState?> = bleManager.securityStateFlow

    /** Individual status notifications, including repeats. No replay; see [BLEManager.securityEventFlow]. */
    val securityEventFlow: SharedFlow<WheelSecurityEvent> = bleManager.securityEventFlow

    /** Submit a four-ASCII-digit KingSong PIN. No persistent storage or reconnect replay. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun authenticate(pin: String) {
        require(pin.length == 4 && pin.all { it in '0'..'9' }) {
            "PIN must contain exactly four ASCII digits"
        }
        sendCommand(CommandType.AUTHENTICATE, pin)
    }

    /** Explicit KingSong request; observe [securityEventFlow] for confirmation or timeout. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun setPassword(newPassword: String) {
        validatePassword(newPassword)
        sendCommand(CommandType.SET_PASSWORD, newPassword)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun changePassword(oldPassword: String, newPassword: String) {
        validatePassword(oldPassword)
        validatePassword(newPassword)
        sendCommand(CommandType.CHANGE_PASSWORD, PasswordChangeRequest(oldPassword, newPassword))
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun removePassword(currentPassword: String) {
        validatePassword(currentPassword)
        sendCommand(CommandType.REMOVE_PASSWORD, currentPassword)
    }

    private fun validatePassword(password: String) {
        require(password.length == 4 && password.all { it in '0'..'9' }) {
            "Password must contain exactly four ASCII digits"
        }
    }

    /** Explicit request only; confirmation arrives via [securityStateFlow]. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun lock() = sendCommand(CommandType.LOCK)

    /** Explicit unlock request; verify behavior on the specific wheel and firmware. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun unlock() = sendCommand(CommandType.UNLOCK)

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun requestLockState() = sendCommand(CommandType.REQUEST_LOCK_STATE)

    fun getConnectionState(): BLEConstants.ConnectionState = bleManager.getConnectionState()

    fun getConnectedDevice(): EUCDevice? = bleManager.getConnectedDevice()

    /**
     * Returns the latest BMS snapshot of the connected wheel (cell voltages, temperatures,
     * pack voltage/current, charging status), or `null` when the wheel does not expose BMS data.
     *
     * Poll it as often as needed; what is done with the snapshot (display, logging, ...) is
     * entirely up to the client application.
     */
    fun getBMSData(): List<BMSData>? = bleManager.getBMSData()

    /**
     * Starts downloading the wheel diagnostic log (InMotion P6/V9). Poll
     * [getDiagnosticLogTransfer] for progress; the verified binary is available via
     * [DiagnosticLogTransfer.copyData] once the state is COMPLETED. Saving or sharing the file is
     * up to the client application.
     */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun requestDiagnosticLog() = sendCommand(CommandType.REQUEST_DIAGNOSTIC_LOG)

    /** Cancels an active diagnostic-log download. */
    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun cancelDiagnosticLog() = sendCommand(CommandType.CANCEL_DIAGNOSTIC_LOG)

    /** Latest diagnostic-log download snapshot, or `null` when none was started. */
    fun getDiagnosticLogTransfer(): DiagnosticLogTransfer? = bleManager.getDiagnosticLogTransfer()

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun setProtocolSelectionMode(mode: ProtocolSelectionMode) {
        bleManager.setProtocolSelectionMode(mode)
    }

    fun getProtocolSelectionMode(): ProtocolSelectionMode = bleManager.getProtocolSelectionMode()

    /**
     * Returns all registered protocols. Callers can use this list to freely choose a protocol
     * for manual selection via [selectProtocol] or [forceProtocol].
     */
    fun getRegisteredProtocols(): List<EUCProtocol> = bleManager.getRegisteredProtocols()

    /**
     * Chooses how every wheel's battery percentage is estimated when the wheel does not
     * report one itself (smart-BMS gauge, Li-ion voltage curve, or legacy linear).
     */
    fun setBatteryEstimationMode(mode: BatteryEstimationMode) {
        bleManager.setBatteryEstimationMode(mode)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun selectProtocol(protocol: EUCProtocol): Boolean {
        return bleManager.selectProtocol(protocol)
    }

    @RequiresPermission(Manifest.permission.BLUETOOTH_CONNECT)
    fun forceProtocol(protocol: EUCProtocol): Boolean {
        return bleManager.forceProtocol(protocol)
    }

    fun clearForcedProtocol() {
        bleManager.clearForcedProtocol()
    }

    fun setConnectionCallback(callback: ConnectionCallback) {
        bleManager.setConnectionCallback(callback)
    }

    fun setDataCallback(callback: DataCallback) {
        bleManager.setDataCallback(callback)
    }

    fun setErrorCallback(callback: ErrorCallback) {
        bleManager.setErrorCallback(callback)
    }

    /** Bidirectional BLE capture; see [BLEManager.trafficFlow] for delivery and buffering semantics. */
    val trafficFlow: SharedFlow<TrafficEvent> = bleManager.trafficFlow

    /** RX-only view of [trafficFlow]. Bytes are shared, read-only notification chunks. */
    val rawFrameFlow: Flow<ByteArray> = bleManager.rawFrameFlow
    val queryTraceFlow: SharedFlow<QueryTraceEvent> = bleManager.queryTraceFlow

    @RequiresPermission(allOf = [
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_SCAN
    ])
    fun cleanup() {
        try {
            bleManager.cleanup()
        } finally {
            clientJob.cancel()
        }
    }

    private fun registerBuiltInProtocols(scope: CoroutineScope) {
        bleManager.registerProtocol(KingsongProtocol(scope = scope))
        bleManager.registerProtocol(GotwayProtocol(scope = scope, logger = logger))
        bleManager.registerProtocol(ExtremeBullProtocol(scope = scope, logger = logger))
        bleManager.registerProtocol(InMotionProtocol(logger = logger))
        bleManager.registerProtocol(NinebotZProtocol())
        bleManager.registerProtocol(NinebotProtocol())
        bleManager.registerProtocol(NosfetProtocol(scope = scope))
        bleManager.registerProtocol(LeaperkimProtocol(scope = scope))
    }
}
