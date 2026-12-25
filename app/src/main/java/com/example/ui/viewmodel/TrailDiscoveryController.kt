package com.example.ui.viewmodel

import com.example.data.local.AppPreferences
import com.example.data.location.DeviceLocationResult
import com.example.data.location.LocationProvider
import com.example.data.repository.GeoUtils
import com.example.data.repository.TrailRepository
import com.example.domain.model.GeoPoint
import com.example.domain.model.LocationPlace
import com.example.domain.model.OfflineRegion
import com.example.domain.model.Trail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

internal class TrailDiscoveryController(
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<MainUiState>,
    private val trailRepository: TrailRepository,
    private val locationProvider: LocationProvider,
    appPreferences: AppPreferences
) {
    private val offlineAndPlace = OfflineAndPlaceHelper(
        scope = scope,
        uiState = uiState,
        trailRepository = trailRepository,
        appPreferences = appPreferences
    )

    private var locateJob: Job? = null
    private var trailScanJob: Job? = null
    private var detailLoadJob: Job? = null
    private var locationLabelJob: Job? = null

    fun initializeStartupTrails() {
        scope.launch {
            yield()
            if (uiState.value.loadOfflineMapsByDefault) {
                val regions = trailRepository.getOfflineRegionsOnce()
                val preferredId = uiState.value.defaultOfflineRegionId
                val targetRegion = regions.firstOrNull { it.id == preferredId } ?: regions.firstOrNull()
                if (targetRegion != null) {
                    openOfflineRegion(targetRegion)
                    return@launch
                }
            }
            if (locationProvider.hasLocationPermission()) locateAndScanCurrentPosition()
        }
    }

    fun syncLocationPermission(): Boolean {
        val granted = locationProvider.hasLocationPermission()
        if (uiState.value.hasLocationPermission != granted) {
            uiState.update { it.copy(hasLocationPermission = granted) }
        }
        return granted
    }

    fun onLocationPermissionResult(
        granted: Boolean,
        triggerExploreScan: Boolean = true,
        downloadOfflineAfter: Boolean = false
    ) {
        uiState.update { it.copy(hasLocationPermission = granted) }
        if (granted) {
            when {
                downloadOfflineAfter -> locateAndDownloadCurrentPosition()
                triggerExploreScan -> locateAndScanCurrentPosition(forceRefresh = true)
            }
        } else {
            val msg = "Location permission is required to scan trails near you, or choose a region manually."
            uiState.update {
                it.copy(
                    locationUnavailableReason = msg,
                    snackbarMessage = if (it.activeLocation != null) msg else it.snackbarMessage
                )
            }
        }
    }

    fun locateAndDownloadCurrentPosition() {
        locateJob?.cancel()
        locateJob = scope.launch {
            val result = withTimeoutOrNull(LOCATE_TIMEOUT_MS) {
                locationProvider.getCurrentLocation(resolveLabel = true, forceFreshFix = true)
            } ?: locationProvider.getBestLastKnownLocation(resolveLabel = true, fusedTimeoutMs = 200L)
            when (result) {
                is DeviceLocationResult.Success -> {
                    uiState.update {
                        it.copy(
                            hasLocationPermission = true,
                            lastKnownUserLocation = GeoPoint(result.lat, result.lon)
                        )
                    }
                    downloadRegionForOffline(result.label, result.lat, result.lon)
                }
                is DeviceLocationResult.PermissionMissing -> {
                    uiState.update {
                        it.copy(
                            hasLocationPermission = false,
                            snackbarMessage = "Location permission is required to download your current GPS area."
                        )
                    }
                }
                is DeviceLocationResult.Unavailable -> {
                    uiState.update {
                        it.copy(snackbarMessage = "Unable to acquire a current GPS fix right now. Ensure device location is on.")
                    }
                }
            }
        }
    }

    fun locateAndScanCurrentPosition(forceRefresh: Boolean = false) {
        locateJob?.cancel()
        locationLabelJob?.cancel()
        val hadLoadedLocation = uiState.value.activeLocation != null
        val useFreshFix = forceRefresh || hadLoadedLocation
        locateJob = scope.launch {
            val thisJob = coroutineContext[Job]
            uiState.update {
                it.copy(
                    currentDestination = AppDestination.EXPLORE,
                    isLocating = true,
                    isFullScreenMap = false,
                    selectedTrail = null,
                    locationUnavailableReason = null,
                    trailErrorMessage = null
                )
            }

            try {
                val result = withTimeoutOrNull(LOCATE_TIMEOUT_MS) {
                    locationProvider.getCurrentLocation(
                        resolveLabel = false,
                        forceFreshFix = useFreshFix
                    )
                } ?: locationProvider.getBestLastKnownLocation(resolveLabel = false, fusedTimeoutMs = 200L)

                when (result) {
                    is DeviceLocationResult.Success -> {
                        val place = LocationPlace(
                            name = result.label,
                            lat = result.lat,
                            lon = result.lon,
                            isCurrentGps = true
                        )
                        uiState.update {
                            it.copy(
                                currentDestination = AppDestination.EXPLORE,
                                isLocating = false,
                                activeLocation = place,
                                lastKnownUserLocation = GeoPoint(result.lat, result.lon),
                                hasLocationPermission = true,
                                isCurrentAreaSavedOffline = isLocationSavedOffline(place, it.offlineRegions),
                                trails = emptyList(),
                                filteredTrails = emptyList(),
                                searchQuery = "",
                                selectedDifficulty = null,
                                selectedTrail = null,
                                isFromOfflineCache = false,
                                activeOfflineRegionName = null,
                                usedSingletrackFallback = false,
                                isFullScreenMap = false,
                                locationUnavailableReason = null,
                                trailErrorMessage = null
                            )
                        }
                        scanTrailsAt(place.lat, place.lon, forceRefresh = useFreshFix)
                        locationLabelJob = scope.launch {
                            val resolvedLabel = locationProvider.reverseGeocodeLabel(place.lat, place.lon)
                            if (resolvedLabel.isNotBlank() && resolvedLabel != place.name) {
                                uiState.update { state ->
                                    val cur = state.activeLocation ?: return@update state
                                    val matches = cur.isCurrentGps &&
                                        kotlin.math.abs(cur.lat - place.lat) < 1e-5 &&
                                        kotlin.math.abs(cur.lon - place.lon) < 1e-5
                                    if (matches) state.copy(activeLocation = cur.copy(name = resolvedLabel)) else state
                                }
                            }
                        }
                    }

                    is DeviceLocationResult.PermissionMissing -> {
                        val msg = "Enable location access to discover MTB trails within 20 miles."
                        uiState.update {
                            it.copy(
                                isLocating = false,
                                hasLocationPermission = false,
                                locationUnavailableReason = msg,
                                snackbarMessage = if (it.activeLocation != null) msg else it.snackbarMessage
                            )
                        }
                    }

                    is DeviceLocationResult.Unavailable -> reportLocateUnavailable()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                reportLocateUnavailable()
            } finally {
                if (thisJob != null && locateJob === thisJob && uiState.value.isLocating) {
                    uiState.update { it.copy(isLocating = false) }
                }
            }
        }
    }

    fun selectCustomLocation(place: LocationPlace) {
        if (place.isCurrentGps) {
            locateAndScanCurrentPosition(forceRefresh = true)
            return
        }
        locateJob?.cancel()
        locationLabelJob?.cancel()
        uiState.update {
            it.copy(
                activeLocation = place,
                isLocating = false,
                locationUnavailableReason = null,
                isCurrentAreaSavedOffline = isLocationSavedOffline(place, it.offlineRegions),
                trails = emptyList(),
                filteredTrails = emptyList(),
                searchQuery = "",
                selectedDifficulty = null,
                selectedTrail = null,
                isFromOfflineCache = false,
                activeOfflineRegionName = null,
                usedSingletrackFallback = false,
                isFullScreenMap = false,
                currentDestination = AppDestination.EXPLORE
            )
        }
        scanTrailsAt(place.lat, place.lon)
    }

    fun refreshActiveLocationTrails() {
        val active = uiState.value.activeLocation
        if (active != null) {
            if (active.isCurrentGps && locationProvider.hasLocationPermission()) {
                locateAndScanCurrentPosition(forceRefresh = true)
            } else {
                scanTrailsAt(active.lat, active.lon, forceRefresh = true)
            }
        } else if (locationProvider.hasLocationPermission()) {
            locateAndScanCurrentPosition(forceRefresh = true)
        }
    }

    private fun scanTrailsAt(lat: Double, lon: Double, forceRefresh: Boolean = false) {
        trailScanJob?.cancel()
        detailLoadJob?.cancel()
        trailScanJob = scope.launch {
            val thisJob = coroutineContext[Job]
            uiState.update {
                it.copy(
                    isLoadingTrails = true,
                    trails = emptyList(),
                    filteredTrails = emptyList(),
                    trailErrorMessage = null,
                    selectedTrail = null,
                    isFromOfflineCache = false,
                    activeOfflineRegionName = null,
                    usedSingletrackFallback = false,
                    isLoadingTrailGeometry = false,
                    isLoadingElevation = false
                )
            }

            try {
                val result = withTimeoutOrNull(TRAIL_SCAN_TIMEOUT_MS) {
                    trailRepository.fetchTrailsNear(lat, lon, forceRefresh = forceRefresh)
                } ?: Result.failure(
                    java.io.IOException("Trail scan timed out. Please retry or open an Offline Region.")
                )
                result.onSuccess { scan ->
                    val currentSnapshot = uiState.value
                    val initialFiltered = withContext(Dispatchers.Default) {
                        applyTrailFiltersAndSort(
                            trails = scan.trails,
                            query = currentSnapshot.searchQuery,
                            difficulty = currentSnapshot.selectedDifficulty,
                            sortOrder = currentSnapshot.sortOrder
                        )
                    }
                    uiState.update { state ->
                        val filtered = if (
                            state.searchQuery == currentSnapshot.searchQuery &&
                            state.selectedDifficulty == currentSnapshot.selectedDifficulty &&
                            state.sortOrder == currentSnapshot.sortOrder
                        ) {
                            initialFiltered
                        } else {
                            applyTrailFiltersAndSort(
                                trails = scan.trails,
                                query = state.searchQuery,
                                difficulty = state.selectedDifficulty,
                                sortOrder = state.sortOrder
                            )
                        }
                        state.copy(
                            isLoadingTrails = false,
                            trails = scan.trails,
                            filteredTrails = filtered,
                            isFromOfflineCache = scan.isFromOfflineCache,
                            activeOfflineRegionName = scan.offlineRegionName,
                            usedSingletrackFallback = scan.usedSingletrackFallback,
                            trailErrorMessage = null
                        )
                    }
                }.onFailure(::reportScanFailure)
            } catch (ce: CancellationException) {
                throw ce
            } catch (error: Exception) {
                reportScanFailure(error)
            } finally {
                if (thisJob != null && trailScanJob === thisJob && uiState.value.isLoadingTrails) {
                    uiState.update { it.copy(isLoadingTrails = false) }
                }
            }
        }
    }

    fun openTrailDetail(trail: Trail) {
        detailLoadJob?.cancel()
        val needsGeometry = trail.geometry.size < 2 && trail.routeSegments.none { it.size >= 2 }
        val needsElevation = trail.elevationProfile == null

        uiState.update {
            it.copy(
                selectedTrail = trail,
                isLoadingTrailGeometry = needsGeometry,
                isLoadingElevation = needsElevation
            )
        }

        if (!needsGeometry && !needsElevation) return

        detailLoadJob = scope.launch {
            try {
                var targetTrail = trail
                if (needsGeometry) {
                    val geom = trailRepository.fetchTrailGeometry(trail)
                    val updatedLength = if (trail.lengthMiles == null && geom.size >= 2) {
                        GeoUtils.polylineLengthMiles(geom).takeIf { it >= 0.05 }
                    } else {
                        trail.lengthMiles
                    }
                    uiState.update { state ->
                        val currentSelected = state.selectedTrail
                        if (currentSelected?.osmKey == trail.osmKey) {
                            val enriched = currentSelected.copy(
                                geometry = geom,
                                routeSegments = if (geom.size >= 2) listOf(geom) else currentSelected.routeSegments,
                                lengthMiles = updatedLength
                            )
                            targetTrail = enriched
                            state.withEnrichedTrail(
                                osmKey = enriched.osmKey,
                                isLoadingTrailGeometry = false
                            ) { enriched }
                        } else {
                            state.copy(isLoadingTrailGeometry = false)
                        }
                    }
                }

                val activeSelected = uiState.value.selectedTrail
                if (activeSelected?.osmKey == trail.osmKey) {
                    targetTrail = activeSelected
                }

                if (targetTrail.elevationProfile == null) {
                    val profile = trailRepository.fetchTrailElevation(targetTrail)
                    if (profile != null) {
                        uiState.update { state ->
                            state.withEnrichedTrail(
                                osmKey = trail.osmKey,
                                isLoadingElevation = false
                            ) { item ->
                                item.copy(
                                    elevationProfile = profile,
                                    elevationGainFeet = profile.elevationGainFeet
                                )
                            }
                        }
                    }
                }
            } finally {
                uiState.update { state ->
                    if (state.selectedTrail?.osmKey == trail.osmKey) {
                        state.copy(
                            isLoadingTrailGeometry = false,
                            isLoadingElevation = false
                        )
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun closeTrailDetail() {
        detailLoadJob?.cancel()
        uiState.update {
            it.copy(
                selectedTrail = null,
                isLoadingTrailGeometry = false,
                isLoadingElevation = false
            )
        }
    }

    fun downloadRegionForOffline(name: String, lat: Double, lon: Double) =
        offlineAndPlace.downloadRegionForOffline(name, lat, lon)

    fun openOfflineRegion(region: OfflineRegion) {
        trailScanJob?.cancel()
        detailLoadJob?.cancel()
        trailScanJob = scope.launch { offlineAndPlace.loadOfflineRegionIntoState(region) }
        if (locationProvider.hasLocationPermission() && uiState.value.lastKnownUserLocation == null) {
            scope.launch { resolveCurrentUserLocation() }
        }
    }

    fun deleteOfflineRegion(regionId: String) = offlineAndPlace.deleteOfflineRegion(regionId)
    fun updatePlaceSearchQuery(query: String) = offlineAndPlace.updatePlaceSearchQuery(query)
    fun searchPlaces() = offlineAndPlace.searchPlaces()

    suspend fun resolveCurrentUserLocation(): GeoPoint? {
        if (!locationProvider.hasLocationPermission()) return null
        val cached = withTimeoutOrNull(QUICK_LOCATE_MS) {
            locationProvider.getBestLastKnownLocation(resolveLabel = false, fusedTimeoutMs = 300L)
        }
        val best = when (cached) {
            is DeviceLocationResult.Success -> cached
            is DeviceLocationResult.PermissionMissing -> {
                uiState.update { it.copy(hasLocationPermission = false) }
                return null
            }
            else -> withTimeoutOrNull(LOCATE_TIMEOUT_MS) {
                locationProvider.getCurrentLocation(resolveLabel = false, forceFreshFix = true)
            }
        }
        return if (best is DeviceLocationResult.Success) {
            GeoPoint(best.lat, best.lon).also { pt ->
                uiState.update { it.copy(hasLocationPermission = true, lastKnownUserLocation = pt) }
            }
        } else {
            uiState.value.lastKnownUserLocation
        }
    }

    private fun reportScanFailure(error: Throwable) {
        val msg = error.localizedMessage ?: "Could not reach OpenStreetMap Overpass servers. Check your connection or open an Offline Region."
        uiState.update { it.copy(isLoadingTrails = false, trailErrorMessage = msg) }
    }

    private fun reportLocateUnavailable() {
        val msg = "Unable to acquire a GPS fix right now. Ensure device location is on or pick a riding area."
        uiState.update {
            it.copy(
                isLocating = false,
                locationUnavailableReason = msg,
                snackbarMessage = if (it.activeLocation != null) "Unable to acquire current GPS location. Ensure device location is enabled." else it.snackbarMessage
            )
        }
    }

    fun clear() {
        locateJob?.cancel()
        trailScanJob?.cancel()
        detailLoadJob?.cancel()
        locationLabelJob?.cancel()
        offlineAndPlace.clear()
    }

    private companion object {
        const val QUICK_LOCATE_MS = 1_500L
        const val LOCATE_TIMEOUT_MS = 6_000L
        const val TRAIL_SCAN_TIMEOUT_MS = 21_000L
    }
}
