package com.example.data.repository

import com.example.data.local.CachedTrailEntity
import com.example.data.local.GeometrySerializer
import com.example.data.local.OfflineRegionEntity
import com.example.domain.model.LocationPlace
import com.example.domain.model.OfflineRegion
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.domain.model.TrailElevationProfile
import kotlinx.coroutines.CompletableDeferred
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

data class TrailScanResult(
    val trails: List<Trail>,
    val isFromOfflineCache: Boolean,
    val offlineRegionName: String?,
    val usedSingletrackFallback: Boolean
)

class TrailRepositoryCaches {
    internal data class CachedScanEntry(
        val lat: Double,
        val lon: Double,
        val result: TrailScanResult,
        val timestampMillis: Long
    )

    internal data class CachedPlaceEntry(
        val places: List<LocationPlace>,
        val timestampMillis: Long
    )

    internal data class InFlightScan(
        val lat: Double,
        val lon: Double,
        val deferred: CompletableDeferred<Result<TrailScanResult>>
    )

    internal val elevationMemoryCache: MutableMap<String, TrailElevationProfile> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, TrailElevationProfile>(64, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, TrailElevationProfile>?
                ): Boolean = size > 150
            }
        )

    internal val scanMemoryCache: MutableMap<String, CachedScanEntry> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, CachedScanEntry>(16, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, CachedScanEntry>?
                ): Boolean = size > 16
            }
        )

    internal val placeSearchCache: MutableMap<String, CachedPlaceEntry> =
        Collections.synchronizedMap(
            object : LinkedHashMap<String, CachedPlaceEntry>(32, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, CachedPlaceEntry>?
                ): Boolean = size > 40
            }
        )

    internal val inFlightScans = ConcurrentHashMap<String, InFlightScan>()

    fun clear() {
        elevationMemoryCache.clear()
        scanMemoryCache.clear()
        placeSearchCache.clear()
        inFlightScans.clear()
    }
}

internal fun Trail.toCachedTrailEntity(
    regionId: String,
    cachedProfile: TrailElevationProfile?
): CachedTrailEntity {
    val segmentsToSave = if (routeSegments.isNotEmpty()) {
        routeSegments
    } else if (geometry.size >= 2) {
        listOf(geometry)
    } else {
        emptyList()
    }
    return CachedTrailEntity(
        regionId = regionId,
        osmKey = osmKey,
        osmType = osmType,
        osmId = osmId,
        name = name,
        difficultyName = difficulty.name,
        rawDifficultyTag = rawDifficultyTag,
        surface = surface,
        centerLat = centerLat,
        centerLon = centerLon,
        lengthMiles = lengthMiles,
        operatorName = operatorName,
        networkName = networkName,
        description = description,
        oneway = oneway,
        uphillScale = uphillScale,
        isDesignatedMtb = isDesignatedMtb,
        geometryEncoded = GeometrySerializer.encodeSegments(segmentsToSave),
        elevationGainFeet = cachedProfile?.elevationGainFeet ?: elevationGainFeet,
        elevationProfileEncoded = cachedProfile?.let { GeometrySerializer.encodeElevationProfile(it) } ?: ""
    )
}

internal fun CachedTrailEntity.toDomainTrail(referenceLat: Double, referenceLon: Double): Trail {
    val dist = GeoUtils.haversineMiles(referenceLat, referenceLon, centerLat, centerLon)
    val bearing = GeoUtils.bearingDegrees(referenceLat, referenceLon, centerLat, centerLon)
    val difficulty = TrailDifficulty.entries.firstOrNull { it.name == difficultyName }
        ?: TrailDifficulty.UNRATED
    val segments = GeometrySerializer.decodeSegments(geometryEncoded)
    val decodedProfile = GeometrySerializer.decodeElevationProfile(elevationProfileEncoded)
    return Trail(
        osmKey = osmKey,
        osmType = osmType,
        osmId = osmId,
        name = name,
        difficulty = difficulty,
        rawDifficultyTag = rawDifficultyTag,
        surface = surface,
        centerLat = centerLat,
        centerLon = centerLon,
        distanceFromUserMiles = dist,
        bearingDegrees = bearing,
        bearingCardinal = GeoUtils.cardinalDirection(bearing),
        lengthMiles = lengthMiles,
        operatorName = operatorName,
        networkName = networkName,
        description = description,
        oneway = oneway,
        uphillScale = uphillScale,
        isDesignatedMtb = isDesignatedMtb,
        geometry = segments.flatten(),
        routeSegments = segments,
        isOfflineCached = true,
        elevationGainFeet = decodedProfile?.elevationGainFeet ?: elevationGainFeet,
        elevationProfile = decodedProfile
    )
}

internal fun OfflineRegionEntity.toDomain(): OfflineRegion = OfflineRegion(
    id = id,
    name = name,
    centerLat = centerLat,
    centerLon = centerLon,
    radiusMiles = radiusMiles,
    trailCount = trailCount,
    downloadedAtMillis = downloadedAtMillis,
    approxSizeBytes = approxSizeBytes,
    hasFullGeometry = hasFullGeometry
)
