package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.DiscoveredBleSensor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal class BleWearableProbe(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sensorState: MutableStateFlow<BleSensorUiState>,
    private val bluetoothManagerProvider: () -> BluetoothManager?,
    private val adapterProvider: () -> BluetoothAdapter?
) {
    private var probeJob: Job? = null
    @Volatile
    private var activeProbeGatt: BluetoothGatt? = null
    @Volatile
    var lastClosedAtMillis: Long = 0L
        private set
    private var lastAttemptedAddress: String? = null
    private var lastAttemptMillis: Long = 0L

    @SuppressLint("MissingPermission")
    fun probeConnectedWearableForHr(onFoundHrService: (DiscoveredBleSensor) -> Unit) {
        val state = sensorState.value
        if (state.pairedHrSensor != null || state.hrConnectionStatus != BleConnectionStatus.DISCONNECTED) return
        if (probeJob?.isActive == true) return
        val adapter = adapterProvider()
        val wearables = BleGattSupport.findConnectedGattWearables(context, bluetoothManagerProvider(), adapter)
        if (wearables.isEmpty()) {
            if (state.connectedWearableName != null || state.connectedWearableNeedsHrBroadcast) {
                sensorState.update { it.copy(connectedWearableName = null, connectedWearableNeedsHrBroadcast = false) }
            }
            return
        }
        val device = wearables.first()
        val address = device.address ?: return
        val deviceName = device.name?.takeIf { it.isNotBlank() } ?: "Connected Wearable"
        val now = System.currentTimeMillis()
        if (address == lastAttemptedAddress && (now - lastAttemptMillis) < PROBE_COOLDOWN_MS) {
            sensorState.update { it.copy(connectedWearableName = deviceName) }
            return
        }
        lastAttemptedAddress = address
        lastAttemptMillis = now
        sensorState.update { it.copy(connectedWearableName = deviceName) }

        probeJob = scope.launch {
            val completed = AtomicBoolean(false)
            val refreshedCache = AtomicBoolean(false)
            val callback = object : BluetoothGattCallback() {
                override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                    if (completed.get()) return
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        val started = BleGattSupport.hasConnectPermission(context) && gatt.discoverServices()
                        if (!started && completed.compareAndSet(false, true)) {
                            finishProbe(gatt, deviceName, address, foundHr = false, verifiedAbsence = false, onFoundHrService = onFoundHrService)
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                        if (completed.compareAndSet(false, true)) {
                            finishProbe(gatt, deviceName, address, foundHr = false, verifiedAbsence = false, onFoundHrService = onFoundHrService)
                        }
                    }
                }

                override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                    if (completed.get()) return
                    val hasHr = status == BluetoothGatt.GATT_SUCCESS &&
                        gatt.getService(BleCyclingSensorManager.HR_SERVICE_UUID)
                            ?.getCharacteristic(BleCyclingSensorManager.HR_MEASUREMENT_CHAR_UUID) != null
                    if (!hasHr && status == BluetoothGatt.GATT_SUCCESS && refreshedCache.compareAndSet(false, true)) {
                        if (BleGattSupport.refreshDeviceCache(gatt)) {
                            scope.launch {
                                delay(300L)
                                if (!completed.get() && BleGattSupport.hasConnectPermission(context)) {
                                    runCatching { gatt.discoverServices() }
                                }
                            }
                            return
                        }
                    }
                    if (completed.compareAndSet(false, true)) {
                        finishProbe(
                            gatt = gatt,
                            deviceName = deviceName,
                            address = address,
                            foundHr = hasHr,
                            verifiedAbsence = (status == BluetoothGatt.GATT_SUCCESS && !hasHr),
                            onFoundHrService = onFoundHrService
                        )
                    }
                }
            }

            try {
                activeProbeGatt = BleGattSupport.connectGattCompat(context, device, callback)
            } catch (_: SecurityException) {
                activeProbeGatt = null
                return@launch
            }
            if (activeProbeGatt == null) return@launch

            delay(PROBE_TIMEOUT_MS)
            if (completed.compareAndSet(false, true)) {
                finishProbe(activeProbeGatt, deviceName, address, foundHr = false, verifiedAbsence = false, onFoundHrService = onFoundHrService)
            }
        }
    }

    fun cancel() {
        probeJob?.cancel()
        probeJob = null
        val gatt = activeProbeGatt
        activeProbeGatt = null
        if (gatt != null) {
            lastClosedAtMillis = System.currentTimeMillis()
            BleGattSupport.disconnectAndClose(context, gatt)
        }
    }

    private fun finishProbe(
        gatt: BluetoothGatt?,
        deviceName: String,
        address: String,
        foundHr: Boolean,
        verifiedAbsence: Boolean,
        onFoundHrService: (DiscoveredBleSensor) -> Unit
    ) {
        if (gatt != null) {
            lastClosedAtMillis = System.currentTimeMillis()
        }
        BleGattSupport.disconnectAndClose(context, gatt)
        if (activeProbeGatt === gatt) activeProbeGatt = null
        scope.launch {
            if (foundHr) {
                delay(250L)
                sensorState.update {
                    it.copy(connectedWearableName = deviceName, connectedWearableNeedsHrBroadcast = false)
                }
                if (sensorState.value.pairedHrSensor == null) {
                    onFoundHrService(DiscoveredBleSensor(name = deviceName, address = address, rssi = 0))
                }
            } else if (verifiedAbsence) {
                sensorState.update {
                    it.copy(connectedWearableName = deviceName, connectedWearableNeedsHrBroadcast = true)
                }
            }
        }
    }

    private companion object {
        const val PROBE_TIMEOUT_MS = 4_000L
        const val PROBE_COOLDOWN_MS = 20_000L
    }
}
