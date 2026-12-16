package com.example.data.bluetooth

import com.example.domain.model.BleSensorUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal class BleStaleWatchdog(
    private val scope: CoroutineScope,
    private val sensorState: MutableStateFlow<BleSensorUiState>,
    private val lastWheelPacketAtProvider: () -> Long,
    private val lastCrankPacketAtProvider: () -> Long,
    private val lastHrPacketAtProvider: () -> Long
) {
    private var cscWatchdogJob: Job? = null
    private var hrWatchdogJob: Job? = null

    fun start(kind: BleSensorKind) {
        val job = scope.launch {
            while (isActive) {
                delay(STALE_WATCHDOG_INTERVAL_MS)
                val now = System.currentTimeMillis()
                when (kind) {
                    BleSensorKind.CSC -> {
                        val lastWheel = lastWheelPacketAtProvider()
                        val lastCrank = lastCrankPacketAtProvider()
                        val clearWheel = lastWheel > 0L && (now - lastWheel) > BleCyclingSensorManager.READING_FRESH_WINDOW_MS
                        val clearCrank = lastCrank > 0L && (now - lastCrank) > BleCyclingSensorManager.READING_FRESH_WINDOW_MS
                        if (clearWheel || clearCrank) {
                            sensorState.update { state ->
                                state.copy(
                                    liveSpeedMph = if (clearWheel) null else state.liveSpeedMph,
                                    liveCadenceRpm = if (clearCrank) null else state.liveCadenceRpm
                                )
                            }
                        }
                    }
                    BleSensorKind.HR -> {
                        val lastHr = lastHrPacketAtProvider()
                        val clearHr = lastHr > 0L && (now - lastHr) > BleCyclingSensorManager.READING_FRESH_WINDOW_MS
                        if (clearHr) {
                            sensorState.update { state ->
                                if (state.liveHeartRateBpm != null) state.copy(liveHeartRateBpm = null) else state
                            }
                        }
                    }
                }
            }
        }
        when (kind) {
            BleSensorKind.CSC -> {
                cscWatchdogJob?.cancel()
                cscWatchdogJob = job
            }
            BleSensorKind.HR -> {
                hrWatchdogJob?.cancel()
                hrWatchdogJob = job
            }
        }
    }

    fun cancel(kind: BleSensorKind) {
        when (kind) {
            BleSensorKind.CSC -> {
                cscWatchdogJob?.cancel()
                cscWatchdogJob = null
            }
            BleSensorKind.HR -> {
                hrWatchdogJob?.cancel()
                hrWatchdogJob = null
            }
        }
    }

    private companion object {
        const val STALE_WATCHDOG_INTERVAL_MS = 1_500L
    }
}
