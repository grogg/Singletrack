package com.example.car

import androidx.car.app.CarContext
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
import androidx.lifecycle.LifecycleOwner
import com.example.R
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
        loadTrails(forceRefresh = false)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        screenScope.cancel()
    }

    fun loadTrails(forceRefresh: Boolean) {
        loadJob?.cancel()
        isLoading = true
        invalidate()
        loadJob = screenScope.launch {
            val result = runCatching {
                dataSource.loadNearbyTrails(forceRefresh = forceRefresh)
            }.getOrElse { err ->
                CarTrailFeed.Error(err.localizedMessage ?: "Unable to load nearby trails.")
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
                        screenManager.push(CarOfflineRegionsScreen(carContext, dataSource))
                    }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_rides))
                    .setOnClickListener {
                        screenManager.push(CarRecentRidesScreen(carContext, dataSource))
                    }
                    .build()
            )
            .build()

        if (isLoading && feed == null) {
            return PlaceListMapTemplate.Builder()
                .setTitle(carContext.getString(R.string.car_title_nearby_trails))
                .setHeaderAction(Action.APP_ICON)
                .setActionStrip(actionStrip)
                .setLoading(true)
                .build()
        }

        return when (val currentFeed = feed) {
            is CarTrailFeed.Loaded -> buildLoadedMapTemplate(currentFeed, actionStrip)
            CarTrailFeed.PermissionMissing -> buildStatusMessageTemplate(
                carContext.getString(R.string.car_location_permission_message)
            )
            CarTrailFeed.LocationUnavailable -> buildStatusMessageTemplate(
                carContext.getString(R.string.car_location_unavailable_message)
            )
            is CarTrailFeed.Error -> buildStatusMessageTemplate(currentFeed.message)
            null -> PlaceListMapTemplate.Builder()
                .setTitle(carContext.getString(R.string.car_title_nearby_trails))
                .setHeaderAction(Action.APP_ICON)
                .setActionStrip(actionStrip)
                .setLoading(true)
                .build()
        }
    }

    private fun buildLoadedMapTemplate(
        loaded: CarTrailFeed.Loaded,
        actionStrip: ActionStrip
    ): Template {
        val unit = dataSource.currentMeasurementUnit()
        val builder = PlaceListMapTemplate.Builder()
            .setTitle(loaded.originLabel.ifBlank { carContext.getString(R.string.car_title_nearby_trails) })
            .setHeaderAction(Action.APP_ICON)
            .setActionStrip(actionStrip)
            .setCurrentLocationEnabled(loaded.hasLiveLocation)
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
                screenManager.push(CarTrailDetailScreen(carContext, trail, unit))
            }
        )
        val anchor = Place.Builder(CarLocation.create(loaded.originLat, loaded.originLon))
            .setMarker(
                PlaceMarker.Builder()
                    .setColor(CarColor.SECONDARY)
                    .build()
            )
            .build()

        return builder
            .setAnchor(anchor)
            .setItemList(itemList)
            .build()
    }

    private fun buildStatusMessageTemplate(message: String): Template {
        return MessageTemplate.Builder(message)
            .setTitle(carContext.getString(R.string.app_name))
            .setHeaderAction(Action.APP_ICON)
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
                        screenManager.push(CarOfflineRegionsScreen(carContext, dataSource))
                    }
                    .build()
            )
            .build()
    }
}
