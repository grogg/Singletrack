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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.example.R
import com.example.car.CarTemplateHelpers.setCompatHeader
import com.example.data.location.RideNotificationSnapshot
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.ui.components.FormatUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class CarRecentRidesScreen(
    carContext: CarContext,
    private val dataSource: CarTrailDataSource
) : Screen(carContext), DefaultLifecycleObserver {

    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null
    private var isLoading = true
    private var rides: List<RecordedRide> = emptyList()
    private var activeSnapshot: RideNotificationSnapshot? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        loadRides(notifyTemplateUpdate = false)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        loadJob?.cancel()
        screenScope.cancel()
    }

    private fun loadRides(notifyTemplateUpdate: Boolean = true) {
        loadJob?.cancel()
        isLoading = true
        if (notifyTemplateUpdate && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            invalidate()
        }
        loadJob = screenScope.launch {
            activeSnapshot = dataSource.activeRideSnapshot()
                ?.takeIf { it.status != RideRecordingStatus.IDLE }
            rides = try {
                dataSource.loadRecentRides()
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
            .setCompatHeader(carContext, carContext.getString(R.string.car_title_recent_rides), Action.BACK)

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
            val title = active.trailName?.trim()?.takeIf { it.isNotBlank() }?.let { "$stateLabel: $it" } ?: stateLabel
            val safeDist = active.distanceMiles.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val safeSpeed = active.currentSpeedMph.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val metricsLine = listOf(
                FormatUtils.formatDuration(active.elapsedSeconds),
                FormatUtils.formatDistance(safeDist, unit, decimals = 2),
                FormatUtils.formatSpeed(safeSpeed, unit)
            ).joinToString(" • ")
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(title)
                    .addText(metricsLine)
                    .setOnClickListener {
                        runCatching {
                            CarToast.makeText(carContext, metricsLine, CarToast.LENGTH_SHORT).show()
                        }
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
                val rideTitle = ride.title.trim().ifBlank { "MTB Ride" }
                val cleanTrail = ride.trailName?.trim()?.takeIf { it.isNotEmpty() }
                val safeDist = ride.distanceMiles.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val safeClimb = ride.elevationGainFeet.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                val baseSummary = listOf(
                    FormatUtils.formatDistance(safeDist, unit, decimals = 2),
                    FormatUtils.formatDuration(ride.durationSeconds),
                    FormatUtils.formatElevation(safeClimb, unit, prefix = "+")
                ).joinToString(" • ")
                val summary = if (cleanTrail != null && !cleanTrail.equals(rideTitle, ignoreCase = true)) {
                    "Trail: $cleanTrail • $baseSummary"
                } else {
                    baseSummary
                }
                val dateLine = FormatUtils.formatDateTimeRange(ride.startTimeMillis, ride.endTimeMillis)
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(rideTitle)
                        .addText(summary)
                        .addText(dateLine)
                        .setBrowsable(true)
                        .setOnClickListener {
                            CarTemplateHelpers.safePush(
                                screenManager,
                                CarRideDetailScreen(carContext, ride, unit)
                            )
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
        val rideTitle = ride.trailName?.trim()?.takeIf { it.isNotBlank() }
            ?: ride.title.trim().ifBlank { "MTB Ride" }
        val safeDist = ride.distanceMiles.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val safeAvg = ride.avgSpeedMph.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val safeMax = ride.maxSpeedMph.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val safeClimb = ride.elevationGainFeet.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0

        val cleanTrail = ride.trailName?.trim()?.takeIf { it.isNotEmpty() }
        val baseDistanceAndTime = "${FormatUtils.formatDistance(safeDist, measurementUnit, decimals = 2)} • ${FormatUtils.formatDuration(ride.durationSeconds)}"
        val distanceAndTime = if (cleanTrail != null && !cleanTrail.equals(rideTitle, ignoreCase = true)) {
            "Trail: $cleanTrail • $baseDistanceAndTime"
        } else {
            baseDistanceAndTime
        }
        val speedAndClimb = "Avg ${FormatUtils.formatSpeed(safeAvg, measurementUnit)} • Max ${FormatUtils.formatSpeed(safeMax, measurementUnit)} • ${FormatUtils.formatElevation(safeClimb, measurementUnit, prefix = "+")}"
        val recordedAt = FormatUtils.formatDateTimeRange(ride.startTimeMillis, ride.endTimeMillis)

        val paneBuilder = Pane.Builder()
            .addRow(
                Row.Builder()
                    .setTitle(if (cleanTrail != null) "Trail & Distance" else "Distance & Duration")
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
                    .setTitle("Ride Time")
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

        val startPoint = ride.routePoints.firstOrNull {
            CarTemplateHelpers.isValidCoordinate(it.lat, it.lon)
        }
        if (startPoint != null) {
            val actionBuilder = Action.Builder()
                .setTitle(carContext.getString(R.string.car_action_drive_to_start))
                .setBackgroundColor(CarColor.PRIMARY)
                .setOnClickListener {
                    CarTemplateHelpers.navigateToTrailhead(
                        carContext = carContext,
                        lat = startPoint.lat,
                        lon = startPoint.lon,
                        label = rideTitle
                    )
                }
            if (CarTemplateHelpers.supportsPrimaryActionFlag(carContext)) {
                actionBuilder.setFlags(Action.FLAG_PRIMARY)
            }
            paneBuilder.addAction(actionBuilder.build())
        }

        return PaneTemplate.Builder(paneBuilder.build())
            .setCompatHeader(carContext, rideTitle, Action.BACK)
            .build()
    }
}
