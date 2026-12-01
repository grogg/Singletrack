package com.example.car

import android.content.Context
import com.example.data.local.AppPreferences
import com.example.data.local.SingletrackDatabase
import com.example.data.location.DeviceLocationResult
import com.example.data.location.LocationProvider
import com.example.data.location.RideNotificationSnapshot
import com.example.data.location.RideRecordingNotificationBus
import com.example.data.repository.RideRepository
import com.example.data.repository.TrailRepository
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.Trail
import kotlinx.coroutines.flow.first

sealed interface CarTrailFeed {
    data class Loaded(
        val originLabel: String,
        val originLat: Double,
        val originLon: Double,
        val trails: List<Trail>,
        val isFromOfflineCache: Boolean,
        val hasLiveLocation: Boolean
    ) : CarTrailFeed

    data object PermissionMissing : CarTrailFeed
    data object LocationUnavailable : CarTrailFeed
    data class Error(val message: String) : CarTrailFeed
}

interface CarTrailDataSource {
    suspend fun loadNearbyTrails(forceRefresh: Boolean): CarTrailFeed
    suspend fun loadOfflineRegions(): List<OfflineRegion>
    suspend fun loadOfflineRegionTrails(region: OfflineRegion): CarTrailFeed
    suspend fun loadRecentRides(): List<RecordedRide>
    fun currentMeasurementUnit(): MeasurementUnit
    fun activeRideSnapshot(): RideNotificationSnapshot?
}

class DefaultCarTrailDataSource(
    context: Context
) : CarTrailDataSource {
    private val appContext = context.applicationContext
    private val dao = SingletrackDatabase.getInstance(appContext).offlineTrailDao()
    private val trailRepository = TrailRepository(dao)
    private val rideRepository = RideRepository(dao)
    private val locationProvider = LocationProvider(appContext)
    private val preferences = AppPreferences(appContext)

    override suspend fun loadNearbyTrails(forceRefresh: Boolean): CarTrailFeed {
        return when (val locationResult = locationProvider.getCurrentLocation(resolveLabel = true)) {
            DeviceLocationResult.PermissionMissing -> {
                fallbackOfflineFeed(hasLiveLocation = false) ?: CarTrailFeed.PermissionMissing
            }
            DeviceLocationResult.Unavailable -> {
                fallbackOfflineFeed(hasLiveLocation = false) ?: CarTrailFeed.LocationUnavailable
            }
            is DeviceLocationResult.Success -> {
                val scanResult = trailRepository.fetchTrailsNear(
                    lat = locationResult.lat,
                    lon = locationResult.lon,
                    forceRefresh = forceRefresh
                )
                scanResult.fold(
                    onSuccess = { scan ->
                        CarTrailFeed.Loaded(
                            originLabel = scan.offlineRegionName ?: locationResult.label,
                            originLat = locationResult.lat,
                            originLon = locationResult.lon,
                            trails = scan.trails,
                            isFromOfflineCache = scan.isFromOfflineCache,
                            hasLiveLocation = true
                        )
                    },
                    onFailure = { err ->
                        fallbackOfflineFeed(
                            hasLiveLocation = true,
                            referenceLat = locationResult.lat,
                            referenceLon = locationResult.lon
                        ) ?: CarTrailFeed.Error(
                            err.localizedMessage ?: "Unable to load nearby MTB trails."
                        )
                    }
                )
            }
        }
    }

    override suspend fun loadOfflineRegions(): List<OfflineRegion> {
        return trailRepository.getOfflineRegionsOnce()
    }

    override suspend fun loadOfflineRegionTrails(region: OfflineRegion): CarTrailFeed {
        val locationResult = locationProvider.getCurrentLocation(resolveLabel = false)
        val (refLat, refLon, hasLiveGps) = when (locationResult) {
            is DeviceLocationResult.Success -> Triple(locationResult.lat, locationResult.lon, true)
            else -> Triple(region.centerLat, region.centerLon, false)
        }
        val trails = trailRepository.loadOfflineRegionTrails(
            regionId = region.id,
            referenceLat = refLat,
            referenceLon = refLon
        )
        return CarTrailFeed.Loaded(
            originLabel = region.name,
            originLat = region.centerLat,
            originLon = region.centerLon,
            trails = trails,
            isFromOfflineCache = true,
            hasLiveLocation = hasLiveGps
        )
    }

    override suspend fun loadRecentRides(): List<RecordedRide> {
        return rideRepository.observeRecordedRides().first()
    }

    override fun currentMeasurementUnit(): MeasurementUnit = preferences.measurementUnit

    override fun activeRideSnapshot(): RideNotificationSnapshot? {
        return RideRecordingNotificationBus.latestSnapshot
    }

    private suspend fun fallbackOfflineFeed(
        hasLiveLocation: Boolean,
        referenceLat: Double? = null,
        referenceLon: Double? = null
    ): CarTrailFeed.Loaded? {
        val regions = trailRepository.getOfflineRegionsOnce()
        if (regions.isEmpty()) return null
        val preferredId = preferences.defaultOfflineRegionId
        val selected = regions.firstOrNull { it.id == preferredId } ?: regions.first()
        val refLat = referenceLat ?: selected.centerLat
        val refLon = referenceLon ?: selected.centerLon
        val trails = trailRepository.loadOfflineRegionTrails(
            regionId = selected.id,
            referenceLat = refLat,
            referenceLon = refLon
        )
        return CarTrailFeed.Loaded(
            originLabel = "${selected.name} (Offline)",
            originLat = selected.centerLat,
            originLon = selected.centerLon,
            trails = trails,
            isFromOfflineCache = true,
            hasLiveLocation = hasLiveLocation
        )
    }
}
