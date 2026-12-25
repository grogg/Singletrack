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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.car.CarTemplateHelpers.setCompatHeader
import com.example.domain.model.OfflineRegion
import com.example.ui.components.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CarOfflineRegionsScreen(
    carContext: CarContext,
    private val dataSource: CarTrailDataSource
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null
    private var isLoading = true
    private var regions: List<OfflineRegion> = emptyList()

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        loadRegions(notifyTemplateUpdate = false)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        loadJob?.cancel()
        screenScope.cancel()
    }

    private fun loadRegions(notifyTemplateUpdate: Boolean = true) {
        loadJob?.cancel()
        isLoading = true
        if (notifyTemplateUpdate && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            invalidate()
        }
        loadJob = screenScope.launch {
            regions = try {
                dataSource.loadOfflineRegions()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
            isLoading = false
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                invalidate()
            }
        }
    }

    override fun onGetTemplate(): Template {
        val builder = ListTemplate.Builder()
            .setCompatHeader(carContext, carContext.getString(R.string.car_title_offline_regions), Action.BACK)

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
                val regionTitle = region.name.trim().ifBlank { "Offline Region" }
                val safeRadius = region.radiusMiles.takeIf { it.isFinite() && it > 0.0 } ?: 20.0
                val radiusLabel = FormatUtils.formatRadiusShort(safeRadius, unit)
                val geomLabel = if (region.hasFullGeometry) "Full trail routes" else "Trailheads"
                val safeBytes = region.approxSizeBytes.coerceAtLeast(0L)
                val row = Row.Builder()
                    .setTitle(regionTitle)
                    .addText("${region.trailCount.coerceAtLeast(0)} trails • $radiusLabel radius")
                    .addText("$geomLabel • ${FormatUtils.formatBytes(safeBytes)}")
                    .setBrowsable(true)
                    .setOnClickListener {
                        CarTemplateHelpers.safePush(
                            screenManager,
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
