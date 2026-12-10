package com.example.data.repository

import com.example.data.local.GeometrySerializer
import com.example.data.local.OfflineRegionEntity
import com.example.data.local.OfflineTrailDao
import com.example.data.remote.ElevationClient
import com.example.data.remote.NominatimClient
import com.example.data.remote.NominatimService
import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassMirrorTracker
import com.example.data.remote.OverpassService
import com.example.data.remote.PhotonClient
import com.example.data.remote.PhotonService
import com.example.domain.model.GeoPoint
import com.example.domain.model.LocationPlace
import com.example.domain.model.OfflineRegion
import com.example.domain.model.Trail
import com.example.domain.model.TrailElevationProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Locale

class TrailRepository(
    private val offlineTrailDao: OfflineTrailDao,
    overpassService: OverpassService = OverpassClient.service,
    photonService: PhotonService = PhotonClient.service,
    nominatimService: NominatimService = NominatimClient.service,
    mirrorTracker: OverpassMirrorTracker = OverpassClient.mirrorTracker,
    private val caches: TrailRepositoryCaches = sharedCaches
) {
    private val overpassExecutor = OverpassExecutor(overpassService, mirrorTracker)
    private val placeGeocoder = PlaceGeocoderHelper(
        offlineTrailDao = offlineTrailDao,
        photonService = photonService,
        nominatimService = nominatimService,
        caches = caches
    )

    private data class FetchedTrailsOutcome(
        val trails: List<Trail>,
        val hasFullGeometry: Boolean,
        val usedSingletrackFallback: Boolean
    )

    fun observeOfflineRegions(): Flow<List<OfflineRegion>> {
        return offlineTrailDao.observeRegions().map { list ->
            list.map { it.toDomain() }
        }
    }

    suspend fun getOfflineRegionsOnce(): List<OfflineRegion> = withContext(Dispatchers.IO) {
        offlineTrailDao.getAllRegionsOnce().map { it.toDomain() }
    }

    suspend fun fetchTrailsNear(
        lat: Double,
        lon: Double,
        forceRefresh: Boolean = false,
        timeoutBudgetMs: Long = DEFAULT_SCAN_BUDGET_MS
    ): Result<TrailScanResult> = withContext(Dispatchers.IO) {
        val cacheKey = buildRegionId(lat, lon)
        var registeredOwner = false
        var myInFlight: TrailRepositoryCaches.InFlightScan? = null

        if (!forceRefresh) {
            var existingToAwait: TrailRepositoryCaches.InFlightScan? = null
            synchronized(caches.inFlightScans) {
                findFreshCachedScanNear(lat, lon)?.let { cached ->
                    return@withContext Result.success(cached)
                }
                val existing = findInFlightScanNear(lat, lon)
                if (existing != null) {
                    existingToAwait = existing
                } else {
                    val created = TrailRepositoryCaches.InFlightScan(
                        lat = lat,
                        lon = lon,
                        deferred = CompletableDeferred()
                    )
                    caches.inFlightScans[cacheKey] = created
                    myInFlight = created
                    registeredOwner = true
                }
            }

            existingToAwait?.let { existingScan ->
                try {
                    val sharedResult = existingScan.deferred.await()
                    return@withContext sharedResult.map { scan ->
                        recomputeDistancesIfNeeded(scan, existingScan.lat, existingScan.lon, lat, lon)
                    }
                } catch (ce: CancellationException) {
                    coroutineContext.ensureActive()
                    return@withContext fetchTrailsNear(lat, lon, forceRefresh = false, timeoutBudgetMs = timeoutBudgetMs)
                }
            }
        }

        val myDeferred = myInFlight?.deferred ?: CompletableDeferred()

        val result = try {
            val effectiveBudgetMs = timeoutBudgetMs.coerceAtLeast(3_000L)
            val deadlineMs = System.currentTimeMillis() + effectiveBudgetMs
            val primaryResult = withTimeoutOrNull(effectiveBudgetMs + 1_500L) {
                val outcome = fetchAndMergeTrails(
                    lat = lat,
                    lon = lon,
                    deadlineMs = deadlineMs,
                    isOfflineCached = false
                )
                TrailScanResult(
                    trails = outcome.trails,
                    isFromOfflineCache = false,
                    offlineRegionName = null,
                    usedSingletrackFallback = outcome.usedSingletrackFallback
                )
            } ?: throw IOException("Trail scan timed out after ${effectiveBudgetMs}ms")

            if (primaryResult.trails.isNotEmpty()) {
                caches.scanMemoryCache[cacheKey] = TrailRepositoryCaches.CachedScanEntry(
                    lat = lat,
                    lon = lon,
                    result = primaryResult,
                    timestampMillis = System.currentTimeMillis()
                )
            }
            Result.success(primaryResult)
        } catch (ce: CancellationException) {
            if (registeredOwner && myInFlight != null) {
                caches.inFlightScans.remove(cacheKey, myInFlight)
                myDeferred.cancel(ce)
            }
            throw ce
        } catch (networkError: Exception) {
            val matchingRegion = findMatchingOfflineRegion(lat, lon)
            if (matchingRegion != null) {
                val cachedTrails = loadOfflineRegionTrails(matchingRegion.id, lat, lon)
                Result.success(
                    TrailScanResult(
                        trails = cachedTrails,
                        isFromOfflineCache = true,
                        offlineRegionName = matchingRegion.name,
                        usedSingletrackFallback = false
                    )
                )
            } else {
                Result.failure(networkError)
            }
        } finally {
            if (registeredOwner && myInFlight != null) {
                caches.inFlightScans.remove(cacheKey, myInFlight)
            }
        }
        if (registeredOwner && myInFlight != null && !myDeferred.isCompleted) {
            myDeferred.complete(result)
        }
        result
    }

    suspend fun fetchTrailGeometry(trail: Trail): List<GeoPoint> = withContext(Dispatchers.IO) {
        if (trail.geometry.size >= 2) return@withContext trail.geometry

        val cached = offlineTrailDao.findCachedTrailByKey(trail.osmKey)
        if (cached != null) {
            val decoded = GeometrySerializer.decode(cached.geometryEncoded)
            if (decoded.size >= 2) return@withContext decoded
        }

        try {
            val query = "[out:json][timeout:8];${trail.osmType}(${trail.osmId});out geom qt;"
            val response = withTimeoutOrNull(9_000L) {
                overpassExecutor.executeOverpassWithFallback(query)
            } ?: return@withContext emptyList()
            val element = response.elements.firstOrNull() ?: return@withContext emptyList()
            GeoUtils.extractGeometry(element)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun fetchTrailElevation(trail: Trail): TrailElevationProfile? = withContext(Dispatchers.IO) {
        trail.elevationProfile?.let { return@withContext it }
        caches.elevationMemoryCache[trail.osmKey]?.let { return@withContext it }

        val cachedEntity = offlineTrailDao.findCachedTrailByKey(trail.osmKey)
        if (cachedEntity != null && cachedEntity.elevationProfileEncoded.isNotBlank()) {
            val decoded = GeometrySerializer.decodeElevationProfile(cachedEntity.elevationProfileEncoded)
            if (decoded != null) {
                caches.elevationMemoryCache[trail.osmKey] = decoded
                return@withContext decoded
            }
        }

        val segments = when {
            trail.routeSegments.any { it.size >= 2 } -> trail.routeSegments
            trail.geometry.size >= 2 -> listOf(trail.geometry)
            else -> emptyList()
        }
        val sampled = GeoUtils.sampleRouteWithDistances(segments, maxSamples = 36)
        if (sampled.size < 2) return@withContext null

        val profile = try {
            val lats = sampled.joinToString(",") { String.format(Locale.US, "%.5f", it.point.lat) }
            val lons = sampled.joinToString(",") { String.format(Locale.US, "%.5f", it.point.lon) }
            val resp = ElevationClient.service.getOpenMeteoElevations(latitudes = lats, longitudes = lons)
            GeoUtils.buildElevationProfile(sampled, resp.elevation, sourceLabel = "DEM Elevation Profile")
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } ?: try {
            val locations = sampled.joinToString("|") {
                String.format(Locale.US, "%.5f,%.5f", it.point.lat, it.point.lon)
            }
            val resp = ElevationClient.service.getOpenTopoDataElevations(locations = locations)
            GeoUtils.buildElevationProfile(
                sampled,
                resp.results.map { it.elevation },
                sourceLabel = "SRTM 30m Elevation Profile"
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }

        if (profile != null) {
            caches.elevationMemoryCache[trail.osmKey] = profile
            if (cachedEntity != null) {
                offlineTrailDao.updateCachedTrailElevation(
                    osmKey = trail.osmKey,
                    gainFeet = profile.elevationGainFeet,
                    profileEncoded = GeometrySerializer.encodeElevationProfile(profile)
                )
            }
        }
        profile
    }

    suspend fun downloadRegionForOffline(
        regionName: String,
        centerLat: Double,
        centerLon: Double
    ): Result<OfflineRegion> = withContext(Dispatchers.IO) {
        try {
            val regionId = buildRegionId(centerLat, centerLon)
            val cachedWithGeometry = findFreshCachedScanNear(centerLat, centerLon)
                ?.trails
                ?.takeIf { cachedTrails ->
                    cachedTrails.isNotEmpty() && cachedTrails.any { t ->
                        t.geometry.size >= 2 || t.routeSegments.any { seg -> seg.size >= 2 }
                    }
                }

            val hasFullGeometry: Boolean
            val trails: List<Trail>
            if (cachedWithGeometry != null) {
                hasFullGeometry = true
                trails = cachedWithGeometry.map { it.copy(isOfflineCached = true) }
            } else {
                val deadlineMs = System.currentTimeMillis() + DEFAULT_SCAN_BUDGET_MS
                val outcome = fetchAndMergeTrails(
                    lat = centerLat,
                    lon = centerLon,
                    deadlineMs = deadlineMs,
                    isOfflineCached = true
                )
                hasFullGeometry = outcome.hasFullGeometry
                trails = outcome.trails
            }

            val entities = trails.map { trail ->
                val cachedProfile = caches.elevationMemoryCache[trail.osmKey] ?: trail.elevationProfile
                trail.toCachedTrailEntity(regionId, cachedProfile)
            }
            val approxBytes = entities.sumOf {
                (it.name.length + it.geometryEncoded.length + (it.description?.length ?: 0) + 128).toLong()
            }.coerceAtLeast(1024L)

            val regionEntity = OfflineRegionEntity(
                id = regionId,
                name = regionName,
                centerLat = centerLat,
                centerLon = centerLon,
                radiusMiles = GeoUtils.RADIUS_TWENTY_MILES,
                trailCount = entities.size,
                downloadedAtMillis = System.currentTimeMillis(),
                approxSizeBytes = approxBytes,
                hasFullGeometry = hasFullGeometry && entities.any { it.geometryEncoded.isNotEmpty() }
            )

            offlineTrailDao.replaceRegionWithTrails(regionEntity, entities)
            Result.success(regionEntity.toDomain())
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun loadOfflineRegionTrails(
        regionId: String,
        referenceLat: Double,
        referenceLon: Double
    ): List<Trail> = withContext(Dispatchers.IO) {
        offlineTrailDao.getTrailsForRegion(regionId)
            .map { entity -> entity.toDomainTrail(referenceLat, referenceLon) }
            .sortedBy { it.distanceFromUserMiles }
    }

    suspend fun findMatchingOfflineRegion(lat: Double, lon: Double): OfflineRegion? = withContext(Dispatchers.IO) {
        val regions = offlineTrailDao.getAllRegionsOnce()
        var closest: OfflineRegionEntity? = null
        var closestDistance = Double.MAX_VALUE
        for (region in regions) {
            val distance = GeoUtils.haversineMiles(lat, lon, region.centerLat, region.centerLon)
            if (distance <= GeoUtils.RADIUS_TWENTY_MILES && distance < closestDistance) {
                closestDistance = distance
                closest = region
            }
        }
        closest?.toDomain()
    }

    suspend fun deleteOfflineRegion(regionId: String) = withContext(Dispatchers.IO) {
        offlineTrailDao.deleteRegionById(regionId)
    }

    suspend fun searchPlaces(query: String): Result<List<LocationPlace>> = withContext(Dispatchers.IO) {
        placeGeocoder.searchPlaces(query)
    }

    fun buildRegionId(lat: Double, lon: Double): String {
        return String.format(Locale.US, "region_%.2f_%.2f", lat, lon)
    }

    private suspend fun fetchAndMergeTrails(
        lat: Double,
        lon: Double,
        deadlineMs: Long,
        isOfflineCached: Boolean
    ): FetchedTrailsOutcome {
        val (primaryElements, hasFullGeom) = overpassExecutor.fetchMtbElementsWithFallback(lat, lon, deadlineMs)
        var trails = GeoUtils.parseAndGroupElements(
            elements = primaryElements,
            originLat = lat,
            originLon = lon,
            isOfflineCached = isOfflineCached
        )
        var usedFallback = false

        val remainingMs = deadlineMs - System.currentTimeMillis()
        if (trails.size < MIN_PRIMARY_TRAIL_THRESHOLD && remainingMs >= MIN_FALLBACK_BUDGET_MS) {
            val fallbackElements = overpassExecutor.fetchSingletrackFallbackElements(
                lat = lat,
                lon = lon,
                preferGeometry = hasFullGeom,
                remainingMs = remainingMs
            )
            val fallbackTrails = GeoUtils.parseAndGroupElements(
                elements = fallbackElements,
                originLat = lat,
                originLon = lon,
                isOfflineCached = isOfflineCached
            )
            if (fallbackTrails.isNotEmpty()) {
                val existingKeys = trails.mapTo(HashSet()) { it.osmKey }
                val newAdditions = fallbackTrails.filter { it.osmKey !in existingKeys }
                if (newAdditions.isNotEmpty()) {
                    trails = (trails + newAdditions).sortedBy { it.distanceFromUserMiles }
                    usedFallback = true
                }
            }
        }
        return FetchedTrailsOutcome(
            trails = trails,
            hasFullGeometry = hasFullGeom,
            usedSingletrackFallback = usedFallback
        )
    }

    private fun findFreshCachedScanNear(lat: Double, lon: Double): TrailScanResult? {
        val now = System.currentTimeMillis()
        var bestEntry: TrailRepositoryCaches.CachedScanEntry? = null
        var bestDist = Double.MAX_VALUE
        synchronized(caches.scanMemoryCache) {
            for (entry in caches.scanMemoryCache.values) {
                if (now - entry.timestampMillis > SCAN_CACHE_TTL_MS) continue
                val d = GeoUtils.haversineMiles(lat, lon, entry.lat, entry.lon)
                if (d <= SCAN_CACHE_MATCH_RADIUS_MILES && d < bestDist) {
                    bestDist = d
                    bestEntry = entry
                }
            }
        }
        val matched = bestEntry ?: return null
        return recomputeDistancesIfNeeded(matched.result, matched.lat, matched.lon, lat, lon)
    }

    private fun recomputeDistancesIfNeeded(
        scanResult: TrailScanResult,
        originLat: Double,
        originLon: Double,
        targetLat: Double,
        targetLon: Double
    ): TrailScanResult {
        if (GeoUtils.haversineMiles(originLat, originLon, targetLat, targetLon) < 0.05) {
            return scanResult
        }
        val adjustedTrails = scanResult.trails.map { trail ->
            val dist = GeoUtils.haversineMiles(targetLat, targetLon, trail.centerLat, trail.centerLon)
            val bearing = GeoUtils.bearingDegrees(targetLat, targetLon, trail.centerLat, trail.centerLon)
            trail.copy(
                distanceFromUserMiles = dist,
                bearingDegrees = bearing,
                bearingCardinal = GeoUtils.cardinalDirection(bearing)
            )
        }.sortedBy { it.distanceFromUserMiles }
        return scanResult.copy(trails = adjustedTrails)
    }

    private fun findInFlightScanNear(lat: Double, lon: Double): TrailRepositoryCaches.InFlightScan? {
        for (inFlight in caches.inFlightScans.values) {
            if (GeoUtils.haversineMiles(lat, lon, inFlight.lat, inFlight.lon) <= SCAN_CACHE_MATCH_RADIUS_MILES) {
                return inFlight
            }
        }
        return null
    }

    internal companion object {
        private val sharedCaches = TrailRepositoryCaches()
        private const val SCAN_CACHE_TTL_MS = 5 * 60_000L
        private const val SCAN_CACHE_MATCH_RADIUS_MILES = 1.25
        private const val MIN_PRIMARY_TRAIL_THRESHOLD = 5
        private const val DEFAULT_SCAN_BUDGET_MS = 18_000L
        private const val MIN_FALLBACK_BUDGET_MS = 1_800L

        internal fun parseCoordinateQuery(query: String): LocationPlace? =
            PlaceGeocoderHelper.parseCoordinateQuery(query)
    }
}
