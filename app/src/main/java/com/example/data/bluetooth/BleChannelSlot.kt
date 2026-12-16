package com.example.data.bluetooth

import android.bluetooth.BluetoothGatt
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicInteger

internal class BleChannelSlot {
    @Volatile
    var activeGatt: BluetoothGatt? = null

    @Volatile
    var activeAddress: String? = null

    @Volatile
    var lastAttemptAtMillis: Long = 0L

    var connectJob: Job? = null
    var connectTimeoutJob: Job? = null
    private val connectGen = AtomicInteger(0)

    fun nextGen(): Int = connectGen.incrementAndGet()

    fun isCurrentGen(gen: Int): Boolean = connectGen.get() == gen

    fun cancelTimeout() {
        connectTimeoutJob?.cancel()
        connectTimeoutJob = null
    }

    fun cancelAllJobs() {
        connectJob?.cancel()
        connectJob = null
        cancelTimeout()
    }
}
