package com.example.data.repository

import com.example.data.remote.OverpassElement
import com.example.domain.model.ElevationPoint
import com.example.domain.model.GeoPoint
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.domain.model.TrailElevationProfile
import java.util.Locale
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class SampledRoutePoint(
    val segmentIndex: Int,
    val distanceMiles: Double,
    val point: GeoPoint
)

data class GeoBoundingBox(
    val south: Double,
    val west: Double,
    val north: Double,
    val east: Double,
    val crossesAntimeridian: Boolean
) {
    fun toOverpassBboxString(): String = String.format(
        Locale.US,
        "%.5f,%.5f,%.5f,%.5f",
        south,
        west,
        north,
        east
    )
}

object GeoUtils {
    const val EARTH_RADIUS_MILES = 3958.7613
    const val RADIUS_TWENTY_MILES = 20.0
    const val RADIUS_TWENTY_MILES_METERS = 32187
    private val CARDINAL_DIRECTIONS = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    fun computeBoundingBox(
        lat: Double,
        lon: Double,
        radiusMiles: Double = RADIUS_TWENTY_MILES
    ): GeoBoundingBox {
        val latDelta = Math.toDegrees(radiusMiles / EARTH_RADIUS_MILES)
        val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.01)
        val lonDelta = Math.toDegrees(radiusMiles / (EARTH_RADIUS_MILES * cosLat))

        val south = (lat - latDelta).coerceIn(-89.9, 89.9)
        val north = (lat + latDelta).coerceIn(-89.9, 89.9)
        val rawWest = lon - lonDelta
        val rawEast = lon + lonDelta
        val crossesAntimeridian = rawWest < -180.0 || rawEast > 180.0 || lonDelta >= 179.0

        return GeoBoundingBox(
            south = south,
            west = normalizeLon(rawWest),
            north = north,
            east = normalizeLon(rawEast),
            crossesAntimeridian = crossesAntimeridian
        )
    }

    private fun normalizeLon(lon: Double): Double {
        var normalized = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
        if (normalized == -180.0 && lon > 0.0) normalized = 180.0
        return normalized
    }

    fun haversineMiles(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)

        val a = (sin(dLat / 2).pow(2) +
            cos(rLat1) * cos(rLat2) * sin(dLon / 2).pow(2)).coerceIn(0.0, 1.0)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return EARTH_RADIUS_MILES * c
    }

    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val rLat1 = Math.toRadians(lat1)
        val rLat2 = Math.toRadians(lat2)
        val dLon = Math.toRadians(lon2 - lon1)

        val y = sin(dLon) * cos(rLat2)
        val x = cos(rLat1) * sin(rLat2) - sin(rLat1) * cos(rLat2) * cos(dLon)
        val deg = Math.toDegrees(atan2(y, x))
        return (deg + 360.0) % 360.0
    }

    fun cardinalDirection(degrees: Double): String {
        val index = (((degrees + 22.5) % 360.0) / 45.0).toInt()
        return CARDINAL_DIRECTIONS[index.coerceIn(0, CARDINAL_DIRECTIONS.lastIndex)]
    }

    fun polylineLengthMiles(points: List<GeoPoint>): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (i in 0 until points.lastIndex) {
            total += haversineMiles(
                points[i].lat,
                points[i].lon,
                points[i + 1].lat,
                points[i + 1].lon
            )
        }
        return total
    }

    fun buildGeodesicCircle(
        centerLat: Double,
        centerLon: Double,
        radiusMiles: Double,
        segments: Int = 64
    ): List<GeoPoint> {
        val angularDist = radiusMiles / EARTH_RADIUS_MILES
        val lat1 = Math.toRadians(centerLat)
        val lon1 = Math.toRadians(centerLon)
        val sinLat1 = sin(lat1)
        val cosLat1 = cos(lat1)
        val sinAng = sin(angularDist)
        val cosAng = cos(angularDist)
        return List(segments) { i ->
            val bearing = 2.0 * PI * i / segments
            val sinLat2 = sinLat1 * cosAng + cosLat1 * sinAng * cos(bearing)
            val lat2 = asin(sinLat2.coerceIn(-1.0, 1.0))
            val lon2 = lon1 + atan2(
                sin(bearing) * sinAng * cosLat1,
                cosAng - sinLat1 * sin(lat2)
            )
            GeoPoint(Math.toDegrees(lat2), Math.toDegrees(lon2))
        }
    }

    fun extractGeometrySegments(element: OverpassElement): List<List<GeoPoint>> =
        OsmTrailParser.extractGeometrySegments(element)

    fun extractGeometry(element: OverpassElement): List<GeoPoint> =
        OsmTrailParser.extractGeometry(element)

    fun parseDifficulty(tags: Map<String, String>): Pair<TrailDifficulty, String?> =
        OsmTrailParser.parseDifficulty(tags)

    fun parseLengthMiles(
        tags: Map<String, String>,
        segments: List<List<GeoPoint>>,
        element: OverpassElement
    ): Double? = OsmTrailParser.parseLengthMiles(tags, segments, element)

    fun formatSurface(tags: Map<String, String>): String =
        OsmTrailParser.formatSurface(tags)

    fun parseAndGroupElements(
        elements: List<OverpassElement>,
        originLat: Double,
        originLon: Double,
        isOfflineCached: Boolean = false
    ): List<Trail> = OsmTrailParser.parseAndGroupElements(elements, originLat, originLon, isOfflineCached)

    fun parseElevationFeet(raw: String?): Int? =
        OsmTrailParser.parseElevationFeet(raw)

    fun sampleRouteWithDistances(
        segments: List<List<GeoPoint>>,
        maxSamples: Int = 36
    ): List<SampledRoutePoint> {
        val validSegments = segments.filter { it.size >= 2 }
        if (validSegments.isEmpty()) return emptyList()

        val segLengths = validSegments.map { polylineLengthMiles(it) }
        val totalLen = segLengths.sum()
        val sampled = mutableListOf<SampledRoutePoint>()
        var cumulativeBaseDist = 0.0

        validSegments.forEachIndexed { segIdx, seg ->
            val segLen = segLengths[segIdx]
            val targetForSeg = if (totalLen > 0.0) {
                ((segLen / totalLen) * maxSamples).roundToInt().coerceIn(2, maxSamples)
            } else {
                2
            }

            if (seg.size <= targetForSeg) {
                var running = cumulativeBaseDist
                seg.forEachIndexed { idx, pt ->
                    if (idx > 0) {
                        running += haversineMiles(seg[idx - 1].lat, seg[idx - 1].lon, pt.lat, pt.lon)
                    }
                    sampled.add(SampledRoutePoint(segIdx, running, pt))
                }
            } else {
                val cumDists = DoubleArray(seg.size)
                for (i in 1 until seg.size) {
                    cumDists[i] = cumDists[i - 1] + haversineMiles(
                        seg[i - 1].lat,
                        seg[i - 1].lon,
                        seg[i].lat,
                        seg[i].lon
                    )
                }
                val totalSegDist = cumDists.last()
                for (k in 0 until targetForSeg) {
                    val targetDist = if (targetForSeg == 1) 0.0 else totalSegDist * k / (targetForSeg - 1)
                    var segPos = 0
                    while (segPos < cumDists.lastIndex && cumDists[segPos + 1] < targetDist) {
                        segPos++
                    }
                    val point = if (segPos >= seg.lastIndex || cumDists[segPos + 1] == cumDists[segPos]) {
                        seg[segPos]
                    } else {
                        val frac = ((targetDist - cumDists[segPos]) / (cumDists[segPos + 1] - cumDists[segPos]))
                            .coerceIn(0.0, 1.0)
                        GeoPoint(
                            lat = seg[segPos].lat + (seg[segPos + 1].lat - seg[segPos].lat) * frac,
                            lon = seg[segPos].lon + (seg[segPos + 1].lon - seg[segPos].lon) * frac
                        )
                    }
                    sampled.add(SampledRoutePoint(segIdx, cumulativeBaseDist + targetDist, point))
                }
            }
            cumulativeBaseDist += segLen
        }

        return sampled
    }

    fun buildElevationProfile(
        sampledPoints: List<SampledRoutePoint>,
        elevationsMeters: List<Double?>,
        sourceLabel: String = "DEM Elevation Profile"
    ): TrailElevationProfile? {
        if (sampledPoints.size < 2 || elevationsMeters.size != sampledPoints.size) return null

        val validEntries = sampledPoints.indices.mapNotNull { idx ->
            val meters = elevationsMeters[idx] ?: return@mapNotNull null
            if (!meters.isFinite()) return@mapNotNull null
            sampledPoints[idx] to (meters * 3.28084)
        }
        if (validEntries.size < 2) return null

        val profilePoints = validEntries.map { (sp, elevFt) ->
            ElevationPoint(distanceMiles = sp.distanceMiles, elevationFeet = elevFt)
        }

        val minFt = validEntries.minOf { it.second }.roundToInt()
        val maxFt = validEntries.maxOf { it.second }.roundToInt()

        var totalGainFt = 0.0
        var totalLossFt = 0.0
        var maxGradePct = 0

        val bySegment = validEntries.groupBy { it.first.segmentIndex }
        for ((_, entries) in bySegment) {
            if (entries.size < 2) continue
            var anchorFt = entries.first().second
            val noiseThresholdFt = 5.0

            for (i in 1 until entries.size) {
                val currFt = entries[i].second
                val diff = currFt - anchorFt
                if (diff >= noiseThresholdFt) {
                    totalGainFt += diff
                    anchorFt = currFt
                } else if (diff <= -noiseThresholdFt) {
                    totalLossFt += -diff
                    anchorFt = currFt
                }

                val prevSp = entries[i - 1].first
                val currSp = entries[i].first
                val segDistMiles = currSp.distanceMiles - prevSp.distanceMiles
                if (segDistMiles >= 0.015) {
                    val riseFeet = kotlin.math.abs(currFt - entries[i - 1].second)
                    val runFeet = segDistMiles * 5280.0
                    val grade = ((riseFeet / runFeet) * 100.0).roundToInt().coerceIn(0, 45)
                    if (grade > maxGradePct) maxGradePct = grade
                }
            }
        }

        return TrailElevationProfile(
            elevationGainFeet = totalGainFt.roundToInt(),
            elevationLossFeet = totalLossFt.roundToInt(),
            minElevationFeet = minFt,
            maxElevationFeet = maxFt,
            maxGradePercent = maxGradePct,
            points = profilePoints,
            sourceLabel = sourceLabel
        )
    }
}
