package com.example.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.location.Location
import android.net.Uri
import com.example.data.audio.VoiceCueAlertEngine
import com.example.data.audio.VoiceCueSpeaker
import com.example.data.bluetooth.BleCyclingSensorManager
import com.example.data.bluetooth.CscSensorReading
import com.example.data.bluetooth.HrSensorReading
import com.example.data.export.GpxExporter
import com.example.data.health.HealthConnectSyncManager
import com.example.data.location.LocationProvider
import com.example.data.location.RideRecordingService
import com.example.data.location.RideTracker
import com.example.data.repository.GpxNavigationEngine
import com.example.data.repository.RideRepository
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.GeoPoint
import com.example.domain.model.GpxNavigationState
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.domain.model.Trail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class RideRecordingController(
    private val application: Application,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<MainUiState>,
    private val rideRepository: RideRepository,
    private val locationProvider: LocationProvider,
    private val rideTracker: RideTracker,
    private val bleSensorManager: BleCyclingSensorManager,
    private val healthConnectSyncManager: HealthConnectSyncManager,
    private val voiceCueAlertEngine: VoiceCueAlertEngine,
    private val voiceCueSpeaker: VoiceCueSpeaker,
    private val onConnectPairedSensors: () -> Unit,
    private val onSyncGpxGpsLoop: () -> Unit,
    private val onGpxTransitionDuringRide: (GpxNavigationState, GpxNavigationState) -> Unit,
    private val onSyncHealthHrPolling: (RideRecordingStatus) -> Unit = {},
    private val onEnrichSavedRide: suspend (RecordedRide) -> RecordedRide = { it },
    private val onHealthConnectStatusUpdated: () -> Unit = {}
) {
    private var rideTimerJob: Job? = null
    private var rideGpsJob: Job? = null
    private var trailMatchJob: Job? = null
    private var hasExplicitTrailName: Boolean = false
    private var lastTrailMatchPointCount: Int = 0
    private val rideAccumulator = RideRecordingAccumulator()

    fun startRideForTrail(trail: Trail) {
        uiState.update {
            it.copy(
                selectedTrail = null,
                isArchivedRidesOpen = false,
                currentDestination = AppDestination.RIDE
            )
        }
        if (uiState.value.activeRide.status == RideRecordingStatus.IDLE) {
            startRide(trailName = trail.name)
        } else {
            uiState.update {
                it.copy(snackbarMessage = "Finish or discard your current ride before starting a new one.")
            }
        }
    }

    fun startRide(trailName: String? = null) {
        if (!locationProvider.hasLocationPermission()) {
            uiState.update {
                it.copy(snackbarMessage = "Location permission is required to record your GPS ride.")
            }
            return
        }
        cancelRideJobs()
        rideAccumulator.reset()
        hasExplicitTrailName = !trailName.isNullOrBlank()
        lastTrailMatchPointCount = 0
        voiceCueAlertEngine.resetRideMilestones()
        onConnectPairedSensors()
        val paired = bleSensorManager.sensorState.value.pairedSensor
        val pairedHr = bleSensorManager.sensorState.value.pairedHrSensor
        val now = System.currentTimeMillis()
        uiState.update { state ->
            state.copy(
                isRecordingScreenOpen = if (state.openRecordingScreenOnStart) true else state.isRecordingScreenOpen,
                activeRide = ActiveRideMetrics(
                    status = RideRecordingStatus.RECORDING,
                    targetTrailName = trailName,
                    startTimeMillis = now,
                    sensorSourceLabel = paired?.name,
                    hrSensorSourceLabel = pairedHr?.name
                )
            )
        }
        launchRideLoops()
        onSyncGpxGpsLoop()
        onSyncHealthHrPolling(RideRecordingStatus.RECORDING)
        syncRecordingNotification()
    }

    fun pauseRide() {
        cancelRideJobs()
        rideAccumulator.onPauseOrResumeResetMotionBaseline()
        onSyncHealthHrPolling(RideRecordingStatus.PAUSED)
        uiState.update { state ->
            state.copy(
                activeRide = state.activeRide.copy(
                    status = RideRecordingStatus.PAUSED,
                    currentSpeedMph = 0.0,
                    currentCadenceRpm = null,
                    currentHeartRateBpm = null
                )
            )
        }
        onSyncGpxGpsLoop()
        syncRecordingNotification()
    }

    fun resumeRide() {
        if (uiState.value.activeRide.status != RideRecordingStatus.PAUSED) return
        rideAccumulator.onPauseOrResumeResetMotionBaseline()
        uiState.update { it.copy(activeRide = it.activeRide.copy(status = RideRecordingStatus.RECORDING)) }
        launchRideLoops()
        onSyncGpxGpsLoop()
        onSyncHealthHrPolling(RideRecordingStatus.RECORDING)
        syncRecordingNotification()
    }

    fun discardRide() {
        cancelRideJobs()
        onSyncHealthHrPolling(RideRecordingStatus.IDLE)
        rideAccumulator.reset()
        hasExplicitTrailName = false
        lastTrailMatchPointCount = 0
        voiceCueAlertEngine.resetRideMilestones()
        if (!uiState.value.gpxNavigation.isNavigating) voiceCueSpeaker.stop()
        uiState.update {
            it.copy(activeRide = ActiveRideMetrics(), isRecordingScreenOpen = false, snackbarMessage = "Ride discarded")
        }
        onSyncGpxGpsLoop()
        RideRecordingService.stopNotification(application)
    }

    fun finishAndSaveRide() {
        val current = uiState.value.activeRide
        if (current.status == RideRecordingStatus.IDLE) return

        val explicitTrail = hasExplicitTrailName
        hasExplicitTrailName = false
        lastTrailMatchPointCount = 0

        cancelRideJobs()
        onSyncHealthHrPolling(RideRecordingStatus.IDLE)
        voiceCueAlertEngine.resetRideMilestones()
        if (!uiState.value.gpxNavigation.isNavigating) voiceCueSpeaker.stop()

        val baseRide = rideAccumulator.finishAndBuildRecordedRide(current)
        uiState.update { it.copy(activeRide = ActiveRideMetrics(), isRecordingScreenOpen = false) }
        onSyncGpxGpsLoop()
        RideRecordingService.stopNotification(application)

        scope.launch {
            val trailResolved = RideTrailMatcher.resolveRideTrailMetadata(
                ride = baseRide,
                hadExplicitTrailName = explicitTrail,
                activeTrails = uiState.value.trails,
                rideRepository = rideRepository
            )
            val resolvedRide = onEnrichSavedRide(trailResolved)
            rideRepository.saveRide(resolvedRide)
            val state = uiState.value
            val willAutoHealthConnect = state.autoSyncToHealthConnect && state.healthConnectStatus.permissionsGranted

            if (willAutoHealthConnect) {
                syncRideToHealthConnect(resolvedRide)
            } else {
                val msg = if (state.healthConnectStatus.permissionsGranted) {
                    "Ride saved!"
                } else {
                    "Ride saved! Connect Health Connect to sync with Google Fit."
                }
                uiState.update { it.copy(snackbarMessage = msg) }
            }
        }
    }

    fun refreshHealthConnectStatus() {
        scope.launch {
            val status = healthConnectSyncManager.getStatus()
            uiState.update { it.copy(healthConnectStatus = status) }
            onHealthConnectStatusUpdated()
        }
    }

    fun syncRideToHealthConnect(ride: RecordedRide) {
        scope.launch {
            uiState.update { it.copy(syncingRideId = ride.id) }
            val result = healthConnectSyncManager.syncRide(ride)
            result.onSuccess { sessionId ->
                rideRepository.markRideSynced(ride.id, sessionId)
                uiState.update {
                    it.copy(
                        syncingRideId = null,
                        snackbarMessage = "Synced \"${ride.title}\" to Health Connect (Google Fit)"
                    )
                }
            }.onFailure { err ->
                refreshHealthConnectStatus()
                uiState.update {
                    it.copy(
                        syncingRideId = null,
                        snackbarMessage = "Sync failed: ${err.localizedMessage ?: "Health Connect error"}"
                    )
                }
            }
        }
    }

    fun setRideArchived(ride: RecordedRide, archived: Boolean) {
        scope.launch {
            rideRepository.setRideArchived(ride.id, archived)
            uiState.update { state ->
                val closeDetail = archived &&
                    state.currentDestination == AppDestination.RIDE &&
                    state.selectedRide?.id == ride.id
                state.copy(
                    selectedRide = if (closeDetail) null else state.selectedRide,
                    isFullScreenRideMap = if (closeDetail) false else state.isFullScreenRideMap,
                    snackbarMessage = if (archived) {
                        "\"${ride.title}\" archived (kept in Logs)"
                    } else {
                        "\"${ride.title}\" restored to Ride tab"
                    }
                )
            }
        }
    }

    fun deleteRide(rideId: String) {
        scope.launch {
            rideRepository.deleteRide(rideId)
            uiState.update { it.copy(snackbarMessage = "Ride deleted") }
        }
    }

    fun saveRideGpxToUri(uri: Uri, ride: RecordedRide) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { GpxExporter.writeGpxToUri(application, uri, ride) }
                uiState.update { it.copy(snackbarMessage = "Saved ${GpxExporter.buildSuggestedFileName(ride)}") }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val detail = err.localizedMessage ?: "Write error"
                uiState.update { it.copy(snackbarMessage = "Failed to save GPX: $detail") }
            }
        }
    }

    fun shareRideGpx(ride: RecordedRide, onChooserReady: (Intent) -> Unit) {
        scope.launch {
            val intent = try {
                withContext(Dispatchers.IO) { GpxExporter.buildShareGpxIntent(application, ride) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Exception) {
                val detail = err.localizedMessage ?: "Export error"
                uiState.update { it.copy(snackbarMessage = "Could not share GPX: $detail") }
                return@launch
            }
            try {
                onChooserReady(intent)
            } catch (err: Exception) {
                val detail = err.localizedMessage ?: "No compatible app"
                uiState.update { it.copy(snackbarMessage = "Could not share GPX: $detail") }
            }
        }
    }

    fun processBleSensorReading(reading: CscSensorReading) {
        if (uiState.value.activeRide.status != RideRecordingStatus.RECORDING) return
        var updatedRideSnapshot: ActiveRideMetrics? = null
        uiState.update { state ->
            val current = state.activeRide
            if (current.status != RideRecordingStatus.RECORDING) return@update state
            val updatedRide = rideAccumulator.applyCscReading(current, reading)
            updatedRideSnapshot = updatedRide
            state.copy(activeRide = updatedRide)
        }
        updatedRideSnapshot?.let { maybeSpeakDistanceMilestone(it) }
    }

    fun processBleHrReading(reading: HrSensorReading) {
        if (uiState.value.activeRide.status != RideRecordingStatus.RECORDING) return
        uiState.update { state ->
            val current = state.activeRide
            if (current.status != RideRecordingStatus.RECORDING) return@update state
            state.copy(activeRide = rideAccumulator.applyHrReading(current, reading))
        }
    }

    fun applyHealthHrReading(reading: HrSensorReading) {
        if (uiState.value.activeRide.status != RideRecordingStatus.RECORDING) return
        if (bleSensorManager.getLatestFreshHeartRate() != null) return
        uiState.update { state ->
            val current = state.activeRide
            if (current.status != RideRecordingStatus.RECORDING) return@update state
            state.copy(activeRide = rideAccumulator.applyHrReading(current, reading, isExternalHealthConnect = true))
        }
    }

    fun syncRecordingNotification() {
        val state = uiState.value
        val activeRide = state.activeRide
        if (activeRide.status == RideRecordingStatus.IDLE) {
            RideRecordingService.stopNotification(application)
        } else {
            RideRecordingService.syncNotification(
                context = application,
                activeRide = activeRide,
                measurementUnit = state.measurementUnit
            )
        }
    }

    fun clear() {
        cancelRideJobs()
        RideRecordingService.stopNotification(application)
    }

    private fun cancelRideJobs() {
        rideTimerJob?.cancel()
        rideGpsJob?.cancel()
        trailMatchJob?.cancel()
    }

    private fun launchRideLoops() {
        rideTimerJob?.cancel()
        rideGpsJob?.cancel()

        rideTimerJob = scope.launch {
            while (isActive) {
                delay(1000L)
                val now = System.currentTimeMillis()
                val hasFreshWheel = bleSensorManager.hasFreshWheelReading(now)
                val hasFreshCrank = bleSensorManager.getLatestFreshCadence(now) != null
                val hasFreshBleHr = bleSensorManager.getLatestFreshHeartRate(now) != null
                var didTick = false
                uiState.update { state ->
                    if (state.activeRide.status == RideRecordingStatus.RECORDING) {
                        didTick = true
                        state.copy(
                            activeRide = rideAccumulator.applyTimerTick(
                                state.activeRide, now, hasFreshWheel, hasFreshCrank, hasFreshBleHr
                            )
                        )
                    } else {
                        state
                    }
                }
                if (didTick) syncRecordingNotification()
            }
        }

        rideGpsJob = scope.launch {
            rideTracker.trackLocationUpdates()
                .catch { err ->
                    uiState.update { it.copy(snackbarMessage = "GPS tracking error: ${err.localizedMessage ?: "Unavailable"}") }
                }
                .collect { location -> processNewRideLocation(location) }
        }
    }

    private fun processNewRideLocation(location: Location) {
        if (uiState.value.activeRide.status != RideRecordingStatus.RECORDING) return
        if (location.hasAccuracy() && location.accuracy > RideRecordingAccumulator.GPS_MAX_ACCURACY_METERS) return

        val now = System.currentTimeMillis()
        val usingWheelSensor = bleSensorManager.hasFreshWheelReading(now)
        val freshCadence = bleSensorManager.getLatestFreshCadence(now)
        val freshHeartRate = bleSensorManager.getLatestFreshHeartRate(now)
        val freshWheelSpeedMps = if (usingWheelSensor) {
            bleSensorManager.sensorState.value.liveSpeedMph?.let { (it / RideRecordingAccumulator.MPS_TO_MPH).toFloat() }
        } else {
            null
        }

        val delta = rideAccumulator.recordLocationSample(
            fallbackLastPoint = uiState.value.activeRide.points.lastOrNull(),
            latitude = location.latitude,
            longitude = location.longitude,
            altitudeMeters = if (location.hasAltitude()) location.altitude else null,
            gpsSpeedMps = if (location.hasSpeed()) location.speed else null,
            freshWheelSpeedMps = freshWheelSpeedMps,
            freshCadence = freshCadence,
            freshHeartRate = freshHeartRate,
            usingWheelSensor = usingWheelSensor,
            nowMillis = now
        )

        var gpxTransition: Pair<GpxNavigationState, GpxNavigationState>? = null
        var updatedRideSnapshot: ActiveRideMetrics? = null
        var trailsForMatch: List<Trail> = emptyList()

        uiState.update { state ->
            val current = state.activeRide
            if (current.status != RideRecordingStatus.RECORDING) return@update state

            val prevGpxNav = state.gpxNavigation
            val nextGpxNav = if (prevGpxNav.isNavigating && prevGpxNav.track != null) {
                val heading = if (location.hasBearing()) location.bearing else prevGpxNav.userHeadingDegrees
                GpxNavigationEngine.updateNavigationProgress(
                    previousState = prevGpxNav,
                    track = prevGpxNav.track,
                    userLat = location.latitude,
                    userLon = location.longitude,
                    userHeadingDegrees = heading
                ).also { gpxTransition = prevGpxNav to it }
            } else {
                prevGpxNav
            }

            val updatedRide = rideAccumulator.applyLocationDelta(
                current = current,
                delta = delta,
                usingWheelSensor = usingWheelSensor,
                bleLiveSpeedMph = state.bleSensorState.liveSpeedMph
            )

            trailsForMatch = state.trails
            updatedRideSnapshot = updatedRide
            state.copy(gpxNavigation = nextGpxNav, activeRide = updatedRide)
        }

        val pts = delta.pointsSnapshot
        if (!hasExplicitTrailName && pts != null && trailsForMatch.isNotEmpty()) {
            scheduleTrailMatchIfNeeded(pts, trailsForMatch, updatedRideSnapshot?.targetTrailName)
        }
        updatedRideSnapshot?.let(::maybeSpeakDistanceMilestone)
        gpxTransition?.let { (prev, next) -> onGpxTransitionDuringRide(prev, next) }
    }

    private fun scheduleTrailMatchIfNeeded(
        points: List<GeoPoint>,
        candidateTrails: List<Trail>,
        currentTrailName: String?
    ) {
        if (trailMatchJob?.isActive == true) return
        val shouldAttempt = (currentTrailName.isNullOrBlank() && lastTrailMatchPointCount == 0) ||
            (points.size - lastTrailMatchPointCount >= TRAIL_MATCH_POINT_STRIDE)
        if (!shouldAttempt) return

        lastTrailMatchPointCount = points.size
        trailMatchJob = scope.launch {
            val detectedTrail = withContext(Dispatchers.Default) {
                RideTrailMatcher.matchTrailNames(points, candidateTrails)
            }?.takeIf { it.isNotBlank() } ?: return@launch
            var updated = false
            uiState.update { state ->
                val active = state.activeRide
                if (hasExplicitTrailName || active.status != RideRecordingStatus.RECORDING || detectedTrail == active.targetTrailName) {
                    state
                } else {
                    updated = true
                    state.copy(activeRide = active.copy(targetTrailName = detectedTrail))
                }
            }
            if (updated) syncRecordingNotification()
        }
    }

    private fun maybeSpeakDistanceMilestone(rideMetrics: ActiveRideMetrics) {
        val currentState = uiState.value
        val cue = voiceCueAlertEngine.evaluateDistanceMilestoneCue(
            isEnabled = currentState.voiceCuesEnabled,
            rideStatus = rideMetrics.status,
            distanceMiles = rideMetrics.distanceMiles,
            elapsedSeconds = rideMetrics.elapsedSeconds,
            unit = currentState.measurementUnit
        )
        if (cue != null) voiceCueSpeaker.speak(cue, interrupt = false)
    }

    private companion object {
        const val TRAIL_MATCH_POINT_STRIDE = 10
    }
}
