package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
        var secondaryCandidate: ScanResult? = null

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
                if (BleGattSupport.matchesTargetWearableName(resolvedName, targetName)) {
                    exactMatchDeferred.complete(result)
                    return
                }
                val advertisedBlank = result.scanRecord?.deviceName.isNullOrBlank()
                if (secondaryCandidate == null &&
                    (advertisedBlank || BleGattSupport.isHeartRateCandidateName(resolvedName))
                ) {
                    secondaryCandidate = result
                }
            }

            override fun onScanFailed(errorCode: Int) {
                exactMatchDeferred.complete(null)
            }
        }

        val filters = listOf(
            ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(BleCyclingSensorManager.HR_SERVICE_UUID))
                .build()
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            val started = runCatching {
                scanner.startScan(filters, settings, callback)
                true
            }.getOrDefault(false)
            if (!started) return null

            val matched = withTimeoutOrNull(timeoutMs) {
                val fallbackTimer = kotlinx.coroutines.CoroutineScope(kotlin.coroutines.coroutineContext).launch {
                    delay(SECONDARY_FALLBACK_WAIT_MS)
                    secondaryCandidate?.let { exactMatchDeferred.complete(it) }
                }
                try {
                    exactMatchDeferred.await()
                } finally {
                    fallbackTimer.cancel()
                }
            }
            matched ?: secondaryCandidate
        } finally {
            if (BleGattSupport.hasScanPermission(context)) {
                runCatching { scanner.stopScan(callback) }
            }
        }
    }

    private const val FALLBACK_SCAN_TIMEOUT_MS = 5_000L
    private const val SECONDARY_FALLBACK_WAIT_MS = 2_200L
}
