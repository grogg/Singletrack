package com.example

import com.example.data.local.CachedTrailEntity
import com.example.data.local.OfflineRegionEntity
import com.example.data.local.OfflineTrailDao
import com.example.data.local.RideEntity
import com.example.data.remote.NominatimPlaceDto
import com.example.data.remote.NominatimReverseDto
import com.example.data.remote.NominatimService
import com.example.data.remote.OverpassCenter
import com.example.data.remote.OverpassClient
import com.example.data.remote.OverpassElement
import com.example.data.remote.OverpassMirrorTracker
import com.example.data.remote.OverpassResponse
import com.example.data.remote.OverpassService
import com.example.data.remote.PhotonFeature
import com.example.data.remote.PhotonGeometry
import com.example.data.remote.PhotonProperties
import com.example.data.remote.PhotonResponse
import com.example.data.remote.PhotonService
import com.example.data.repository.OverpassQueryBuilder
import com.example.data.repository.TrailRepository
import com.example.data.repository.TrailRepositoryCaches
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class TrailQueryOptimizationTest {

    @Test
    fun overpassQueryBuilder_splitsRelationCentersAndFiltersPavedWays() {
        val geomQuery = OverpassQueryBuilder.buildPrimaryMtbQuery(
            lat = 38.5733,
            lon = -109.5498,
            includeGeometry = true
        )
        assertTrue(geomQuery.contains("out geom qt;"))
        assertTrue(geomQuery.contains("relation[\"route\"=\"mtb\"];\nout tags center qt;"))
        assertTrue(geomQuery.contains("asphalt|paved|concrete"))

        val centerQuery = OverpassQueryBuilder.buildPrimaryMtbQuery(
            lat = 38.5733,
            lon = -109.5498,
            includeGeometry = false
        )
        assertFalse(centerQuery.contains("out geom qt;"))
        assertTrue(centerQuery.contains("out tags center qt;"))
    }

    @Test
    fun mirrorTracker_deprioritizesSlowAndTimedOutMirrorsAndRecovers() {
        var nowMs = 1_000_000L
        val tracker = OverpassMirrorTracker(nowProvider = { nowMs })
        val endpoints = listOf(
            "https://mirror-a.example/api",
            "https://mirror-b.example/api",
            "https://mirror-c.example/api"
        )

        tracker.recordSuccess(endpoints[0], latencyMs = 1_800L)
        tracker.recordSuccess(endpoints[1], latencyMs = 350L)
        tracker.recordFailure(endpoints[2], SocketTimeoutException("Read timed out"))

        val ordered = tracker.orderEndpoints(endpoints)
        assertEquals(endpoints[1], ordered[0])
        assertEquals(endpoints[0], ordered[1])
        assertEquals(endpoints[2], ordered[2])
        assertTrue(tracker.isInCooldown(endpoints[2]))

        // After 90s timeout cooldown expires, mirror-c is eligible again
        nowMs += 95_000L
        assertFalse(tracker.isInCooldown(endpoints[2]))
    }

    @Test
    fun trailRepository_downgradesImmediatelyToFastCenterQueryAndCoalescesNearbyScans() = runBlocking {
        val recordedQueries = CopyOnWriteArrayList<String>()
        val callCount = AtomicInteger(0)
        val fakeOverpass = object : OverpassService {
            override suspend fun query(url: String, query: String): OverpassResponse {
                recordedQueries.add(query)
                callCount.incrementAndGet()
                if (query.contains("out geom qt;")) {
                    throw SocketTimeoutException("Overpass out geom timed out")
                }
                val elements = (1L..6L).map { id ->
                    OverpassElement(
                        type = "way",
                        id = id,
                        center = OverpassCenter(38.5733 + id * 0.002, -109.5498),
                        tags = mapOf("name" to "Fast Trail $id", "mtb:scale" to "1")
                    )
                }
                return OverpassResponse(elements = elements)
            }
        }

        val repo = TrailRepository(
            offlineTrailDao = FakeOfflineTrailDao(),
            overpassService = fakeOverpass,
            photonService = emptyPhotonService(),
            nominatimService = emptyNominatimService(),
            mirrorTracker = OverpassMirrorTracker(),
            caches = TrailRepositoryCaches()
        )

        // Concurrent requests for the same coordinates coalesce onto a single network scan
        val (resA, resB) = listOf(
            async { repo.fetchTrailsNear(38.5733, -109.5498, timeoutBudgetMs = 8_000L) },
            async { repo.fetchTrailsNear(38.5733, -109.5498, timeoutBudgetMs = 8_000L) }
        ).awaitAll().let { it[0] to it[1] }

        assertTrue(resA.isSuccess)
        assertTrue(resB.isSuccess)
        assertEquals(6, resA.getOrThrow().trails.size)
        assertEquals(6, resB.getOrThrow().trails.size)

        // Verify Tier 2 downgraded straight to `out tags center qt;` without repeating `out geom`
        val geomAttempts = recordedQueries.count { it.contains("out geom qt;") }
        val centerAttempts = recordedQueries.count { !it.contains("out geom qt;") }
        assertTrue("Expected fast downgrade to center-only query", centerAttempts >= 1)
        assertTrue("Expected at most 1 geom attempt batch before downgrading", geomAttempts <= 3)

        // Nearby query (~0.3 miles away) hits spatial proximity cache without touching Overpass
        val callsBefore = callCount.get()
        val drifted = repo.fetchTrailsNear(38.5760, -109.5460, timeoutBudgetMs = 8_000L)
        assertTrue(drifted.isSuccess)
        assertEquals(6, drifted.getOrThrow().trails.size)
        assertEquals(callsBefore, callCount.get())
    }

    @Test
    fun trailRepository_searchPlacesDoesNotStallOnSlowNominatimWhenPhotonSucceeds() = runBlocking {
        val fastPhoton = object : PhotonService {
            override suspend fun searchPlaces(query: String, limit: Int, lang: String): PhotonResponse {
                return PhotonResponse(
                    features = listOf(
                        PhotonFeature(
                            geometry = PhotonGeometry(listOf(-109.5498, 38.5733)),
                            properties = PhotonProperties(name = "Moab", state = "Utah")
                        )
                    )
                )
            }
        }
        val slowNominatim = object : NominatimService {
            override suspend fun searchPlaces(
                query: String,
                format: String,
                addressDetails: Int,
                limit: Int
            ): List<NominatimPlaceDto> {
                delay(4_500L)
                return listOf(NominatimPlaceDto("Moab, Utah", "38.5733", "-109.5498"))
            }

            override suspend fun reverseGeocode(
                lat: Double,
                lon: Double,
                format: String,
                zoom: Int
            ): NominatimReverseDto = NominatimReverseDto()
        }

        val repo = TrailRepository(
            offlineTrailDao = FakeOfflineTrailDao(),
            overpassService = failingOverpassService(),
            photonService = fastPhoton,
            nominatimService = slowNominatim,
            mirrorTracker = OverpassMirrorTracker(),
            caches = TrailRepositoryCaches()
        )

        val start = System.currentTimeMillis()
        val result = repo.searchPlaces("Moab")
        val elapsedMs = System.currentTimeMillis() - start

        assertTrue(result.isSuccess)
        assertEquals(1, result.getOrThrow().size)
        assertEquals("Moab, Utah", result.getOrThrow().first().name)
        assertTrue("Place search should not wait 4.5s on slow Nominatim (took ${elapsedMs}ms)", elapsedMs < 1_500L)
    }

    @Test
    fun overpassEndpoints_naAndEuPrioritizeRegionalMirrorsBeforeTaiwan() {
        val naEndpoints = OverpassClient.endpointsForLocation(38.5733, -109.5498)
        val naDreselIdx = naEndpoints.indexOf("https://ovp.dresel.systems/api-na/interpreter")
        val taiwanIdx = naEndpoints.indexOf("https://overpass.nchc.org.tw/api/interpreter")
        assertTrue(naDreselIdx in 0 until taiwanIdx)

        val euEndpoints = OverpassClient.endpointsForLocation(47.2, 11.4)
        val euDreselIdx = euEndpoints.indexOf("https://ovp.dresel.systems/api/interpreter")
        val euTaiwanIdx = euEndpoints.indexOf("https://overpass.nchc.org.tw/api/interpreter")
        assertTrue(euDreselIdx in 0 until euTaiwanIdx)
    }

    @Test
    fun trailRepository_downgradesOnRealTier1TimeoutAndCompletesWithinBudget() = runBlocking {
        val hangingGeomOverpass = object : OverpassService {
            override suspend fun query(url: String, query: String): OverpassResponse {
                if (query.contains("out geom qt;")) {
                    delay(12_000L)
                    return OverpassResponse()
                }
                val elements = (1L..5L).map { id ->
                    OverpassElement(
                        type = "way",
                        id = id,
                        center = OverpassCenter(38.5733 + id * 0.002, -109.5498),
                        tags = mapOf("name" to "Timed Fallback Trail $id", "mtb:scale" to "2")
                    )
                }
                return OverpassResponse(elements = elements)
            }
        }

        val repo = TrailRepository(
            offlineTrailDao = FakeOfflineTrailDao(),
            overpassService = hangingGeomOverpass,
            photonService = emptyPhotonService(),
            nominatimService = emptyNominatimService(),
            mirrorTracker = OverpassMirrorTracker(),
            caches = TrailRepositoryCaches()
        )

        val result = repo.fetchTrailsNear(38.5733, -109.5498, timeoutBudgetMs = 4_800L)
        assertTrue("Expected timeout downgrade to succeed, got $result", result.isSuccess)
        assertEquals(5, result.getOrThrow().trails.size)
    }

    @Test
    fun overpassQueryBuilder_fallbackQueryIncludesUnpavedPathsBridlewaysAndCycleways() {
        val fallback = OverpassQueryBuilder.buildSingletrackFallbackQuery(
            lat = 40.0150,
            lon = -105.2705,
            includeGeometry = false
        )
        assertTrue(fallback.contains("out tags center qt;"))
        assertTrue(fallback.contains("\"highway\"=\"path\""))
        assertTrue(fallback.contains("\"highway\"=\"track\""))
        assertTrue(fallback.contains("\"highway\"=\"bridleway\""))
        assertTrue(fallback.contains("\"highway\"=\"cycleway\""))
        assertTrue(fallback.contains("\"highway\"=\"footway\""))
    }

    @Test
    fun trailRepository_downgradesFallbackGeometryToCenterQueryInsteadOfReturningEmpty() = runBlocking {
        val fallbackOverpass = object : OverpassService {
            override suspend fun query(url: String, query: String): OverpassResponse {
                if (query.contains("out geom qt;") && query.contains("\"highway\"=\"track\"")) {
                    throw SocketTimeoutException("Fallback geom timed out")
                }
                if (query.contains("\"highway\"=\"track\"")) {
                    return OverpassResponse(
                        elements = listOf(
                            OverpassElement(
                                type = "way",
                                id = 901L,
                                center = OverpassCenter(40.020, -105.280),
                                tags = mapOf(
                                    "name" to "Marshall Mesa Fire Road",
                                    "highway" to "track",
                                    "surface" to "dirt"
                                )
                            ),
                            OverpassElement(
                                type = "way",
                                id = 902L,
                                center = OverpassCenter(40.024, -105.285),
                                tags = mapOf(
                                    "name" to "Coal Creek Trail",
                                    "highway" to "cycleway",
                                    "surface" to "gravel"
                                )
                            )
                        )
                    )
                }
                // Primary MTB returns empty so singletrack fallback triggers
                return OverpassResponse(elements = emptyList())
            }
        }

        val repo = TrailRepository(
            offlineTrailDao = FakeOfflineTrailDao(),
            overpassService = fallbackOverpass,
            photonService = emptyPhotonService(),
            nominatimService = emptyNominatimService(),
            mirrorTracker = OverpassMirrorTracker(),
            caches = TrailRepositoryCaches()
        )

        val result = repo.fetchTrailsNear(40.0150, -105.2705, timeoutBudgetMs = 12_000L)
        assertTrue(result.isSuccess)
        val scan = result.getOrThrow()
        assertTrue(scan.usedSingletrackFallback)
        assertEquals(2, scan.trails.size)
        assertTrue(scan.trails.any { it.name == "Marshall Mesa Fire Road" })
        assertTrue(scan.trails.any { it.name == "Coal Creek Trail" })
    }

    private fun failingOverpassService() = object : OverpassService {
        override suspend fun query(url: String, query: String): OverpassResponse {
            throw IOException("Network unavailable")
        }
    }

    private fun emptyPhotonService() = object : PhotonService {
        override suspend fun searchPlaces(query: String, limit: Int, lang: String) = PhotonResponse()
    }

    private fun emptyNominatimService() = object : NominatimService {
        override suspend fun searchPlaces(query: String, format: String, addressDetails: Int, limit: Int) =
            emptyList<NominatimPlaceDto>()

        override suspend fun reverseGeocode(lat: Double, lon: Double, format: String, zoom: Int) =
            NominatimReverseDto()
    }

    private class FakeOfflineTrailDao : OfflineTrailDao {
        override fun observeRegions(): Flow<List<OfflineRegionEntity>> = flowOf(emptyList())
        override suspend fun getAllRegionsOnce(): List<OfflineRegionEntity> = emptyList()
        override suspend fun getTrailsForRegion(regionId: String): List<CachedTrailEntity> = emptyList()
        override suspend fun findCachedTrailByKey(osmKey: String): CachedTrailEntity? = null
        override suspend fun getCachedTrailsInBounds(
            minLat: Double,
            maxLat: Double,
            minLon: Double,
            maxLon: Double
        ): List<CachedTrailEntity> = emptyList()
        override suspend fun updateCachedTrailElevation(osmKey: String, gainFeet: Int?, profileEncoded: String) = Unit
        override suspend fun insertRegion(region: OfflineRegionEntity) = Unit
        override suspend fun insertTrails(trails: List<CachedTrailEntity>) = Unit
        override suspend fun deleteTrailsForRegion(regionId: String) = Unit
        override suspend fun deleteRegionById(regionId: String) = Unit
        override fun observeRides(): Flow<List<RideEntity>> = flowOf(emptyList())
        override suspend fun getAllRideIds(): List<String> = emptyList()
        override suspend fun insertRide(ride: RideEntity) = Unit
        override suspend fun markRideSynced(rideId: String, sessionId: String?) = Unit
        override suspend fun setRideArchived(rideId: String, archived: Boolean) = Unit
        override suspend fun deleteRideById(rideId: String) = Unit
    }
}
