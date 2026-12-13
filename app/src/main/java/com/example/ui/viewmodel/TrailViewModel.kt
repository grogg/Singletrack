package com.example.ui.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.audio.AndroidVoiceCueSpeaker
import com.example.data.audio.VoiceCueAlertEngine
import com.example.data.audio.VoiceCueSpeaker
import com.example.data.bluetooth.BleCyclingSensorManager
import com.example.data.health.ExternalHealthRideSummary
import com.example.data.health.HealthConnectSyncManager
import com.example.data.local.AppPreferences
import com.example.data.local.GpxTrackStorage
import com.example.data.local.SingletrackDatabase
import com.example.data.location.LocationProvider
import com.example.data.location.RideNotificationAction
import com.example.data.location.RideRecordingNotificationBus
import com.example.data.location.RideTracker
import com.example.data.repository.RideRepository
import com.example.data.repository.TrailRepository
import com.example.domain.model.DiscoveredBleSensor
import com.example.domain.model.LocationPlace
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.domain.model.TrailSortOrder
import com.example.domain.model.TrailViewMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

class TrailViewModel(application: Application) : AndroidViewModel(application) {
    private val database = SingletrackDatabase.getInstance(application)
    private val trailRepository = TrailRepository(database.offlineTrailDao())
    private val rideRepository = RideRepository(database.offlineTrailDao())
    private val locationProvider = LocationProvider(application)
    private val rideTracker = RideTracker(application)
    private val gpxTrackStorage = GpxTrackStorage(application)
    private val voiceCueSpeaker: VoiceCueSpeaker = AndroidVoiceCueSpeaker(application)
    private val voiceCueAlertEngine = VoiceCueAlertEngine()
    private val appPreferences = AppPreferences(application)
    val healthConnectSyncManager = HealthConnectSyncManager(application)
    val bleSensorManager = BleCyclingSensorManager(application)

    private val _uiState = MutableStateFlow(
        MainUiState(
            measurementUnit = appPreferences.measurementUnit,
            loadOfflineMapsByDefault = appPreferences.loadOfflineMapsByDefault,
            defaultOfflineRegionId = appPreferences.defaultOfflineRegionId,
            openRecordingScreenOnStart = appPreferences.openRecordingScreenOnStart,
            voiceCuesEnabled = appPreferences.voiceCuesEnabled,
            gpxFullVoiceNavigationEnabled = appPreferences.gpxFullVoiceNavigationEnabled,
            autoSyncToHealthConnect = appPreferences.autoSyncToHealthConnect,
            useHealthConnectData = appPreferences.useHealthConnectData,
            hasLocationPermission = locationProvider.hasLocationPermission(),
            bleSensorState = bleSensorManager.sensorState.value
        )
    )
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val discoveryController = TrailDiscoveryController(
        scope = viewModelScope,
        uiState = _uiState,
        trailRepository = trailRepository,
        locationProvider = locationProvider,
        appPreferences = appPreferences
    )

    private val rideController: RideRecordingController

    private val healthRideController = HealthConnectRideController(
        scope = viewModelScope,
        uiState = _uiState,
        healthConnectSyncManager = healthConnectSyncManager,
        rideRepository = rideRepository,
        bleSensorManager = bleSensorManager,
        appPreferences = appPreferences,
        onApplyLiveHealthHrReading = { reading -> rideController.applyHealthHrReading(reading) }
    )

    private val gpxController = GpxNavigationController(
        application = application,
        scope = viewModelScope,
        uiState = _uiState,
        gpxTrackStorage = gpxTrackStorage,
        locationProvider = locationProvider,
        rideTracker = rideTracker,
        voiceCueAlertEngine = voiceCueAlertEngine,
        voiceCueSpeaker = voiceCueSpeaker,
        onStartRideForTrack = { trackName -> rideController.startRide(trailName = trackName) },
        onFinishRideIfActive = { rideController.finishAndSaveRide() }
    )

    init {
        rideController = RideRecordingController(
            application = application,
            scope = viewModelScope,
            uiState = _uiState,
            rideRepository = rideRepository,
            locationProvider = locationProvider,
            rideTracker = rideTracker,
            bleSensorManager = bleSensorManager,
            healthConnectSyncManager = healthConnectSyncManager,
            voiceCueAlertEngine = voiceCueAlertEngine,
            voiceCueSpeaker = voiceCueSpeaker,
            onConnectPairedSensors = ::connectPairedSensorsIfPermitted,
            onSyncGpxGpsLoop = gpxController::syncGpxNavigationGpsLoop,
            onGpxTransitionDuringRide = gpxController::maybeSpeakOffRouteAlert,
            onSyncHealthHrPolling = healthRideController::syncLiveHrPolling,
            onEnrichSavedRide = healthRideController::enrichSavedRideIfEnabled,
            onHealthConnectStatusUpdated = healthRideController::refreshConnectedSnapshot
        )
        observeLocalData()
        observeBleSensors()
        observeNotificationActions()
        refreshHealthConnectStatus()
        discoveryController.initializeStartupTrails()
        gpxController.loadSavedTrackOnStartup()
        viewModelScope.launch {
            yield()
            connectPairedSensorsIfPermitted()
        }
    }

    private fun observeLocalData() {
        viewModelScope.launch {
            trailRepository.observeOfflineRegions().collect { regions ->
                _uiState.update { state ->
                    val savedNearby = isLocationSavedOffline(state.activeLocation, regions)
                    state.copy(
                        offlineRegions = regions,
                        isCurrentAreaSavedOffline = savedNearby
                    )
                }
            }
        }

        viewModelScope.launch {
            rideRepository.observeRideHistorySnapshot().collect { snapshot ->
                _uiState.update { state ->
                    val updatedSelected = state.selectedRide?.let { sel ->
                        snapshot.allRides.firstOrNull { it.id == sel.id }
                    }
                    state.copy(
                        recordedRides = snapshot.activeRides,
                        archivedRides = snapshot.archivedRides,
                        totalSavedRideCount = snapshot.allRides.size,
                        completedTrailLogs = snapshot.completedTrailLogs,
                        selectedRide = updatedSelected,
                        isFullScreenRideMap = if (updatedSelected == null) false else state.isFullScreenRideMap
                    )
                }
            }
        }
    }

    private fun observeBleSensors() {
        viewModelScope.launch {
            bleSensorManager.sensorState.collect { sensorUi ->
                _uiState.update { it.copy(bleSensorState = sensorUi) }
            }
        }
        viewModelScope.launch {
            bleSensorManager.readings.collect { reading ->
                rideController.processBleSensorReading(reading)
            }
        }
        viewModelScope.launch {
            bleSensorManager.hrReadings.collect { reading ->
                rideController.processBleHrReading(reading)
            }
        }
    }

    private fun observeNotificationActions() {
        viewModelScope.launch {
            RideRecordingNotificationBus.actions.collect { action ->
                when (action) {
                    RideNotificationAction.PAUSE -> pauseRide()
                    RideNotificationAction.RESUME -> resumeRide()
                    RideNotificationAction.FINISH -> finishAndSaveRide()
                }
            }
        }
    }

    fun selectDestination(destination: AppDestination) {
        _uiState.update { state ->
            val switchedTab = state.currentDestination != destination
            state.copy(
                currentDestination = destination,
                selectedRide = if (switchedTab) null else state.selectedRide,
                isArchivedRidesOpen = if (switchedTab) false else state.isArchivedRidesOpen,
                isFullScreenRideMap = if (switchedTab) false else state.isFullScreenRideMap
            )
        }
        if (destination == AppDestination.RIDE) {
            refreshHealthConnectStatus()
            bleSensorManager.refreshCapabilities()
        }
    }

    fun refreshBleCapabilities() {
        bleSensorManager.refreshCapabilities()
    }

    fun onBluetoothPermissionsResult(
        granted: Boolean,
        action: BlePermissionAction = BlePermissionAction.CONNECT_ALL
    ) {
        bleSensorManager.refreshCapabilities()
        if (granted) {
            when (action) {
                BlePermissionAction.SCAN_CSC -> bleSensorManager.startScan()
                BlePermissionAction.SCAN_HR -> bleSensorManager.startHrScan()
                BlePermissionAction.CONNECT_CSC -> {
                    if (bleSensorManager.sensorState.value.pairedSensor != null) {
                        bleSensorManager.connectPairedSensor()
                    }
                }
                BlePermissionAction.CONNECT_HR -> {
                    if (bleSensorManager.sensorState.value.pairedHrSensor != null) {
                        bleSensorManager.connectPairedHrSensor()
                    }
                }
                BlePermissionAction.CONNECT_ALL -> connectPairedSensorsIfPermitted()
            }
        } else {
            _uiState.update {
                it.copy(snackbarMessage = "Bluetooth permission is needed to scan or connect cycling and heart rate sensors.")
            }
        }
    }

    private fun connectPairedSensorsIfPermitted() {
        if (!bleSensorManager.hasRequiredPermissions()) return
        if (bleSensorManager.sensorState.value.pairedSensor != null) {
            bleSensorManager.connectPairedSensor()
        }
        if (bleSensorManager.sensorState.value.pairedHrSensor != null) {
            bleSensorManager.connectPairedHrSensor()
        }
    }

    fun startBleSensorScan() = bleSensorManager.startScan()
    fun stopBleSensorScan() = bleSensorManager.stopScan()
    fun pairBleSensor(sensor: DiscoveredBleSensor) = bleSensorManager.pairAndConnect(sensor)
    fun connectPairedBleSensor() = bleSensorManager.connectPairedSensor()
    fun forgetBleSensor() {
        bleSensorManager.forgetPairedSensor()
        _uiState.update { it.copy(snackbarMessage = "Bluetooth cycling sensor unpaired") }
    }
    fun setWheelCircumferenceMm(circumferenceMm: Int) = bleSensorManager.updateWheelCircumference(circumferenceMm)
    fun startBleHrScan() = bleSensorManager.startHrScan()
    fun stopBleHrScan() = bleSensorManager.stopHrScan()
    fun pairBleHrSensor(sensor: DiscoveredBleSensor) = bleSensorManager.pairAndConnectHr(sensor)
    fun connectPairedBleHrSensor() = bleSensorManager.connectPairedHrSensor()
    fun forgetBleHrSensor() {
        bleSensorManager.forgetPairedHrSensor()
        _uiState.update { it.copy(snackbarMessage = "Bluetooth heart rate monitor unpaired") }
    }

    fun openArchivedRides() = _uiState.update { it.copy(isArchivedRidesOpen = true, selectedRide = null) }
    fun closeArchivedRides() = _uiState.update { it.copy(isArchivedRidesOpen = false, selectedRide = null) }
    fun openRideDetail(ride: RecordedRide) = _uiState.update { it.copy(selectedRide = ride, isFullScreenRideMap = false) }
    fun closeRideDetail() = _uiState.update { it.copy(selectedRide = null, isFullScreenRideMap = false) }
    fun openFullScreenRideMap() = _uiState.update { it.copy(isFullScreenRideMap = true) }
    fun closeFullScreenRideMap() = _uiState.update { it.copy(isFullScreenRideMap = false) }
    fun openRecordingScreen() = _uiState.update { it.copy(isRecordingScreenOpen = true, isArchivedRidesOpen = false) }
    fun closeRecordingScreen() = _uiState.update { it.copy(isRecordingScreenOpen = false) }

    fun selectGpxFile(uri: Uri) = gpxController.selectGpxFile(uri)
    fun openExternalGpxFile(uri: Uri) = gpxController.selectGpxFile(uri, openViewer = true)
    fun startGpxNavigation() = gpxController.startGpxNavigation()
    fun stopGpxNavigation() = gpxController.stopGpxNavigation(clearTrack = false)
    fun reverseGpxTrack() = gpxController.reverseGpxTrack()
    fun clearGpxTrack() = gpxController.stopGpxNavigation(clearTrack = true)
    fun openGpxFullScreenMap() = gpxController.openFullScreenMap()
    fun closeGpxFullScreenMap() = gpxController.closeFullScreenMap()
    fun toggleGpxFollowLocation() = gpxController.toggleFollowLocation()
    fun disableGpxFollowLocation() = gpxController.disableFollowLocation()

    fun setVoiceCuesEnabled(enabled: Boolean) {
        appPreferences.voiceCuesEnabled = enabled
        val state = _uiState.value
        if (!enabled && !(state.gpxFullVoiceNavigationEnabled && state.gpxNavigation.isNavigating)) {
            voiceCueSpeaker.stop()
        }
        _uiState.update { it.copy(voiceCuesEnabled = enabled) }
    }

    fun setGpxFullVoiceNavigationEnabled(enabled: Boolean) {
        appPreferences.gpxFullVoiceNavigationEnabled = enabled
        val state = _uiState.value
        if (!enabled && !state.voiceCuesEnabled) {
            voiceCueSpeaker.stop()
        }
        _uiState.update { it.copy(gpxFullVoiceNavigationEnabled = enabled) }
    }

    fun setOpenRecordingScreenOnStart(enabled: Boolean) {
        appPreferences.openRecordingScreenOnStart = enabled
        _uiState.update { it.copy(openRecordingScreenOnStart = enabled) }
    }

    fun notifyMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun setMeasurementUnit(unit: MeasurementUnit) {
        appPreferences.measurementUnit = unit
        val active = _uiState.value.activeRide
        if (active.status != RideRecordingStatus.IDLE) {
            voiceCueAlertEngine.syncMilestoneBaseline(active.distanceMiles, unit)
        }
        _uiState.update { it.copy(measurementUnit = unit) }
        rideController.syncRecordingNotification()
    }

    fun setLoadOfflineMapsByDefault(enabled: Boolean) {
        appPreferences.loadOfflineMapsByDefault = enabled
        _uiState.update { state ->
            val fallbackId = if (enabled && state.defaultOfflineRegionId == null) {
                state.offlineRegions.firstOrNull()?.id
            } else {
                state.defaultOfflineRegionId
            }
            if (fallbackId != state.defaultOfflineRegionId && fallbackId != null) {
                appPreferences.defaultOfflineRegionId = fallbackId
            }
            state.copy(
                loadOfflineMapsByDefault = enabled,
                defaultOfflineRegionId = fallbackId
            )
        }
    }

    fun setDefaultOfflineRegion(region: OfflineRegion) {
        appPreferences.defaultOfflineRegionId = region.id
        _uiState.update {
            it.copy(
                defaultOfflineRegionId = region.id,
                snackbarMessage = "${region.name} set as default offline map on launch"
            )
        }
    }

    fun syncLocationPermission(): Boolean = discoveryController.syncLocationPermission()

    fun onLocationPermissionResult(
        granted: Boolean,
        triggerExploreScan: Boolean = true,
        downloadOfflineAfter: Boolean = false
    ) = discoveryController.onLocationPermissionResult(granted, triggerExploreScan, downloadOfflineAfter)

    fun locateAndScanCurrentPosition(forceRefresh: Boolean = false) =
        discoveryController.locateAndScanCurrentPosition(forceRefresh)

    fun downloadCurrentGpsRegionForOffline() =
        discoveryController.locateAndDownloadCurrentPosition()

    fun selectCustomLocation(place: LocationPlace) = discoveryController.selectCustomLocation(place)
    fun refreshActiveLocationTrails() = discoveryController.refreshActiveLocationTrails()

    fun setViewMode(mode: TrailViewMode) = _uiState.update { it.copy(viewMode = mode) }

    fun updateSearchQuery(query: String) {
        _uiState.update { state ->
            state.copy(
                searchQuery = query,
                filteredTrails = applyTrailFiltersAndSort(
                    trails = state.trails,
                    query = query,
                    difficulty = state.selectedDifficulty,
                    sortOrder = state.sortOrder
                )
            )
        }
    }

    fun selectDifficultyFilter(difficulty: TrailDifficulty?) {
        _uiState.update { state ->
            val next = if (state.selectedDifficulty == difficulty) null else difficulty
            state.copy(
                selectedDifficulty = next,
                filteredTrails = applyTrailFiltersAndSort(
                    trails = state.trails,
                    query = state.searchQuery,
                    difficulty = next,
                    sortOrder = state.sortOrder
                )
            )
        }
    }

    fun selectSortOrder(sortOrder: TrailSortOrder) {
        _uiState.update { state ->
            state.copy(
                sortOrder = sortOrder,
                filteredTrails = applyTrailFiltersAndSort(
                    trails = state.trails,
                    query = state.searchQuery,
                    difficulty = state.selectedDifficulty,
                    sortOrder = sortOrder
                )
            )
        }
    }

    fun openTrailDetail(trail: Trail) = discoveryController.openTrailDetail(trail)
    fun closeTrailDetail() = discoveryController.closeTrailDetail()
    fun openFullScreenMap(focusTrail: Trail? = null) {
        _uiState.update { state ->
            state.copy(
                isFullScreenMap = true,
                selectedTrail = focusTrail ?: state.selectedTrail
            )
        }
    }
    fun closeFullScreenMap() = _uiState.update { it.copy(isFullScreenMap = false) }

    fun downloadActiveRegionForOffline() {
        val location = _uiState.value.activeLocation ?: return
        downloadRegionForOffline(location.name, location.lat, location.lon)
    }

    fun downloadRegionForOffline(name: String, lat: Double, lon: Double) =
        discoveryController.downloadRegionForOffline(name, lat, lon)
    fun openOfflineRegion(region: OfflineRegion) = discoveryController.openOfflineRegion(region)
    fun deleteOfflineRegion(regionId: String) = discoveryController.deleteOfflineRegion(regionId)
    fun updatePlaceSearchQuery(query: String) = discoveryController.updatePlaceSearchQuery(query)
    fun searchPlaces() = discoveryController.searchPlaces()

    fun startRideForTrail(trail: Trail) = rideController.startRideForTrail(trail)
    fun startRide(trailName: String? = null) = rideController.startRide(trailName)
    fun pauseRide() = rideController.pauseRide()
    fun resumeRide() = rideController.resumeRide()
    fun discardRide() = rideController.discardRide()
    fun finishAndSaveRide() = rideController.finishAndSaveRide()

    fun refreshHealthConnectStatus() = rideController.refreshHealthConnectStatus()
    fun onHealthConnectPermissionsResult(granted: Set<String>) {
        refreshHealthConnectStatus()
        val hasWrite = granted.containsAll(HealthConnectSyncManager.CORE_PERMISSIONS)
        val hasRead = granted.any { it in HealthConnectSyncManager.CORE_READ_PERMISSIONS }
        val message = when {
            hasWrite && hasRead ->
                "Health Connect connected! Rides can sync out and read HR & metrics from Fitbit and watches."
            hasWrite ->
                "Health Connect write access granted. Grant read access anytime to import HR & watch data."
            hasRead ->
                "Health Connect read access granted for heart rate and connected device metrics."
            else ->
                "Health Connect permissions were not granted."
        }
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun setAutoSyncToHealthConnect(enabled: Boolean) {
        appPreferences.autoSyncToHealthConnect = enabled
        _uiState.update { it.copy(autoSyncToHealthConnect = enabled) }
    }

    fun setUseHealthConnectData(enabled: Boolean) = healthRideController.setUseHealthConnectData(enabled)
    fun refreshConnectedHealthSnapshot() = healthRideController.refreshConnectedSnapshot()
    fun pullHealthDataForRide(ride: RecordedRide) = healthRideController.pullHealthDataForRide(ride)
    fun openHealthConnectWorkoutsDialog() = healthRideController.openWorkoutsImport()
    fun closeHealthConnectWorkoutsDialog() = healthRideController.closeWorkoutsImport()
    fun loadExternalHealthSessions() = healthRideController.loadExternalCyclingSessions()
    fun importExternalHealthSession(summary: ExternalHealthRideSummary) =
        healthRideController.importExternalCyclingSession(summary)

    fun syncRideToHealthConnect(ride: RecordedRide) = rideController.syncRideToHealthConnect(ride)
    fun setRideArchived(ride: RecordedRide, archived: Boolean) = rideController.setRideArchived(ride, archived)
    fun deleteRide(rideId: String) = rideController.deleteRide(rideId)
    fun saveRideGpxToUri(uri: Uri, ride: RecordedRide) = rideController.saveRideGpxToUri(uri, ride)
    fun shareRideGpx(ride: RecordedRide, onChooserReady: (Intent) -> Unit) =
        rideController.shareRideGpx(ride, onChooserReady)
    fun clearSnackbar() = _uiState.update { it.copy(snackbarMessage = null) }
    fun refreshRecordingNotification() = rideController.syncRecordingNotification()

    override fun onCleared() {
        discoveryController.clear()
        gpxController.clear()
        healthRideController.clear()
        rideController.clear()
        voiceCueSpeaker.release()
        bleSensorManager.release()
    }
}
