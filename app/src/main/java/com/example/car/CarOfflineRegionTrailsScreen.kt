package com.example.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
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
import com.example.domain.model.OfflineRegion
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
    private val dataSource: CarTrailDataSource
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null
    private var isLoading = true
    private var loadedFeed: CarTrailFeed.Loaded? = null
    private var errorMessage: String? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        loadTrails(notifyTemplateUpdate = false)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        loadJob?.cancel()
        screenScope.cancel()
    }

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
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val regionTitle = region.name.trim().ifBlank {
            carContext.getString(R.string.car_title_offline_regions)
        }
        val canShowLocationDot = dataSource.hasLocationPermission()

        val currentError = errorMessage
        if (!isLoading && currentError != null && loadedFeed == null) {
            return MessageTemplate.Builder(currentError)
                .setCompatHeader(carContext, regionTitle, Action.BACK)
                .addAction(
                    Action.Builder()
                        .setTitle(carContext.getString(R.string.car_action_retry))
                        .setFlags(Action.FLAG_PRIMARY)
                        .setOnClickListener { loadTrails() }
                        .build()
                )
                .build()
        }

        val builder = PlaceListMapTemplate.Builder()
            .setTitle(regionTitle)
            .setHeaderAction(Action.BACK)
            .setCurrentLocationEnabled(canShowLocationDot)
            .setOnContentRefreshListener { loadTrails() }

        val currentFeed = loadedFeed
        if (isLoading || currentFeed == null) {
            return builder.setLoading(true).build()
        }

        val unit = dataSource.currentMeasurementUnit()
        val itemList = CarTemplateHelpers.buildTrailPlaceItemList(
            carContext = carContext,
            trails = currentFeed.trails,
            unit = unit,
            emptyMessage = carContext.getString(R.string.car_empty_nearby_trails),
            onTrailSelected = { trail ->
                CarTemplateHelpers.safePush(
                    screenManager,
                    CarTrailDetailScreen(carContext, trail, unit)
                )
            }
        )
        if (CarTemplateHelpers.isValidCoordinate(currentFeed.originLat, currentFeed.originLon)) {
            val anchor = Place.Builder(CarLocation.create(currentFeed.originLat, currentFeed.originLon))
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
}
