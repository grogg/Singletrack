package com.example.car

import android.Manifest
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarLocation
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.car.CarTemplateHelpers.setCompatHeader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CarNearbyTrailsScreen(
    carContext: CarContext,
    private val dataSource: CarTrailDataSource
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null
    private var isLoading: Boolean = true
    private var feed: CarTrailFeed? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        loadTrails(forceRefresh = false, notifyTemplateUpdate = false)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        loadJob?.cancel()
        screenScope.cancel()
    }

    fun loadTrails(forceRefresh: Boolean, notifyTemplateUpdate: Boolean = true) {
        loadJob?.cancel()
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
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val actionStrip = ActionStrip.Builder()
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

        val canShowLocationDot = dataSource.hasLocationPermission()

        if (isLoading && feed == null) {
            return PlaceListMapTemplate.Builder()
                .setTitle(carContext.getString(R.string.car_title_nearby_trails))
                .setHeaderAction(Action.APP_ICON)
                .setActionStrip(actionStrip)
                .setCurrentLocationEnabled(canShowLocationDot)
                .setLoading(true)
                .build()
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
            null -> PlaceListMapTemplate.Builder()
                .setTitle(carContext.getString(R.string.car_title_nearby_trails))
                .setHeaderAction(Action.APP_ICON)
                .setActionStrip(actionStrip)
                .setCurrentLocationEnabled(canShowLocationDot)
                .setLoading(true)
                .build()
        }
    }

    private fun buildLoadedMapTemplate(
        loaded: CarTrailFeed.Loaded,
        actionStrip: ActionStrip,
        canShowLocationDot: Boolean
    ): Template {
        val unit = dataSource.currentMeasurementUnit()
        val builder = PlaceListMapTemplate.Builder()
            .setTitle(loaded.originLabel.trim().ifBlank { carContext.getString(R.string.car_title_nearby_trails) })
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(actionStrip)
            .setCurrentLocationEnabled(canShowLocationDot)
            .setOnContentRefreshListener { loadTrails(forceRefresh = true) }

        if (isLoading) {
            return builder.setLoading(true).build()
        }

        val itemList = CarTemplateHelpers.buildTrailPlaceItemList(
            carContext = carContext,
            trails = loaded.trails,
            unit = unit,
            emptyMessage = carContext.getString(R.string.car_empty_nearby_trails),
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
