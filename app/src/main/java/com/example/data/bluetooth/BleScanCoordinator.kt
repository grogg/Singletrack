package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.DiscoveredBleSensor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

internal class BleScanCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sensorState: MutableStateFlow<BleSensorUiState>,
    private val bluetoothManagerProvider: () -> BluetoothManager?,
    private val adapterProvider: () -> BluetoothAdapter?,
    private val hasRequiredPermissions: () -> Boolean,
    private val refreshCapabilities: () -> Unit,
    private val onStopChannel: (BleSensorKind) -> Unit,
    private val onDeviceCached: (String, BluetoothDevice) -> Unit,
    private val onVerifiedHrAddress: (String) -> Unit,
    private val isVerifiedHrAddress: (String) -> Boolean,
    private val verifiedHrAddressesSnapshot: () -> Set<String>
) {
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
            sensorState.update { current ->
                when (kind) {
                    BleSensorKind.CSC -> current.copy(statusMessage = message)
                    BleSensorKind.HR -> current.copy(hrStatusMessage = message)
                }
            }
        } ?: return

        stopActiveScan()

        val callback = createScanCallback(kind)
        activeScanner = scanner
        activeScanCallback = callback
        activeScanKind = kind

        val preseededHr = if (kind == BleSensorKind.HR) {
            BleGattSupport.collectKnownBleHrCandidates(
                context = context,
                bluetoothManager = bluetoothManagerProvider(),
                adapter = adapterProvider(),
                onDeviceFound = { dev -> dev.address?.let { onDeviceCached(it, dev) } }
            )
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
                    BleSensorKind.CSC -> current.copy(isScanning = false, statusMessage = "Missing Bluetooth scan permission.")
                    BleSensorKind.HR -> current.copy(isScanningHr = false, hrStatusMessage = "Missing Bluetooth scan permission.")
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

    @Volatile
    var lastScanStoppedAtMillis: Long = 0L
        private set

    @SuppressLint("MissingPermission")
    fun stopActiveScan(onlyKind: BleSensorKind? = null): Boolean {
        if (onlyKind != null && activeScanKind != onlyKind) return false
        scanTimeoutJob?.cancel()
        scanTimeoutJob = null
        val scanner = activeScanner
        val callback = activeScanCallback
        activeScanner = null
        activeScanCallback = null
        activeScanKind = null
        if (scanner != null && callback != null && BleGattSupport.hasScanPermission(context)) {
            runCatching { scanner.stopScan(callback) }
            lastScanStoppedAtMillis = System.currentTimeMillis()
            return true
        }
        return false
    }

    private fun acquireBleScanner(label: String, onError: (String) -> Unit): BluetoothLeScanner? {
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

    private fun createScanCallback(kind: BleSensorKind): ScanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address ?: return
            onDeviceCached(address, device)
            val fallbackPrefix = if (kind == BleSensorKind.CSC) "Cycling Sensor" else "HR Monitor"
            val resolvedName = BleGattSupport.resolveScanDeviceName(context, result, device, address, fallbackPrefix)
            val hasHrUuid = kind == BleSensorKind.HR && result.scanRecord?.serviceUuids
                ?.any { it.uuid == BleCyclingSensorManager.HR_SERVICE_UUID } == true
            if (kind == BleSensorKind.HR) {
                if (hasHrUuid) onVerifiedHrAddress(address)
                if (!hasHrUuid && !isVerifiedHrAddress(address) && !BleGattSupport.isHeartRateCandidateName(resolvedName)) {
                    return
                }
            }
            val candidate = DiscoveredBleSensor(name = resolvedName, address = address, rssi = result.rssi)
            sensorState.update { current ->
                when (kind) {
                    BleSensorKind.CSC -> {
                        val updated = (current.discoveredSensors.filterNot { it.address == address } + candidate)
                            .sortedByDescending { it.rssi }
                        current.copy(discoveredSensors = updated, statusMessage = "Found ${updated.size} BLE cycling sensor(s)")
                    }
                    BleSensorKind.HR -> {
                        val updated = BleGattSupport.mergeHrDiscoveredSensors(
                            existing = current.discoveredHrSensors,
                            incoming = candidate,
                            incomingHasHrUuid = hasHrUuid,
                            verifiedHrAddresses = verifiedHrAddressesSnapshot()
                        )
                        current.copy(
                            discoveredHrSensors = updated,
                            connectedWearableNeedsHrBroadcast = if (hasHrUuid) false else current.connectedWearableNeedsHrBroadcast,
                            hrStatusMessage = "Found ${updated.size} BLE heart rate sensor(s)"
                        )
                    }
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            sensorState.update { current ->
                when (kind) {
                    BleSensorKind.CSC -> current.copy(isScanning = false, statusMessage = "BLE sensor scan failed (code $errorCode).")
                    BleSensorKind.HR -> current.copy(isScanningHr = false, hrStatusMessage = "BLE HR sensor scan failed (code $errorCode).")
                }
            }
        }
    }

    private companion object {
        const val SCAN_TIMEOUT_MS = 12_000L
    }
}
