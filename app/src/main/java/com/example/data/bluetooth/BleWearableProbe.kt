package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal class BleWearableProbe(
    private val context: Context,
    private val sensorState: MutableStateFlow<BleSensorUiState>,
    private val bluetoothManagerProvider: () -> BluetoothManager?,
    private val adapterProvider: () -> BluetoothAdapter?,
    private val isProbeSessionActive: () -> Boolean,
    private val startSingleGattProbe: (BluetoothDevice, String, String) -> Unit,
    private val connectedWearablesProvider: () -> List<BluetoothDevice> = {
        BleGattSupport.findConnectedGattWearables(context, bluetoothManagerProvider(), adapterProvider())
    }
) {
    private var lastAttemptedAddress: String? = null
    private var lastAttemptMillis: Long = 0L

    @SuppressLint("MissingPermission")
    fun probeConnectedWearableForHr() {
        val state = sensorState.value
        if (state.pairedHrSensor != null || state.hrConnectionStatus != BleConnectionStatus.DISCONNECTED) return
        if (isProbeSessionActive()) return
        val wearables = connectedWearablesProvider()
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
            if (state.connectedWearableName != deviceName) {
                sensorState.update { it.copy(connectedWearableName = deviceName) }
            }
            return
        }
        lastAttemptedAddress = address
        lastAttemptMillis = now
        sensorState.update { it.copy(connectedWearableName = deviceName) }
        startSingleGattProbe(device, address, deviceName)
    }

    fun resetCooldown() {
        lastAttemptedAddress = null
        lastAttemptMillis = 0L
    }

    private companion object {
        const val PROBE_COOLDOWN_MS = 5 * 60_000L
    }
}
