package com.example.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarLocation
import androidx.car.app.model.Place
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.PlaceMarker
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.domain.model.OfflineRegion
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

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        loadTrails()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        screenScope.cancel()
    }

    private fun loadTrails() {
        loadJob?.cancel()
        isLoading = true
        invalidate()
        loadJob = screenScope.launch {
            val result = runCatching { dataSource.loadOfflineRegionTrails(region) }.getOrNull()
            if (result is CarTrailFeed.Loaded) {
                loadedFeed = result
            }
            isLoading = false
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = PlaceListMapTemplate.Builder()
            .setTitle(region.name)
            .setHeaderAction(Action.BACK)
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
                screenManager.push(CarTrailDetailScreen(carContext, trail, unit))
            }
        )
        val anchor = Place.Builder(CarLocation.create(currentFeed.originLat, currentFeed.originLon))
            .setMarker(
                PlaceMarker.Builder()
                    .setColor(CarColor.SECONDARY)
                    .build()
            )
            .build()

        return builder
            .setCurrentLocationEnabled(currentFeed.hasLiveLocation)
            .setAnchor(anchor)
            .setItemList(itemList)
            .build()
    }
}
