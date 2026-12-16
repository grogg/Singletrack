package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.example.domain.model.BleConnectionStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

internal class BleGattChannelCallbackFactory(
    private val context: Context,
    private val scope: CoroutineScope,
    private val bondingCoordinator: BleBondingCoordinator,
    private val getActiveGatt: (BleSensorKind) -> BluetoothGatt?,
    private val setActiveGatt: (BleSensorKind, BluetoothGatt?) -> Unit,
    private val isCurrentGen: (BleSensorKind, Int) -> Boolean,
    private val getChannelStatus: (BleSensorKind) -> BleConnectionStatus,
    private val cancelConnectTimeout: (BleSensorKind) -> Unit,
    private val setConnectJob: (BleSensorKind, Job?) -> Unit,
    private val markVerifiedHrAddress: (String) -> Unit,
    private val markChannelConnected: (BleSensorKind, String) -> Unit,
    private val updateConnectionState: (BleSensorKind, BleConnectionStatus, String) -> Unit,
    private val onHandshakeFailure: (BleSensorKind, String, String, Int, Boolean, Int, Int) -> Unit,
    private val onFallbackHrScan: (String, String, Int) -> Unit,
    private val onChannelDisconnected: (BleSensorKind, Int, String) -> Unit,
    private val onPacketReceived: (BleSensorKind, UUID, ByteArray) -> Unit,
    private val onProbeHrConfirmed: (String, String) -> Unit = { _, _ -> },
    private val onProbeMissingHr: (String, Int) -> Unit = { _, _ -> }
) {

    fun create(
        kind: BleSensorKind,
        address: String,
        name: String,
        attempt: Int,
        allowFallbackScan: Boolean,
        gen: Int,
        isProbe: Boolean = false
    ): BluetoothGattCallback {
        val serviceUuid = if (kind == BleSensorKind.CSC) {
            BleCyclingSensorManager.CSC_SERVICE_UUID
        } else {
            BleCyclingSensorManager.HR_SERVICE_UUID
        }
        val charUuid = if (kind == BleSensorKind.CSC) {
            BleCyclingSensorManager.CSC_MEASUREMENT_CHAR_UUID
        } else {
            BleCyclingSensorManager.HR_MEASUREMENT_CHAR_UUID
        }
        val label = if (kind == BleSensorKind.CSC) "Sensor" else "HR sensor"
        var descriptorWriteRetries = 0
        var authRetries = 0
        var serviceRefreshAttempted = false
        var notificationsEnabled = false
        var enabledCharInstanceId: Int? = null
        var probeConfirmed = false
        var targetCharacteristic: BluetoothGattCharacteristic? = null

        return object : BluetoothGattCallback() {
            @SuppressLint("MissingPermission")
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                val active = getActiveGatt(kind)
                if ((active != null && active !== gatt) || !isCurrentGen(kind, gen)) {
                    if (BleGattSupport.hasConnectPermission(context)) runCatching { gatt.close() }
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    cancelConnectTimeout(kind)
                    if (!BleGattSupport.hasConnectPermission(context)) return
                    if (gatt.device.bondState == BluetoothDevice.BOND_BONDING) {
                        val bondWaitJob = scope.launch {
                            if (!isProbe) {
                                updateConnectionState(
                                    kind,
                                    BleConnectionStatus.CONNECTING,
                                    "Completing Bluetooth pairing for $name…"
                                )
                            }
                            bondingCoordinator.ensureBonded(gatt.device)
                            delay(GATT_SETTLE_DELAY_MS)
                            if (isCurrentGen(kind, gen) && getActiveGatt(kind) === gatt) {
                                val started = runCatching { gatt.discoverServices() }.getOrDefault(false)
                                if (!started) {
                                    setActiveGatt(kind, null)
                                    BleGattSupport.disconnectAndClose(context, gatt)
                                    if (isProbe && !probeConfirmed) {
                                        onProbeMissingHr(name, gen)
                                    } else {
                                        onHandshakeFailure(kind, address, name, attempt, allowFallbackScan, 133, gen)
                                    }
                                }
                            }
                        }
                        setConnectJob(kind, bondWaitJob)
                        return
                    }
                    val started = runCatching { gatt.discoverServices() }.getOrDefault(false)
                    if (!started) {
                        setActiveGatt(kind, null)
                        if (BleGattSupport.hasConnectPermission(context)) runCatching { gatt.close() }
                        if (isProbe && !probeConfirmed) {
                            onProbeMissingHr(name, gen)
                        } else {
                            onHandshakeFailure(kind, address, name, attempt, allowFallbackScan, 133, gen)
                        }
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    cancelConnectTimeout(kind)
                    notificationsEnabled = false
                    enabledCharInstanceId = null
                    val wasConnected = getChannelStatus(kind) == BleConnectionStatus.CONNECTED
                    if (active === gatt) setActiveGatt(kind, null)
                    if (BleGattSupport.hasConnectPermission(context)) runCatching { gatt.close() }
                    when {
                        isProbe && !probeConfirmed && !wasConnected -> onProbeMissingHr(name, gen)
                        !wasConnected -> onHandshakeFailure(kind, address, name, attempt, allowFallbackScan, status, gen)
                        else -> onChannelDisconnected(kind, status, label)
                    }
                }
            }

            @SuppressLint("MissingPermission")
            override fun onServiceChanged(gatt: BluetoothGatt) {
                if (getActiveGatt(kind) !== gatt || !isCurrentGen(kind, gen)) return
                if (BleGattSupport.hasConnectPermission(context)) {
                    runCatching { gatt.discoverServices() }
                }
            }

            @SuppressLint("MissingPermission")
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (getActiveGatt(kind) !== gatt || !isCurrentGen(kind, gen)) return
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    notificationsEnabled = false
                    enabledCharInstanceId = null
                    setActiveGatt(kind, null)
                    BleGattSupport.disconnectAndClose(context, gatt)
                    if (isProbe && !probeConfirmed) {
                        onProbeMissingHr(name, gen)
                    } else {
                        onHandshakeFailure(kind, address, name, attempt, allowFallbackScan, status, gen)
                    }
                    return
                }

                val characteristic = gatt.getService(serviceUuid)?.getCharacteristic(charUuid)
                if (characteristic == null) {
                    if (!serviceRefreshAttempted && BleGattSupport.refreshDeviceCache(gatt)) {
                        serviceRefreshAttempted = true
                        val refreshJob = scope.launch {
                            delay(CACHE_REFRESH_DELAY_MS)
                            if (isCurrentGen(kind, gen) && getActiveGatt(kind) === gatt &&
                                BleGattSupport.hasConnectPermission(context)
                            ) {
                                val restarted = runCatching { gatt.discoverServices() }.getOrDefault(false)
                                if (!restarted) {
                                    notificationsEnabled = false
                                    enabledCharInstanceId = null
                                    setActiveGatt(kind, null)
                                    BleGattSupport.disconnectAndClose(context, gatt)
                                    if (isProbe && !probeConfirmed) {
                                        onProbeMissingHr(name, gen)
                                    } else {
                                        finishMissingService(kind, address, name, allowFallbackScan, gen)
                                    }
                                }
                            }
                        }
                        setConnectJob(kind, refreshJob)
                        return
                    }
                    notificationsEnabled = false
                    enabledCharInstanceId = null
                    setActiveGatt(kind, null)
                    BleGattSupport.disconnectAndClose(context, gatt)
                    if (isProbe && !probeConfirmed) {
                        onProbeMissingHr(name, gen)
                    } else {
                        finishMissingService(kind, address, name, allowFallbackScan, gen)
                    }
                    return
                }

                // Skip redundant CCCD writes when already subscribed to the exact same characteristic.
                if (getChannelStatus(kind) == BleConnectionStatus.CONNECTED &&
                    notificationsEnabled &&
                    characteristic.instanceId == enabledCharInstanceId
                ) {
                    return
                }

                targetCharacteristic = characteristic
                if (kind == BleSensorKind.HR) markVerifiedHrAddress(address)
                if (isProbe && !probeConfirmed) {
                    probeConfirmed = true
                    cancelConnectTimeout(kind)
                    onProbeHrConfirmed(name, address)
                }
                dispatchNotifications(
                    kind = kind,
                    gatt = gatt,
                    characteristic = characteristic,
                    fallbackName = name,
                    gen = gen,
                    busyRetryCount = 0,
                    onImmediateEnabled = {
                        notificationsEnabled = true
                        enabledCharInstanceId = characteristic.instanceId
                    }
                )
            }

            @SuppressLint("MissingPermission")
            override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                if (getActiveGatt(kind) !== gatt || !isCurrentGen(kind, gen)) return
                if (descriptor.uuid != BleCyclingSensorManager.CCCD_UUID) return

                if (status == BluetoothGatt.GATT_SUCCESS) {
                    notificationsEnabled = true
                    enabledCharInstanceId = targetCharacteristic?.instanceId
                    markChannelConnected(kind, name)
                    return
                }

                if (BleGattSupport.isAuthRequiredGattStatus(status)) {
                    val ch = targetCharacteristic ?: return
                    if (authRetries >= 2) {
                        notificationsEnabled = false
                        enabledCharInstanceId = null
                        setActiveGatt(kind, null)
                        BleGattSupport.disconnectAndClose(context, gatt)
                        updateConnectionState(
                            kind,
                            BleConnectionStatus.ERROR,
                            "Encrypted Heart Rate pairing rejected by $name (GATT $status). Toggle 'Share heart rate' off and on, then try again."
                        )
                        return
                    }
                    val attemptIndex = authRetries++
                    val bondJob = scope.launch {
                        updateConnectionState(kind, BleConnectionStatus.CONNECTING, "Pairing $name for encrypted Heart Rate access…")
                        val alreadyBonded = BleGattSupport.hasConnectPermission(context) &&
                            gatt.device.bondState == BluetoothDevice.BOND_BONDED
                        val outcome = bondingCoordinator.ensureBonded(gatt.device)
                        if (!isCurrentGen(kind, gen) || getActiveGatt(kind) !== gatt) return@launch
                        when (outcome) {
                            BondOutcome.BONDED -> {
                                delay(GATT_SETTLE_DELAY_MS)
                                if (!isCurrentGen(kind, gen) || getActiveGatt(kind) !== gatt) return@launch
                                if (alreadyBonded && attemptIndex == 0) {
                                    runCatching { gatt.discoverServices() }
                                } else {
                                    dispatchNotifications(
                                        kind = kind,
                                        gatt = gatt,
                                        characteristic = ch,
                                        fallbackName = name,
                                        gen = gen,
                                        busyRetryCount = 0,
                                        onImmediateEnabled = {
                                            notificationsEnabled = true
                                            enabledCharInstanceId = ch.instanceId
                                        }
                                    )
                                }
                            }
                            BondOutcome.FAILED, BondOutcome.MISSING_PERMISSION -> {
                                setActiveGatt(kind, null)
                                BleGattSupport.disconnectAndClose(context, gatt)
                                updateConnectionState(
                                    kind,
                                    BleConnectionStatus.ERROR,
                                    "Bluetooth pairing required for $name. Accept the pairing prompt and try again."
                                )
                            }
                        }
                    }
                    setConnectJob(kind, bondJob)
                    return
                }

                val ch = targetCharacteristic
                if (ch != null && descriptorWriteRetries < 1) {
                    descriptorWriteRetries += 1
                    val retryJob = scope.launch {
                        delay(GATT_SETTLE_DELAY_MS)
                        if (isCurrentGen(kind, gen) && getActiveGatt(kind) === gatt) {
                            dispatchNotifications(
                                kind = kind,
                                gatt = gatt,
                                characteristic = ch,
                                fallbackName = name,
                                gen = gen,
                                busyRetryCount = 0,
                                onImmediateEnabled = {
                                    notificationsEnabled = true
                                    enabledCharInstanceId = ch.instanceId
                                }
                            )
                        }
                    }
                    setConnectJob(kind, retryJob)
                } else {
                    setActiveGatt(kind, null)
                    BleGattSupport.disconnectAndClose(context, gatt)
                    updateConnectionState(kind, BleConnectionStatus.ERROR, "Could not enable $label notifications (status $status).")
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                onPacketReceived(kind, characteristic.uuid, value)
            }

            @Suppress("DEPRECATION")
            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    val value = characteristic.value ?: return
                    onPacketReceived(kind, characteristic.uuid, value)
                }
            }
        }
    }

    private fun finishMissingService(
        kind: BleSensorKind,
        address: String,
        name: String,
        allowFallbackScan: Boolean,
        gen: Int
    ) {
        if (kind == BleSensorKind.HR && allowFallbackScan) {
            onFallbackHrScan(name, address, gen)
        } else {
            val unsupportedMsg = if (kind == BleSensorKind.CSC) {
                "Device does not expose CSC Speed/Cadence service (0x1816)."
            } else {
                "Device does not expose Heart Rate service (0x180D). Confirm 'Share heart rate' is turned on and active in Google Health, then Scan again."
            }
            updateConnectionState(kind, BleConnectionStatus.ERROR, unsupportedMsg)
        }
    }

    private fun dispatchNotifications(
        kind: BleSensorKind,
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        fallbackName: String,
        gen: Int,
        busyRetryCount: Int,
        onImmediateEnabled: () -> Unit
    ) {
        if (!BleGattSupport.hasConnectPermission(context) || !isCurrentGen(kind, gen)) return
        when (
            BleGattSupport.enableCharacteristicNotifications(
                context = context,
                gatt = gatt,
                characteristic = characteristic,
                cccdUuid = BleCyclingSensorManager.CCCD_UUID
            )
        ) {
            DescriptorWriteDispatch.WRITING -> Unit
            DescriptorWriteDispatch.NO_CCCD_NEEDED -> {
                onImmediateEnabled()
                markChannelConnected(kind, fallbackName)
            }
            DescriptorWriteDispatch.BUSY -> {
                if (busyRetryCount < 2) {
                    val job = scope.launch {
                        delay(GATT_SETTLE_DELAY_MS)
                        if (isCurrentGen(kind, gen) && getActiveGatt(kind) === gatt) {
                            dispatchNotifications(
                                kind, gatt, characteristic, fallbackName, gen, busyRetryCount + 1, onImmediateEnabled
                            )
                        }
                    }
                    setConnectJob(kind, job)
                } else {
                    setActiveGatt(kind, null)
                    BleGattSupport.disconnectAndClose(context, gatt)
                    updateConnectionState(kind, BleConnectionStatus.ERROR, "Bluetooth GATT busy while enabling $fallbackName.")
                }
            }
            DescriptorWriteDispatch.FAILED -> {
                setActiveGatt(kind, null)
                BleGattSupport.disconnectAndClose(context, gatt)
                updateConnectionState(kind, BleConnectionStatus.ERROR, "Failed to enable notifications on $fallbackName.")
            }
        }
    }

    private companion object {
        const val GATT_SETTLE_DELAY_MS = 250L
        const val CACHE_REFRESH_DELAY_MS = 350L
    }
}
