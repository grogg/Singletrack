package com.example

import com.example.data.bluetooth.CscSensorReading
import com.example.data.bluetooth.HrSensorReading
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.RideRecordingStatus
import com.example.ui.viewmodel.RideRecordingAccumulator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RideRecordingAccumulatorTest {

    @Test
    fun `gps jitter under threshold does not add route points or distance`() {
        val acc = RideRecordingAccumulator()
        var ride = ActiveRideMetrics(
            status = RideRecordingStatus.RECORDING,
            startTimeMillis = 1_000L,
            elapsedSeconds = 10L
        )

        val firstDelta = acc.recordLocationSample(
            fallbackLastPoint = null,
            latitude = 38.57330,
            longitude = -109.54980,
            altitudeMeters = 1200.0,
            gpsSpeedMps = 4.0f,
            freshWheelSpeedMps = null,
            freshCadence = null,
            freshHeartRate = null,
            usingWheelSensor = false,
            nowMillis = 2_000L
        )
        ride = acc.applyLocationDelta(ride, firstDelta, usingWheelSensor = false, bleLiveSpeedMph = null)
        assertEquals(1, ride.points.size)
        assertEquals(0.0, ride.distanceMiles, 1e-6)

        // ~1 foot shift (< 0.002 miles) should be ignored for points and GPS distance
        val jitterDelta = acc.recordLocationSample(
            fallbackLastPoint = ride.points.lastOrNull(),
            latitude = 38.573302,
            longitude = -109.549802,
            altitudeMeters = 1200.5, // within 1.5m hysteresis
            gpsSpeedMps = 0.0f,
            freshWheelSpeedMps = null,
            freshCadence = null,
            freshHeartRate = null,
            usingWheelSensor = false,
            nowMillis = 3_000L
        )
        ride = acc.applyLocationDelta(ride, jitterDelta, usingWheelSensor = false, bleLiveSpeedMph = null)
        assertEquals(1, ride.points.size)
        assertEquals(0.0, ride.distanceMiles, 1e-6)
        assertEquals(0.0, ride.elevationGainFeet, 1e-6)

        // Move > 0.002 miles and climb > 1.5m
        val moveDelta = acc.recordLocationSample(
            fallbackLastPoint = ride.points.lastOrNull(),
            latitude = 38.57500,
            longitude = -109.54980,
            altitudeMeters = 1210.0,
            gpsSpeedMps = 5.0f,
            freshWheelSpeedMps = null,
            freshCadence = null,
            freshHeartRate = null,
            usingWheelSensor = false,
            nowMillis = 4_000L
        )
        ride = acc.applyLocationDelta(ride, moveDelta, usingWheelSensor = false, bleLiveSpeedMph = null)
        assertEquals(2, ride.points.size)
        assertTrue(ride.distanceMiles > 0.1)
        assertEquals(10.0 * RideRecordingAccumulator.METERS_TO_FEET, ride.elevationGainFeet, 0.01)
    }

    @Test
    fun `ble csc and hr readings update ride metrics and preserve sensor labels on finish`() {
        val acc = RideRecordingAccumulator()
        var ride = ActiveRideMetrics(
            status = RideRecordingStatus.RECORDING,
            targetTrailName = "Porcupine Rim",
            startTimeMillis = 10_000L,
            elapsedSeconds = 1800L,
            sensorSourceLabel = "Wahoo Cadence",
            hrSensorSourceLabel = "Polar H10"
        )

        ride = acc.applyCscReading(
            ride,
            CscSensorReading(
                sensorName = "Wahoo Speed/Cadence",
                wheelDataPresent = true,
                crankDataPresent = true,
                speedMps = 6.0,
                incrementalDistanceMeters = 1609.344,
                cadenceRpm = 80,
                timestampMillis = 11_000L
            )
        )
        ride = acc.applyCscReading(
            ride,
            CscSensorReading(
                sensorName = "Wahoo Speed/Cadence",
                wheelDataPresent = true,
                crankDataPresent = true,
                speedMps = 8.0,
                incrementalDistanceMeters = 1609.344,
                cadenceRpm = 100,
                timestampMillis = 12_000L
            )
        )
        ride = acc.applyHrReading(ride, HrSensorReading("Polar H10", 140, 11_000L))
        ride = acc.applyHrReading(ride, HrSensorReading("Polar H10", 160, 12_000L))

        val saved = acc.finishAndBuildRecordedRide(ride, endTimeMillis = 1_810_000L)
        assertEquals("Porcupine Rim Ride", saved.title)
        assertEquals(2.0, saved.distanceMiles, 1e-4)
        assertEquals(90, saved.avgCadenceRpm)
        assertEquals(100, saved.maxCadenceRpm)
        assertEquals("Wahoo Speed/Cadence", saved.sensorName)
        assertEquals(150, saved.avgHeartRateBpm)
        assertEquals(160, saved.maxHeartRateBpm)
        assertEquals("Polar H10", saved.hrSensorName)

        // Subsequent finish without sensor readings should report null sensor names after reset()
        val nextSaved = acc.finishAndBuildRecordedRide(
            ActiveRideMetrics(status = RideRecordingStatus.RECORDING, elapsedSeconds = 60L, sensorSourceLabel = "Stale"),
            endTimeMillis = 2_000_000L
        )
        assertNull(nextSaved.sensorName)
        assertNull(nextSaved.hrSensorName)
    }
}
