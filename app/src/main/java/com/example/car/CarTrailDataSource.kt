package com.example.car

import android.content.Context
import android.location.Location
import androidx.car.app.CarContext
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.CarHardwareLocation
import androidx.car.app.hardware.info.CarSensors
import androidx.core.content.ContextCompat
import com.example.data.local.AppPreferences
import com.example.data.local.SingletrackDatabase
import com.example.data.location.DeviceLocationResult
import com.example.data.location.LocationProvider
import com.example.data.location.RideNotificationSnapshot
import com.example.data.location.RideRecordingNotificationBus
import com.example.data.repository.GeoUtils
import com.example.data.repository.RideRepository
import com.example.data.repository.TrailRepository
import com.example.domain.model.GeoPoint
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.Trail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

sealed interface CarTrailFeed {
    data class Loaded(
        val originLabel: String,
        val originLat: Double,
        val originLon: Double,
        val trails: List<Trail>,
        val isFromOfflineCache: Boolean,
        val hasLiveLocation: Boolean,
        val userLat: Double? = null,
        val userLon: Double? = null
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
    suspend fun loadTrailGeometry(trail: Trail): List<GeoPoint> = trail.geometry
    suspend fun getLastKnownUserLocation(): GeoPoint? = null
    suspend fun resolveUserLocation(): GeoPoint? = getLastKnownUserLocation()
    fun currentMeasurementUnit(): MeasurementUnit
    fun activeRideSnapshot(): RideNotificationSnapshot?
    fun hasLocationPermission(): Boolean
}

class DefaultCarTrailDataSource(
    context: Context
) : CarTrailDataSource {
    private val carContext: CarContext? = context as? CarContext
    private val appContext = context.applicationContext
    private val dao by lazy { SingletrackDatabase.getInstance(appContext).offlineTrailDao() }
    private val trailRepository by lazy { TrailRepository(dao) }
    private val rideRepository by lazy { RideRepository(dao) }
    private val locationProvider by lazy { LocationProvider(appContext) }
    private val preferences by lazy { AppPreferences(appContext) }

    override fun hasLocationPermission(): Boolean = locationProvider.hasLocationPermission()

    override suspend fun loadNearbyTrails(forceRefresh: Boolean): CarTrailFeed {
        val locationPermissionGranted = locationProvider.hasLocationPermission()

        if (!forceRefresh && preferences.loadOfflineMapsByDefault) {
            val cachedCoords = if (locationPermissionGranted) {
                locationProvider.getBestLastKnownLocation(resolveLabel = false, fusedTimeoutMs = 200L)
                    as? DeviceLocationResult.Success
            } else {
                null
            }
            val defaultOffline = fallbackOfflineFeed(
                hasLiveLocation = locationPermissionGranted,
                referenceLat = cachedCoords?.lat,
                referenceLon = cachedCoords?.lon
            )
            if (defaultOffline != null) {
                return defaultOffline
            }
        }

        return when (val locationResult = resolveCarLocation(resolveLabel = false, forceFreshFix = forceRefresh)) {
            DeviceLocationResult.PermissionMissing -> {
                fallbackOfflineFeed(hasLiveLocation = false) ?: CarTrailFeed.PermissionMissing
            }
            DeviceLocationResult.Unavailable -> {
                fallbackOfflineFeed(hasLiveLocation = locationPermissionGranted)
                    ?: CarTrailFeed.LocationUnavailable
            }
            is DeviceLocationResult.Success -> coroutineScope {
                val labelDeferred = async {
                    locationProvider.reverseGeocodeLabel(locationResult.lat, locationResult.lon)
                }
                val scanResult = withTimeoutOrNull(CAR_ONLINE_FETCH_TIMEOUT_MS) {
                    trailRepository.fetchTrailsNear(
                        lat = locationResult.lat,
                        lon = locationResult.lon,
                        forceRefresh = forceRefresh,
                        timeoutBudgetMs = CAR_SCAN_BUDGET_MS
                    )
                }

                if (scanResult == null) {
                    labelDeferred.cancel()
                    return@coroutineScope fallbackOfflineFeed(
                        hasLiveLocation = true,
                        referenceLat = locationResult.lat,
                        referenceLon = locationResult.lon
                    ) ?: CarTrailFeed.Error("Trail lookup timed out. Check connection or browse Offline Regions.")
                }

                val resolvedLabel = withTimeoutOrNull(250L) {
                    labelDeferred.await()
                } ?: locationResult.label
                labelDeferred.cancel()

                scanResult.fold(
                    onSuccess = { scan ->
                        if (scan.trails.isEmpty()) {
                            val nearbyOffline = fallbackOfflineFeed(
                                hasLiveLocation = true,
                                referenceLat = locationResult.lat,
                                referenceLon = locationResult.lon,
                                requireWithinRegionRadius = true
                            )
                            if (nearbyOffline != null && nearbyOffline.trails.isNotEmpty()) {
                                return@fold nearbyOffline
                            }
                        }
                        CarTrailFeed.Loaded(
                            originLabel = scan.offlineRegionName ?: resolvedLabel,
                            originLat = locationResult.lat,
                            originLon = locationResult.lon,
                            trails = scan.trails,
                            isFromOfflineCache = scan.isFromOfflineCache,
                            hasLiveLocation = true,
                            userLat = locationResult.lat,
                            userLon = locationResult.lon
                        )
                    },
                    onFailure = { err ->
                        fallbackOfflineFeed(
                            hasLiveLocation = true,
                            referenceLat = locationResult.lat,
                            referenceLon = locationResult.lon
                        ) ?: CarTrailFeed.Error(
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: "Unable to load nearby MTB trails."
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
        val locationPermissionGranted = locationProvider.hasLocationPermission()
        val cachedLocation = if (locationPermissionGranted) {
            locationProvider.getBestLastKnownLocation(resolveLabel = false, fusedTimeoutMs = 200L)
        } else {
            DeviceLocationResult.PermissionMissing
        }
        val (refLat, refLon) = when (cachedLocation) {
            is DeviceLocationResult.Success -> cachedLocation.lat to cachedLocation.lon
            else -> region.centerLat to region.centerLon
        }
        val trails = trailRepository.loadOfflineRegionTrails(
            regionId = region.id,
            referenceLat = refLat,
            referenceLon = refLon
        )
        val liveLocation = cachedLocation as? DeviceLocationResult.Success
        val userWithinRegion = liveLocation != null &&
            GeoUtils.haversineMiles(
                liveLocation.lat,
                liveLocation.lon,
                region.centerLat,
                region.centerLon
            ) <= region.radiusMiles.coerceAtLeast(1.0)
        return CarTrailFeed.Loaded(
            originLabel = region.name.ifBlank { "Offline Region" },
            originLat = region.centerLat,
            originLon = region.centerLon,
            trails = trails,
            isFromOfflineCache = true,
            hasLiveLocation = userWithinRegion,
            userLat = liveLocation?.lat,
            userLon = liveLocation?.lon
        )
    }

    override suspend fun loadRecentRides(): List<RecordedRide> {
        return rideRepository.observeRecordedRides().first()
    }

    override suspend fun loadTrailGeometry(trail: Trail): List<GeoPoint> {
        return trailRepository.fetchTrailGeometry(trail)
    }

    override suspend fun getLastKnownUserLocation(): GeoPoint? {
        if (!locationProvider.hasLocationPermission()) return null
        val result = locationProvider.getBestLastKnownLocation(resolveLabel = false, fusedTimeoutMs = 300L)
        return (result as? DeviceLocationResult.Success)?.let { GeoPoint(it.lat, it.lon) }
    }

    override suspend fun resolveUserLocation(): GeoPoint? {
        if (!locationProvider.hasLocationPermission()) return null
        getLastKnownUserLocation()?.let { return it }
        val fresh = resolveCarLocation(resolveLabel = false, forceFreshFix = true)
        return (fresh as? DeviceLocationResult.Success)?.let { GeoPoint(it.lat, it.lon) }
    }

    override fun currentMeasurementUnit(): MeasurementUnit = preferences.measurementUnit

    override fun activeRideSnapshot(): RideNotificationSnapshot? {
        return RideRecordingNotificationBus.latestSnapshot
    }

    private suspend fun resolveCarLocation(
        resolveLabel: Boolean,
        forceFreshFix: Boolean = false
    ): DeviceLocationResult {
        return withTimeoutOrNull(CAR_LOCATION_TIMEOUT_MS) {
            val primary = locationProvider.getCurrentLocation(
                resolveLabel = resolveLabel,
                forceFreshFix = forceFreshFix
            )
            if (primary != DeviceLocationResult.Unavailable) {
                return@withTimeoutOrNull primary
            }
            val hardwareLoc = fetchCarHardwareLocation() ?: return@withTimeoutOrNull DeviceLocationResult.Unavailable
            val label = if (resolveLabel) {
                locationProvider.reverseGeocodeLabel(hardwareLoc.latitude, hardwareLoc.longitude)
            } else {
                "${hardwareLoc.latitude}, ${hardwareLoc.longitude}"
            }
            DeviceLocationResult.Success(
                lat = hardwareLoc.latitude,
                lon = hardwareLoc.longitude,
                label = label
            )
        } ?: locationProvider.getBestLastKnownLocation(resolveLabel = resolveLabel, fusedTimeoutMs = 200L)
    }

    private suspend fun fetchCarHardwareLocation(): Location? {
        val ctx = carContext ?: return null
        if (!locationProvider.hasFineLocationPermission()) return null
        val apiLevel = runCatching { ctx.carAppApiLevel }.getOrDefault(1)
        if (apiLevel < 3) return null

        val carSensors = runCatching {
            ctx.getCarService(CarHardwareManager::class.java).carSensors
        }.getOrNull() ?: return null

        return withTimeoutOrNull(CAR_HARDWARE_LOCATION_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val resumed = AtomicBoolean(false)
                var listenerRef: OnCarDataAvailableListener<CarHardwareLocation>? = null
                val listener = OnCarDataAvailableListener<CarHardwareLocation> { data ->
                    val locValue = data.location
                    if (locValue.status == CarValue.STATUS_SUCCESS) {
                        val loc = locValue.value
                        if (loc != null &&
                            loc.latitude.isFinite() &&
                            loc.longitude.isFinite() &&
                            loc.latitude in -90.0..90.0 &&
                            loc.longitude in -180.0..180.0 &&
                            !(loc.latitude == 0.0 && loc.longitude == 0.0) &&
                            resumed.compareAndSet(false, true)
                        ) {
                            listenerRef?.let { runCatching { carSensors.removeCarHardwareLocationListener(it) } }
                            if (cont.isActive) cont.resume(loc)
                        }
                    } else if (locValue.status == CarValue.STATUS_UNIMPLEMENTED &&
                        resumed.compareAndSet(false, true)
                    ) {
                        listenerRef?.let { runCatching { carSensors.removeCarHardwareLocationListener(it) } }
                        if (cont.isActive) cont.resume(null)
                    }
                }
                listenerRef = listener
                cont.invokeOnCancellation {
                    runCatching { carSensors.removeCarHardwareLocationListener(listener) }
                }
                try {
                    carSensors.addCarHardwareLocationListener(
                        CarSensors.UPDATE_RATE_NORMAL,
                        ContextCompat.getMainExecutor(ctx),
                        listener
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    if (resumed.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(null)
                    }
                }
            }
        }
    }

    private suspend fun fallbackOfflineFeed(
        hasLiveLocation: Boolean,
        referenceLat: Double? = null,
        referenceLon: Double? = null,
        requireWithinRegionRadius: Boolean = false
    ): CarTrailFeed.Loaded? {
        val regions = trailRepository.getOfflineRegionsOnce()
        if (regions.isEmpty()) return null

        val preferredId = preferences.defaultOfflineRegionId
        val selected = if (referenceLat != null && referenceLon != null) {
            val regionsWithDistance = regions.map { region ->
                region to GeoUtils.haversineMiles(
                    referenceLat,
                    referenceLon,
                    region.centerLat,
                    region.centerLon
                )
            }
            val withinRadius = regionsWithDistance
                .filter { (_, distance) -> distance <= GeoUtils.RADIUS_TWENTY_MILES }
                .minByOrNull { (_, distance) -> distance }
                ?.first
            when {
                withinRadius != null -> withinRadius
                requireWithinRegionRadius -> return null
                else -> regions.firstOrNull { it.id == preferredId }
                    ?: regionsWithDistance.minByOrNull { (_, distance) -> distance }?.first
                    ?: regions.first()
            }
        } else {
            if (requireWithinRegionRadius) return null
            regions.firstOrNull { it.id == preferredId } ?: regions.first()
        }

        val refLat = referenceLat ?: selected.centerLat
        val refLon = referenceLon ?: selected.centerLon
        val trails = trailRepository.loadOfflineRegionTrails(
            regionId = selected.id,
            referenceLat = refLat,
            referenceLon = refLon
        )
        val regionTitle = selected.name.trim().ifBlank { "Offline Region" }
        return CarTrailFeed.Loaded(
            originLabel = "$regionTitle (Offline)",
            originLat = selected.centerLat,
            originLon = selected.centerLon,
            trails = trails,
            isFromOfflineCache = true,
            hasLiveLocation = hasLiveLocation,
            userLat = referenceLat.takeIf { hasLiveLocation },
            userLon = referenceLon.takeIf { hasLiveLocation }
        )
    }

    private companion object {
        const val CAR_LOCATION_TIMEOUT_MS = 5_200L
        const val CAR_SCAN_BUDGET_MS = 6_400L
        const val CAR_ONLINE_FETCH_TIMEOUT_MS = 7_500L
        const val CAR_HARDWARE_LOCATION_TIMEOUT_MS = 1_200L
    }
}
