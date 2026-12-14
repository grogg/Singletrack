package com.example.data.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattConnectionSettings
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.domain.model.DiscoveredBleSensor
import java.util.Locale
import java.util.UUID

data class CscSensorReading(
    val sensorName: String,
    val wheelDataPresent: Boolean,
    val crankDataPresent: Boolean,
    val speedMps: Double?,
    val incrementalDistanceMeters: Double,
    val cadenceRpm: Int?,
    val timestampMillis: Long
)

data class HrSensorReading(
    val sensorName: String,
    val heartRateBpm: Int,
    val timestampMillis: Long
)

internal object BleGattSupport {

    private val WEARABLE_HR_KEYWORDS = listOf(
        "fitbit", "pixel watch", "garmin", "polar", "wahoo", "coros",
        "suunto", "whoop", "oura", "heart", "hrm", "coospo", "magene",
        "scosche", "tickr", "watch"
    )

    fun isHeartRateCandidateName(name: String?): Boolean {
        val normalized = name?.trim()?.lowercase(Locale.US) ?: return false
        return WEARABLE_HR_KEYWORDS.any { normalized.contains(it) }
    }

    @SuppressLint("MissingPermission")
    fun collectKnownBleHrCandidates(
        context: Context,
        bluetoothManager: BluetoothManager?,
        adapter: BluetoothAdapter?
    ): List<DiscoveredBleSensor> {
        if (adapter == null || !adapter.isEnabled || !hasConnectPermission(context)) return emptyList()
        val byAddress = linkedMapOf<String, DiscoveredBleSensor>()
        val gattConnected = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrDefault(emptyList())
        for (device in gattConnected) {
            val address = device.address ?: continue
            val name = device.name?.takeIf { it.isNotBlank() } ?: continue
            byAddress[address] = DiscoveredBleSensor(name = name, address = address, rssi = 0)
        }
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        for (device in bonded) {
            val address = device.address ?: continue
            if (byAddress.containsKey(address)) continue
            if (device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue
            val name = device.name?.takeIf { it.isNotBlank() } ?: continue
            if (isHeartRateCandidateName(name) || device.type == BluetoothDevice.DEVICE_TYPE_LE) {
                byAddress[address] = DiscoveredBleSensor(name = name, address = address, rssi = -1)
            }
        }
        return byAddress.values.sortedWith(
            compareByDescending<DiscoveredBleSensor> { isHeartRateCandidateName(it.name) }
                .thenByDescending { it.rssi }
        )
    }

    @SuppressLint("MissingPermission")
    fun findConnectedGattWearables(
        context: Context,
        bluetoothManager: BluetoothManager?,
        adapter: BluetoothAdapter?
    ): List<BluetoothDevice> {
        if (adapter == null || !adapter.isEnabled || !hasConnectPermission(context)) return emptyList()
        val gattConnected = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrDefault(emptyList())
        return gattConnected.filter { isHeartRateCandidateName(it.name) }
    }

    fun hasScanPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasConnectPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    @SuppressLint("MissingPermission")
    fun resolveScanDeviceName(
        context: Context,
        result: ScanResult,
        device: BluetoothDevice,
        address: String,
        fallbackPrefix: String
    ): String {
        val advertised = result.scanRecord?.deviceName
        if (!advertised.isNullOrBlank()) return advertised
        val deviceName = if (hasConnectPermission(context)) device.name else null
        return deviceName?.takeIf { it.isNotBlank() } ?: "$fallbackPrefix (${address.takeLast(5)})"
    }

    @SuppressLint("MissingPermission")
    fun connectGattCompat(
        context: Context,
        device: BluetoothDevice,
        callback: BluetoothGattCallback
    ): BluetoothGatt? {
        return if (Build.VERSION.SDK_INT >= 37) {
            val settings = BluetoothGattConnectionSettings.Builder()
                .setTransport(BluetoothDevice.TRANSPORT_LE)
                .setAutoConnectEnabled(false)
                .build()
            device.connectGatt(settings, context.mainExecutor, callback)
        } else {
            @Suppress("DEPRECATION")
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        }
    }

    @SuppressLint("MissingPermission")
    fun disconnectAndClose(context: Context, gatt: BluetoothGatt?) {
        if (gatt != null && hasConnectPermission(context)) {
            runCatching {
                gatt.disconnect()
                gatt.close()
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun enableCharacteristicNotifications(
        context: Context,
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        cccdUuid: UUID
    ) {
        if (!hasConnectPermission(context)) return
        gatt.setCharacteristicNotification(characteristic, true)
        val cccd = characteristic.getDescriptor(cccdUuid) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
        } else {
            @Suppress("DEPRECATION")
            cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(cccd)
        }
    }
}
