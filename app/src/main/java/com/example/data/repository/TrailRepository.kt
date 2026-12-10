package com.example.data.repository

import com.example.data.local.CachedTrailEntity
import com.example.data.local.GeometrySerializer
import com.example.data.local.OfflineRegionEntity
import com.example.data.local.OfflineTrailDao
import com.example.data.remote.ElevationClient
import com.example.data.remote.NominatimClient
import com.example.data.remote.NominatimPlaceDto
import com.example.data.remote.NominatimService
import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassElement
import com.example.data.remote.OverpassMirrorTracker
import com.example.data.remote.OverpassResponse
import com.example.data.remote.OverpassService
import com.example.data.remote.PhotonClient
import com.example.data.remote.PhotonFeature
import com.example.data.remote.PhotonService
import com.example.domain.model.GeoPoint
import com.example.domain.model.LocationPlace
import com.example.domain.model.OfflineRegion
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.domain.model.TrailElevationProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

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

class TrailRepository(
    private val offlineTrailDao: OfflineTrailDao,
    private val overpassService: OverpassService = OverpassClient.service,
    private val photonService: PhotonService = PhotonClient.service,
    private val nominatimService: NominatimService = NominatimClient.service,
    private val mirrorTracker: OverpassMirrorTracker = OverpassClient.mirrorTracker,
    private val caches: TrailRepositoryCaches = sharedCaches
) {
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
            val deadlineMs = System.currentTimeMillis() + timeoutBudgetMs.coerceAtLeast(3_000L)
            val (primaryElements, hasFullGeom) = fetchMtbElementsWithFallback(lat, lon, deadlineMs)
            var trails = GeoUtils.parseAndGroupElements(primaryElements, lat, lon)
            var usedFallback = false

            val remainingMs = deadlineMs - System.currentTimeMillis()
            if (trails.size < MIN_PRIMARY_TRAIL_THRESHOLD && remainingMs >= MIN_FALLBACK_BUDGET_MS) {
                val fallbackElements = fetchSingletrackFallbackElements(
                    lat = lat,
                    lon = lon,
                    preferGeometry = hasFullGeom,
                    remainingMs = remainingMs
                )
                val fallbackTrails = GeoUtils.parseAndGroupElements(fallbackElements, lat, lon)
                if (fallbackTrails.isNotEmpty()) {
                    val existingKeys = trails.mapTo(HashSet()) { it.osmKey }
                    val newAdditions = fallbackTrails.filter { it.osmKey !in existingKeys }
                    if (newAdditions.isNotEmpty()) {
                        trails = (trails + newAdditions).sortedBy { it.distanceFromUserMiles }
                        usedFallback = true
                    }
                }
            }

            val scanResult = TrailScanResult(
                trails = trails,
                isFromOfflineCache = false,
                offlineRegionName = null,
                usedSingletrackFallback = usedFallback
            )
            if (trails.isNotEmpty()) {
                caches.scanMemoryCache[cacheKey] = TrailRepositoryCaches.CachedScanEntry(
                    lat = lat,
                    lon = lon,
                    result = scanResult,
                    timestampMillis = System.currentTimeMillis()
                )
            }
            Result.success(scanResult)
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
        }

        if (registeredOwner && myInFlight != null) {
            myDeferred.complete(result)
            caches.inFlightScans.remove(cacheKey, myInFlight)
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
            val response = withTimeout(9_000L) {
                executeOverpassWithFallback(query)
            }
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
            var trails: List<Trail>
            if (cachedWithGeometry != null) {
                hasFullGeometry = true
                trails = cachedWithGeometry.map { it.copy(isOfflineCached = true) }
            } else {
                val deadlineMs = System.currentTimeMillis() + DEFAULT_SCAN_BUDGET_MS
                val (elements, fetchedFullGeom) = fetchMtbElementsWithFallback(centerLat, centerLon, deadlineMs)
                hasFullGeometry = fetchedFullGeom
                trails = GeoUtils.parseAndGroupElements(
                    elements = elements,
                    originLat = centerLat,
                    originLon = centerLon,
                    isOfflineCached = true
                )

                val remainingMs = deadlineMs - System.currentTimeMillis()
                if (trails.size < MIN_PRIMARY_TRAIL_THRESHOLD && remainingMs >= MIN_FALLBACK_BUDGET_MS) {
                    val fallbackElements = fetchSingletrackFallbackElements(
                        centerLat,
                        centerLon,
                        preferGeometry = hasFullGeometry,
                        remainingMs = remainingMs
                    )
                    val fallbackTrails = GeoUtils.parseAndGroupElements(
                        elements = fallbackElements,
                        originLat = centerLat,
                        originLon = centerLon,
                        isOfflineCached = true
                    )
                    if (fallbackTrails.isNotEmpty()) {
                        val existingKeys = trails.mapTo(HashSet()) { it.osmKey }
                        trails = (trails + fallbackTrails.filter { it.osmKey !in existingKeys })
                            .sortedBy { it.distanceFromUserMiles }
                    }
                }
            }
            val entities = trails.map { trail ->
                val segmentsToSave = if (trail.routeSegments.isNotEmpty()) {
                    trail.routeSegments
                } else if (trail.geometry.size >= 2) {
                    listOf(trail.geometry)
                } else {
                    emptyList()
                }
                val encodedGeom = GeometrySerializer.encodeSegments(segmentsToSave)
                val cachedProfile = caches.elevationMemoryCache[trail.osmKey] ?: trail.elevationProfile
                CachedTrailEntity(
                    regionId = regionId,
                    osmKey = trail.osmKey,
                    osmType = trail.osmType,
                    osmId = trail.osmId,
                    name = trail.name,
                    difficultyName = trail.difficulty.name,
                    rawDifficultyTag = trail.rawDifficultyTag,
                    surface = trail.surface,
                    centerLat = trail.centerLat,
                    centerLon = trail.centerLon,
                    lengthMiles = trail.lengthMiles,
                    operatorName = trail.operatorName,
                    networkName = trail.networkName,
                    description = trail.description,
                    oneway = trail.oneway,
                    uphillScale = trail.uphillScale,
                    isDesignatedMtb = trail.isDesignatedMtb,
                    geometryEncoded = encodedGeom,
                    elevationGainFeet = cachedProfile?.elevationGainFeet ?: trail.elevationGainFeet,
                    elevationProfileEncoded = cachedProfile?.let { GeometrySerializer.encodeElevationProfile(it) } ?: ""
                )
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
        val entities = offlineTrailDao.getTrailsForRegion(regionId)
        entities.map { entity ->
            val dist = GeoUtils.haversineMiles(referenceLat, referenceLon, entity.centerLat, entity.centerLon)
            val bearing = GeoUtils.bearingDegrees(referenceLat, referenceLon, entity.centerLat, entity.centerLon)
            val difficulty = TrailDifficulty.entries.firstOrNull { it.name == entity.difficultyName }
                ?: TrailDifficulty.UNRATED
            val segments = GeometrySerializer.decodeSegments(entity.geometryEncoded)
            val decodedProfile = GeometrySerializer.decodeElevationProfile(entity.elevationProfileEncoded)
            Trail(
                osmKey = entity.osmKey,
                osmType = entity.osmType,
                osmId = entity.osmId,
                name = entity.name,
                difficulty = difficulty,
                rawDifficultyTag = entity.rawDifficultyTag,
                surface = entity.surface,
                centerLat = entity.centerLat,
                centerLon = entity.centerLon,
                distanceFromUserMiles = dist,
                bearingDegrees = bearing,
                bearingCardinal = GeoUtils.cardinalDirection(bearing),
                lengthMiles = entity.lengthMiles,
                operatorName = entity.operatorName,
                networkName = entity.networkName,
                description = entity.description,
                oneway = entity.oneway,
                uphillScale = entity.uphillScale,
                isDesignatedMtb = entity.isDesignatedMtb,
                geometry = segments.flatten(),
                routeSegments = segments,
                isOfflineCached = true,
                elevationGainFeet = decodedProfile?.elevationGainFeet ?: entity.elevationGainFeet,
                elevationProfile = decodedProfile
            )
        }.sortedBy { it.distanceFromUserMiles }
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
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return@withContext Result.success(emptyList())

        val offlineMatches = runCatching {
            offlineTrailDao.getAllRegionsOnce()
                .filter { it.name.contains(trimmed, ignoreCase = true) }
                .map { LocationPlace(name = "${it.name} (Offline)", lat = it.centerLat, lon = it.centerLon) }
        }.getOrElse { emptyList() }

        parseCoordinateQuery(trimmed)?.let { coordPlace ->
            val combined = deduplicatePlaces(listOf(coordPlace) + offlineMatches).take(MAX_PLACE_RESULTS)
            return@withContext Result.success(combined)
        }

        val cacheKey = trimmed.lowercase(Locale.US)
        val cached = caches.placeSearchCache[cacheKey]
        if (cached != null && (System.currentTimeMillis() - cached.timestampMillis) <= PLACE_CACHE_TTL_MS) {
            val combined = deduplicatePlaces(offlineMatches + cached.places).take(MAX_PLACE_RESULTS)
            return@withContext Result.success(combined)
        }

        try {
            val (photonResult, nominatimResult) = coroutineScope {
                val photonDeferred = async {
                    try {
                        Result.success(
                            photonService.searchPlaces(query = trimmed).features.mapNotNull(::mapPhotonFeature)
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
                val nominatimDeferred = async {
                    try {
                        Result.success(
                            nominatimService.searchPlaces(query = trimmed).mapNotNull(::mapNominatimDto)
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }

                // Wait for primary fast geocoder (Photon) first; only grant Nominatim a brief merge window
                // if Photon already succeeded so rate-limited Nominatim never stalls place search.
                val photonOutcome = photonDeferred.await()
                val photonHasResults = photonOutcome.getOrNull()?.isNotEmpty() == true
                val nominatimOutcome = if (photonHasResults) {
                    val quickMerged = withTimeoutOrNull(NOMINATIM_MERGE_GRACE_MS) {
                        nominatimDeferred.await()
                    }
                    if (quickMerged == null) {
                        nominatimDeferred.cancel()
                        Result.success(emptyList())
                    } else {
                        quickMerged
                    }
                } else {
                    nominatimDeferred.await()
                }
                photonOutcome to nominatimOutcome
            }

            val photonPlaces = photonResult.getOrElse { emptyList() }
            val nominatimPlaces = nominatimResult.getOrElse { emptyList() }
            val remotePlaces = deduplicatePlaces(photonPlaces + nominatimPlaces)

            if (photonResult.isFailure && nominatimPlaces.isEmpty() && offlineMatches.isEmpty()) {
                return@withContext Result.failure(
                    photonResult.exceptionOrNull()
                        ?: nominatimResult.exceptionOrNull()
                        ?: IllegalStateException("Location search failed")
                )
            }

            if (remotePlaces.isNotEmpty()) {
                caches.placeSearchCache[cacheKey] = TrailRepositoryCaches.CachedPlaceEntry(
                    places = remotePlaces,
                    timestampMillis = System.currentTimeMillis()
                )
            }

            val combined = deduplicatePlaces(offlineMatches + remotePlaces).take(MAX_PLACE_RESULTS)
            Result.success(combined)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (offlineMatches.isNotEmpty()) {
                Result.success(offlineMatches.take(MAX_PLACE_RESULTS))
            } else {
                Result.failure(e)
            }
        }
    }

    fun buildRegionId(lat: Double, lon: Double): String {
        return String.format(Locale.US, "region_%.2f_%.2f", lat, lon)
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

    /**
     * Adaptive 3-tier ladder bounded by [deadlineMillis]:
     * 1) Full way-geometry + relation-center query (fails fast if area is overloaded).
     * 2) Immediate downgrade to ultra-fast tags+center query across 20 miles (`out tags center qt;`),
     *    skipping redundant full-geometry retries that would stall again.
     * 3) Minimal core MTB tags+center fallback.
     */
    private suspend fun fetchMtbElementsWithFallback(
        lat: Double,
        lon: Double,
        deadlineMillis: Long
    ): Pair<List<OverpassElement>, Boolean> {
        val endpoints = OverpassClient.endpointsForLocation(lat, lon)
        val totalRemaining = (deadlineMillis - System.currentTimeMillis()).coerceAtLeast(2_500L)
        val tier1Timeout = (totalRemaining * 0.62).toLong().coerceIn(3_200L, 9_500L)

        val attempts = listOf(
            Triple(OverpassQueryBuilder.buildPrimaryMtbQuery(lat, lon, includeGeometry = true), true, tier1Timeout),
            Triple(OverpassQueryBuilder.buildPrimaryMtbQuery(lat, lon, includeGeometry = false), false, Long.MAX_VALUE),
            Triple(OverpassQueryBuilder.buildCoreMtbQuery(lat, lon, includeGeometry = false), false, Long.MAX_VALUE)
        )

        var lastError: Exception? = null
        for ((index, spec) in attempts.withIndex()) {
            val (query, hasGeom, maxAttemptMs) = spec
            val remaining = (deadlineMillis - System.currentTimeMillis())
            if (index > 0 && remaining <= 750L) break
            val budget = if (index == 0) {
                minOf(maxAttemptMs, remaining.coerceAtLeast(2_500L))
            } else {
                remaining.coerceAtLeast(1_500L)
            }
            try {
                val response = withTimeout(budget) {
                    executeOverpassWithFallback(query, endpoints)
                }
                return response.elements to hasGeom
            } catch (ce: CancellationException) {
                // Only abort all tiers if our parent coroutine was cancelled, not on withTimeout
                if (ce.javaClass.simpleName != "TimeoutCancellationException") {
                    throw ce
                }
                lastError = IOException("Overpass query timed out after ${budget}ms", ce)
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("Overpass query failed")
    }

    private suspend fun fetchSingletrackFallbackElements(
        lat: Double,
        lon: Double,
        preferGeometry: Boolean,
        remainingMs: Long
    ): List<OverpassElement> {
        val endpoints = OverpassClient.endpointsForLocation(lat, lon)
        val query = OverpassQueryBuilder.buildSingletrackFallbackQuery(
            lat = lat,
            lon = lon,
            radiusMiles = 12.0,
            includeGeometry = preferGeometry
        )
        return try {
            withTimeout(remainingMs.coerceIn(2_000L, 6_000L)) {
                executeOverpassWithFallback(query, endpoints).elements
            }
        } catch (ce: CancellationException) {
            if (ce.javaClass.simpleName != "TimeoutCancellationException") throw ce
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun executeOverpassWithFallback(
        query: String,
        baseEndpoints: List<String> = OverpassClient.ENDPOINTS
    ): OverpassResponse = coroutineScope {
        val endpoints = mirrorTracker.orderEndpoints(baseEndpoints).take(MAX_MIRRORS_PER_QUERY)
        val resultsChannel = Channel<Pair<String, Result<OverpassResponse>>>(endpoints.size)
        val wakeSignal = Channel<Unit>(endpoints.size)
        val completedOrFailed = AtomicInteger(0)

        endpoints.forEachIndexed { index, endpoint ->
            launch {
                if (index > 0) {
                    val delayMs = index * HEDGE_STAGGER_MS
                    val deadline = System.currentTimeMillis() + delayMs
                    while (completedOrFailed.get() < index) {
                        val remaining = deadline - System.currentTimeMillis()
                        if (remaining <= 0L) break
                        withTimeoutOrNull(remaining) {
                            wakeSignal.receive()
                        }
                    }
                }
                val startMs = System.currentTimeMillis()
                val attempt = try {
                    val response = overpassService.query(url = endpoint, query = query)
                    if (response.hasRuntimeError()) {
                        throw IOException("Overpass runtime error: ${response.remark}")
                    }
                    mirrorTracker.recordSuccess(endpoint, System.currentTimeMillis() - startMs)
                    if (response.elements.isEmpty()) {
                        completedOrFailed.incrementAndGet()
                        wakeSignal.trySend(Unit)
                    }
                    Result.success(response)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    mirrorTracker.recordFailure(endpoint, e)
                    completedOrFailed.incrementAndGet()
                    wakeSignal.trySend(Unit)
                    Result.failure(e)
                }
                resultsChannel.trySend(endpoint to attempt)
            }
        }

        var lastError: Throwable? = null
        var firstEmptyResponse: OverpassResponse? = null
        var remainingOutcomes = endpoints.size

        while (remainingOutcomes > 0) {
            val received = if (firstEmptyResponse == null) {
                resultsChannel.receive()
            } else {
                withTimeoutOrNull(EMPTY_VERIFY_WAIT_MS) { resultsChannel.receive() }
            }
            if (received == null) break
            remainingOutcomes--

            val (_, outcome) = received
            outcome.onSuccess { response ->
                if (response.elements.isNotEmpty()) {
                    coroutineContext.cancelChildren()
                    return@coroutineScope response
                } else if (firstEmptyResponse == null) {
                    firstEmptyResponse = response
                }
            }.onFailure { err ->
                lastError = err
            }
        }

        if (firstEmptyResponse != null) {
            coroutineContext.cancelChildren()
            return@coroutineScope firstEmptyResponse
        }
        throw (lastError as? Exception) ?: IllegalStateException("Overpass query failed")
    }

    private fun mapPhotonFeature(feature: PhotonFeature): LocationPlace? {
        val coords = feature.geometry?.coordinates ?: return null
        if (coords.size < 2) return null
        val lon = coords[0]
        val lat = coords[1]
        if (!lat.isFinite() || !lon.isFinite()) return null
        val props = feature.properties ?: return null
        val parts = listOfNotNull(
            props.name?.takeIf { it.isNotBlank() },
            props.city?.takeIf { it.isNotBlank() },
            props.county?.takeIf { it.isNotBlank() }?.takeIf { props.city.isNullOrBlank() && props.name != it },
            props.state?.takeIf { it.isNotBlank() } ?: props.country?.takeIf { it.isNotBlank() }
        ).distinct()
        val label = parts.take(3).joinToString(", ").ifBlank {
            String.format(Locale.US, "%.3f°, %.3f°", lat, lon)
        }
        return LocationPlace(name = label, lat = lat, lon = lon, isCurrentGps = false)
    }

    private fun mapNominatimDto(dto: NominatimPlaceDto): LocationPlace? {
        val lat = dto.lat.toDoubleOrNull() ?: return null
        val lon = dto.lon.toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite()) return null
        val address = dto.address
        val cleanName = if (!address.isNullOrEmpty()) {
            val primary = address["tourism"]
                ?: address["leisure"]
                ?: address["park"]
                ?: address["natural"]
                ?: address["city"]
                ?: address["town"]
                ?: address["village"]
                ?: address["hamlet"]
                ?: address["county"]
            val locality = address["city"] ?: address["town"] ?: address["village"]
            val region = address["state"] ?: address["country"]
            listOfNotNull(
                primary?.takeIf { it.isNotBlank() },
                locality?.takeIf { it.isNotBlank() && it != primary },
                region?.takeIf { it.isNotBlank() && it != primary }
            ).distinct().take(3).joinToString(", ")
        } else {
            ""
        }.ifBlank {
            dto.displayName
                .split(",")
                .take(2)
                .joinToString(", ") { it.trim() }
        }
        return LocationPlace(name = cleanName, lat = lat, lon = lon, isCurrentGps = false)
    }

    private fun deduplicatePlaces(places: List<LocationPlace>): List<LocationPlace> {
        val deduped = ArrayList<LocationPlace>(places.size)
        for (candidate in places) {
            val alreadyPresent = deduped.any { existing ->
                existing.name.equals(candidate.name, ignoreCase = true) ||
                    GeoUtils.haversineMiles(existing.lat, existing.lon, candidate.lat, candidate.lon) < 0.5
            }
            if (!alreadyPresent) {
                deduped.add(candidate)
            }
        }
        return deduped
    }

    private fun OfflineRegionEntity.toDomain(): OfflineRegion = OfflineRegion(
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

    internal companion object {
        private val sharedCaches = TrailRepositoryCaches()
        private const val SCAN_CACHE_TTL_MS = 5 * 60_000L
        private const val SCAN_CACHE_MATCH_RADIUS_MILES = 1.25
        private const val PLACE_CACHE_TTL_MS = 10 * 60_000L
        private const val MAX_PLACE_RESULTS = 10
        private const val NOMINATIM_MERGE_GRACE_MS = 350L
        private const val HEDGE_STAGGER_MS = 1_600L
        private const val EMPTY_VERIFY_WAIT_MS = 1_200L
        private const val MAX_MIRRORS_PER_QUERY = 3
        private const val MIN_PRIMARY_TRAIL_THRESHOLD = 5
        private const val DEFAULT_SCAN_BUDGET_MS = 15_000L
        private const val MIN_FALLBACK_BUDGET_MS = 2_200L

        private val COORDINATE_QUERY_REGEX = Regex(
            """^\s*(-?\d{1,2}(?:\.\d+)?)\s*[,;\s]\s*(-?\d{1,3}(?:\.\d+)?)\s*$"""
        )

        internal fun parseCoordinateQuery(query: String): LocationPlace? {
            val match = COORDINATE_QUERY_REGEX.matchEntire(query) ?: return null
            val lat = match.groupValues[1].toDoubleOrNull() ?: return null
            val lon = match.groupValues[2].toDoubleOrNull() ?: return null
            if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
            val label = String.format(Locale.US, "Coordinates (%.4f°, %.4f°)", lat, lon)
            return LocationPlace(name = label, lat = lat, lon = lon, isCurrentGps = false)
        }
    }
}
