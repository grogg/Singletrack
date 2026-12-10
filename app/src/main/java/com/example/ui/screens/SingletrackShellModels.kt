package com.example.ui.screens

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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import com.example.domain.model.OfflineRegion
import com.example.domain.model.RecordedRide
import com.example.domain.model.Trail
import com.example.ui.viewmodel.AppDestination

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
    }
}
