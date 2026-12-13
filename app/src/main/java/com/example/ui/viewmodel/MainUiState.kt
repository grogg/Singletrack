package com.example.ui.viewmodel

import androidx.compose.runtime.Immutable
import com.example.data.health.ConnectedHealthSnapshot
import com.example.data.health.ExternalHealthRideSummary
import com.example.data.health.HealthConnectAvailability
import com.example.data.health.HealthConnectStatus
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.CompletedTrailLog
import com.example.domain.model.GpxNavigationState
import com.example.domain.model.LocationPlace
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.domain.model.TrailSortOrder
import com.example.domain.model.TrailViewMode

enum class AppDestination(val label: String) {
    EXPLORE("Explore"),
    OFFLINE("Offline"),
    RIDE("Ride"),
    LOGS("Logs")
}

enum class BlePermissionAction {
    CONNECT_ALL,
    SCAN_CSC,
    SCAN_HR,
    CONNECT_CSC,
    CONNECT_HR
}

@Immutable
data class MainUiState(
    val currentDestination: AppDestination = AppDestination.EXPLORE,
    val measurementUnit: MeasurementUnit = MeasurementUnit.IMPERIAL,
    val hasLocationPermission: Boolean = false,
    val isLocating: Boolean = false,
    val locationUnavailableReason: String? = null,
    val activeLocation: LocationPlace? = null,
    val trails: List<Trail> = emptyList(),
    val filteredTrails: List<Trail> = emptyList(),
    val selectedDifficulty: TrailDifficulty? = null,
    val sortOrder: TrailSortOrder = TrailSortOrder.CLOSEST,
    val searchQuery: String = "",
    val viewMode: TrailViewMode = TrailViewMode.LIST,
    val isLoadingTrails: Boolean = false,
    val trailErrorMessage: String? = null,
    val isFromOfflineCache: Boolean = false,
    val activeOfflineRegionName: String? = null,
    val usedSingletrackFallback: Boolean = false,
    val selectedTrail: Trail? = null,
    val isLoadingTrailGeometry: Boolean = false,
    val isLoadingElevation: Boolean = false,
    val isFullScreenMap: Boolean = false,
    val offlineRegions: List<OfflineRegion> = emptyList(),
    val loadOfflineMapsByDefault: Boolean = false,
    val defaultOfflineRegionId: String? = null,
    val isDownloadingRegion: Boolean = false,
    val downloadingRegionName: String? = null,
    val isCurrentAreaSavedOffline: Boolean = false,
    val placeSearchQuery: String = "",
    val placeSearchResults: List<LocationPlace> = emptyList(),
    val isSearchingPlaces: Boolean = false,
    val placeSearchError: String? = null,
    val activeRide: ActiveRideMetrics = ActiveRideMetrics(),
    val isRecordingScreenOpen: Boolean = false,
    val openRecordingScreenOnStart: Boolean = false,
    val recordedRides: List<RecordedRide> = emptyList(),
    val archivedRides: List<RecordedRide> = emptyList(),
    val totalSavedRideCount: Int = 0,
    val completedTrailLogs: List<CompletedTrailLog> = emptyList(),
    val isArchivedRidesOpen: Boolean = false,
    val selectedRide: RecordedRide? = null,
    val isFullScreenRideMap: Boolean = false,
    val gpxNavigation: GpxNavigationState = GpxNavigationState(),
    val voiceCuesEnabled: Boolean = true,
    val gpxFullVoiceNavigationEnabled: Boolean = false,
    val bleSensorState: BleSensorUiState = BleSensorUiState(),
    val healthConnectStatus: HealthConnectStatus = HealthConnectStatus(
        availability = HealthConnectAvailability.UNAVAILABLE,
        permissionsGranted = false
    ),
    val autoSyncToHealthConnect: Boolean = true,
    val syncingRideId: String? = null,
    val useHealthConnectData: Boolean = true,
    val connectedHealthSnapshot: ConnectedHealthSnapshot = ConnectedHealthSnapshot(),
    val isLoadingHealthData: Boolean = false,
    val enrichingRideId: String? = null,
    val showHealthConnectWorkoutsDialog: Boolean = false,
    val externalHealthSessions: List<ExternalHealthRideSummary> = emptyList(),
    val isLoadingExternalHealthSessions: Boolean = false,
    val importingHealthSessionId: String? = null,
    val snackbarMessage: String? = null
)

@Immutable
data class ExploreUiState(
    val measurementUnit: MeasurementUnit = MeasurementUnit.IMPERIAL,
    val hasLocationPermission: Boolean = false,
    val isLocating: Boolean = false,
    val locationUnavailableReason: String? = null,
    val activeLocation: LocationPlace? = null,
    val trails: List<Trail> = emptyList(),
    val filteredTrails: List<Trail> = emptyList(),
    val selectedDifficulty: TrailDifficulty? = null,
    val sortOrder: TrailSortOrder = TrailSortOrder.CLOSEST,
    val searchQuery: String = "",
    val viewMode: TrailViewMode = TrailViewMode.LIST,
    val isLoadingTrails: Boolean = false,
    val trailErrorMessage: String? = null,
    val isFromOfflineCache: Boolean = false,
    val activeOfflineRegionName: String? = null,
    val usedSingletrackFallback: Boolean = false,
    val selectedTrail: Trail? = null,
    val isDownloadingRegion: Boolean = false,
    val isCurrentAreaSavedOffline: Boolean = false
)

internal fun MainUiState.toExploreUiState(): ExploreUiState = ExploreUiState(
    measurementUnit = measurementUnit,
    hasLocationPermission = hasLocationPermission,
    isLocating = isLocating,
    locationUnavailableReason = locationUnavailableReason,
    activeLocation = activeLocation,
    trails = trails,
    filteredTrails = filteredTrails,
    selectedDifficulty = selectedDifficulty,
    sortOrder = sortOrder,
    searchQuery = searchQuery,
    viewMode = viewMode,
    isLoadingTrails = isLoadingTrails,
    trailErrorMessage = trailErrorMessage,
    isFromOfflineCache = isFromOfflineCache,
    activeOfflineRegionName = activeOfflineRegionName,
    usedSingletrackFallback = usedSingletrackFallback,
    selectedTrail = selectedTrail,
    isDownloadingRegion = isDownloadingRegion,
    isCurrentAreaSavedOffline = isCurrentAreaSavedOffline
)

