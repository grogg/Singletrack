package com.example.ui.viewmodel

import com.example.data.bluetooth.CscSensorReading
import com.example.data.bluetooth.HrSensorReading
import com.example.data.repository.GeoUtils
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.GeoPoint
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideSample
import java.util.UUID

internal data class LocationTelemetryDelta(
    val gpsDistanceMiles: Double,
    val elevationGainFeet: Double,
    val pointsSnapshot: List<GeoPoint>?,
    val gpsSpeedMps: Float?,
    val altitudeMeters: Double?,
    val timestampMillis: Long
)

internal class RideRecordingAccumulator {
    private val activeRidePoints = ArrayList<GeoPoint>()
    private val activeRideSamples = ArrayList<RideSample>()
    private var lastAltitudeMeters: Double? = null
    private var rideCadenceSum: Long = 0L
    private var rideCadenceCount: Int = 0
    private var usedBleSensorInRide: Boolean = false
    private var rideHrSum: Long = 0L
    private var rideHrCount: Int = 0
    private var usedHrSensorInRide: Boolean = false
    private var lastHealthConnectHrBpm: Int? = null
    private var lastHealthConnectHrMillis: Long = 0L
    private var lastSpeedUpdateMillis: Long = 0L
    private var lastCadenceUpdateMillis: Long = 0L
    private var lastGpsFixMillis: Long = 0L

    fun reset() {
        activeRidePoints.clear()
        activeRideSamples.clear()
        lastAltitudeMeters = null
        rideCadenceSum = 0L
        rideCadenceCount = 0
        usedBleSensorInRide = false
        rideHrSum = 0L
        rideHrCount = 0
        usedHrSensorInRide = false
        lastHealthConnectHrBpm = null
        lastHealthConnectHrMillis = 0L
        lastSpeedUpdateMillis = 0L
        lastCadenceUpdateMillis = 0L
        lastGpsFixMillis = 0L
    }

    fun onPauseOrResumeResetMotionBaseline() {
        lastSpeedUpdateMillis = 0L
        lastCadenceUpdateMillis = 0L
        lastGpsFixMillis = 0L
    }

    fun lastPointOrNull(fallback: GeoPoint?): GeoPoint? =
        activeRidePoints.lastOrNull() ?: fallback

    fun applyCscReading(
        current: ActiveRideMetrics,
        reading: CscSensorReading
    ): ActiveRideMetrics {
        usedBleSensorInRide = true

        val updatedAvgCadence: Int? =
            if (reading.crankDataPresent && reading.cadenceRpm != null && reading.cadenceRpm > 0) {
                rideCadenceSum += reading.cadenceRpm
                rideCadenceCount += 1
                (rideCadenceSum / rideCadenceCount).toInt()
            } else {
                null
            }

        var nextDistance = current.distanceMiles
        var nextSpeedMph = current.currentSpeedMph
        var nextMaxSpeedMph = current.maxSpeedMph

        if (reading.wheelDataPresent && reading.speedMps != null) {
            lastSpeedUpdateMillis = reading.timestampMillis
            nextDistance += reading.incrementalDistanceMeters / METERS_PER_MILE
            val rawMph = reading.speedMps * MPS_TO_MPH
            nextSpeedMph = if (rawMph < STATIONARY_SPEED_THRESHOLD_MPH) 0.0 else rawMph
            if (nextSpeedMph > nextMaxSpeedMph) {
                nextMaxSpeedMph = nextSpeedMph
            }
        }

        var nextCadence = current.currentCadenceRpm
        var nextAvgCadence = current.avgCadenceRpm
        var nextMaxCadence = current.maxCadenceRpm

        if (reading.crankDataPresent && reading.cadenceRpm != null) {
            lastCadenceUpdateMillis = reading.timestampMillis
            nextCadence = reading.cadenceRpm
            if (reading.cadenceRpm > 0) {
                nextAvgCadence = updatedAvgCadence ?: nextAvgCadence
                nextMaxCadence = maxOf(current.maxCadenceRpm ?: 0, reading.cadenceRpm)
            }
        }

        return current.copy(
            distanceMiles = nextDistance,
            currentSpeedMph = nextSpeedMph,
            maxSpeedMph = nextMaxSpeedMph,
            currentCadenceRpm = nextCadence,
            avgCadenceRpm = nextAvgCadence,
            maxCadenceRpm = nextMaxCadence,
            sensorSourceLabel = reading.sensorName
        )
    }

    fun applyHrReading(
        current: ActiveRideMetrics,
        reading: HrSensorReading,
        isExternalHealthConnect: Boolean = false
    ): ActiveRideMetrics {
        usedHrSensorInRide = true
        if (isExternalHealthConnect) {
            lastHealthConnectHrBpm = reading.heartRateBpm
            lastHealthConnectHrMillis = reading.timestampMillis
        }
        rideHrSum += reading.heartRateBpm
        rideHrCount += 1
        val nextAvgHr = (rideHrSum / rideHrCount).toInt()
        val nextMaxHr = maxOf(current.maxHeartRateBpm ?: 0, reading.heartRateBpm)

        return current.copy(
            currentHeartRateBpm = reading.heartRateBpm,
            avgHeartRateBpm = nextAvgHr,
            maxHeartRateBpm = nextMaxHr,
            hrSensorSourceLabel = reading.sensorName,
            lastHeartRateSampleMillis = reading.timestampMillis
        )
    }

    fun applyTimerTick(
        current: ActiveRideMetrics,
        nowMillis: Long,
        hasFreshWheelSensor: Boolean,
        hasFreshCadenceSensor: Boolean,
        hasFreshBleHeartRate: Boolean = false
    ): ActiveRideMetrics {
        val speedStale = !hasFreshWheelSensor &&
            current.currentSpeedMph > 0.0 &&
            (lastSpeedUpdateMillis == 0L || (nowMillis - lastSpeedUpdateMillis) > SPEED_STALE_TIMEOUT_MS)
        val cadenceStale = !hasFreshCadenceSensor &&
            current.currentCadenceRpm != null &&
            lastCadenceUpdateMillis > 0L &&
            (nowMillis - lastCadenceUpdateMillis) > SPEED_STALE_TIMEOUT_MS
        val hrSampleMillis = current.lastHeartRateSampleMillis
        val hrTimeoutMs = if (lastHealthConnectHrMillis > 0L && hrSampleMillis == lastHealthConnectHrMillis) {
            HEALTH_CONNECT_HR_LIVE_TIMEOUT_MS
        } else {
            BLE_HR_STALE_TIMEOUT_MS
        }
        val hrStale = !hasFreshBleHeartRate &&
            current.currentHeartRateBpm != null &&
            hrSampleMillis != null &&
            (nowMillis - hrSampleMillis) > hrTimeoutMs

        return current.copy(
            elapsedSeconds = current.elapsedSeconds + 1L,
            currentSpeedMph = if (speedStale) 0.0 else current.currentSpeedMph,
            currentCadenceRpm = if (cadenceStale) null else current.currentCadenceRpm,
            currentHeartRateBpm = if (hrStale) null else current.currentHeartRateBpm
        )
    }

    private fun freshHealthConnectHr(nowMillis: Long): Int? {
        val bpm = lastHealthConnectHrBpm ?: return null
        return if (nowMillis - lastHealthConnectHrMillis <= HEALTH_CONNECT_HR_FRESH_MS) bpm else null
    }

    fun recordLocationSample(
        fallbackLastPoint: GeoPoint?,
        latitude: Double,
        longitude: Double,
        altitudeMeters: Double?,
        gpsSpeedMps: Float?,
        freshWheelSpeedMps: Float?,
        freshCadence: Int?,
        freshHeartRate: Int?,
        usingWheelSensor: Boolean,
        nowMillis: Long
    ): LocationTelemetryDelta {
        val newPoint = GeoPoint(latitude, longitude)
        val prevPoint = lastPointOrNull(fallbackLastPoint)
        val segmentMiles = if (prevPoint != null) {
            GeoUtils.haversineMiles(prevPoint.lat, prevPoint.lon, newPoint.lat, newPoint.lon)
        } else {
            0.0
        }

        // Filter tiny stationary GPS jitter (< ~10 ft) after the first point
        val shouldAppendPoint = prevPoint == null || segmentMiles >= GPS_JITTER_THRESHOLD_MILES
        val gpsDistanceIncrement = if (!usingWheelSensor && prevPoint != null && shouldAppendPoint) {
            segmentMiles
        } else {
            0.0
        }

        val resolvedGpsSpeedMps: Float? = when {
            gpsSpeedMps != null -> {
                val mph = gpsSpeedMps * MPS_TO_MPH
                if (mph < STATIONARY_SPEED_THRESHOLD_MPH || (!shouldAppendPoint && mph < JITTER_STATIONARY_CAP_MPH)) {
                    0f
                } else {
                    gpsSpeedMps
                }
            }
            prevPoint != null && !shouldAppendPoint -> 0f
            prevPoint != null && lastGpsFixMillis in 1L until nowMillis -> {
                val elapsedSec = (nowMillis - lastGpsFixMillis) / 1000.0
                if (elapsedSec in 0.5..30.0) {
                    val derivedMps = (segmentMiles * METERS_PER_MILE) / elapsedSec
                    if (derivedMps in 0.0..30.0) derivedMps.toFloat() else null
                } else {
                    null
                }
            }
            else -> null
        }

        if (!usingWheelSensor && resolvedGpsSpeedMps != null) {
            lastSpeedUpdateMillis = nowMillis
        }
        lastGpsFixMillis = nowMillis

        var elevGainIncrementFeet = 0.0
        if (altitudeMeters != null) {
            val prevAlt = lastAltitudeMeters
            if (prevAlt != null) {
                val deltaMeters = altitudeMeters - prevAlt
                if (deltaMeters > ALTITUDE_HYSTERESIS_METERS) {
                    elevGainIncrementFeet = deltaMeters * METERS_TO_FEET
                    lastAltitudeMeters = altitudeMeters
                } else if (deltaMeters < -ALTITUDE_HYSTERESIS_METERS) {
                    lastAltitudeMeters = altitudeMeters
                }
            } else {
                lastAltitudeMeters = altitudeMeters
            }
        }

        val sample = RideSample(
            lat = latitude,
            lon = longitude,
            altitudeMeters = altitudeMeters,
            speedMps = freshWheelSpeedMps ?: resolvedGpsSpeedMps,
            timestampMillis = nowMillis,
            cadenceRpm = freshCadence,
            heartRateBpm = freshHeartRate ?: freshHealthConnectHr(nowMillis)
        )
        activeRideSamples.add(sample)

        val updatedPointsSnapshot = if (shouldAppendPoint) {
            activeRidePoints.add(newPoint)
            activeRidePoints.toList()
        } else {
            null
        }

        return LocationTelemetryDelta(
            gpsDistanceMiles = gpsDistanceIncrement,
            elevationGainFeet = elevGainIncrementFeet,
            pointsSnapshot = updatedPointsSnapshot,
            gpsSpeedMps = resolvedGpsSpeedMps,
            altitudeMeters = altitudeMeters,
            timestampMillis = nowMillis
        )
    }

    fun applyLocationDelta(
        current: ActiveRideMetrics,
        delta: LocationTelemetryDelta,
        usingWheelSensor: Boolean,
        bleLiveSpeedMph: Double?
    ): ActiveRideMetrics {
        val speedMph = when {
            usingWheelSensor -> bleLiveSpeedMph ?: 0.0
            delta.gpsSpeedMps != null -> {
                val rawMph = (delta.gpsSpeedMps * MPS_TO_MPH).coerceAtLeast(0.0)
                if (rawMph < STATIONARY_SPEED_THRESHOLD_MPH) 0.0 else rawMph
            }
            lastSpeedUpdateMillis == 0L || (delta.timestampMillis - lastSpeedUpdateMillis) > SPEED_STALE_TIMEOUT_MS -> 0.0
            else -> current.currentSpeedMph
        }
        val currentAltFeet = delta.altitudeMeters?.let { it * METERS_TO_FEET } ?: current.currentAltitudeFeet

        return current.copy(
            distanceMiles = current.distanceMiles + delta.gpsDistanceMiles,
            currentSpeedMph = speedMph,
            maxSpeedMph = maxOf(current.maxSpeedMph, speedMph),
            elevationGainFeet = current.elevationGainFeet + delta.elevationGainFeet,
            currentAltitudeFeet = currentAltFeet,
            points = delta.pointsSnapshot ?: current.points
        )
    }

    fun finishAndBuildRecordedRide(
        current: ActiveRideMetrics,
        endTimeMillis: Long = System.currentTimeMillis()
    ): RecordedRide {
        val capturedPoints = if (activeRidePoints.isNotEmpty()) activeRidePoints.toList() else current.points
        val capturedSamples = if (activeRideSamples.isNotEmpty()) activeRideSamples.toList() else current.samples
        val recordedWithBleSensor = usedBleSensorInRide
        val recordedWithHrSensor = usedHrSensorInRide
        reset()

        val durationSec = current.elapsedSeconds.coerceAtLeast(1L)
        val avgSpeedMph = current.distanceMiles / (durationSec / 3600.0)
        val title = if (!current.targetTrailName.isNullOrBlank()) {
            "${current.targetTrailName} Ride"
        } else {
            "Mountain Bike Ride"
        }

        return RecordedRide(
            id = UUID.randomUUID().toString(),
            title = title,
            trailName = current.targetTrailName,
            startTimeMillis = current.startTimeMillis.takeIf { it > 0L } ?: (endTimeMillis - durationSec * 1000L),
            endTimeMillis = endTimeMillis,
            durationSeconds = durationSec,
            distanceMiles = current.distanceMiles,
            avgSpeedMph = avgSpeedMph,
            maxSpeedMph = current.maxSpeedMph.coerceAtLeast(avgSpeedMph),
            elevationGainFeet = current.elevationGainFeet,
            routePoints = capturedPoints,
            samples = capturedSamples,
            syncedToHealthConnect = false,
            healthConnectSessionId = null,
            avgCadenceRpm = current.avgCadenceRpm,
            maxCadenceRpm = current.maxCadenceRpm,
            sensorName = if (recordedWithBleSensor) current.sensorSourceLabel else null,
            avgHeartRateBpm = current.avgHeartRateBpm,
            maxHeartRateBpm = current.maxHeartRateBpm,
            hrSensorName = if (recordedWithHrSensor) current.hrSensorSourceLabel else null
        )
    }

    companion object {
        const val GPS_MAX_ACCURACY_METERS = 50f
        const val GPS_JITTER_THRESHOLD_MILES = 0.002
        const val ALTITUDE_HYSTERESIS_METERS = 1.5
        const val METERS_PER_MILE = 1609.344
        const val MPS_TO_MPH = 2.23694
        const val METERS_TO_FEET = 3.28084
        const val HEALTH_CONNECT_HR_FRESH_MS = 60_000L
        const val HEALTH_CONNECT_HR_LIVE_TIMEOUT_MS = 180_000L
        const val BLE_HR_STALE_TIMEOUT_MS = 15_000L
        const val SPEED_STALE_TIMEOUT_MS = 4_500L
        const val STATIONARY_SPEED_THRESHOLD_MPH = 0.5
        const val JITTER_STATIONARY_CAP_MPH = 1.2
    }
}
