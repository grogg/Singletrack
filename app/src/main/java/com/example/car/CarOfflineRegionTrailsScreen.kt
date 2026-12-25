package com.example.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.car.CarTemplateHelpers.setCompatHeader
import com.example.domain.model.OfflineRegion
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CarOfflineRegionTrailsScreen(
    carContext: CarContext,
    private val region: OfflineRegion,
    private val dataSource: CarTrailDataSource,
    mapSurfaceRenderer: CarTrailMapSurfaceRenderer? = null
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null
    private var isLoading = true
    private var loadedFeed: CarTrailFeed.Loaded? = null
    private var errorMessage: String? = null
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
        loadTrails(notifyTemplateUpdate = false)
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

    private fun loadTrails(notifyTemplateUpdate: Boolean = true) {
        loadJob?.cancel()
        isLoading = true
        errorMessage = null
        if (notifyTemplateUpdate && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            invalidate()
        }
        loadJob = screenScope.launch {
            val result = try {
                dataSource.loadOfflineRegionTrails(region)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                CarTrailFeed.Error(
                    err.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: carContext.getString(R.string.car_offline_region_error_message)
                )
            }
            when (result) {
                is CarTrailFeed.Loaded -> {
                    loadedFeed = result
                    errorMessage = null
                }
                is CarTrailFeed.Error -> {
                    errorMessage = result.message.ifBlank {
                        carContext.getString(R.string.car_offline_region_error_message)
                    }
                }
                CarTrailFeed.PermissionMissing -> {
                    errorMessage = carContext.getString(R.string.car_location_permission_message)
                }
                CarTrailFeed.LocationUnavailable -> {
                    errorMessage = carContext.getString(R.string.car_offline_region_error_message)
                }
            }
            isLoading = false
            syncSelectionAndMap(recenterCamera = true)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val regionTitle = region.name.trim().ifBlank {
            carContext.getString(R.string.car_title_offline_regions)
        }
        val currentError = errorMessage
        if (!isLoading && currentError != null && loadedFeed == null) {
            val retryActionBuilder = Action.Builder()
                .setTitle(carContext.getString(R.string.car_action_retry))
                .setOnClickListener { loadTrails() }
            if (CarTemplateHelpers.supportsPrimaryActionFlag(carContext)) {
                retryActionBuilder.setFlags(Action.FLAG_PRIMARY)
            }
            return MessageTemplate.Builder(currentError)
                .setCompatHeader(carContext, regionTitle, Action.BACK)
                .addAction(retryActionBuilder.build())
                .build()
        }

        val actionStrip = CarNearbyMapTemplates.buildMainActionStrip(
            carContext = carContext,
            screenManager = screenManager,
            dataSource = dataSource,
            selectedDifficulty = selectedDifficulty,
            loadedTrails = loadedFeed?.trails.orEmpty(),
            onDifficultySelected = ::setDifficultyFilter,
            includeOfflineAction = false
        )
        val canShowLocationDot = dataSource.hasLocationPermission()
        val currentFeed = loadedFeed

        if (currentFeed == null) {
            return CarNearbyMapTemplates.buildLoadingMapTemplate(
                carContext = carContext,
                renderer = mapHost.resolveRenderer(),
                actionStrip = actionStrip,
                canShowLocationDot = canShowLocationDot,
                title = regionTitle,
                startHeaderAction = Action.BACK,
                onRecenterUserLocation = mapHost::centerOnUserLocation
            )
        }

        return CarNearbyMapTemplates.buildLoadedMapTemplate(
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
            onRefresh = { loadTrails() },
            onSelectTrail = ::selectAndCenterTrail,
            startHeaderAction = Action.BACK,
            onRecenterUserLocation = mapHost::centerOnUserLocation
        )
    }

    private fun syncSelectionAndMap(recenterCamera: Boolean) {
        val loaded = loadedFeed ?: return
        val filtered = mapHost.filteredTrailsFor(loaded, selectedDifficulty)
        val nextKey = mapHost.resolveSelectedTrailKey(filtered, selectedTrailKey)
        val selectionChanged = selectedTrailKey != nextKey
        selectedTrailKey = nextKey

        mapHost.pushState(
            loaded = loaded,
            filtered = filtered,
            selectedKey = nextKey,
            hasLiveLocation = loaded.hasLiveLocation,
            recenterCamera = recenterCamera || selectionChanged
        )
        filtered.firstOrNull { it.osmKey == nextKey }?.let(mapHost::ensureTrailOutlineLoaded)
        if (loaded.userLat == null || loaded.userLon == null) {
            mapHost.prefetchUserLocationIfMissing()
        }
    }

    private fun syncMapRenderer(recenterCamera: Boolean) {
        val loaded = loadedFeed ?: return
        val filtered = mapHost.filteredTrailsFor(loaded, selectedDifficulty)
        val nextKey = mapHost.resolveSelectedTrailKey(filtered, selectedTrailKey)
        selectedTrailKey = nextKey
        mapHost.pushState(
            loaded = loaded,
            filtered = filtered,
            selectedKey = nextKey,
            hasLiveLocation = loaded.hasLiveLocation,
            recenterCamera = recenterCamera
        )
    }
}
