package com.example.car

import androidx.car.app.AppManager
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
    private val mapSurfaceRenderer: CarTrailMapSurfaceRenderer? = null
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null
    private var geometryJob: Job? = null
    private var isLoading: Boolean = true
    private var feed: CarTrailFeed? = null
    private var selectedDifficulty: TrailDifficulty? = null
    private var selectedTrailKey: String? = null

    private val hydratedTrails = LinkedHashMap<String, Trail>()
    private val geometryAttemptedKeys = HashSet<String>()
    private var ownedRenderer: CarTrailMapSurfaceRenderer? = null

    init {
        lifecycle.addObserver(this)
    }

    private fun supportsMapWithContent(): Boolean {
        return runCatching { carContext.carAppApiLevel >= 7 }.getOrDefault(true)
    }

    private fun resolveRenderer(): CarTrailMapSurfaceRenderer? {
        if (!supportsMapWithContent()) return null
        mapSurfaceRenderer?.let { return it }
        ownedRenderer?.let { return it }

        val created = CarTrailMapSurfaceRenderer(
            context = carContext,
            isDarkMode = carContext.isDarkMode,
            onTrailTapped = ::onTrailTappedOnMap
        )
        ownedRenderer = created
        runCatching {
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(created)
        }
        return created
    }

    override fun onCreate(owner: LifecycleOwner) {
        resolveRenderer()
        loadTrails(forceRefresh = false, notifyTemplateUpdate = false)
    }

    override fun onResume(owner: LifecycleOwner) {
        syncMapRenderer(recenterCamera = false)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        loadJob?.cancel()
        geometryJob?.cancel()
        screenScope.cancel()
        ownedRenderer?.release()
        ownedRenderer = null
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
            resolveRenderer()?.recenterOnSelectedTrail()
            return
        }
        selectAndCenterTrail(trail)
    }

    fun selectAndCenterTrail(trail: Trail) {
        selectedTrailKey = trail.osmKey
        syncMapRenderer(recenterCamera = true)
        ensureTrailOutlineLoaded(trail)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            invalidate()
        }
    }

    fun currentSelectedTrailKey(): String? = selectedTrailKey

    fun activeMapRenderer(): CarTrailMapSurfaceRenderer? = resolveRenderer()

    fun loadTrails(forceRefresh: Boolean, notifyTemplateUpdate: Boolean = true) {
        loadJob?.cancel()
        geometryJob?.cancel()
        if (forceRefresh) {
            geometryAttemptedKeys.clear()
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
            invalidate()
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
        val renderer = resolveRenderer()

        if (isLoading && feed == null) {
            return CarNearbyMapTemplates.buildLoadingMapTemplate(
                carContext = carContext,
                renderer = renderer,
                actionStrip = actionStrip,
                canShowLocationDot = canShowLocationDot
            )
        }

        return when (val currentFeed = feed) {
            is CarTrailFeed.Loaded -> CarNearbyMapTemplates.buildLoadedMapTemplate(
                carContext = carContext,
                screenManager = screenManager,
                loaded = currentFeed,
                filteredTrails = filteredTrailsFor(currentFeed),
                selectedTrailKey = selectedTrailKey,
                selectedDifficulty = selectedDifficulty,
                isLoading = isLoading,
                unit = dataSource.currentMeasurementUnit(),
                renderer = renderer,
                actionStrip = actionStrip,
                canShowLocationDot = canShowLocationDot,
                onRefresh = { loadTrails(forceRefresh = true) },
                onSelectTrail = ::selectAndCenterTrail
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
                renderer = renderer,
                actionStrip = actionStrip,
                canShowLocationDot = canShowLocationDot
            )
        }
    }

    private fun filteredTrailsFor(loaded: CarTrailFeed.Loaded): List<Trail> {
        val hydrated = loaded.trails.map { hydratedTrails[it.osmKey] ?: it }
        val activeDifficulty = selectedDifficulty ?: return hydrated
        return hydrated.filter { it.difficulty == activeDifficulty }
    }

    private fun resolveSelectedTrailKey(filtered: List<Trail>): String? {
        val validCurrent = selectedTrailKey?.takeIf { key -> filtered.any { it.osmKey == key } }
        return validCurrent ?: filtered.firstOrNull()?.osmKey
    }

    private fun syncSelectionAndMap(recenterCamera: Boolean) {
        val loaded = feed as? CarTrailFeed.Loaded ?: return
        val filtered = filteredTrailsFor(loaded)
        val nextKey = resolveSelectedTrailKey(filtered)
        val selectionChanged = selectedTrailKey != nextKey
        selectedTrailKey = nextKey

        pushStateToRenderer(loaded, filtered, nextKey, recenterCamera = recenterCamera || selectionChanged)
        filtered.firstOrNull { it.osmKey == nextKey }?.let(::ensureTrailOutlineLoaded)
    }

    private fun syncMapRenderer(recenterCamera: Boolean) {
        val loaded = feed as? CarTrailFeed.Loaded ?: return
        val filtered = filteredTrailsFor(loaded)
        val nextKey = resolveSelectedTrailKey(filtered)
        selectedTrailKey = nextKey
        pushStateToRenderer(loaded, filtered, nextKey, recenterCamera = recenterCamera)
    }

    private fun pushStateToRenderer(
        loaded: CarTrailFeed.Loaded,
        filtered: List<Trail>,
        selectedKey: String?,
        recenterCamera: Boolean
    ) {
        val renderer = resolveRenderer() ?: return
        renderer.updateMapState(
            trails = filtered,
            selectedTrailKey = selectedKey,
            originLat = loaded.originLat,
            originLon = loaded.originLon,
            hasLiveLocation = loaded.hasLiveLocation || dataSource.hasLocationPermission(),
            recenterCamera = recenterCamera
        )
    }

    private fun ensureTrailOutlineLoaded(trail: Trail) {
        if (trail.routeSegments.any { it.size >= 2 } || trail.geometry.size >= 2) return
        if (!geometryAttemptedKeys.add(trail.osmKey)) return

        geometryJob?.cancel()
        geometryJob = screenScope.launch {
            val points = try {
                dataSource.loadTrailGeometry(trail)
            } catch (ce: CancellationException) {
                geometryAttemptedKeys.remove(trail.osmKey)
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            if (points.size >= 2) {
                hydratedTrails[trail.osmKey] = trail.copy(
                    geometry = points,
                    routeSegments = listOf(points)
                )
                syncMapRenderer(recenterCamera = trail.osmKey == selectedTrailKey)
            }
        }
    }
}
