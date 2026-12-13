package com.example.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.outlined.DirectionsBike
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.health.HealthConnectAvailability
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.Trail
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.ExploreUiState
import com.example.ui.viewmodel.MainUiState
import com.example.ui.viewmodel.TrailViewModel

internal enum class PickerPurpose {
    NONE,
    EXPLORE_LOCATION,
    OFFLINE_DOWNLOAD
}

@Stable
internal class SingletrackAppActions(
    val onSelectDestination: (AppDestination) -> Unit,
    val onRequestLocationPermission: () -> Unit,
    val onOpenExploreLocationPicker: () -> Unit,
    val onOpenOfflineLocationPicker: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onExpandFullScreenMap: () -> Unit,
    val onExpandTrailOnTopoMap: (Trail) -> Unit,
    val onUpdateOfflineRegion: (OfflineRegion) -> Unit,
    val onStartRide: () -> Unit,
    val onConnectHealthConnect: () -> Unit,
    val onSyncRideOrConnect: (RecordedRide) -> Unit,
    val onShareRideGpx: (RecordedRide) -> Unit,
    val onSaveRideGpxFile: (RecordedRide) -> Unit,
    val onSetRideArchived: (RecordedRide, Boolean) -> Unit,
    val onSelectGpxFile: () -> Unit,
    val onStartGpxNavigation: () -> Unit,
    val onPullHealthDataOrConnect: (RecordedRide) -> Unit = {}
)

@Composable
internal fun DestinationIcon(
    destination: AppDestination,
    selected: Boolean,
    offlineCount: Int,
    isRecording: Boolean
) {
    when (destination) {
        AppDestination.EXPLORE -> {
            Icon(
                imageVector = if (selected) Icons.Filled.Explore else Icons.Outlined.Explore,
                contentDescription = destination.label
            )
        }
        AppDestination.OFFLINE -> {
            BadgedBox(
                badge = {
                    if (offlineCount > 0) {
                        Badge { Text("$offlineCount") }
                    }
                }
            ) {
                Icon(
                    imageVector = if (selected) Icons.Filled.CloudOff else Icons.Outlined.CloudOff,
                    contentDescription = destination.label
                )
            }
        }
        AppDestination.RIDE -> {
            BadgedBox(
                badge = {
                    if (isRecording) {
                        Badge(containerColor = MaterialTheme.colorScheme.secondary)
                    }
                }
            ) {
                Icon(
                    imageVector = if (selected) {
                        Icons.AutoMirrored.Filled.DirectionsBike
                    } else {
                        Icons.AutoMirrored.Outlined.DirectionsBike
                    },
                    contentDescription = destination.label
                )
            }
        }
        AppDestination.LOGS -> {
            Icon(
                imageVector = if (selected) Icons.Filled.EmojiEvents else Icons.Outlined.EmojiEvents,
                contentDescription = destination.label
            )
        }
    }
}

internal val GPX_MIME_TYPES = arrayOf(
    "application/gpx+xml",
    "application/xml",
    "text/xml",
    "application/octet-stream",
    "*/*"
)

@Composable
internal fun ExplorePane(
    state: ExploreUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    paneTopInset: Dp,
    bottomInset: Dp,
    modifier: Modifier = Modifier
) {
    ExploreScreen(
        state = state,
        onRequestLocationPermission = actions.onRequestLocationPermission,
        onOpenLocationPicker = actions.onOpenExploreLocationPicker,
        onOpenSettings = actions.onOpenSettings,
        onRefreshTrails = viewModel::refreshActiveLocationTrails,
        onDownloadRegion = viewModel::downloadActiveRegionForOffline,
        onSearchQueryChange = viewModel::updateSearchQuery,
        onSelectDifficulty = viewModel::selectDifficultyFilter,
        onSelectSortOrder = viewModel::selectSortOrder,
        onSelectViewMode = viewModel::setViewMode,
        onOpenTrailDetail = viewModel::openTrailDetail,
        onExpandFullScreenMap = actions.onExpandFullScreenMap,
        modifier = modifier,
        topInset = paneTopInset,
        bottomInset = bottomInset
    )
}

@Composable
internal fun TrailDetailPane(
    trail: Trail,
    state: MainUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    showBack: Boolean,
    paneTopInset: Dp,
    bottomInset: Dp,
    modifier: Modifier = Modifier
) {
    TrailDetailScreen(
        trail = trail,
        isLoadingGeometry = state.isLoadingTrailGeometry,
        isLoadingElevation = state.isLoadingElevation,
        measurementUnit = state.measurementUnit,
        showBackNavigation = showBack,
        onBack = viewModel::closeTrailDetail,
        onOpenSettings = actions.onOpenSettings,
        onRecordRideOnTrail = viewModel::startRideForTrail,
        onExpandOnTopoMap = actions.onExpandTrailOnTopoMap,
        modifier = modifier,
        topInset = paneTopInset,
        bottomInset = bottomInset
    )
}

@Composable
internal fun RideOrLogsTwoPane(
    isExpanded: Boolean,
    selectedRide: RecordedRide?,
    state: MainUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    topInset: Dp,
    bottomInset: Dp,
    mainPane: @Composable (Modifier) -> Unit
) {
    if (isExpanded && selectedRide != null) {
        Row(modifier = Modifier.fillMaxSize()) {
            mainPane(Modifier.weight(1f))
            VerticalDivider()
            RideDetailPane(
                ride = selectedRide,
                state = state,
                viewModel = viewModel,
                actions = actions,
                showBack = false,
                paneTopInset = topInset,
                bottomInset = bottomInset,
                modifier = Modifier.weight(1f)
            )
        }
    } else {
        mainPane(Modifier.widthIn(max = 760.dp))
    }
}

@Composable
internal fun RideMainPane(
    state: MainUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    topInset: Dp,
    bottomInset: Dp,
    modifier: Modifier = Modifier
) {
    RideScreen(
        activeRide = state.activeRide,
        recordedRides = state.recordedRides,
        measurementUnit = state.measurementUnit,
        bleSensorState = state.bleSensorState,
        healthConnectStatus = state.healthConnectStatus,
        syncingRideId = state.syncingRideId,
        hasLocationPermission = state.hasLocationPermission,
        onOpenSettings = actions.onOpenSettings,
        onOpenRecordingScreen = viewModel::openRecordingScreen,
        onRequestLocationPermission = actions.onRequestLocationPermission,
        onConnectHealthConnect = actions.onConnectHealthConnect,
        onStartRide = actions.onStartRide,
        onPauseRide = viewModel::pauseRide,
        onResumeRide = viewModel::resumeRide,
        onFinishRide = viewModel::finishAndSaveRide,
        onDiscardRide = viewModel::discardRide,
        onOpenRideDetail = viewModel::openRideDetail,
        onShareRideGpx = actions.onShareRideGpx,
        onSyncRide = viewModel::syncRideToHealthConnect,
        onDeleteRide = viewModel::deleteRide,
        gpxNavigation = state.gpxNavigation,
        onSelectGpxFile = actions.onSelectGpxFile,
        onStartGpxNavigation = actions.onStartGpxNavigation,
        onStopGpxNavigation = viewModel::stopGpxNavigation,
        onReverseGpxTrack = viewModel::reverseGpxTrack,
        onClearGpxTrack = viewModel::clearGpxTrack,
        onOpenGpxFullScreenMap = viewModel::openGpxFullScreenMap,
        onToggleGpxFollowLocation = viewModel::toggleGpxFollowLocation,
        onDisableGpxFollowLocation = viewModel::disableGpxFollowLocation,
        voiceCuesEnabled = state.voiceCuesEnabled,
        onToggleVoiceCues = viewModel::setVoiceCuesEnabled,
        archivedRideCount = state.archivedRides.size,
        onArchiveRide = { ride -> actions.onSetRideArchived(ride, true) },
        onOpenArchivedRides = viewModel::openArchivedRides,
        useHealthConnectData = state.useHealthConnectData,
        onOpenHealthConnectImport = viewModel::openHealthConnectWorkoutsDialog,
        connectedHealthSnapshot = state.connectedHealthSnapshot,
        modifier = modifier,
        topInset = topInset,
        bottomInset = bottomInset
    )
}

@Composable
internal fun ArchivedRidesPane(
    state: MainUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    showBack: Boolean,
    topInset: Dp,
    bottomInset: Dp,
    modifier: Modifier = Modifier
) {
    ArchivedRidesScreen(
        archivedRides = state.archivedRides,
        measurementUnit = state.measurementUnit,
        canSyncHealthConnect = state.healthConnectStatus.permissionsGranted,
        syncingRideId = state.syncingRideId,
        onBack = viewModel::closeArchivedRides,
        onOpenSettings = actions.onOpenSettings,
        onOpenRideDetail = viewModel::openRideDetail,
        onShareRideGpx = actions.onShareRideGpx,
        onSyncRide = viewModel::syncRideToHealthConnect,
        onConnectHealthConnect = actions.onConnectHealthConnect,
        onUnarchiveRide = { ride -> actions.onSetRideArchived(ride, false) },
        onDeleteRide = viewModel::deleteRide,
        showBackNavigation = showBack,
        modifier = modifier,
        topInset = topInset,
        bottomInset = bottomInset
    )
}

@Composable
internal fun RideDetailPane(
    ride: RecordedRide,
    state: MainUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    showBack: Boolean,
    paneTopInset: Dp,
    bottomInset: Dp,
    modifier: Modifier = Modifier
) {
    RideDetailScreen(
        ride = ride,
        measurementUnit = state.measurementUnit,
        isSyncing = state.syncingRideId == ride.id,
        canSyncHealthConnect = state.healthConnectStatus.permissionsGranted,
        showBackNavigation = showBack,
        onBack = viewModel::closeRideDetail,
        onOpenSettings = actions.onOpenSettings,
        onExpandFullScreenMap = viewModel::openFullScreenRideMap,
        onShareGpx = actions.onShareRideGpx,
        onSaveGpxFile = actions.onSaveRideGpxFile,
        onSyncHealthConnect = actions.onSyncRideOrConnect,
        onDeleteRide = viewModel::deleteRide,
        onSetRideArchived = actions.onSetRideArchived,
        isEnrichingHealthData = state.enrichingRideId == ride.id,
        isHealthConnectAvailable = state.healthConnectStatus.availability == HealthConnectAvailability.AVAILABLE,
        hasHealthReadPermission = state.healthConnectStatus.readPermissionsGranted,
        onPullHealthData = actions.onPullHealthDataOrConnect,
        modifier = modifier,
        topInset = paneTopInset,
        bottomInset = bottomInset
    )
}

@Composable
internal fun LogsMainPane(
    state: MainUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    topInset: Dp,
    bottomInset: Dp,
    modifier: Modifier = Modifier
) {
    LogsScreen(
        trailLogs = state.completedTrailLogs,
        savedRideCount = state.totalSavedRideCount,
        measurementUnit = state.measurementUnit,
        onOpenSettings = actions.onOpenSettings,
        onOpenRideDetail = viewModel::openRideDetail,
        modifier = modifier,
        topInset = topInset,
        bottomInset = bottomInset
    )
}
