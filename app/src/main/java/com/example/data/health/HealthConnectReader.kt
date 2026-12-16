package com.example.data.health

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.time.TimeRangeFilter
import com.example.domain.model.RecordedRide
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

internal class HealthConnectReader(context: Context) {

    private val support = HealthConnectRecordSupport(context)

    suspend fun readConnectedSnapshot(
        client: HealthConnectClient,
        granted: Set<String>
    ): ConnectedHealthSnapshot {
        val now = Instant.now()
        val queryEnd = now.plusSeconds(CLOCK_SKEW_PADDING_SECONDS)

        var newestSample: HeartRateRecord.Sample? = null
        var newestSource: String? = null
        val sources = linkedSetOf<String>()

        if (granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) {
            val hrRecords = support.readExternalRecords(
                client = client,
                recordType = HeartRateRecord::class,
                filter = TimeRangeFilter.between(now.minus(24, ChronoUnit.HOURS), queryEnd),
                ascendingOrder = false,
                maxRecords = 500
            )
            for (record in hrRecords) {
                val label = support.resolveSourceLabel(record.metadata)
                sources.add(label)
                for (sample in record.samples) {
                    if (sample.beatsPerMinute > 0 &&
                        (newestSample == null || sample.time.isAfter(newestSample.time))
                    ) {
                        newestSample = sample
                        newestSource = label
                    }
                }
            }
        }

        return ConnectedHealthSnapshot(
            latestHeartRateBpm = newestSample?.beatsPerMinute?.toInt(),
            latestHeartRateTimeMillis = newestSample?.time?.toEpochMilli(),
            latestHeartRateSource = newestSource,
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
    ): HealthConnectRideEnrichment {
        if (!granted.contains(HealthPermission.getReadPermission(HeartRateRecord::class))) {
            return HealthConnectRideEnrichment()
        }
        val paddedStart = startTimeMillis - RIDE_WINDOW_PADDING_MS
        val paddedEnd = endTimeMillis + RIDE_WINDOW_PADDING_MS
        val paddedFilter = TimeRangeFilter.between(
            Instant.ofEpochMilli(paddedStart),
            Instant.ofEpochMilli(paddedEnd)
        )

        val records = support.readExternalRecords(client, HeartRateRecord::class, paddedFilter)
        val sources = linkedSetOf<String>()
        var hrSum = 0L
        var maxHr = 0
        val hrPoints = buildList {
            for (record in records) {
                val source = support.resolveSourceLabel(record.metadata)
                sources.add(source)
                for (sample in record.samples) {
                    val ts = sample.time.toEpochMilli()
                    val bpm = sample.beatsPerMinute.toInt()
                    if (bpm > 0 && ts in paddedStart..paddedEnd) {
                        add(HealthHeartRatePoint(ts, bpm, source))
                        hrSum += bpm
                        if (bpm > maxHr) maxHr = bpm
                    }
                }
            }
        }
        val avgHr = if (hrPoints.isNotEmpty()) (hrSum.toDouble() / hrPoints.size).roundToInt() else null

        return HealthConnectRideEnrichment(
            hrPoints = hrPoints,
            avgHeartRateBpm = avgHr,
            maxHeartRateBpm = maxHr.takeIf { hrPoints.isNotEmpty() },
            sourceLabels = sources.toList()
        )
    }

    private companion object {
        const val RIDE_WINDOW_PADDING_MS = 30_000L
        const val CLOCK_SKEW_PADDING_SECONDS = 120L
    }
}
