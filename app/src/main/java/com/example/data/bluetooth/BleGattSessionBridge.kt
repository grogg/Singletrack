package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.ParcelUuid
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.DiscoveredBleSensor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

internal enum class BleSensorKind { CSC, HR }

internal class BleGattSessionBridge(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sensorState: MutableStateFlow<BleSensorUiState>,
    private val bluetoothManagerProvider: () -> BluetoothManager?,
    private val adapterProvider: () -> BluetoothAdapter?,
    private val hasRequiredPermissions: () -> Boolean,
    private val refreshCapabilities: () -> Unit,
    private val onStopChannel: (BleSensorKind) -> Unit,
    private val onPrepareChannelConnect: (BleSensorKind) -> Unit,
    private val onStartWatchdog: (BleSensorKind) -> Unit,
    private val onChannelDisconnected: (BleSensorKind, Int, Int, String) -> Unit,
    private val onPacketReceived: (BleSensorKind, UUID, ByteArray) -> Unit
) {
    private var activeCscGatt: BluetoothGatt? = null
    private var activeHrGatt: BluetoothGatt? = null
    private var activeScanner: BluetoothLeScanner? = null
    private var activeScanCallback: ScanCallback? = null
    private var activeScanKind: BleSensorKind? = null
    private var scanTimeoutJob: Job? = null

    @SuppressLint("MissingPermission")
    fun startScan(
        kind: BleSensorKind,
        serviceUuid: UUID,
        scanLabel: String,
        scanningMessage: String
    ) {
        val scanner = acquireBleScanner(scanLabel) { message ->
            updateChannelStatusMessage(kind, message)
        } ?: return

        stopActiveScan()

        val callback = createScanCallback(kind)
        activeScanner = scanner
        activeScanCallback = callback
        activeScanKind = kind

        val preseededHr = if (kind == BleSensorKind.HR) {
            BleGattSupport.collectKnownBleHrCandidates(context, bluetoothManagerProvider(), adapterProvider())
        } else {
            emptyList()
        }

        sensorState.update { current ->
            when (kind) {
                BleSensorKind.CSC -> current.copy(
                    isScanning = true,
                    isScanningHr = false,
                    discoveredSensors = emptyList(),
                    statusMessage = scanningMessage
                )
                BleSensorKind.HR -> current.copy(
                    isScanning = false,
                    isScanningHr = true,
                    discoveredHrSensors = preseededHr,
                    hrStatusMessage = if (preseededHr.isNotEmpty()) {
                        "Found ${preseededHr.size} paired/connected device(s). Scanning…"
                    } else {
                        scanningMessage
                    }
                )
            }
        }

        val filters = if (kind == BleSensorKind.CSC) {
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(serviceUuid)).build())
        } else {
            emptyList()
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            scanner.startScan(filters, settings, callback)
        } catch (_: SecurityException) {
            activeScanner = null
            activeScanCallback = null
            activeScanKind = null
            sensorState.update { current ->
                when (kind) {
                    BleSensorKind.CSC -> current.copy(
                        isScanning = false,
                        statusMessage = "Missing Bluetooth scan permission."
                    )
                    BleSensorKind.HR -> current.copy(
                        isScanningHr = false,
                        hrStatusMessage = "Missing Bluetooth scan permission."
                    )
                }
            }
            return
        }

        scanTimeoutJob?.cancel()
        scanTimeoutJob = scope.launch {
            delay(SCAN_TIMEOUT_MS)
            onStopChannel(kind)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopActiveScan(onlyKind: BleSensorKind? = null) {
        if (onlyKind != null && activeScanKind != onlyKind) return
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        val scanner = activeScanner
        val callback = activeScanCallback
        activeScanner = null
        activeScanCallback = null
        activeScanKind = null
        if (scanner != null && callback != null && BleGattSupport.hasScanPermission(context)) {
            runCatching { scanner.stopScan(callback) }
        }
    }

    @SuppressLint("MissingPermission")
    fun connectSensor(kind: BleSensorKind, address: String, name: String) {
        refreshCapabilities()
        val adapter = adapterProvider() ?: return
        if (!adapter.isEnabled || !BleGattSupport.hasConnectPermission(context)) {
            val message = if (!adapter.isEnabled) {
                "Enable Bluetooth to connect $name"
            } else {
                "Grant Bluetooth permission to connect $name"
            }
            updateConnectionState(kind, BleConnectionStatus.DISCONNECTED, message)
            return
        }

        val currentStatus = when (kind) {
            BleSensorKind.CSC -> sensorState.value.connectionStatus
            BleSensorKind.HR -> sensorState.value.hrConnectionStatus
        }
        if (currentStatus == BleConnectionStatus.CONNECTED && getActiveGatt(kind) != null) {
            return
        }

        disconnectGatt(kind)
        onPrepareChannelConnect(kind)

        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
        if (device == null) {
            val invalidMsg = if (kind == BleSensorKind.CSC) {
                "Saved sensor address is invalid."
            } else {
                "Saved HR sensor address is invalid."
            }
            updateConnectionState(kind, BleConnectionStatus.ERROR, invalidMsg)
            return
        }

        updateConnectionState(kind, BleConnectionStatus.CONNECTING, "Connecting to $name…")

        try {
            val gatt = BleGattSupport.connectGattCompat(context, device, createGattCallback(kind))
            setActiveGatt(kind, gatt)
            onStartWatchdog(kind)
        } catch (_: SecurityException) {
            updateConnectionState(kind, BleConnectionStatus.ERROR, "Bluetooth Connect permission required.")
        }
    }

    fun disconnectGatt(kind: BleSensorKind) {
        val gatt = getActiveGatt(kind)
        setActiveGatt(kind, null)
        BleGattSupport.disconnectAndClose(context, gatt)
    }

    private fun acquireBleScanner(
        label: String,
        onError: (String) -> Unit
    ): BluetoothLeScanner? {
        refreshCapabilities()
        val state = sensorState.value
        if (!state.isBluetoothSupported) {
            onError("Bluetooth Low Energy is not supported on this device.")
            return null
        }
        if (!hasRequiredPermissions()) {
            onError("Bluetooth permission is required to scan for $label.")
            return null
        }
        val adapter = adapterProvider()
        if (adapter == null || !adapter.isEnabled) {
            onError("Turn on Bluetooth in system settings to scan for $label.")
            return null
        }
        return adapter.bluetoothLeScanner ?: run {
            onError("BLE scanner unavailable.")
            null
        }
    }

    private fun getActiveGatt(kind: BleSensorKind): BluetoothGatt? = when (kind) {
        BleSensorKind.CSC -> activeCscGatt
        BleSensorKind.HR -> activeHrGatt
    }

    private fun setActiveGatt(kind: BleSensorKind, gatt: BluetoothGatt?) {
        when (kind) {
            BleSensorKind.CSC -> activeCscGatt = gatt
            BleSensorKind.HR -> activeHrGatt = gatt
        }
    }

    private fun updateChannelStatusMessage(kind: BleSensorKind, message: String) {
        sensorState.update { current ->
            when (kind) {
                BleSensorKind.CSC -> current.copy(statusMessage = message)
                BleSensorKind.HR -> current.copy(hrStatusMessage = message)
            }
        }
    }

    private fun updateConnectionState(
        kind: BleSensorKind,
        status: BleConnectionStatus,
        message: String
    ) {
        sensorState.update { current ->
            when (kind) {
                BleSensorKind.CSC -> current.copy(connectionStatus = status, statusMessage = message)
                BleSensorKind.HR -> current.copy(hrConnectionStatus = status, hrStatusMessage = message)
            }
        }
    }

    private fun createScanCallback(kind: BleSensorKind): ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            val fallbackPrefix = if (kind == BleSensorKind.CSC) "Cycling Sensor" else "HR Monitor"
            val resolvedName = BleGattSupport.resolveScanDeviceName(context, result, device, address, fallbackPrefix)
            if (kind == BleSensorKind.HR) {
                val hasHrUuid = result.scanRecord?.serviceUuids
                    ?.any { it.uuid == BleCyclingSensorManager.HR_SERVICE_UUID } == true
                if (!hasHrUuid && !BleGattSupport.isHeartRateCandidateName(resolvedName)) {
                    return
                }
            }
            val candidate = DiscoveredBleSensor(
                name = resolvedName,
                address = address,
                rssi = result.rssi
            )
            sensorState.update { current ->
                when (kind) {
                    BleSensorKind.CSC -> {
                        val updated = (current.discoveredSensors.filterNot { it.address == address } + candidate)
                            .sortedByDescending { it.rssi }
                        current.copy(
                            discoveredSensors = updated,
                            statusMessage = "Found ${updated.size} BLE cycling sensor(s)"
                        )
                    }
                    BleSensorKind.HR -> {
                        val updated = (current.discoveredHrSensors.filterNot { it.address == address } + candidate)
                            .sortedByDescending { it.rssi }
                        current.copy(
                            discoveredHrSensors = updated,
                            hrStatusMessage = "Found ${updated.size} BLE heart rate sensor(s)"
                        )
                    }
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            sensorState.update { current ->
                when (kind) {
                    BleSensorKind.CSC -> current.copy(
                        isScanning = false,
                        statusMessage = "BLE sensor scan failed (code $errorCode)."
                    )
                    BleSensorKind.HR -> current.copy(
                        isScanningHr = false,
                        hrStatusMessage = "BLE HR sensor scan failed (code $errorCode)."
                    )
                }
            }
        }
    }

    private fun createGattCallback(kind: BleSensorKind): BluetoothGattCallback {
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

        return object : BluetoothGattCallback() {
            @SuppressLint("MissingPermission")
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                val active = getActiveGatt(kind)
                if (active != null && active !== gatt) {
                    if (BleGattSupport.hasConnectPermission(context)) {
                        runCatching { gatt.close() }
                    }
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    if (BleGattSupport.hasConnectPermission(context)) {
                        gatt.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    if (active === gatt && BleGattSupport.hasConnectPermission(context)) {
                        runCatching { gatt.close() }
                        setActiveGatt(kind, null)
                    }
                    onChannelDisconnected(kind, status, newState, label)
                }
            }

            @SuppressLint("MissingPermission")
            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    val errMsg = if (kind == BleSensorKind.CSC) {
                        "Could not read cycling sensor services."
                    } else {
                        "Could not read heart rate sensor services."
                    }
                    updateConnectionState(kind, BleConnectionStatus.ERROR, errMsg)
                    return
                }

                val characteristic = gatt.getService(serviceUuid)?.getCharacteristic(charUuid)
                if (characteristic == null) {
                    val unsupportedMsg = if (kind == BleSensorKind.CSC) {
                        "Device does not expose CSC Speed/Cadence service (0x1816)."
                    } else {
                        "Device does not expose Heart Rate service (0x180D)."
                    }
                    updateConnectionState(kind, BleConnectionStatus.ERROR, unsupportedMsg)
                    return
                }

                if (!BleGattSupport.hasConnectPermission(context)) return
                BleGattSupport.enableCharacteristicNotifications(
                    context,
                    gatt,
                    characteristic,
                    BleCyclingSensorManager.CCCD_UUID
                )

                val sensorName = when (kind) {
                    BleSensorKind.CSC -> sensorState.value.pairedSensor?.name
                        ?: BleSensorPreferences.DEFAULT_CSC_NAME
                    BleSensorKind.HR -> sensorState.value.pairedHrSensor?.name
                        ?: BleSensorPreferences.DEFAULT_HR_NAME
                }
                updateConnectionState(kind, BleConnectionStatus.CONNECTED, "Connected to $sensorName")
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

    private companion object {
        const val SCAN_TIMEOUT_MS = 12_000L
    }
}
