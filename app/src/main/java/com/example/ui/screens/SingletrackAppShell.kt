package com.example.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.automirrored.outlined.DirectionsBike
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.RideRecordingStatus
import com.example.domain.model.Trail
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.ExploreUiState
import com.example.ui.viewmodel.MainUiState
import com.example.ui.viewmodel.TrailViewModel
import com.example.ui.viewmodel.toExploreUiState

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
    val onSelectGpxFile: () -> Unit,
    val onStartGpxNavigation: () -> Unit
)

@Composable
internal fun SingletrackScaffoldShell(
    state: MainUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    snackbarHostState: SnackbarHostState,
    isTabletOrWide: Boolean,
    isExpanded: Boolean,
    showCompactTrailDetail: Boolean,
    showCompactRideDetail: Boolean
) {
    val selectedTrail = state.selectedTrail
    val selectedRide = state.selectedRide
    val isRecordingActive = state.activeRide.status != RideRecordingStatus.IDLE
    val offlineCount = state.offlineRegions.size

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (!isTabletOrWide && !showCompactTrailDetail && !showCompactRideDetail) {
                NavigationBar(
                    windowInsets = WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
                    )
                ) {
                    AppDestination.entries.forEach { dest ->
                        val selected = state.currentDestination == dest
                        NavigationBarItem(
                            selected = selected,
                            onClick = { actions.onSelectDestination(dest) },
                            icon = {
                                DestinationIcon(
                                    destination = dest,
                                    selected = selected,
                                    offlineCount = offlineCount,
                                    isRecording = isRecordingActive
                                )
                            },
                            label = { Text(dest.label) },
                            modifier = Modifier.testTag("nav_${dest.name.lowercase()}")
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        val layoutDirection = LocalLayoutDirection.current
        val topInset = innerPadding.calculateTopPadding()
        val bottomInset = innerPadding.calculateBottomPadding()
        val startInset = innerPadding.calculateStartPadding(layoutDirection)
        val endInset = innerPadding.calculateEndPadding(layoutDirection)

        Row(modifier = Modifier.fillMaxSize()) {
            if (isTabletOrWide) {
                NavigationRail(
                    windowInsets = WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Vertical + WindowInsetsSides.Start
                    )
                ) {
                    AppDestination.entries.forEach { dest ->
                        val selected = state.currentDestination == dest
                        NavigationRailItem(
                            selected = selected,
                            onClick = { actions.onSelectDestination(dest) },
                            icon = {
                                DestinationIcon(
                                    destination = dest,
                                    selected = selected,
                                    offlineCount = offlineCount,
                                    isRecording = isRecordingActive
                                )
                            },
                            label = { Text(dest.label) },
                            modifier = Modifier.testTag("rail_${dest.name.lowercase()}")
                        )
                    }
                }
                VerticalDivider()
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(
                        start = if (isTabletOrWide) 0.dp else startInset,
                        end = endInset
                    )
                    .consumeWindowInsets(innerPadding),
                contentAlignment = Alignment.TopCenter
            ) {
                when {
                    showCompactTrailDetail && selectedTrail != null -> {
                        TrailDetailPane(
                            trail = selectedTrail,
                            state = state,
                            viewModel = viewModel,
                            actions = actions,
                            showBack = true,
                            paneTopInset = topInset,
                            bottomInset = bottomInset
                        )
                    }

                    showCompactRideDetail && selectedRide != null -> {
                        RideDetailPane(
                            ride = selectedRide,
                            state = state,
                            viewModel = viewModel,
                            actions = actions,
                            showBack = true,
                            paneTopInset = topInset,
                            bottomInset = bottomInset
                        )
                    }

                    state.currentDestination == AppDestination.EXPLORE -> {
                        val exploreState = remember(
                            state.measurementUnit,
                            state.hasLocationPermission,
                            state.isLocating,
                            state.locationUnavailableReason,
                            state.activeLocation,
                            state.trails,
                            state.filteredTrails,
                            state.selectedDifficulty,
                            state.sortOrder,
                            state.searchQuery,
                            state.viewMode,
                            state.isLoadingTrails,
                            state.trailErrorMessage,
                            state.isFromOfflineCache,
                            state.activeOfflineRegionName,
                            state.usedSingletrackFallback,
                            state.selectedTrail,
                            state.isDownloadingRegion,
                            state.isCurrentAreaSavedOffline
                        ) {
                            state.toExploreUiState()
                        }
                        if (isExpanded && selectedTrail != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(top = topInset)
                            ) {
                                ExplorePane(
                                    state = exploreState,
                                    viewModel = viewModel,
                                    actions = actions,
                                    paneTopInset = 0.dp,
                                    bottomInset = bottomInset,
                                    modifier = Modifier.weight(1f)
                                )
                                VerticalDivider()
                                TrailDetailPane(
                                    trail = selectedTrail,
                                    state = state,
                                    viewModel = viewModel,
                                    actions = actions,
                                    showBack = false,
                                    paneTopInset = 0.dp,
                                    bottomInset = bottomInset,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        } else {
                            ExplorePane(
                                state = exploreState,
                                viewModel = viewModel,
                                actions = actions,
                                paneTopInset = topInset,
                                bottomInset = bottomInset,
                                modifier = Modifier.widthIn(max = 760.dp)
                            )
                        }
                    }

                    state.currentDestination == AppDestination.OFFLINE -> {
                        OfflineRegionsScreen(
                            regions = state.offlineRegions,
                            activeLocation = state.activeLocation,
                            measurementUnit = state.measurementUnit,
                            loadOfflineByDefault = state.loadOfflineMapsByDefault,
                            defaultOfflineRegionId = state.defaultOfflineRegionId,
                            isDownloadingRegion = state.isDownloadingRegion,
                            downloadingRegionName = state.downloadingRegionName,
                            onOpenSettings = actions.onOpenSettings,
                            onToggleLoadOfflineByDefault = viewModel::setLoadOfflineMapsByDefault,
                            onSetDefaultOfflineRegion = viewModel::setDefaultOfflineRegion,
                            onDownloadCurrentArea = viewModel::downloadActiveRegionForOffline,
                            onOpenRegionPicker = actions.onOpenOfflineLocationPicker,
                            onOpenOfflineRegion = viewModel::openOfflineRegion,
                            onUpdateRegion = actions.onUpdateOfflineRegion,
                            onDeleteRegion = viewModel::deleteOfflineRegion,
                            modifier = Modifier.widthIn(max = 760.dp),
                            topInset = topInset,
                            bottomInset = bottomInset
                        )
                    }

                    state.currentDestination == AppDestination.RIDE -> {
                        if (isExpanded && selectedRide != null) {
                            Row(modifier = Modifier.fillMaxSize()) {
                                RideMainPane(
                                    state = state,
                                    viewModel = viewModel,
                                    actions = actions,
                                    topInset = topInset,
                                    bottomInset = bottomInset,
                                    modifier = Modifier.weight(1f)
                                )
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
                            RideMainPane(
                                state = state,
                                viewModel = viewModel,
                                actions = actions,
                                topInset = topInset,
                                bottomInset = bottomInset,
                                modifier = Modifier.widthIn(max = 760.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExplorePane(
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
private fun TrailDetailPane(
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
private fun RideMainPane(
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
        modifier = modifier,
        topInset = topInset,
        bottomInset = bottomInset
    )
}

@Composable
private fun RideDetailPane(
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
        modifier = modifier,
        topInset = paneTopInset,
        bottomInset = bottomInset
    )
}

@Composable
private fun DestinationIcon(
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
    }
}
