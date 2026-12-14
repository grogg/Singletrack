package com.example.data.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

internal enum class BondOutcome {
    BONDED,
    FAILED,
    MISSING_PERMISSION
}

internal class BleBondingCoordinator(private val context: Context) {

    @SuppressLint("MissingPermission")
    suspend fun ensureBonded(device: BluetoothDevice, timeoutMs: Long = BOND_TIMEOUT_MS): BondOutcome {
        if (!BleGattSupport.hasConnectPermission(context)) {
            return BondOutcome.MISSING_PERMISSION
        }
        if (device.bondState == BluetoothDevice.BOND_BONDED) {
            return BondOutcome.BONDED
        }

        val appContext = context.applicationContext
        val deferred = CompletableDeferred<BondOutcome>()
        val targetAddress = device.address

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                val changedDevice = extractDevice(intent) ?: return
                if (targetAddress != null && changedDevice.address != targetAddress) return
                val state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
                val prevState = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR)
                when (state) {
                    BluetoothDevice.BOND_BONDED -> deferred.complete(BondOutcome.BONDED)
                    BluetoothDevice.BOND_NONE -> {
                        if (prevState == BluetoothDevice.BOND_BONDING) {
                            deferred.complete(BondOutcome.FAILED)
                        }
                    }
                }
            }
        }

        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        return try {
            if (device.bondState == BluetoothDevice.BOND_NONE) {
                val started = runCatching { device.createBond() }.getOrDefault(false)
                if (!started && device.bondState != BluetoothDevice.BOND_BONDING) {
                    return BondOutcome.FAILED
                }
            }
            if (device.bondState == BluetoothDevice.BOND_BONDED) {
                BondOutcome.BONDED
            } else {
                withTimeoutOrNull(timeoutMs) { deferred.await() } ?: BondOutcome.FAILED
            }
        } finally {
            runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    private fun extractDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    private companion object {
        const val BOND_TIMEOUT_MS = 18_000L
    }
}
