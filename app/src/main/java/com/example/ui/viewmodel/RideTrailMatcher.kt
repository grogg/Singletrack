package com.example.ui.viewmodel

import com.example.data.repository.GeoUtils
import com.example.data.repository.RideRepository
import com.example.domain.model.GeoPoint
import com.example.domain.model.RecordedRide
import com.example.domain.model.Trail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sqrt

internal object RideTrailMatcher {
    private const val DEFAULT_MAX_SEGMENT_DISTANCE_MILES = 0.12
    private const val DEFAULT_MAX_CENTER_DISTANCE_MILES = 0.25
    private const val MAX_MATCHED_TRAILS = 3
    private const val MAX_SAMPLED_ROUTE_POINTS = 240
    private const val BBOX_PADDING_DEGREES = 0.015

    private data class TrailHit(
        val firstRouteIndex: Int,
        val minDistanceMiles: Double,
        val name: String
    )

    suspend fun resolveRideTrailMetadata(
        ride: RecordedRide,
        hadExplicitTrailName: Boolean,
        activeTrails: List<Trail>,
        rideRepository: RideRepository
    ): RecordedRide {
        if (hadExplicitTrailName || ride.routePoints.isEmpty()) return ride
        val offlineCandidates = rideRepository.getOfflineTrailsNearRoute(ride.routePoints)
        val matchedNames = withContext(Dispatchers.Default) {
            val combinedCandidates = (activeTrails + offlineCandidates).distinctBy { it.osmKey }
            matchTrailNames(ride.routePoints, combinedCandidates)
        } ?: ride.trailName?.takeIf { it.isNotBlank() }
            ?: return ride

        val updatedTitle = if (ride.title == "Mountain Bike Ride" || ride.trailName.isNullOrBlank()) {
            "$matchedNames Ride"
        } else {
            ride.title
        }
        return ride.copy(title = updatedTitle, trailName = matchedNames)
    }

    fun matchTrailNames(
        routePoints: List<GeoPoint>,
        candidateTrails: List<Trail>,
        maxSegmentDistanceMiles: Double = DEFAULT_MAX_SEGMENT_DISTANCE_MILES,
        maxCenterDistanceMiles: Double = DEFAULT_MAX_CENTER_DISTANCE_MILES,
        maxMatchedTrails: Int = MAX_MATCHED_TRAILS
    ): String? {
        if (routePoints.isEmpty() || candidateTrails.isEmpty()) return null

        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (pt in routePoints) {
            if (pt.lat < minLat) minLat = pt.lat
            if (pt.lat > maxLat) maxLat = pt.lat
            if (pt.lon < minLon) minLon = pt.lon
            if (pt.lon > maxLon) maxLon = pt.lon
        }

        val paddedMinLat = minLat - BBOX_PADDING_DEGREES
        val paddedMaxLat = maxLat + BBOX_PADDING_DEGREES
        val paddedMinLon = minLon - BBOX_PADDING_DEGREES
        val paddedMaxLon = maxLon + BBOX_PADDING_DEGREES

        val sampledPoints = sampleWithIndices(routePoints, MAX_SAMPLED_ROUTE_POINTS)
        val midLat = (minLat + maxLat) * 0.5
        val milesPerDegLat = GeoUtils.EARTH_RADIUS_MILES * Math.PI / 180.0
        val milesPerDegLon = milesPerDegLat * cos(Math.toRadians(midLat)).coerceAtLeast(0.01)

        val hits = ArrayList<TrailHit>()
        for (trail in candidateTrails) {
            val cleanName = trail.name.trim()
            if (cleanName.isBlank()) continue

            val segments = when {
                trail.routeSegments.any { it.size >= 2 } -> trail.routeSegments
                trail.geometry.size >= 2 -> listOf(trail.geometry)
                else -> emptyList()
            }

            if (segments.isEmpty()) {
                if (trail.centerLat !in paddedMinLat..paddedMaxLat ||
                    trail.centerLon !in paddedMinLon..paddedMaxLon
                ) {
                    continue
                }
                var firstIdx = Int.MAX_VALUE
                var bestDist = Double.POSITIVE_INFINITY
                for ((idx, pt) in sampledPoints) {
                    val dLat = (pt.lat - trail.centerLat) * milesPerDegLat
                    val dLon = (pt.lon - trail.centerLon) * milesPerDegLon
                    val dist = sqrt(dLat * dLat + dLon * dLon)
                    if (dist <= maxCenterDistanceMiles) {
                        if (idx < firstIdx) firstIdx = idx
                        if (dist < bestDist) bestDist = dist
                    }
                }
                if (firstIdx != Int.MAX_VALUE) {
                    hits.add(TrailHit(firstIdx, bestDist, cleanName))
                }
                continue
            }

            if (!segmentsOverlapBounds(segments, paddedMinLat, paddedMaxLat, paddedMinLon, paddedMaxLon)) {
                continue
            }

            var firstIdx = Int.MAX_VALUE
            var bestDist = Double.POSITIVE_INFINITY
            for ((idx, pt) in sampledPoints) {
                for (segment in segments) {
                    if (segment.size < 2) continue
                    for (i in 0 until segment.lastIndex) {
                        val d = pointToSegmentDistanceMiles(
                            pt = pt,
                            a = segment[i],
                            b = segment[i + 1],
                            milesPerDegLat = milesPerDegLat,
                            milesPerDegLon = milesPerDegLon
                        )
                        if (d <= maxSegmentDistanceMiles) {
                            if (idx < firstIdx) firstIdx = idx
                            if (d < bestDist) bestDist = d
                        }
                    }
                }
            }
            if (firstIdx != Int.MAX_VALUE) {
                hits.add(TrailHit(firstIdx, bestDist, cleanName))
            }
        }

        if (hits.isEmpty()) return null

        hits.sortWith(compareBy<TrailHit> { it.firstRouteIndex }.thenBy { it.minDistanceMiles })
        val seenLower = HashSet<String>()
        val selected = ArrayList<String>(maxMatchedTrails)
        for (hit in hits) {
            val key = hit.name.lowercase(Locale.US)
            if (seenLower.add(key)) {
                selected.add(hit.name)
                if (selected.size >= maxMatchedTrails) break
            }
        }
        return if (selected.isEmpty()) null else selected.joinToString(", ")
    }

    private fun sampleWithIndices(
        points: List<GeoPoint>,
        maxSamples: Int
    ): List<IndexedValue<GeoPoint>> {
        if (points.size <= maxSamples) {
            return points.mapIndexed { idx, pt -> IndexedValue(idx, pt) }
        }
        val sampled = ArrayList<IndexedValue<GeoPoint>>(maxSamples)
        val step = (points.size - 1).toDouble() / (maxSamples - 1)
        var lastAdded = -1
        for (k in 0 until maxSamples - 1) {
            val idx = (k * step).toInt().coerceIn(0, points.lastIndex)
            if (idx != lastAdded) {
                sampled.add(IndexedValue(idx, points[idx]))
                lastAdded = idx
            }
        }
        if (lastAdded != points.lastIndex) {
            sampled.add(IndexedValue(points.lastIndex, points.last()))
        }
        return sampled
    }

    private fun segmentsOverlapBounds(
        segments: List<List<GeoPoint>>,
        minLat: Double,
        maxLat: Double,
        minLon: Double,
        maxLon: Double
    ): Boolean {
        var segMinLat = Double.POSITIVE_INFINITY
        var segMaxLat = Double.NEGATIVE_INFINITY
        var segMinLon = Double.POSITIVE_INFINITY
        var segMaxLon = Double.NEGATIVE_INFINITY
        for (segment in segments) {
            if (segment.size < 2) continue
            for (pt in segment) {
                if (pt.lat < segMinLat) segMinLat = pt.lat
                if (pt.lat > segMaxLat) segMaxLat = pt.lat
                if (pt.lon < segMinLon) segMinLon = pt.lon
                if (pt.lon > segMaxLon) segMaxLon = pt.lon
            }
        }
        return segMaxLat >= minLat && segMinLat <= maxLat &&
            segMaxLon >= minLon && segMinLon <= maxLon
    }

    private fun pointToSegmentDistanceMiles(
        pt: GeoPoint,
        a: GeoPoint,
        b: GeoPoint,
        milesPerDegLat: Double,
        milesPerDegLon: Double
    ): Double {
        val ax = 0.0
        val ay = 0.0
        val bx = (b.lon - a.lon) * milesPerDegLon
        val by = (b.lat - a.lat) * milesPerDegLat
        val px = (pt.lon - a.lon) * milesPerDegLon
        val py = (pt.lat - a.lat) * milesPerDegLat

        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-12) {
            return sqrt(px * px + py * py)
        }
        val t = ((px * dx + py * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = t * dx
        val projY = t * dy
        val distX = px - projX
        val distY = py - projY
        return sqrt(distX * distX + distY * distY)
    }
}
