package com.example.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Pane
import androidx.car.app.model.PaneTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.data.location.RideNotificationSnapshot
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.ui.components.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CarRecentRidesScreen(
    carContext: CarContext,
    private val dataSource: CarTrailDataSource
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var isLoading = true
    private var rides: List<RecordedRide> = emptyList()
    private var activeSnapshot: RideNotificationSnapshot? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        loadRides()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        screenScope.cancel()
    }

    private fun loadRides() {
        isLoading = true
        invalidate()
        screenScope.launch {
            activeSnapshot = dataSource.activeRideSnapshot()
                ?.takeIf { it.status != RideRecordingStatus.IDLE }
            rides = runCatching { dataSource.loadRecentRides() }.getOrDefault(emptyList())
            isLoading = false
            invalidate()
        }
    }

    override fun onGetTemplate(): Template {
        val builder = ListTemplate.Builder()
            .setTitle(carContext.getString(R.string.car_title_recent_rides))
            .setHeaderAction(Action.BACK)

        if (isLoading) {
            return builder.setLoading(true).build()
        }

        val unit = dataSource.currentMeasurementUnit()
        val maxItems = CarTemplateHelpers.resolveContentLimit(
            carContext,
            ConstraintManager.CONTENT_LIMIT_TYPE_LIST
        )
        val listBuilder = ItemList.Builder()
        var addedCount = 0

        activeSnapshot?.let { active ->
            val stateLabel = if (active.status == RideRecordingStatus.PAUSED) "Paused Ride" else "Active Ride"
            val title = active.trailName?.takeIf { it.isNotBlank() }?.let { "$stateLabel: $it" } ?: stateLabel
            val metricsLine = listOf(
                FormatUtils.formatDuration(active.elapsedSeconds),
                FormatUtils.formatDistance(active.distanceMiles, unit, decimals = 2),
                FormatUtils.formatSpeed(active.currentSpeedMph, unit)
            ).joinToString(" • ")
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(title)
                    .addText(metricsLine)
                    .setOnClickListener {
                        CarToast.makeText(carContext, metricsLine, CarToast.LENGTH_SHORT).show()
                    }
                    .build()
            )
            addedCount++
        }

        val remainingSlots = (maxItems - addedCount).coerceAtLeast(0)
        if (rides.isEmpty() && addedCount == 0) {
            listBuilder.setNoItemsMessage(carContext.getString(R.string.car_empty_recent_rides))
        } else {
            rides.take(remainingSlots).forEach { ride ->
                val summary = listOf(
                    FormatUtils.formatDistance(ride.distanceMiles, unit, decimals = 2),
                    FormatUtils.formatDuration(ride.durationSeconds),
                    FormatUtils.formatElevation(ride.elevationGainFeet, unit, prefix = "+")
                ).joinToString(" • ")
                val dateLine = FormatUtils.formatTimestamp(ride.startTimeMillis)
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(ride.title)
                        .addText(summary)
                        .addText(dateLine)
                        .setOnClickListener {
                            screenManager.push(CarRideDetailScreen(carContext, ride, unit))
                        }
                        .build()
                )
            }
        }

        return builder
            .setSingleList(listBuilder.build())
            .build()
    }
}

class CarRideDetailScreen(
    carContext: CarContext,
    private val ride: RecordedRide,
    private val measurementUnit: MeasurementUnit
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val distanceAndTime = "${FormatUtils.formatDistance(ride.distanceMiles, measurementUnit, decimals = 2)} • ${FormatUtils.formatDuration(ride.durationSeconds)}"
        val speedAndClimb = "Avg ${FormatUtils.formatSpeed(ride.avgSpeedMph, measurementUnit)} • Max ${FormatUtils.formatSpeed(ride.maxSpeedMph, measurementUnit)} • ${FormatUtils.formatElevation(ride.elevationGainFeet, measurementUnit, prefix = "+")}"
        val recordedAt = FormatUtils.formatTimestamp(ride.startTimeMillis)

        val paneBuilder = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle("Distance & Duration")
                    .addText(distanceAndTime)
                    .build()
            )
            .addRow(
                Row.Builder()
                    .setTitle("Speed & Elevation")
                    .addText(speedAndClimb)
                    .build()
            )
            .addRow(
                Row.Builder()
                    .setTitle("Recorded")
                    .addText(recordedAt)
                    .build()
            )

        val sensorStats = buildList {
            ride.avgHeartRateBpm?.let { add("Avg $it bpm") }
            ride.avgCadenceRpm?.let { add("Avg $it rpm") }
        }.joinToString(" • ")
        if (sensorStats.isNotBlank()) {
            paneBuilder.addRow(
                Row.Builder()
                    .setTitle("Sensors")
                    .addText(sensorStats)
                    .build()
            )
        }

        val startPoint = ride.routePoints.firstOrNull()
        if (startPoint != null) {
            paneBuilder.addAction(
                Action.Builder()
                    .setTitle(carContext.getString(R.string.car_action_drive_to_start))
                    .setBackgroundColor(CarColor.PRIMARY)
                    .setFlags(Action.FLAG_PRIMARY)
                    .setOnClickListener {
                        CarTemplateHelpers.navigateToTrailhead(
                            carContext = carContext,
                            lat = startPoint.lat,
                            lon = startPoint.lon,
                            label = ride.trailName ?: ride.title
                        )
                    }
                    .build()
            )
        }

        return PaneTemplate.Builder(paneBuilder.build())
            .setTitle(ride.trailName?.takeIf { it.isNotBlank() } ?: ride.title)
            .setHeaderAction(Action.BACK)
            .build()
    }
}
