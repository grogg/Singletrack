package com.example.ui.viewmodel

import android.app.Application
import android.location.Location
import android.net.Uri
import com.example.data.audio.VoiceCueAlertEngine
import com.example.data.audio.VoiceCueSpeaker
import com.example.data.export.GpxTrackParser
import com.example.data.local.GpxTrackStorage
import com.example.data.location.DeviceLocationResult
import com.example.data.location.LocationProvider
import com.example.data.location.RideTracker
import com.example.data.repository.GpxNavigationEngine
import com.example.domain.model.GpxNavigationState
import com.example.domain.model.RideRecordingStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class GpxNavigationController(
    private val application: Application,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<MainUiState>,
    private val gpxTrackStorage: GpxTrackStorage,
    private val locationProvider: LocationProvider,
    private val rideTracker: RideTracker,
    private val voiceCueAlertEngine: VoiceCueAlertEngine,
    private val voiceCueSpeaker: VoiceCueSpeaker,
    private val onStartRideForTrack: (String) -> Unit,
    private val onFinishRideIfActive: () -> Unit
) {
    private var gpxNavGpsJob: Job? = null
    private var gpxInitFixJob: Job? = null
    private var gpxLoadJob: Job? = null

    fun loadSavedTrackOnStartup() {
        scope.launch {
            val savedTrack = withContext(Dispatchers.IO) { gpxTrackStorage.loadActiveTrack() }
            if (savedTrack != null) {
                uiState.update { state ->
                    if (state.gpxNavigation.track == null) {
                        state.copy(gpxNavigation = GpxNavigationEngine.idleState(savedTrack))
                    } else {
                        state
                    }
                }
            }
        }
    }

    fun selectGpxFile(uri: Uri, openViewer: Boolean = false) {
        gpxLoadJob?.cancel()
        gpxLoadJob = scope.launch {
            val parsed = try {
                withContext(Dispatchers.IO) {
                    GpxTrackParser.parseFromUri(application, uri)
                }
            } catch (ce: CancellationException) {
                throw ce
            }
            parsed.onSuccess { track ->
                gpxInitFixJob?.cancel()
                gpxNavGpsJob?.cancel()
                voiceCueAlertEngine.resetGpxState()
                withContext(Dispatchers.IO) {
                    gpxTrackStorage.saveActiveTrack(track)
                }
                val idleNav = GpxNavigationEngine.idleState(track)
                uiState.update { state ->
                    val nextNav = if (openViewer) idleNav.copy(isFullScreenMap = true) else idleNav
                    state.copy(
                        currentDestination = if (openViewer) AppDestination.RIDE else state.currentDestination,
                        selectedTrail = if (openViewer) null else state.selectedTrail,
                        selectedRide = if (openViewer) null else state.selectedRide,
                        isArchivedRidesOpen = if (openViewer) false else state.isArchivedRidesOpen,
                        isFullScreenMap = if (openViewer) false else state.isFullScreenMap,
                        isFullScreenRideMap = if (openViewer) false else state.isFullScreenRideMap,
                        isRecordingScreenOpen = if (openViewer) false else state.isRecordingScreenOpen,
                        gpxNavigation = nextNav,
                        snackbarMessage = "Loaded GPX route \"${track.name}\" (${track.points.size} pts)"
                    )
                }
            }.onFailure { err ->
                uiState.update {
                    it.copy(snackbarMessage = "Could not load GPX file: ${err.localizedMessage ?: "Invalid GPX"}")
                }
            }
        }
    }

    fun startGpxNavigation() {
        val currentNav = uiState.value.gpxNavigation
        val track = currentNav.track ?: return
        if (!locationProvider.hasLocationPermission()) {
            uiState.update {
                it.copy(snackbarMessage = "Location permission is required to navigate GPX tracks.")
            }
            return
        }

        voiceCueAlertEngine.resetGpxState()
        val initial = currentNav.userLocation?.let { loc ->
            GpxNavigationEngine.updateNavigationProgress(
                previousState = currentNav.copy(isNavigating = true, followUserLocation = true),
                track = track,
                userLat = loc.lat,
                userLon = loc.lon,
                userHeadingDegrees = currentNav.userHeadingDegrees
            )
        } ?: currentNav.copy(
            isNavigating = true,
            followUserLocation = true,
            turnInstruction = "Acquiring GPS signal for ${track.name}…"
        )

        uiState.update { it.copy(gpxNavigation = initial) }
        maybeSpeakOffRouteAlert(currentNav, initial)
        if (uiState.value.activeRide.status == RideRecordingStatus.IDLE) {
            onStartRideForTrack(track.name)
        } else {
            syncGpxNavigationGpsLoop()
        }

        if (initial.userLocation == null) {
            gpxInitFixJob?.cancel()
            gpxInitFixJob = scope.launch {
                val fix = locationProvider.getCurrentLocation(resolveLabel = false)
                if (fix is DeviceLocationResult.Success) {
                    var transition: Pair<GpxNavigationState, GpxNavigationState>? = null
                    uiState.update { state ->
                        val nav = state.gpxNavigation
                        val activeTrack = nav.track ?: return@update state
                        if (!nav.isNavigating) return@update state
                        val next = GpxNavigationEngine.updateNavigationProgress(
                            previousState = nav,
                            track = activeTrack,
                            userLat = fix.lat,
                            userLon = fix.lon,
                            userHeadingDegrees = nav.userHeadingDegrees
                        )
                        transition = nav to next
                        state.copy(gpxNavigation = next)
                    }
                    transition?.let { (prev, next) ->
                        maybeSpeakOffRouteAlert(prev, next)
                    }
                }
            }
        }
    }

    fun stopGpxNavigation(clearTrack: Boolean) {
        val wasNavigating = uiState.value.gpxNavigation.isNavigating
        gpxInitFixJob?.cancel()
        gpxNavGpsJob?.cancel()
        gpxNavGpsJob = null
        voiceCueAlertEngine.resetGpxState()
        if (clearTrack) {
            scope.launch(Dispatchers.IO) {
                gpxTrackStorage.clearActiveTrack()
            }
        }
        uiState.update { state ->
            state.copy(
                gpxNavigation = if (clearTrack) {
                    GpxNavigationState()
                } else {
                    GpxNavigationEngine.idleState(state.gpxNavigation.track)
                }
            )
        }
        if (wasNavigating && uiState.value.activeRide.status != RideRecordingStatus.IDLE) {
            onFinishRideIfActive()
        } else if (uiState.value.activeRide.status != RideRecordingStatus.RECORDING) {
            voiceCueSpeaker.stop()
        }
    }

    fun reverseGpxTrack() {
        val currentNav = uiState.value.gpxNavigation
        val track = currentNav.track ?: return
        val reversed = GpxTrackParser.reverseTrack(track)
        voiceCueAlertEngine.resetGpxState()
        scope.launch(Dispatchers.IO) {
            gpxTrackStorage.saveActiveTrack(reversed)
        }
        var transition: Pair<GpxNavigationState, GpxNavigationState>? = null
        uiState.update { state ->
            val nav = state.gpxNavigation
            val updated = if (nav.isNavigating && nav.userLocation != null) {
                GpxNavigationEngine.updateNavigationProgress(
                    previousState = nav,
                    track = reversed,
                    userLat = nav.userLocation.lat,
                    userLon = nav.userLocation.lon,
                    userHeadingDegrees = nav.userHeadingDegrees
                )
            } else {
                GpxNavigationEngine.idleState(reversed).copy(isFullScreenMap = nav.isFullScreenMap)
            }
            transition = nav to updated
            state.copy(
                gpxNavigation = updated,
                snackbarMessage = if (reversed.isReversed) "GPX track direction reversed" else "GPX track direction restored"
            )
        }
        transition?.let { (prev, next) ->
            maybeSpeakOffRouteAlert(prev, next)
        }
    }

    fun syncGpxNavigationGpsLoop() {
        val state = uiState.value
        val shouldRunDedicatedGps = state.gpxNavigation.isNavigating &&
            state.gpxNavigation.track != null &&
            state.activeRide.status != RideRecordingStatus.RECORDING &&
            locationProvider.hasLocationPermission()

        if (!shouldRunDedicatedGps) {
            gpxNavGpsJob?.cancel()
            gpxNavGpsJob = null
            return
        }
        if (gpxNavGpsJob?.isActive == true) return

        gpxNavGpsJob = scope.launch {
            rideTracker.trackLocationUpdates()
                .catch { err ->
                    uiState.update {
                        it.copy(snackbarMessage = "GPX navigation GPS error: ${err.localizedMessage ?: "Unavailable"}")
                    }
                }
                .collect { location ->
                    if (location.hasAccuracy() && location.accuracy > RideRecordingAccumulator.GPS_MAX_ACCURACY_METERS) {
                        return@collect
                    }
                    updateGpxLocation(location)
                }
        }
    }

    fun maybeSpeakOffRouteAlert(
        previousState: GpxNavigationState,
        newState: GpxNavigationState
    ) {
        val currentState = uiState.value
        val cue = voiceCueAlertEngine.evaluateGpxNavigationCue(
            offRouteAlertsEnabled = currentState.voiceCuesEnabled,
            fullVoiceNavEnabled = currentState.gpxFullVoiceNavigationEnabled,
            previousState = previousState,
            newState = newState,
            unit = currentState.measurementUnit
        )
        if (cue != null) {
            voiceCueSpeaker.speak(cue.text, interrupt = cue.interrupt)
        }
    }

    fun openFullScreenMap() {
        uiState.update { state ->
            if (state.gpxNavigation.track == null) state
            else state.copy(gpxNavigation = state.gpxNavigation.copy(isFullScreenMap = true))
        }
    }

    fun closeFullScreenMap() {
        uiState.update { state ->
            state.copy(gpxNavigation = state.gpxNavigation.copy(isFullScreenMap = false))
        }
    }

    fun toggleFollowLocation() {
        uiState.update { state ->
            state.copy(
                gpxNavigation = state.gpxNavigation.copy(
                    followUserLocation = !state.gpxNavigation.followUserLocation
                )
            )
        }
    }

    fun disableFollowLocation() {
        uiState.update { state ->
            if (!state.gpxNavigation.followUserLocation) state
            else state.copy(gpxNavigation = state.gpxNavigation.copy(followUserLocation = false))
        }
    }

    fun clear() {
        gpxLoadJob?.cancel()
        gpxInitFixJob?.cancel()
        gpxNavGpsJob?.cancel()
    }

    private fun updateGpxLocation(location: Location) {
        var transition: Pair<GpxNavigationState, GpxNavigationState>? = null
        uiState.update { state ->
            val nav = state.gpxNavigation
            val track = nav.track ?: return@update state
            if (!nav.isNavigating) return@update state
            val heading = if (location.hasBearing()) location.bearing else nav.userHeadingDegrees
            val next = GpxNavigationEngine.updateNavigationProgress(
                previousState = nav,
                track = track,
                userLat = location.latitude,
                userLon = location.longitude,
                userHeadingDegrees = heading
            )
            transition = nav to next
            state.copy(gpxNavigation = next)
        }
        transition?.let { (prev, next) ->
            maybeSpeakOffRouteAlert(prev, next)
        }
    }
}
