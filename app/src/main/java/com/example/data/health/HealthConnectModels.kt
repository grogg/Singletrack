package com.example.data.health

import androidx.compose.runtime.Immutable
import com.example.domain.model.GeoPoint
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideSample
import kotlin.math.abs
import kotlin.math.roundToInt

enum class HealthConnectAvailability {
    AVAILABLE,
    UPDATE_REQUIRED,
    UNAVAILABLE
}

@Immutable
data class HealthConnectStatus(
    val availability: HealthConnectAvailability,
    val permissionsGranted: Boolean,
    val readPermissionsGranted: Boolean = false,
    val hasHeartRateRead: Boolean = false,
    val hasExerciseRead: Boolean = false
)

@Immutable
data class ConnectedHealthSnapshot(
    val latestHeartRateBpm: Int? = null,
    val latestHeartRateTimeMillis: Long? = null,
    val latestHeartRateSource: String? = null,
    val restingHeartRateBpm: Int? = null,
    val todayActiveCaloriesKcal: Int? = null,
    val todaySteps: Long? = null,
    val connectedSources: List<String> = emptyList(),
    val lastSyncedMillis: Long? = null
) {
    val hasAnyData: Boolean
        get() = latestHeartRateBpm != null ||
            restingHeartRateBpm != null ||
            todayActiveCaloriesKcal != null ||
            todaySteps != null ||
            connectedSources.isNotEmpty()
}

data class HealthHeartRatePoint(
    val timestampMillis: Long,
    val bpm: Int,
    val sourceLabel: String? = null
)

data class HealthConnectRideEnrichment(
    val hrPoints: List<HealthHeartRatePoint> = emptyList(),
    val avgHeartRateBpm: Int? = null,
    val maxHeartRateBpm: Int? = null,
    val activeCaloriesKcal: Int? = null,
    val avgCadenceRpm: Int? = null,
    val maxCadenceRpm: Int? = null,
    val avgPowerWatts: Int? = null,
    val maxPowerWatts: Int? = null,
    val sourceLabels: List<String> = emptyList()
) {
    val hasTelemetry: Boolean
        get() = hrPoints.isNotEmpty() ||
            avgHeartRateBpm != null ||
            activeCaloriesKcal != null ||
            avgCadenceRpm != null ||
            avgPowerWatts != null
}

@Immutable
data class ExternalHealthRideSummary(
    val sessionId: String,
    val title: String,
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val durationSeconds: Long,
    val distanceMiles: Double,
    val avgSpeedMph: Double,
    val maxSpeedMph: Double,
    val elevationGainFeet: Double,
    val activeCaloriesKcal: Int? = null,
    val avgHeartRateBpm: Int? = null,
    val maxHeartRateBpm: Int? = null,
    val avgCadenceRpm: Int? = null,
    val maxCadenceRpm: Int? = null,
    val avgPowerWatts: Int? = null,
    val maxPowerWatts: Int? = null,
    val routePoints: List<GeoPoint> = emptyList(),
    val samples: List<RideSample> = emptyList(),
    val sourceLabel: String
)

object HealthRideMerger {
    private const val MAX_HR_MATCH_GAP_MS = 45_000L

    fun formatSourceAttribution(
        appName: String?,
        manufacturer: String?,
        model: String?
    ): String {
        val cleanApp = appName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanMfg = manufacturer?.trim()?.takeIf { it.isNotEmpty() }
        val cleanModel = model?.trim()?.takeIf { it.isNotEmpty() }
        val deviceLabel = when {
            cleanMfg != null && cleanModel != null -> {
                if (cleanModel.contains(cleanMfg, ignoreCase = true)) cleanModel else "$cleanMfg $cleanModel"
            }
            cleanModel != null -> cleanModel
            cleanMfg != null -> cleanMfg
            else -> null
        }
        return when {
            cleanApp != null && deviceLabel != null && !cleanApp.contains(deviceLabel, ignoreCase = true) ->
                "$cleanApp ($deviceLabel)"
            cleanApp != null -> cleanApp
            deviceLabel != null -> deviceLabel
            else -> "Health Connect"
        }
    }

    fun mergeEnrichment(
        ride: RecordedRide,
        enrichment: HealthConnectRideEnrichment
    ): RecordedRide {
        if (!enrichment.hasTelemetry) return ride

        val sortedHr = enrichment.hrPoints
            .filter { it.bpm > 0 }
            .sortedBy { it.timestampMillis }
        val mergedSamples = if (sortedHr.isNotEmpty() && ride.samples.isNotEmpty()) {
            ride.samples.map { sample ->
                if (sample.heartRateBpm != null && sample.heartRateBpm > 0) {
                    sample
                } else {
                    val nearestHr = findNearestBpm(sortedHr, sample.timestampMillis)
                    if (nearestHr != null) sample.copy(heartRateBpm = nearestHr) else sample
                }
            }
        } else {
            ride.samples
        }

        val computedAvgHr = enrichment.avgHeartRateBpm ?: if (sortedHr.isNotEmpty()) {
            var hrSum = 0L
            for (point in sortedHr) hrSum += point.bpm
            (hrSum.toDouble() / sortedHr.size).roundToInt()
        } else {
            null
        }
        val computedMaxHr = enrichment.maxHeartRateBpm
            ?: sortedHr.maxOfOrNull { it.bpm }

        val nextAvgHr = ride.avgHeartRateBpm ?: computedAvgHr
        val nextMaxHr = when {
            ride.maxHeartRateBpm != null && computedMaxHr != null -> maxOf(ride.maxHeartRateBpm, computedMaxHr)
            else -> ride.maxHeartRateBpm ?: computedMaxHr
        }

        val primarySource = enrichment.sourceLabels.firstOrNull()
        val nextHrSensorName = ride.hrSensorName ?: if (nextAvgHr != null) {
            primarySource?.let { "$it (Health Connect)" } ?: "Health Connect"
        } else {
            null
        }
        val nextCadenceSensorName = ride.sensorName ?: if (enrichment.avgCadenceRpm != null) {
            primarySource?.let { "$it (Health Connect)" } ?: "Health Connect"
        } else {
            null
        }
        val combinedAttribution = enrichment.sourceLabels
            .distinct()
            .takeIf { it.isNotEmpty() }
            ?.joinToString(", ")
            ?: ride.healthDataSourceLabel

        return ride.copy(
            samples = mergedSamples,
            avgHeartRateBpm = nextAvgHr,
            maxHeartRateBpm = nextMaxHr,
            hrSensorName = nextHrSensorName,
            avgCadenceRpm = ride.avgCadenceRpm ?: enrichment.avgCadenceRpm,
            maxCadenceRpm = ride.maxCadenceRpm ?: enrichment.maxCadenceRpm,
            sensorName = nextCadenceSensorName,
            activeCaloriesKcal = enrichment.activeCaloriesKcal ?: ride.activeCaloriesKcal,
            avgPowerWatts = enrichment.avgPowerWatts ?: ride.avgPowerWatts,
            maxPowerWatts = enrichment.maxPowerWatts ?: ride.maxPowerWatts,
            healthDataSourceLabel = combinedAttribution
        )
    }

    fun toRecordedRide(
        summary: ExternalHealthRideSummary,
        matchedTrailName: String? = null
    ): RecordedRide {
        val resolvedTrail = matchedTrailName?.takeIf { it.isNotBlank() }
        val resolvedTitle = when {
            resolvedTrail != null -> "$resolvedTrail Ride"
            summary.title.isNotBlank() -> summary.title
            else -> "Connected Device Ride"
        }
        return RecordedRide(
            id = "hc_${summary.sessionId}",
            title = resolvedTitle,
            trailName = resolvedTrail,
            startTimeMillis = summary.startTimeMillis,
            endTimeMillis = summary.endTimeMillis,
            durationSeconds = summary.durationSeconds,
            distanceMiles = summary.distanceMiles,
            avgSpeedMph = summary.avgSpeedMph,
            maxSpeedMph = summary.maxSpeedMph,
            elevationGainFeet = summary.elevationGainFeet,
            routePoints = summary.routePoints,
            samples = summary.samples,
            syncedToHealthConnect = true,
            healthConnectSessionId = summary.sessionId,
            avgCadenceRpm = summary.avgCadenceRpm,
            maxCadenceRpm = summary.maxCadenceRpm,
            sensorName = if (summary.avgCadenceRpm != null) summary.sourceLabel else null,
            avgHeartRateBpm = summary.avgHeartRateBpm,
            maxHeartRateBpm = summary.maxHeartRateBpm,
            hrSensorName = if (summary.avgHeartRateBpm != null) summary.sourceLabel else null,
            activeCaloriesKcal = summary.activeCaloriesKcal,
            avgPowerWatts = summary.avgPowerWatts,
            maxPowerWatts = summary.maxPowerWatts,
            healthDataSourceLabel = summary.sourceLabel
        )
    }

    private fun findNearestBpm(
        sortedHr: List<HealthHeartRatePoint>,
        targetMillis: Long
    ): Int? {
        if (sortedHr.isEmpty()) return null
        var low = 0
        var high = sortedHr.lastIndex
        while (low < high) {
            val mid = (low + high) ushr 1
            if (sortedHr[mid].timestampMillis < targetMillis) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        var best = sortedHr[low]
        var bestGap = abs(best.timestampMillis - targetMillis)
        if (low > 0) {
            val prev = sortedHr[low - 1]
            val prevGap = abs(prev.timestampMillis - targetMillis)
            if (prevGap < bestGap) {
                best = prev
                bestGap = prevGap
            }
        }
        return if (bestGap <= MAX_HR_MATCH_GAP_MS) best.bpm else null
    }
}
