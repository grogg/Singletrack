package com.example.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CarNearbyTrailsScreen(
    carContext: CarContext,
    private val dataSource: CarTrailDataSource,
    mapSurfaceRenderer: CarTrailMapSurfaceRenderer? = null
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null
    private var isLoading: Boolean = true
    private var feed: CarTrailFeed? = null
    private var selectedDifficulty: TrailDifficulty? = null
    private var selectedTrailKey: String? = null

    private val mapHost = CarTrailMapSurfaceHost(
        carContext = carContext,
        dataSource = dataSource,
        screenScope = screenScope,
        injectedRenderer = mapSurfaceRenderer,
        onTrailTapped = ::onTrailTappedOnMap,
        onGeometryHydrated = { syncMapRenderer(recenterCamera = false) }
    )

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        loadTrails(forceRefresh = false, notifyTemplateUpdate = false)
    }

    override fun onResume(owner: LifecycleOwner) {
        val tookOwnership = mapHost.claimSurface()
        syncMapRenderer(recenterCamera = tookOwnership)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        loadJob?.cancel()
        mapHost.release()
        screenScope.cancel()
    }

    fun onCarDarkModeChanged(isDarkMode: Boolean) {
        mapHost.updateDarkMode(isDarkMode)
    }

    fun setDifficultyFilter(difficulty: TrailDifficulty?) {
        if (selectedDifficulty == difficulty) return
        selectedDifficulty = difficulty
        syncSelectionAndMap(recenterCamera = true)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            invalidate()
        }
    }

    fun onTrailTappedOnMap(trail: Trail) {
        if (selectedTrailKey == trail.osmKey) {
            mapHost.resolveRenderer()?.recenterOnSelectedTrail()
            return
        }
        selectAndCenterTrail(trail)
    }

    fun selectAndCenterTrail(trail: Trail) {
        selectedTrailKey = trail.osmKey
        syncMapRenderer(recenterCamera = true)
        mapHost.ensureTrailOutlineLoaded(trail)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            invalidate()
        }
    }

    fun currentSelectedTrailKey(): String? = selectedTrailKey

    fun activeMapRenderer(): CarTrailMapSurfaceRenderer? = mapHost.resolveRenderer()

    fun loadTrails(forceRefresh: Boolean, notifyTemplateUpdate: Boolean = true) {
        loadJob?.cancel()
        if (forceRefresh) {
            mapHost.clearGeometryAttempts()
        }
        isLoading = true
        if (notifyTemplateUpdate && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            invalidate()
        }
        loadJob = screenScope.launch {
            val result = try {
                dataSource.loadNearbyTrails(forceRefresh = forceRefresh)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                CarTrailFeed.Error(
                    err.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: "Unable to load nearby trails."
                )
            }
            feed = result
            isLoading = false
            syncSelectionAndMap(recenterCamera = true)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val loadedTrails = (feed as? CarTrailFeed.Loaded)?.trails.orEmpty()
        val actionStrip = CarNearbyMapTemplates.buildMainActionStrip(
            carContext = carContext,
            screenManager = screenManager,
            dataSource = dataSource,
            selectedDifficulty = selectedDifficulty,
            loadedTrails = loadedTrails,
            onDifficultySelected = ::setDifficultyFilter
        )
        val canShowLocationDot = dataSource.hasLocationPermission()

        if (isLoading && feed == null) {
            return CarNearbyMapTemplates.buildLoadingMapTemplate(
                carContext = carContext,
                renderer = mapHost.resolveRenderer(),
                actionStrip = actionStrip,
                canShowLocationDot = canShowLocationDot,
                onRecenterUserLocation = mapHost::centerOnUserLocation
            )
        }

        return when (val currentFeed = feed) {
            is CarTrailFeed.Loaded -> CarNearbyMapTemplates.buildLoadedMapTemplate(
                carContext = carContext,
                screenManager = screenManager,
                loaded = currentFeed,
                filteredTrails = mapHost.filteredTrailsFor(currentFeed, selectedDifficulty),
                selectedTrailKey = selectedTrailKey,
                selectedDifficulty = selectedDifficulty,
                isLoading = isLoading,
                unit = dataSource.currentMeasurementUnit(),
                renderer = mapHost.resolveRenderer(),
                actionStrip = actionStrip,
                canShowLocationDot = canShowLocationDot,
                onRefresh = { loadTrails(forceRefresh = true) },
                onSelectTrail = ::selectAndCenterTrail,
                onRecenterUserLocation = mapHost::centerOnUserLocation
            )
            CarTrailFeed.PermissionMissing -> CarNearbyMapTemplates.buildPermissionMessageTemplate(
                carContext = carContext,
                screenManager = screenManager,
                dataSource = dataSource,
                onPermissionGranted = { loadTrails(forceRefresh = true) }
            )
            CarTrailFeed.LocationUnavailable -> CarNearbyMapTemplates.buildStatusMessageTemplate(
                carContext = carContext,
                screenManager = screenManager,
                dataSource = dataSource,
                message = carContext.getString(R.string.car_location_unavailable_message),
                onRefresh = { loadTrails(forceRefresh = true) }
            )
            is CarTrailFeed.Error -> CarNearbyMapTemplates.buildStatusMessageTemplate(
                carContext = carContext,
                screenManager = screenManager,
                dataSource = dataSource,
                message = currentFeed.message.ifBlank {
                    carContext.getString(R.string.car_location_unavailable_message)
                },
                onRefresh = { loadTrails(forceRefresh = true) }
            )
            null -> CarNearbyMapTemplates.buildLoadingMapTemplate(
                carContext = carContext,
                renderer = mapHost.resolveRenderer(),
                actionStrip = actionStrip,
                canShowLocationDot = canShowLocationDot,
                onRecenterUserLocation = mapHost::centerOnUserLocation
            )
        }
    }

    private fun syncSelectionAndMap(recenterCamera: Boolean) {
        val loaded = feed as? CarTrailFeed.Loaded ?: return
        val filtered = mapHost.filteredTrailsFor(loaded, selectedDifficulty)
        val nextKey = mapHost.resolveSelectedTrailKey(filtered, selectedTrailKey)
        val selectionChanged = selectedTrailKey != nextKey
        selectedTrailKey = nextKey

        mapHost.pushState(
            loaded = loaded,
            filtered = filtered,
            selectedKey = nextKey,
            hasLiveLocation = loaded.hasLiveLocation || dataSource.hasLocationPermission(),
            recenterCamera = recenterCamera || selectionChanged
        )
        filtered.firstOrNull { it.osmKey == nextKey }?.let(mapHost::ensureTrailOutlineLoaded)
        if (loaded.userLat == null || loaded.userLon == null) {
            mapHost.prefetchUserLocationIfMissing()
        }
    }

    private fun syncMapRenderer(recenterCamera: Boolean) {
        val loaded = feed as? CarTrailFeed.Loaded ?: return
        val filtered = mapHost.filteredTrailsFor(loaded, selectedDifficulty)
        val nextKey = mapHost.resolveSelectedTrailKey(filtered, selectedTrailKey)
        selectedTrailKey = nextKey
        mapHost.pushState(
            loaded = loaded,
            filtered = filtered,
            selectedKey = nextKey,
            hasLiveLocation = loaded.hasLiveLocation || dataSource.hasLocationPermission(),
            recenterCamera = recenterCamera
        )
    }
}
