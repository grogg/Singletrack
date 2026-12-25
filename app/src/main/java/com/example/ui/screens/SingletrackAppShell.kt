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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.RideRecordingStatus
import com.example.ui.viewmodel.AppDestination
import com.example.ui.viewmodel.MainUiState
import com.example.ui.viewmodel.TrailViewModel
import com.example.ui.viewmodel.toExploreUiState

@Composable
internal fun SingletrackScaffoldShell(
    state: MainUiState,
    viewModel: TrailViewModel,
    actions: SingletrackAppActions,
    snackbarHostState: SnackbarHostState,
    isTabletOrWide: Boolean,
    isExpanded: Boolean,
    showCompactTrailDetail: Boolean,
    showCompactRideDetail: Boolean,
    showCompactArchivedRides: Boolean
) {
    val selectedTrail = state.selectedTrail
    val selectedRide = state.selectedRide
    val isRecordingActive = state.activeRide.status != RideRecordingStatus.IDLE
    val offlineCount = state.offlineRegions.size

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (!isTabletOrWide &&
                !showCompactTrailDetail &&
                !showCompactRideDetail &&
                !showCompactArchivedRides
            ) {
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
                            label = {
                                Text(
                                    text = dest.label,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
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
                            label = {
                                Text(
                                    text = dest.label,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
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

                    showCompactArchivedRides -> {
                        ArchivedRidesPane(
                            state = state,
                            viewModel = viewModel,
                            actions = actions,
                            showBack = true,
                            topInset = topInset,
                            bottomInset = bottomInset,
                            modifier = Modifier.widthIn(max = 760.dp)
                        )
                    }

                    state.currentDestination == AppDestination.EXPLORE -> {
                        val exploreState = remember(
                            state.measurementUnit,
                            state.hasLocationPermission,
                            state.isLocating,
                            state.locationUnavailableReason,
                            state.activeLocation,
                            state.lastKnownUserLocation,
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
                        RideOrLogsTwoPane(
                            isExpanded = isExpanded,
                            selectedRide = selectedRide,
                            state = state,
                            viewModel = viewModel,
                            actions = actions,
                            topInset = topInset,
                            bottomInset = bottomInset
                        ) { paneModifier ->
                            if (state.isArchivedRidesOpen) {
                                ArchivedRidesPane(
                                    state = state,
                                    viewModel = viewModel,
                                    actions = actions,
                                    showBack = true,
                                    topInset = topInset,
                                    bottomInset = bottomInset,
                                    modifier = paneModifier
                                )
                            } else {
                                RideMainPane(
                                    state = state,
                                    viewModel = viewModel,
                                    actions = actions,
                                    topInset = topInset,
                                    bottomInset = bottomInset,
                                    modifier = paneModifier
                                )
                            }
                        }
                    }

                    state.currentDestination == AppDestination.LOGS -> {
                        RideOrLogsTwoPane(
                            isExpanded = isExpanded,
                            selectedRide = selectedRide,
                            state = state,
                            viewModel = viewModel,
                            actions = actions,
                            topInset = topInset,
                            bottomInset = bottomInset
                        ) { paneModifier ->
                            LogsMainPane(
                                state = state,
                                viewModel = viewModel,
                                actions = actions,
                                topInset = topInset,
                                bottomInset = bottomInset,
                                modifier = paneModifier
                            )
                        }
                    }
                }
            }
        }
    }
}
