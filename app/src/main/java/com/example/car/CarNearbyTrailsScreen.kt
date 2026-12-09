package com.example.car

import android.Manifest
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarLocation
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MapController
import androidx.car.app.navigation.model.MapWithContentTemplate
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.car.CarTemplateHelpers.setCompatHeader
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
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
        isLoading = true
        if (notifyTemplateUpdate && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            invalidate()
        }
        loadJob = screenScope.launch {
            val result = runCatching {
                dataSource.loadNearbyTrails(forceRefresh = forceRefresh)
            }.getOrElse { err ->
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
        val actionStrip = buildMainActionStrip()
        val canShowLocationDot = dataSource.hasLocationPermission()

        if (isLoading && feed == null) {
            return buildLoadingMapTemplate(actionStrip, canShowLocationDot)
        }

        return when (val currentFeed = feed) {
            is CarTrailFeed.Loaded -> buildLoadedMapTemplate(currentFeed, actionStrip, canShowLocationDot)
            CarTrailFeed.PermissionMissing -> buildPermissionMessageTemplate()
            CarTrailFeed.LocationUnavailable -> buildStatusMessageTemplate(
                carContext.getString(R.string.car_location_unavailable_message)
            )
            is CarTrailFeed.Error -> buildStatusMessageTemplate(
                currentFeed.message.ifBlank { carContext.getString(R.string.car_location_unavailable_message) }
            )
            null -> buildLoadingMapTemplate(actionStrip, canShowLocationDot)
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
            val points = runCatching { dataSource.loadTrailGeometry(trail) }.getOrDefault(emptyList())
            if (points.size >= 2) {
                hydratedTrails[trail.osmKey] = trail.copy(
                    geometry = points,
                    routeSegments = listOf(points)
                )
                syncMapRenderer(recenterCamera = trail.osmKey == selectedTrailKey)
            }
        }
    }

    private fun buildMainActionStrip(): ActionStrip {
        val activeDifficulty = selectedDifficulty
        val filterActionBuilder = Action.Builder()
            .setTitle(activeDifficulty?.label ?: carContext.getString(R.string.car_action_difficulty))
            .setOnClickListener {
                val loadedTrails = (feed as? CarTrailFeed.Loaded)?.trails.orEmpty()
                CarTemplateHelpers.safePush(
                    screenManager,
                    CarDifficultyFilterScreen(
                        carContext = carContext,
                        trails = loadedTrails,
                        selectedDifficulty = selectedDifficulty,
                        onDifficultySelected = ::setDifficultyFilter
                    )
                )
            }
        if (activeDifficulty != null) {
            filterActionBuilder.setFlags(Action.FLAG_PRIMARY)
        }

        return ActionStrip.Builder()
            .addAction(filterActionBuilder.build())
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_offline))
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
                            CarOfflineRegionsScreen(carContext, dataSource)
                        )
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_rides))
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
                            CarRecentRidesScreen(carContext, dataSource)
                        )
                    }
                    .build()
            )
            .build()
    }

    private fun buildMapController(renderer: CarTrailMapSurfaceRenderer): MapController {
        val zoomInIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_zoom_in)
        ).setTint(CarColor.DEFAULT).build()
        val zoomOutIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_zoom_out)
        ).setTint(CarColor.DEFAULT).build()
        val recenterIcon = CarIcon.Builder(
            IconCompat.createWithResource(carContext, R.drawable.ic_car_recenter)
        ).setTint(CarColor.DEFAULT).build()

        val mapActionStrip = ActionStrip.Builder()
            .addAction(Action.PAN)
            .addAction(
                Action.Builder()
                    .setIcon(recenterIcon)
                    .setOnClickListener { renderer.recenterOnSelectedTrail() }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(zoomInIcon)
                    .setOnClickListener { renderer.zoomBy(1.0f) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setIcon(zoomOutIcon)
                    .setOnClickListener { renderer.zoomBy(-1.0f) }
                    .build()
            )
            .build()

        return MapController.Builder()
            .setMapActionStrip(mapActionStrip)
            .build()
    }

    private fun buildLoadingMapTemplate(
        actionStrip: ActionStrip,
        canShowLocationDot: Boolean
    ): Template {
        val renderer = resolveRenderer()
        if (renderer != null) {
            val loadingList = ListTemplate.Builder()
                .setCompatHeader(
                    carContext = carContext,
                    title = carContext.getString(R.string.car_title_nearby_trails),
                    startHeaderAction = Action.APP_ICON
                )
                .setLoading(true)
                .build()
            return MapWithContentTemplate.Builder()
                .setContentTemplate(loadingList)
                .setActionStrip(actionStrip)
                .setMapController(buildMapController(renderer))
                .build()
        }

        return PlaceListMapTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_title_nearby_trails))
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(actionStrip)
            .setCurrentLocationEnabled(canShowLocationDot)
            .setLoading(true)
            .build()
    }

    private fun buildLoadedMapTemplate(
        loaded: CarTrailFeed.Loaded,
        actionStrip: ActionStrip,
        canShowLocationDot: Boolean
    ): Template {
        val unit = dataSource.currentMeasurementUnit()
        val activeDifficulty = selectedDifficulty
        val baseTitle = loaded.originLabel.trim().ifBlank {
            carContext.getString(R.string.car_title_nearby_trails)
        }
        val title = activeDifficulty?.let { "$baseTitle • ${it.label}" } ?: baseTitle

        val renderer = resolveRenderer()
        if (renderer != null) {
            val refreshIcon = CarIcon.Builder(
                IconCompat.createWithResource(carContext, R.drawable.ic_car_refresh)
            ).setTint(CarColor.DEFAULT).build()
            val refreshAction = Action.Builder()
                .setIcon(refreshIcon)
                .setOnClickListener { loadTrails(forceRefresh = true) }
                .build()

            val listBuilder = ListTemplate.Builder()
                .setCompatHeader(
                    carContext = carContext,
                    title = title,
                    startHeaderAction = Action.APP_ICON,
                    endAction = refreshAction
                )

            if (isLoading) {
                listBuilder.setLoading(true)
            } else {
                val filteredTrails = filteredTrailsFor(loaded)
                val emptyMessage = if (activeDifficulty != null) {
                    carContext.getString(R.string.car_empty_filtered_trails, activeDifficulty.label)
                } else {
                    carContext.getString(R.string.car_empty_nearby_trails)
                }

                val itemList = CarTemplateHelpers.buildTrailMapListItemList(
                    carContext = carContext,
                    trails = filteredTrails,
                    selectedTrailKey = selectedTrailKey,
                    unit = unit,
                    emptyMessage = emptyMessage,
                    onTrailClicked = { trail ->
                        if (trail.osmKey != selectedTrailKey) {
                            selectAndCenterTrail(trail)
                        } else {
                            CarTemplateHelpers.safePush(
                                screenManager,
                                CarTrailDetailScreen(carContext, trail, unit)
                            )
                        }
                    }
                )
                listBuilder.setSingleList(itemList)
            }

            return MapWithContentTemplate.Builder()
                .setContentTemplate(listBuilder.build())
                .setActionStrip(actionStrip)
                .setMapController(buildMapController(renderer))
                .build()
        }

        val builder = PlaceListMapTemplate.Builder()
            .setTitle(title)
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(actionStrip)
            .setCurrentLocationEnabled(canShowLocationDot)
            .setOnContentRefreshListener { loadTrails(forceRefresh = true) }

        if (isLoading) {
            return builder.setLoading(true).build()
        }

        val filteredTrails = filteredTrailsFor(loaded)
        val emptyMessage = if (activeDifficulty != null) {
            carContext.getString(R.string.car_empty_filtered_trails, activeDifficulty.label)
        } else {
            carContext.getString(R.string.car_empty_nearby_trails)
        }

        val itemList = CarTemplateHelpers.buildTrailPlaceItemList(
            carContext = carContext,
            trails = filteredTrails,
            unit = unit,
            emptyMessage = emptyMessage,
            onTrailSelected = { trail ->
                CarTemplateHelpers.safePush(
                    screenManager,
                    CarTrailDetailScreen(carContext, trail, unit)
                )
            }
        )
        if (CarTemplateHelpers.isValidCoordinate(loaded.originLat, loaded.originLon)) {
            val anchor = Place.Builder(CarLocation.create(loaded.originLat, loaded.originLon))
                .setMarker(
                    PlaceMarker.Builder()
                        .setColor(CarColor.SECONDARY)
                        .build()
                )
                .build()
            builder.setAnchor(anchor)
        }

        return builder
            .setItemList(itemList)
            .build()
    }

    private fun buildPermissionMessageTemplate(): Template {
        return MessageTemplate.Builder(carContext.getString(R.string.car_location_permission_message))
            .setCompatHeader(carContext, carContext.getString(R.string.app_name), Action.APP_ICON)
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_grant_location))
                    .setFlags(Action.FLAG_PRIMARY)
                    .setOnClickListener {
                        runCatching {
                            carContext.requestPermissions(
                                listOf(
                                    Manifest.permission.ACCESS_FINE_LOCATION,
                                    Manifest.permission.ACCESS_COARSE_LOCATION
                                )
                            ) { approvedPermissions, _ ->
                                if (approvedPermissions.isNotEmpty()) {
                                    loadTrails(forceRefresh = true)
                                } else {
                                    CarToast.makeText(
                                        carContext,
                                        carContext.getString(R.string.car_permission_phone_hint),
                                        CarToast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }.onFailure {
                            CarToast.makeText(
                                carContext,
                                carContext.getString(R.string.car_permission_phone_hint),
                                CarToast.LENGTH_LONG
                            ).show()
                        }
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_offline))
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
                            CarOfflineRegionsScreen(carContext, dataSource)
                        )
                    }
                    .build()
            )
            .build()
    }

    private fun buildStatusMessageTemplate(message: String): Template {
        val safeMessage = message.trim().ifBlank {
            carContext.getString(R.string.car_location_unavailable_message)
        }
        return MessageTemplate.Builder(safeMessage)
            .setCompatHeader(carContext, carContext.getString(R.string.app_name), Action.APP_ICON)
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_refresh))
                    .setFlags(Action.FLAG_PRIMARY)
                    .setOnClickListener { loadTrails(forceRefresh = true) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_offline))
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
                            CarOfflineRegionsScreen(carContext, dataSource)
                        )
                    }
                    .build()
            )
            .build()
    }
}
