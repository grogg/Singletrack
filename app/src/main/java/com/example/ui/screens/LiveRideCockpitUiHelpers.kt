package com.example.ui.screens

import com.example.data.health.ConnectedHealthSnapshot
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.RideRecordingStatus

internal data class CockpitHeartRateUi(
    val label: String,
    val valueText: String,
    val subtitle: String
)

internal fun resolveCockpitHeartRateUi(
    activeRide: ActiveRideMetrics,
    bleSensorState: BleSensorUiState,
    healthConnectHrReady: Boolean,
    connectedHealthSnapshot: ConnectedHealthSnapshot,
    nowMillis: Long
): CockpitHeartRateUi {
    val bleConnected = bleSensorState.hrConnectionStatus == BleConnectionStatus.CONNECTED
    val avgMax = if (activeRide.avgHeartRateBpm != null || activeRide.maxHeartRateBpm != null) {
        "Avg ${activeRide.avgHeartRateBpm ?: "--"} • Max ${activeRide.maxHeartRateBpm ?: "--"}"
    } else {
        null
    }

    if (bleConnected && (bleSensorState.liveHeartRateBpm != null || activeRide.currentHeartRateBpm != null)) {
        val bleBpm = activeRide.currentHeartRateBpm ?: bleSensorState.liveHeartRateBpm
        val sub = avgMax ?: bleSensorState.pairedHrSensor?.name ?: "HR connected"
        return CockpitHeartRateUi("Heart Rate (BLE)", bleBpm?.let { "$it bpm" } ?: "-- bpm", sub)
    }

    val healthSrc = activeRide.hrSensorSourceLabel
        ?: connectedHealthSnapshot.latestHeartRateSource
        ?: connectedHealthSnapshot.connectedSources.firstOrNull()
    val isRecording = activeRide.status == RideRecordingStatus.RECORDING
    val rideHr = activeRide.currentHeartRateBpm
    if (isRecording && rideHr != null) {
        val ageMs = activeRide.lastHeartRateSampleMillis?.let { (nowMillis - it).coerceAtLeast(0L) }
        val label = if (healthConnectHrReady) "Heart Rate (HC)" else "Heart Rate"
        if (ageMs == null || ageMs <= COCKPIT_HR_LIVE_FRESH_MS) {
            val sub = when {
                avgMax != null && !healthSrc.isNullOrBlank() -> "$avgMax • $healthSrc"
                avgMax != null -> avgMax
                else -> healthSrc?.let { "Live • $it" } ?: "Live • Health Connect"
            }
            return CockpitHeartRateUi(label, "$rideHr bpm", sub)
        }
        val sub = avgMax?.let { "$it • Waiting sync" }
            ?: "Waiting sync (last $rideHr bpm ${formatHrAgeShort(ageMs)} ago)"
        return CockpitHeartRateUi(label, "-- bpm", sub)
    }

    val wearableNeedsShare = bleSensorState.connectedWearableNeedsHrBroadcast &&
        !bleSensorState.connectedWearableName.isNullOrBlank()

    if (healthConnectHrReady && connectedHealthSnapshot.latestHeartRateBpm != null) {
        val hcBpm = connectedHealthSnapshot.latestHeartRateBpm
        val ageMs = connectedHealthSnapshot.latestHeartRateTimeMillis?.let { (nowMillis - it).coerceAtLeast(0L) }
        val src = healthSrc ?: "Health Connect"
        return when {
            ageMs == null || ageMs <= COCKPIT_HR_LIVE_FRESH_MS -> CockpitHeartRateUi(
                "Heart Rate (HC)",
                "$hcBpm bpm",
                avgMax?.let { "$it • $src" } ?: "Live • $src"
            )
            !isRecording && ageMs <= COCKPIT_HR_IDLE_MAX_AGE_MS -> CockpitHeartRateUi(
                "Heart Rate (HC)",
                "$hcBpm bpm",
                avgMax?.let { "$it • ${formatHrAgeShort(ageMs)} ago" } ?: "${formatHrAgeShort(ageMs)} ago • $src"
            )
            else -> {
                val staleSubtitle = when {
                    avgMax != null -> "$avgMax • Waiting sync"
                    wearableNeedsShare ->
                        "${bleSensorState.connectedWearableName}: turn on Share Heart Rate in Fitbit/Google Health (HC: ${formatHrAgeShort(ageMs)} ago)"
                    else ->
                        "Last: $hcBpm bpm (${formatHrAgeShort(ageMs)} ago) • $src • Tap to pair live BLE HR"
                }
                CockpitHeartRateUi("Heart Rate (HC)", "-- bpm", staleSubtitle)
            }
        }
    }

    bleSensorState.liveHeartRateBpm?.let {
        return CockpitHeartRateUi("Heart Rate", "$it bpm", avgMax ?: "HR sensor")
    }
    val emptySub = when {
        avgMax != null -> avgMax
        bleConnected -> bleSensorState.pairedHrSensor?.name ?: "HR connected"
        wearableNeedsShare ->
            "${bleSensorState.connectedWearableName} detected • Turn on Share Heart Rate in Fitbit/Google Health"
        bleSensorState.pairedHrSensor != null -> "HR disconnected • Tap to manage"
        healthConnectHrReady -> "Health Connect ready • Tap to pair BLE HR for live BPM"
        else -> "No HR paired • Tap to pair"
    }
    return CockpitHeartRateUi("Heart Rate", "-- bpm", emptySub)
}

private fun formatHrAgeShort(ageMs: Long): String {
    val minutes = ageMs / 60_000L
    return when {
        ageMs < 60_000L -> "${(ageMs / 1000L).coerceAtLeast(1L)}s"
        minutes < 60L -> "${minutes}m"
        else -> "${minutes / 60L}h"
    }
}

private const val COCKPIT_HR_LIVE_FRESH_MS = 3 * 60_000L
private const val COCKPIT_HR_IDLE_MAX_AGE_MS = 15 * 60_000L
