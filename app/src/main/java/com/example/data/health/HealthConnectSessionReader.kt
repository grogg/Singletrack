package com.example.data.health

import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ElevationGainedRecord
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.SpeedRecord
import androidx.health.connect.client.time.TimeRangeFilter
import com.example.domain.model.GeoPoint
import com.example.domain.model.RideSample
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.time.Instant
import java.time.temporal.ChronoUnit

internal class HealthConnectSessionReader(
    private val support: HealthConnectRecordSupport,
    private val readEnrichment: suspend (HealthConnectClient, Set<String>, Long, Long) -> HealthConnectRideEnrichment
) {
    suspend fun readExternalCyclingSessions(
        client: HealthConnectClient,
        granted: Set<String>,
        daysBack: Long = 14L
    ): List<ExternalHealthRideSummary> = coroutineScope {
        if (!granted.contains(HealthPermission.getReadPermission(ExerciseSessionRecord::class))) {
            return@coroutineScope emptyList()
        }
        val end = Instant.now()
        val start = end.minus(daysBack, ChronoUnit.DAYS)
        val sessions = support.readExternalRecords(
            client = client,
            recordType = ExerciseSessionRecord::class,
            filter = TimeRangeFilter.between(start, end),
            ascendingOrder = false,
            maxRecords = 100
        ).asSequence()
            .filter { it.exerciseType == ExerciseSessionRecord.EXERCISE_TYPE_BIKING }
            .sortedByDescending { it.startTime }
            .take(MAX_EXTERNAL_SESSIONS)
            .toList()

        val canReadDistance = granted.contains(HealthPermission.getReadPermission(DistanceRecord::class))
        val canReadSpeed = granted.contains(HealthPermission.getReadPermission(SpeedRecord::class))
        val canReadElevation = granted.contains(HealthPermission.getReadPermission(ElevationGainedRecord::class))

        val summaries = ArrayList<ExternalHealthRideSummary>(sessions.size)
        for (batch in sessions.chunked(SESSION_CONCURRENCY_BATCH)) {
            val batchSummaries = batch.map { session ->
                async {
                    buildSessionSummary(
                        client = client,
                        granted = granted,
                        session = session,
                        canReadDistance = canReadDistance,
                        canReadSpeed = canReadSpeed,
                        canReadElevation = canReadElevation
                    )
                }
            }.awaitAll()
            summaries.addAll(batchSummaries)
        }
        summaries
    }

    private suspend fun buildSessionSummary(
        client: HealthConnectClient,
        granted: Set<String>,
        session: ExerciseSessionRecord,
        canReadDistance: Boolean,
        canReadSpeed: Boolean,
        canReadElevation: Boolean
    ): ExternalHealthRideSummary = coroutineScope {
        val sessionFilter = TimeRangeFilter.between(session.startTime, session.endTime)
        val startMs = session.startTime.toEpochMilli()
        val endMs = session.endTime.toEpochMilli().coerceAtLeast(startMs + 1_000L)
        val durationSec = ((endMs - startMs) / 1_000L).coerceAtLeast(1L)

        val enrichmentDeferred = async { readEnrichment(client, granted, startMs, endMs) }
        val distanceDeferred = async {
            if (!canReadDistance) return@async 0.0
            val distRecords = support.readExternalRecords(client, DistanceRecord::class, sessionFilter)
            distRecords.sumOf { it.distance.inMeters } / METERS_PER_MILE
        }
        val speedDeferred = async {
            if (!canReadSpeed) return@async (0.0 to 0.0)
            val records = support.readExternalRecords(client, SpeedRecord::class, sessionFilter)
            var sum = 0.0
            var count = 0
            var maxMph = 0.0
            for (rec in records) {
                for (sample in rec.samples) {
                    val mph = sample.speed.inMetersPerSecond * MPS_TO_MPH
                    if (mph >= 0.0) {
                        sum += mph
                        count += 1
                        if (mph > maxMph) maxMph = mph
                    }
                }
            }
            val avg = if (count > 0) sum / count else 0.0
            avg to maxMph
        }
        val elevationDeferred = async {
            if (!canReadElevation) return@async 0.0
            support.readExternalRecords(client, ElevationGainedRecord::class, sessionFilter)
                .sumOf { it.elevation.inMeters } * METERS_TO_FEET
        }

        val enrichment = enrichmentDeferred.await()
        val distanceMiles = distanceDeferred.await()
        val (sampleAvgSpeed, sampleMaxSpeed) = speedDeferred.await()
        val elevationGainFeet = elevationDeferred.await()

        val computedAvgSpeed = if (distanceMiles > 0.0) {
            distanceMiles / (durationSec / 3600.0)
        } else {
            sampleAvgSpeed
        }
        val maxSpeedMph = maxOf(sampleMaxSpeed, computedAvgSpeed)

        val routeLocations = when (val routeRes = session.exerciseRouteResult) {
            is ExerciseRouteResult.Data -> routeRes.exerciseRoute.route
            else -> emptyList()
        }
        val routePoints = routeLocations.map { GeoPoint(it.latitude, it.longitude) }
        val samples = routeLocations.map { loc ->
            RideSample(
                lat = loc.latitude,
                lon = loc.longitude,
                altitudeMeters = loc.altitude?.inMeters,
                speedMps = null,
                timestampMillis = loc.time.toEpochMilli()
            )
        }
        val sourceLabel = support.resolveSourceLabel(session.metadata)
        val baseSummary = ExternalHealthRideSummary(
            sessionId = session.metadata.id,
            title = session.title?.takeIf { it.isNotBlank() } ?: "$sourceLabel Bike Ride",
            startTimeMillis = startMs,
            endTimeMillis = endMs,
            durationSeconds = durationSec,
            distanceMiles = distanceMiles,
            avgSpeedMph = computedAvgSpeed,
            maxSpeedMph = maxSpeedMph,
            elevationGainFeet = elevationGainFeet,
            activeCaloriesKcal = enrichment.activeCaloriesKcal,
            avgHeartRateBpm = enrichment.avgHeartRateBpm,
            maxHeartRateBpm = enrichment.maxHeartRateBpm,
            avgCadenceRpm = enrichment.avgCadenceRpm,
            maxCadenceRpm = enrichment.maxCadenceRpm,
            avgPowerWatts = enrichment.avgPowerWatts,
            maxPowerWatts = enrichment.maxPowerWatts,
            routePoints = routePoints,
            samples = samples,
            sourceLabel = sourceLabel
        )
        if (enrichment.hrPoints.isNotEmpty() && samples.isNotEmpty()) {
            val merged = HealthRideMerger.mergeEnrichment(
                HealthRideMerger.toRecordedRide(baseSummary),
                enrichment
            )
            baseSummary.copy(samples = merged.samples)
        } else {
            baseSummary
        }
    }

    private companion object {
        const val METERS_PER_MILE = 1609.344
        const val MPS_TO_MPH = 2.23694
        const val METERS_TO_FEET = 3.28084
        const val MAX_EXTERNAL_SESSIONS = 20
        const val SESSION_CONCURRENCY_BATCH = 4
    }
}
