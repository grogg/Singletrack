package com.example.data.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.CyclingPedalingCadenceRecord
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.example.domain.model.RecordedRide
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.time.Instant
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

internal class HealthConnectReader(context: Context) {

    private val support = HealthConnectRecordSupport(context)
    private val sessionReader = HealthConnectSessionReader(support, ::readRideEnrichment)

    suspend fun readConnectedSnapshot(
        client: HealthConnectClient,
        granted: Set<String>
    ): ConnectedHealthSnapshot = coroutineScope {
        val now = Instant.now()
        val queryEnd = now.plusSeconds(CLOCK_SKEW_PADDING_SECONDS)
        val startOfDay = ZonedDateTime.now().truncatedTo(ChronoUnit.DAYS).toInstant()

        val hrDeferred = async {
            if (!granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) {
                return@async null
            }
            val hrRecords = support.readExternalRecords(
                client = client,
                recordType = HeartRateRecord::class,
                filter = TimeRangeFilter.between(now.minus(24, ChronoUnit.HOURS), queryEnd),
                ascendingOrder = false,
                maxRecords = 500
            )
            var newestSample: HeartRateRecord.Sample? = null
            var newestSource: String? = null
            val hrSources = linkedSetOf<String>()
            for (record in hrRecords) {
                val label = support.resolveSourceLabel(record.metadata)
                hrSources.add(label)
                for (sample in record.samples) {
                    if (sample.beatsPerMinute > 0 &&
                        (newestSample == null || sample.time.isAfter(newestSample.time))
                    ) {
                        newestSample = sample
                        newestSource = label
                    }
                }
            }
            Triple(newestSample, newestSource, hrSources)
        }

        val restingDeferred = async {
            if (!granted.contains(HealthPermission.getReadPermission(RestingHeartRateRecord::class))) {
                return@async null
            }
            val restingRecords = support.readExternalRecords(
                client = client,
                recordType = RestingHeartRateRecord::class,
                filter = TimeRangeFilter.between(now.minus(7, ChronoUnit.DAYS), queryEnd),
                ascendingOrder = false,
                maxRecords = 30
            )
            val latest = restingRecords.maxByOrNull { it.time }
            if (latest != null && latest.beatsPerMinute > 0) {
                latest.beatsPerMinute.toInt() to support.resolveSourceLabel(latest.metadata)
            } else {
                null
            }
        }

        val caloriesDeferred = async {
            if (!granted.contains(HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class))) {
                return@async null
            }
            val aggResult = support.safeAggregate(
                client,
                AggregateRequest(
                    metrics = setOf(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(startOfDay, now)
                )
            )
            val kcal = aggResult?.get(ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL)
                ?.inKilocalories?.roundToInt()?.takeIf { it > 0 }
            val originSources = support.extractExternalOrigins(aggResult)
            kcal to originSources
        }

        val stepsDeferred = async {
            if (!granted.contains(HealthPermission.getReadPermission(StepsRecord::class))) {
                return@async null
            }
            val aggResult = support.safeAggregate(
                client,
                AggregateRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(startOfDay, now)
                )
            )
            val steps = aggResult?.get(StepsRecord.COUNT_TOTAL)?.takeIf { it > 0L }
            val originSources = support.extractExternalOrigins(aggResult)
            steps to originSources
        }

        val hrResult = hrDeferred.await()
        val restingResult = restingDeferred.await()
        val caloriesResult = caloriesDeferred.await()
        val stepsResult = stepsDeferred.await()

        val sources = linkedSetOf<String>()
        hrResult?.third?.let { sources.addAll(it) }
        restingResult?.second?.let { sources.add(it) }
        caloriesResult?.second?.let { sources.addAll(it) }
        stepsResult?.second?.let { sources.addAll(it) }

        val newestSample = hrResult?.first
        ConnectedHealthSnapshot(
            latestHeartRateBpm = newestSample?.beatsPerMinute?.toInt(),
            latestHeartRateTimeMillis = newestSample?.time?.toEpochMilli(),
            latestHeartRateSource = hrResult?.second,
            restingHeartRateBpm = restingResult?.first,
            todayActiveCaloriesKcal = caloriesResult?.first,
            todaySteps = stepsResult?.first,
            connectedSources = sources.toList(),
            lastSyncedMillis = System.currentTimeMillis()
        )
    }

    suspend fun readLatestHeartRateSample(
        client: HealthConnectClient,
        granted: Set<String>,
        sinceMillis: Long
    ): HealthHeartRatePoint? {
        if (!granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) return null
        val now = Instant.now()
        val end = now.plusSeconds(CLOCK_SKEW_PADDING_SECONDS)
        val safeStartMillis = minOf(sinceMillis, now.toEpochMilli() - 60_000L)
        val start = Instant.ofEpochMilli(safeStartMillis)
        if (!end.isAfter(start)) return null
        val records = support.readExternalRecords(
            client = client,
            recordType = HeartRateRecord::class,
            filter = TimeRangeFilter.between(start, end),
            ascendingOrder = false,
            maxRecords = 500
        )
        var best: HealthHeartRatePoint? = null
        for (record in records) {
            val source = support.resolveSourceLabel(record.metadata)
            for (sample in record.samples) {
                val bpm = sample.beatsPerMinute.toInt()
                val ts = sample.time.toEpochMilli()
                if (bpm > 0 && ts >= sinceMillis && (best == null || ts > best.timestampMillis)) {
                    best = HealthHeartRatePoint(timestampMillis = ts, bpm = bpm, sourceLabel = source)
                }
            }
        }
        return best
    }

    suspend fun enrichRide(
        client: HealthConnectClient,
        granted: Set<String>,
        ride: RecordedRide
    ): RecordedRide {
        val enrichment = readRideEnrichment(
            client = client,
            granted = granted,
            startTimeMillis = ride.startTimeMillis,
            endTimeMillis = ride.endTimeMillis.coerceAtLeast(ride.startTimeMillis + 1_000L)
        )
        return HealthRideMerger.mergeEnrichment(ride, enrichment)
    }

    suspend fun readRideEnrichment(
        client: HealthConnectClient,
        granted: Set<String>,
        startTimeMillis: Long,
        endTimeMillis: Long
    ): HealthConnectRideEnrichment = coroutineScope {
        val paddedStart = startTimeMillis - RIDE_WINDOW_PADDING_MS
        val paddedEnd = endTimeMillis + RIDE_WINDOW_PADDING_MS
        val paddedFilter = TimeRangeFilter.between(
            Instant.ofEpochMilli(paddedStart),
            Instant.ofEpochMilli(paddedEnd)
        )
        val exactFilter = TimeRangeFilter.between(
            Instant.ofEpochMilli(startTimeMillis),
            Instant.ofEpochMilli(endTimeMillis.coerceAtLeast(startTimeMillis + 1_000L))
        )

        val hrDeferred = async {
            if (!granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) {
                return@async Pair(emptyList<HealthHeartRatePoint>(), emptySet<String>())
            }
            val records = support.readExternalRecords(client, HeartRateRecord::class, paddedFilter)
            val sources = linkedSetOf<String>()
            val points = buildList {
                for (record in records) {
                    val source = support.resolveSourceLabel(record.metadata)
                    sources.add(source)
                    for (sample in record.samples) {
                        val ts = sample.time.toEpochMilli()
                        val bpm = sample.beatsPerMinute.toInt()
                        if (bpm > 0 && ts in paddedStart..paddedEnd) {
                            add(HealthHeartRatePoint(ts, bpm, source))
                        }
                    }
                }
            }
            points to sources
        }

        val calDeferred = async {
            if (!granted.contains(HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class))) {
                return@async null to emptySet<String>()
            }
            val records = support.readExternalRecords(client, ActiveCaloriesBurnedRecord::class, exactFilter)
            val sources = linkedSetOf<String>()
            var totalKcal = 0.0
            for (record in records) {
                sources.add(support.resolveSourceLabel(record.metadata))
                totalKcal += record.energy.inKilocalories
            }
            totalKcal.roundToInt().takeIf { it > 0 } to sources
        }

        val cadenceDeferred = async {
            if (!granted.contains(HealthPermission.getReadPermission(ExerciseSessionRecord::class))) {
                return@async Triple<Int?, Int?, Set<String>>(null, null, emptySet())
            }
            val records = support.readExternalRecords(client, CyclingPedalingCadenceRecord::class, paddedFilter)
            val sources = linkedSetOf<String>()
            var sum = 0.0
            var count = 0
            var maxVal = 0.0
            for (record in records) {
                sources.add(support.resolveSourceLabel(record.metadata))
                for (sample in record.samples) {
                    val rpm = sample.revolutionsPerMinute
                    if (rpm > 0.0) {
                        sum += rpm
                        count += 1
                        if (rpm > maxVal) maxVal = rpm
                    }
                }
            }
            val avg = if (count > 0) (sum / count).roundToInt() else null
            val max = if (count > 0) maxVal.roundToInt() else null
            Triple(avg, max, sources)
        }

        val powerDeferred = async {
            if (!granted.contains(HealthPermission.getReadPermission(PowerRecord::class))) {
                return@async Triple<Int?, Int?, Set<String>>(null, null, emptySet())
            }
            val records = support.readExternalRecords(client, PowerRecord::class, paddedFilter)
            val sources = linkedSetOf<String>()
            var sum = 0.0
            var count = 0
            var maxVal = 0.0
            for (record in records) {
                sources.add(support.resolveSourceLabel(record.metadata))
                for (sample in record.samples) {
                    val watts = sample.power.inWatts
                    if (watts > 0.0) {
                        sum += watts
                        count += 1
                        if (watts > maxVal) maxVal = watts
                    }
                }
            }
            val avg = if (count > 0) (sum / count).roundToInt() else null
            val max = if (count > 0) maxVal.roundToInt() else null
            Triple(avg, max, sources)
        }

        val (hrPoints, hrSources) = hrDeferred.await()
        val (activeCalories, calSources) = calDeferred.await()
        val (avgCadence, maxCadence, cadSources) = cadenceDeferred.await()
        val (avgPower, maxPower, powerSources) = powerDeferred.await()

        var hrSum = 0L
        var maxHr = 0
        for (pt in hrPoints) {
            hrSum += pt.bpm
            if (pt.bpm > maxHr) maxHr = pt.bpm
        }
        val avgHr = if (hrPoints.isNotEmpty()) (hrSum.toDouble() / hrPoints.size).roundToInt() else null

        val allSources = linkedSetOf<String>().apply {
            addAll(hrSources)
            addAll(calSources)
            addAll(cadSources)
            addAll(powerSources)
        }

        HealthConnectRideEnrichment(
            hrPoints = hrPoints,
            avgHeartRateBpm = avgHr,
            maxHeartRateBpm = maxHr.takeIf { hrPoints.isNotEmpty() },
            activeCaloriesKcal = activeCalories,
            avgCadenceRpm = avgCadence,
            maxCadenceRpm = maxCadence,
            avgPowerWatts = avgPower,
            maxPowerWatts = maxPower,
            sourceLabels = allSources.toList()
        )
    }

    suspend fun readExternalCyclingSessions(
        client: HealthConnectClient,
        granted: Set<String>,
        daysBack: Long = 14L
    ): List<ExternalHealthRideSummary> =
        sessionReader.readExternalCyclingSessions(client, granted, daysBack)

    private companion object {
        const val RIDE_WINDOW_PADDING_MS = 30_000L
        const val CLOCK_SKEW_PADDING_SECONDS = 120L
    }
}
