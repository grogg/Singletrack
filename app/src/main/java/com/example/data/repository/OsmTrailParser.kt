package com.example.data.repository

import com.example.data.remote.OverpassElement
import com.example.domain.model.GeoPoint
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import java.util.Locale
import kotlin.math.roundToInt

internal object OsmTrailParser {
    private val POSITIVE_NUMBER_REGEX = Regex("""([0-9]+(?:\.[0-9]+)?)""")
    private val SIGNED_NUMBER_REGEX = Regex("""(-?[0-9]+(?:\.[0-9]+)?)""")
    private val PAVED_SURFACES = setOf("asphalt", "paved", "concrete", "paving_stones", "cobblestone")
    private val ALLOWED_BIKE_ACCESS_TAGS = setOf("yes", "designated", "permissive")
    private val DENIED_MTB_TAGS = setOf("no", "false")
    private val TRAIL_HIGHWAY_TAGS = setOf("cycleway", "path", "track")

    fun extractGeometrySegments(element: OverpassElement): List<List<GeoPoint>> {
        val direct = element.geometry?.map { GeoPoint(it.lat, it.lon) }.orEmpty()
        if (direct.size >= 2) return listOf(direct)

        return element.members
            ?.mapNotNull { member ->
                val pts = member.geometry?.map { GeoPoint(it.lat, it.lon) }.orEmpty()
                if (pts.size >= 2) pts else null
            }
            .orEmpty()
    }

    fun extractGeometry(element: OverpassElement): List<GeoPoint> {
        return extractGeometrySegments(element).flatten()
    }

    fun parseDifficulty(tags: Map<String, String>): Pair<TrailDifficulty, String?> {
        val imba = tags["mtb:scale:imba"]?.trim()?.lowercase(Locale.US)
        if (!imba.isNullOrBlank()) {
            val mapped = when (imba) {
                "0", "green", "easiest" -> TrailDifficulty.EASY
                "1", "blue", "more_difficult" -> TrailDifficulty.INTERMEDIATE
                "2", "3", "black", "black_diamond", "very_difficult" -> TrailDifficulty.ADVANCED
                "4", "double_black", "double_black_diamond", "pro", "extremely_difficult" -> TrailDifficulty.EXPERT
                else -> null
            }
            if (mapped != null) return mapped to "IMBA: $imba"
        }

        val sts = tags["mtb:scale"]?.trim()?.lowercase(Locale.US)
        if (!sts.isNullOrBlank()) {
            val digit = sts.firstOrNull { it.isDigit() }?.digitToIntOrNull()
            val mapped = when (digit) {
                0 -> TrailDifficulty.EASY
                1 -> TrailDifficulty.INTERMEDIATE
                2, 3 -> TrailDifficulty.ADVANCED
                4, 5, 6 -> TrailDifficulty.EXPERT
                else -> null
            }
            if (mapped != null) return mapped to "STS S$sts"
        }

        val genericDiff = tags["difficulty"]?.trim()?.lowercase(Locale.US)
        if (!genericDiff.isNullOrBlank()) {
            val mapped = when {
                genericDiff.contains("easy") || genericDiff.contains("green") -> TrailDifficulty.EASY
                genericDiff.contains("intermediate") || genericDiff.contains("moderate") || genericDiff.contains("blue") -> TrailDifficulty.INTERMEDIATE
                genericDiff.contains("double") || genericDiff.contains("expert") -> TrailDifficulty.EXPERT
                genericDiff.contains("hard") || genericDiff.contains("difficult") || genericDiff.contains("black") -> TrailDifficulty.ADVANCED
                else -> null
            }
            if (mapped != null) return mapped to genericDiff
        }

        return TrailDifficulty.UNRATED to null
    }

    fun parseLengthMiles(
        tags: Map<String, String>,
        segments: List<List<GeoPoint>>,
        element: OverpassElement
    ): Double? {
        val raw = tags["distance"] ?: tags["length"]
        if (!raw.isNullOrBlank()) {
            val cleaned = raw.trim().lowercase(Locale.US)
            val number = POSITIVE_NUMBER_REGEX.find(cleaned)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
            if (number != null && number > 0.0) {
                return when {
                    cleaned.contains("mi") -> number
                    cleaned.contains("km") -> number * 0.621371
                    cleaned.contains("ft") -> number / 5280.0
                    cleaned.endsWith("m") -> number * 0.000621371
                    else -> number * 0.621371
                }
            }
        }

        if (segments.isNotEmpty()) {
            val len = segments.sumOf { GeoUtils.polylineLengthMiles(it) }
            if (len >= 0.05) return len
        }

        val bounds = element.bounds
        if (bounds != null) {
            val diag = GeoUtils.haversineMiles(bounds.minLat, bounds.minLon, bounds.maxLat, bounds.maxLon)
            if (diag >= 0.1) return diag
        }
        return null
    }

    fun formatSurface(tags: Map<String, String>): String {
        val raw = tags["surface"] ?: tags["tracktype"] ?: return "Natural Trail"
        return raw.replace('_', ' ')
            .split(' ')
            .joinToString(" ") { word ->
                word.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
            }
    }

    fun parseElevationFeet(raw: String?): Int? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim().lowercase(Locale.US).replace(",", "")
        val number = SIGNED_NUMBER_REGEX
            .find(cleaned)
            ?.groupValues
            ?.getOrNull(1)
            ?.toDoubleOrNull()
            ?: return null
        if (number <= 0.0) return null
        return if (cleaned.contains("ft") || cleaned.contains("'")) {
            number.roundToInt()
        } else {
            (number * 3.28084).roundToInt()
        }
    }

    fun parseAndGroupElements(
        elements: List<OverpassElement>,
        originLat: Double,
        originLon: Double,
        isOfflineCached: Boolean = false
    ): List<Trail> {
        val parsed = elements.mapNotNull { el ->
            val tags = el.tags.orEmpty()
            val mtbTag = tags["mtb"]?.trim()?.lowercase(Locale.US)
            val bikeTag = tags["bicycle"]?.trim()?.lowercase(Locale.US)
            val accessTag = tags["access"]?.trim()?.lowercase(Locale.US)
            val isMtbRoute = tags["route"] == "mtb"

            if (!isMtbRoute) {
                if (mtbTag in DENIED_MTB_TAGS) return@mapNotNull null
                if (bikeTag == "no" || bikeTag == "dismount") return@mapNotNull null
                if ((accessTag == "private" || accessTag == "no") &&
                    bikeTag !in ALLOWED_BIKE_ACCESS_TAGS
                ) {
                    return@mapNotNull null
                }
            }

            val hasExplicitMtbTag = tags.containsKey("mtb:scale") ||
                tags.containsKey("mtb:scale:imba") ||
                tags.containsKey("mtb:type") ||
                isMtbRoute ||
                (mtbTag != null && mtbTag !in DENIED_MTB_TAGS)

            val surfaceTag = tags["surface"]?.trim()?.lowercase(Locale.US)
            if (!hasExplicitMtbTag &&
                tags["highway"] in TRAIL_HIGHWAY_TAGS &&
                surfaceTag in PAVED_SURFACES
            ) {
                return@mapNotNull null
            }

            val segments = extractGeometrySegments(el)
            val flatGeom = segments.flatten()
            val boundsMidLat = el.bounds?.let { (it.minLat + it.maxLat) / 2.0 }
            val boundsMidLon = el.bounds?.let { (it.minLon + it.maxLon) / 2.0 }
            val geomMid = if (flatGeom.isNotEmpty()) flatGeom[flatGeom.size / 2] else null

            val centerLat = el.center?.lat ?: el.lat ?: boundsMidLat ?: geomMid?.lat ?: return@mapNotNull null
            val centerLon = el.center?.lon ?: el.lon ?: boundsMidLon ?: geomMid?.lon ?: return@mapNotNull null

            val centerDist = GeoUtils.haversineMiles(originLat, originLon, centerLat, centerLon)
            var distanceMiles = centerDist
            var bearingTargetLat = centerLat
            var bearingTargetLon = centerLon

            if (flatGeom.isNotEmpty()) {
                val step = maxOf(1, flatGeom.size / 12)
                for (i in flatGeom.indices step step) {
                    val pt = flatGeom[i]
                    val d = GeoUtils.haversineMiles(originLat, originLon, pt.lat, pt.lon)
                    if (d < distanceMiles) {
                        distanceMiles = d
                        bearingTargetLat = pt.lat
                        bearingTargetLon = pt.lon
                    }
                }
                val last = flatGeom.last()
                val lastDist = GeoUtils.haversineMiles(originLat, originLon, last.lat, last.lon)
                if (lastDist < distanceMiles) {
                    distanceMiles = lastDist
                    bearingTargetLat = last.lat
                    bearingTargetLon = last.lon
                }
            }

            if (distanceMiles > GeoUtils.RADIUS_TWENTY_MILES) return@mapNotNull null

            val rawName = tags["name"]?.trim()?.takeIf { it.isNotBlank() }
                ?: tags["ref"]?.trim()?.takeIf { it.isNotBlank() }?.let { "Trail $it" }

            if (rawName == null && !hasExplicitMtbTag) return@mapNotNull null

            val bearing = GeoUtils.bearingDegrees(originLat, originLon, bearingTargetLat, bearingTargetLon)
            val (difficulty, rawDiff) = parseDifficulty(tags)
            val lengthMiles = parseLengthMiles(tags, segments, el)
            val taggedAscentFeet = parseElevationFeet(tags["ascent"] ?: tags["climb"])
            val displayName = rawName ?: buildFallbackName(tags, el.id)

            Trail(
                osmKey = "${el.type}/${el.id}",
                osmType = el.type,
                osmId = el.id,
                name = displayName,
                difficulty = difficulty,
                rawDifficultyTag = rawDiff,
                surface = formatSurface(tags),
                centerLat = centerLat,
                centerLon = centerLon,
                distanceFromUserMiles = distanceMiles,
                bearingDegrees = bearing,
                bearingCardinal = GeoUtils.cardinalDirection(bearing),
                lengthMiles = lengthMiles,
                operatorName = tags["operator"],
                networkName = tags["network"] ?: tags["mtb:network"],
                description = tags["description"] ?: tags["note"] ?: tags["mtb:description"],
                oneway = tags["oneway:bicycle"] ?: tags["oneway"],
                uphillScale = tags["mtb:scale:uphill"],
                isDesignatedMtb = hasExplicitMtbTag,
                geometry = flatGeom,
                routeSegments = segments,
                isOfflineCached = isOfflineCached,
                elevationGainFeet = taggedAscentFeet
            )
        }

        val result = mutableListOf<Trail>()
        val namedGroups = parsed.groupBy { it.name.lowercase(Locale.US) }

        for ((_, group) in namedGroups) {
            if (group.size == 1) {
                result.add(group.first())
                continue
            }

            val clusters = mutableListOf<MutableList<Trail>>()
            for (trail in group.sortedBy { it.distanceFromUserMiles }) {
                val targetCluster = clusters.firstOrNull { cluster ->
                    val rep = cluster.first()
                    GeoUtils.haversineMiles(rep.centerLat, rep.centerLon, trail.centerLat, trail.centerLon) <= 4.0
                }
                if (targetCluster != null) {
                    targetCluster.add(trail)
                } else {
                    clusters.add(mutableListOf(trail))
                }
            }

            for (cluster in clusters) {
                val primary = cluster.sortedWith(
                    compareBy<Trail> { it.osmType != "relation" }
                        .thenBy { it.difficulty == TrailDifficulty.UNRATED }
                        .thenBy { it.distanceFromUserMiles }
                ).first()

                val allSegments = cluster
                    .flatMap { it.routeSegments }
                    .distinctBy { seg ->
                        val first = seg.firstOrNull()
                        val last = seg.lastOrNull()
                        "${first?.lat},${first?.lon}->${last?.lat},${last?.lon}:${seg.size}"
                    }

                val combinedLength = if (primary.osmType == "relation" && primary.lengthMiles != null) {
                    primary.lengthMiles
                } else {
                    val geomLen = allSegments.sumOf { GeoUtils.polylineLengthMiles(it) }
                    if (geomLen >= 0.05) geomLen else cluster.mapNotNull { it.lengthMiles }.maxOrNull()
                }

                val mergedGeometry = if (primary.geometry.isNotEmpty()) {
                    primary.geometry
                } else {
                    allSegments.firstOrNull().orEmpty()
                }

                result.add(
                    primary.copy(
                        lengthMiles = combinedLength,
                        geometry = mergedGeometry,
                        routeSegments = if (allSegments.isNotEmpty()) allSegments else primary.routeSegments,
                        elevationGainFeet = primary.elevationGainFeet
                            ?: cluster.mapNotNull { it.elevationGainFeet }.maxOrNull()
                    )
                )
            }
        }

        return result.sortedBy { it.distanceFromUserMiles }
    }

    private fun buildFallbackName(tags: Map<String, String>, id: Long): String {
        val network = tags["network"]?.takeIf { it.isNotBlank() }
        val area = tags["park"] ?: tags["place"]
        return when {
            network != null -> "$network Singletrack"
            area != null -> "$area MTB Trail"
            else -> "MTB Trail #${id % 10000}"
        }
    }
}
