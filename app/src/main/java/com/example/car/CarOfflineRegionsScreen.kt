package com.example.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.domain.model.OfflineRegion
import com.example.ui.components.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CarOfflineRegionsScreen(
    carContext: CarContext,
    private val dataSource: CarTrailDataSource
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var isLoading = true
    private var regions: List<OfflineRegion> = emptyList()

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        loadRegions()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        screenScope.cancel()
    }

    private fun loadRegions() {
        isLoading = true
        invalidate()
        screenScope.launch {
            regions = runCatching { dataSource.loadOfflineRegions() }.getOrDefault(emptyList())
            isLoading = false
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_title_offline_regions))
            .setHeaderAction(Action.BACK)

        if (isLoading) {
            return builder.setLoading(true).build()
        }

        val unit = dataSource.currentMeasurementUnit()
        val listBuilder = ItemList.Builder()
        if (regions.isEmpty()) {
            listBuilder.setNoItemsMessage(carContext.getString(R.string.car_empty_offline_regions))
        } else {
            val maxItems = CarTemplateHelpers.resolveContentLimit(
                carContext,
                ConstraintManager.CONTENT_LIMIT_TYPE_LIST
            )
            regions.take(maxItems).forEach { region ->
                val radiusLabel = FormatUtils.formatRadiusShort(region.radiusMiles, unit)
                val geomLabel = if (region.hasFullGeometry) "Full trail routes" else "Trailheads"
                val row = Row.Builder()
                    .setTitle(region.name)
                    .addText("${region.trailCount} trails • $radiusLabel radius")
                    .addText("$geomLabel • ${FormatUtils.formatBytes(region.approxSizeBytes)}")
                    .setOnClickListener {
                        screenManager.push(
                            CarOfflineRegionTrailsScreen(carContext, region, dataSource)
                        )
                    }
                    .build()
                listBuilder.addItem(row)
            }
        }

        return builder
            .setSingleList(listBuilder.build())
            .build()
    }
}
