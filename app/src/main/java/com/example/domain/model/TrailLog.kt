package com.example.domain.model

import androidx.compose.runtime.Immutable

enum class TrailLogSortOrder(val label: String) {
    RECENT("Recent"),
    FASTEST("Best Time"),
    MOST_RIDDEN("Most Ridden"),
    NAME("A–Z")
}

@Immutable
data class TrailRideEntry(
    val ride: RecordedRide,
    val isBestTime: Boolean
)

@Immutable
data class CompletedTrailLog(
    val trailKey: String,
    val trailName: String,
    val bestTimeSeconds: Long,
    val bestRideId: String,
    val bestRideDateMillis: Long,
    val totalRides: Int,
    val totalDistanceMiles: Double,
    val latestRideMillis: Long,
    val entries: List<TrailRideEntry>
)
