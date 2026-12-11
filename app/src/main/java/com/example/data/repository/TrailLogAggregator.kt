package com.example.data.repository

import com.example.domain.model.CompletedTrailLog
import com.example.domain.model.RecordedRide
import com.example.domain.model.TrailLogSortOrder
import com.example.domain.model.TrailRideEntry
import java.util.Locale

object TrailLogAggregator {
    private val whitespaceRegex = Regex("\\s+")

    fun buildLogs(rides: List<RecordedRide>): List<CompletedTrailLog> {
        if (rides.isEmpty()) return emptyList()

        val grouped = LinkedHashMap<String, MutableList<RecordedRide>>()
        for (ride in rides) {
            val normalizedName = ride.trailName
                ?.trim()
                ?.replace(whitespaceRegex, " ")
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            val key = normalizedName.lowercase(Locale.US)
            grouped.getOrPut(key) { ArrayList() }.add(ride)
        }

        if (grouped.isEmpty()) return emptyList()

        return grouped.entries.mapNotNull { (key, trailRides) ->
            val sortedNewest = trailRides.sortedWith(
                compareByDescending<RecordedRide> { it.startTimeMillis }
                    .thenByDescending { it.endTimeMillis }
            )
            val bestRide = sortedNewest.minWithOrNull(
                compareBy<RecordedRide> { it.durationSeconds.coerceAtLeast(0L) }
                    .thenByDescending { it.startTimeMillis }
            ) ?: return@mapNotNull null

            val bestSeconds = bestRide.durationSeconds.coerceAtLeast(0L)
            val displayName = sortedNewest.first().trailName
                ?.trim()
                ?.replace(whitespaceRegex, " ")
                .orEmpty()
                .ifEmpty { return@mapNotNull null }

            val entries = sortedNewest.map { ride ->
                TrailRideEntry(
                    ride = ride,
                    isBestTime = ride.durationSeconds.coerceAtLeast(0L) == bestSeconds
                )
            }

            CompletedTrailLog(
                trailKey = key,
                trailName = displayName,
                bestTimeSeconds = bestSeconds,
                bestRideId = bestRide.id,
                bestRideDateMillis = bestRide.startTimeMillis,
                totalRides = sortedNewest.size,
                totalDistanceMiles = sortedNewest.sumOf { it.distanceMiles.coerceAtLeast(0.0) },
                latestRideMillis = sortedNewest.first().startTimeMillis,
                entries = entries
            )
        }.sortedWith(
            compareByDescending<CompletedTrailLog> { it.latestRideMillis }
                .thenBy { it.trailName.lowercase(Locale.US) }
        )
    }

    fun filterAndSort(
        logs: List<CompletedTrailLog>,
        query: String,
        sortOrder: TrailLogSortOrder
    ): List<CompletedTrailLog> {
        val trimmedQuery = query.trim().lowercase(Locale.US)
        val filtered = if (trimmedQuery.isEmpty()) {
            logs
        } else {
            logs.filter { it.trailName.lowercase(Locale.US).contains(trimmedQuery) }
        }
        return when (sortOrder) {
            TrailLogSortOrder.RECENT -> filtered.sortedWith(
                compareByDescending<CompletedTrailLog> { it.latestRideMillis }
                    .thenBy { it.trailName.lowercase(Locale.US) }
            )
            TrailLogSortOrder.FASTEST -> filtered.sortedWith(
                compareBy<CompletedTrailLog> { it.bestTimeSeconds }
                    .thenByDescending { it.latestRideMillis }
            )
            TrailLogSortOrder.MOST_RIDDEN -> filtered.sortedWith(
                compareByDescending<CompletedTrailLog> { it.totalRides }
                    .thenByDescending { it.latestRideMillis }
            )
            TrailLogSortOrder.NAME -> filtered.sortedBy { it.trailName.lowercase(Locale.US) }
        }
    }
}
