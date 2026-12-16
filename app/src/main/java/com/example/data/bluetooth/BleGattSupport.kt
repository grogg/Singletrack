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
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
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

internal enum class DescriptorWriteDispatch {
    WRITING,
    NO_CCCD_NEEDED,
    BUSY,
    FAILED
}

internal object BleGattSupport {

    private const val GATT_AUTH_FAIL = 137
    private const val GATT_ERROR = 133
    private const val GATT_STACK_FAILURE = 257
    private const val GATT_CONN_TIMEOUT = 8
    private const val GATT_REMOTE_TERMINATED = 19
    private const val GATT_LOCAL_TERMINATED = 22
    private const val GATT_FAIL_ESTABLISH = 62

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val WEARABLE_HR_KEYWORDS = listOf(
        "fitbit", "pixel watch", "garmin", "polar", "wahoo", "coros",
        "suunto", "whoop", "oura", "heart", "hrm", "coospo", "magene",
        "scosche", "tickr", "watch"
    )

    fun isHeartRateCandidateName(name: String?): Boolean {
        val normalized = name?.trim()?.lowercase(Locale.US) ?: return false
        return WEARABLE_HR_KEYWORDS.any { normalized.contains(it) }
    }

    fun matchesTargetWearableName(candidateName: String?, targetName: String): Boolean {
        val candidate = candidateName?.trim()?.lowercase(Locale.US).orEmpty()
        val target = targetName.trim().lowercase(Locale.US)
        if (candidate.isBlank() || target.isBlank()) return false
        if (candidate == target) return true
        return candidate.contains(target) || target.contains(candidate)
    }

    fun mergeHrDiscoveredSensors(
        existing: List<DiscoveredBleSensor>,
        incoming: DiscoveredBleSensor,
        incomingHasHrUuid: Boolean,
        verifiedHrAddresses: Set<String>
    ): List<DiscoveredBleSensor> {
        if (!incomingHasHrUuid && incoming.address !in verifiedHrAddresses) {
            val shadowedByVerifiedSameName = existing.any { known ->
                known.address != incoming.address &&
                    known.address in verifiedHrAddresses &&
                    matchesTargetWearableName(known.name, incoming.name)
            }
            if (shadowedByVerifiedSameName) {
                return existing
            }
        }

        val filtered = existing.filterNot { candidate ->
            candidate.address == incoming.address || (
                incomingHasHrUuid &&
                    candidate.address !in verifiedHrAddresses &&
                    (candidate.rssi == 0 || candidate.rssi == -1) &&
                    matchesTargetWearableName(candidate.name, incoming.name)
                )
        }

        return (filtered + incoming).sortedWith(
            compareByDescending<DiscoveredBleSensor> { it.address in verifiedHrAddresses }
                .thenByDescending { isHeartRateCandidateName(it.name) }
                .thenByDescending { it.rssi }
        )
    }

    fun shouldRetryGattStatus(status: Int): Boolean {
        return status == GATT_ERROR ||
            status == GATT_STACK_FAILURE ||
            status == GATT_CONN_TIMEOUT ||
            status == GATT_REMOTE_TERMINATED ||
            status == GATT_LOCAL_TERMINATED ||
            status == GATT_FAIL_ESTABLISH
    }

    fun isAuthRequiredGattStatus(status: Int): Boolean {
        return status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
            status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION ||
            status == GATT_AUTH_FAIL
    }

    @SuppressLint("MissingPermission")
    fun collectKnownBleHrCandidates(
        context: Context,
        bluetoothManager: BluetoothManager?,
        adapter: BluetoothAdapter?,
        onDeviceFound: (BluetoothDevice) -> Unit = {}
    ): List<DiscoveredBleSensor> {
        if (adapter == null || !adapter.isEnabled || !hasConnectPermission(context)) return emptyList()
        val byAddress = linkedMapOf<String, DiscoveredBleSensor>()
        val gattConnected = runCatching {
            bluetoothManager?.getConnectedDevices(BluetoothProfile.GATT).orEmpty()
        }.getOrDefault(emptyList())
        for (device in gattConnected) {
            if (device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue
            val address = device.address ?: continue
            onDeviceFound(device)
            val name = device.name?.takeIf { it.isNotBlank() } ?: continue
            byAddress[address] = DiscoveredBleSensor(name = name, address = address, rssi = 0)
        }
        val bonded = runCatching { adapter.bondedDevices.orEmpty() }.getOrDefault(emptySet())
        for (device in bonded) {
            val address = device.address ?: continue
            if (device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue
            onDeviceFound(device)
            if (byAddress.containsKey(address)) continue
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
        return gattConnected.filter {
            it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC && isHeartRateCandidateName(it.name)
        }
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
    fun readLocalBluetoothName(context: Context, adapter: BluetoothAdapter?): String? {
        if (adapter == null || !hasConnectPermission(context)) return null
        return runCatching { adapter.name?.trim()?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    fun isMdlPlaceholderDeviceName(name: String?): Boolean {
        val normalized = name?.trim()?.lowercase(Locale.US) ?: return false
        return normalized.contains("mdl") && normalized.contains("holder")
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
        callback: BluetoothGattCallback,
        autoConnect: Boolean = false,
        transport: Int = BluetoothDevice.TRANSPORT_LE
    ): BluetoothGatt? {
        return if (Build.VERSION.SDK_INT >= 37) {
            val settings = BluetoothGattConnectionSettings.Builder()
                .setTransport(transport)
                .setAutoConnectEnabled(autoConnect)
                .build()
            device.connectGatt(settings, context.mainExecutor, callback)
        } else {
            @Suppress("DEPRECATION")
            device.connectGatt(
                context,
                autoConnect,
                callback,
                transport,
                BluetoothDevice.PHY_LE_1M_MASK,
                mainHandler
            )
        }
    }

    fun refreshDeviceCache(gatt: BluetoothGatt?): Boolean {
        if (gatt == null) return false
        return runCatching {
            val method = gatt.javaClass.getMethod("refresh")
            method.invoke(gatt) as? Boolean ?: false
        }.getOrDefault(false)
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
    ): DescriptorWriteDispatch {
        if (!hasConnectPermission(context)) return DescriptorWriteDispatch.FAILED
        if (!gatt.setCharacteristicNotification(characteristic, true)) {
            return DescriptorWriteDispatch.FAILED
        }
        val cccd = characteristic.getDescriptor(cccdUuid) ?: return DescriptorWriteDispatch.NO_CCCD_NEEDED
        val notifySupported = (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
        val indicateSupported = (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
        val cccdValue = if (!notifySupported && indicateSupported) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            when (gatt.writeDescriptor(cccd, cccdValue)) {
                BluetoothStatusCodes.SUCCESS -> DescriptorWriteDispatch.WRITING
                BluetoothStatusCodes.ERROR_GATT_WRITE_REQUEST_BUSY -> DescriptorWriteDispatch.BUSY
                else -> DescriptorWriteDispatch.FAILED
            }
        } else {
            @Suppress("DEPRECATION")
            cccd.value = cccdValue
            @Suppress("DEPRECATION")
            if (gatt.writeDescriptor(cccd)) DescriptorWriteDispatch.WRITING else DescriptorWriteDispatch.FAILED
        }
    }
}
