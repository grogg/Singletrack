package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

internal object BleHrFallbackScanner {

    @SuppressLint("MissingPermission")
    suspend fun findLiveHrScanResult(
        context: Context,
        adapter: BluetoothAdapter?,
        targetName: String,
        excludedAddress: String?,
        timeoutMs: Long = FALLBACK_SCAN_TIMEOUT_MS
    ): ScanResult? {
        if (adapter == null || !adapter.isEnabled || !BleGattSupport.hasScanPermission(context)) {
            return null
        }
        val scanner = adapter.bluetoothLeScanner ?: return null
        val exactMatchDeferred = CompletableDeferred<ScanResult?>()
        val namedFallback = AtomicReference<ScanResult?>(null)
        val uuidFallback = AtomicReference<ScanResult?>(null)

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val device = result.device ?: return
                val address = device.address ?: return
                if (excludedAddress != null && address == excludedAddress) return
                val resolvedName = BleGattSupport.resolveScanDeviceName(
                    context = context,
                    result = result,
                    device = device,
                    address = address,
                    fallbackPrefix = "HR Monitor"
                )
                val hasHrUuid = result.scanRecord?.serviceUuids
                    ?.any { it.uuid == BleCyclingSensorManager.HR_SERVICE_UUID } == true
                val nameMatches = BleGattSupport.matchesTargetWearableName(resolvedName, targetName)

                if (hasHrUuid && nameMatches) {
                    exactMatchDeferred.complete(result)
                    return
                }
                if (nameMatches && excludedAddress == null) {
                    namedFallback.compareAndSet(null, result)
                }
                val advertisedBlank = result.scanRecord?.deviceName.isNullOrBlank()
                if (hasHrUuid && (advertisedBlank || BleGattSupport.isHeartRateCandidateName(resolvedName))) {
                    uuidFallback.compareAndSet(null, result)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                exactMatchDeferred.complete(null)
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            val started = runCatching {
                scanner.startScan(emptyList(), settings, callback)
                true
            }.getOrDefault(false)
            if (!started) return null

            val fastMatch = withTimeoutOrNull(SECONDARY_FALLBACK_WAIT_MS) { exactMatchDeferred.await() }
            if (fastMatch != null || exactMatchDeferred.isCompleted) {
                return fastMatch ?: uuidFallback.get() ?: namedFallback.get()
            }
            uuidFallback.get()
                ?: namedFallback.get()
                ?: withTimeoutOrNull((timeoutMs - SECONDARY_FALLBACK_WAIT_MS).coerceAtLeast(0L)) {
                    exactMatchDeferred.await()
                }
                ?: uuidFallback.get()
                ?: namedFallback.get()
        } finally {
            if (BleGattSupport.hasScanPermission(context)) {
                runCatching { scanner.stopScan(callback) }
            }
        }
    }

    private const val FALLBACK_SCAN_TIMEOUT_MS = 5_000L
    private const val SECONDARY_FALLBACK_WAIT_MS = 2_200L
}
