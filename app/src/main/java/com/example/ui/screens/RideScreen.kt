package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.data.health.ConnectedHealthSnapshot
import com.example.data.health.HealthConnectAvailability
import com.example.data.health.HealthConnectStatus
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.GpxNavigationState
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.ui.components.GpxTrackNavigatorSection

@Composable
fun RideScreen(
    activeRide: ActiveRideMetrics,
    recordedRides: List<RecordedRide>,
    measurementUnit: MeasurementUnit,
    bleSensorState: BleSensorUiState,
    healthConnectStatus: HealthConnectStatus,
    syncingRideId: String?,
    hasLocationPermission: Boolean,
    onOpenSettings: () -> Unit,
    onOpenRecordingScreen: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onConnectHealthConnect: () -> Unit,
    onStartRide: () -> Unit,
    onPauseRide: () -> Unit,
    onResumeRide: () -> Unit,
    onFinishRide: () -> Unit,
    onDiscardRide: () -> Unit,
    onOpenRideDetail: (RecordedRide) -> Unit,
    onShareRideGpx: (RecordedRide) -> Unit,
    onSyncRide: (RecordedRide) -> Unit,
    onDeleteRide: (String) -> Unit,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
    gpxNavigation: GpxNavigationState = GpxNavigationState(),
    onSelectGpxFile: () -> Unit = {},
    onStartGpxNavigation: () -> Unit = {},
    onStopGpxNavigation: () -> Unit = {},
    onReverseGpxTrack: () -> Unit = {},
    onClearGpxTrack: () -> Unit = {},
    onOpenGpxFullScreenMap: () -> Unit = {},
    onToggleGpxFollowLocation: () -> Unit = {},
    onDisableGpxFollowLocation: () -> Unit = {},
    voiceCuesEnabled: Boolean = true,
    onToggleVoiceCues: (Boolean) -> Unit = {},
    archivedRideCount: Int = 0,
    onArchiveRide: (RecordedRide) -> Unit = {},
    onOpenArchivedRides: () -> Unit = {},
    useHealthConnectData: Boolean = true,
    onOpenHealthConnectImport: () -> Unit = {},
    connectedHealthSnapshot: ConnectedHealthSnapshot = ConnectedHealthSnapshot()
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag("ride_screen_list"),
        contentPadding = PaddingValues(
            start = 20.dp,
            end = 20.dp,
            top = 20.dp + topInset,
            bottom = 20.dp + bottomInset
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item(key = "header") {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Ride Tracker",
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ride_screen_title")
                    )
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("ride_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Settings and Bluetooth sensors"
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Record live GPS MTB rides, connect Bluetooth cycling sensors, view routes, and export GPX tracks.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        item(key = "live_recorder_card") {
            LiveRideRecorderCard(
                activeRide = activeRide,
                measurementUnit = measurementUnit,
                bleSensorState = bleSensorState,
                hasLocationPermission = hasLocationPermission,
                voiceCuesEnabled = voiceCuesEnabled,
                onToggleVoiceCues = onToggleVoiceCues,
                onOpenSettings = onOpenSettings,
                onOpenRecordingScreen = onOpenRecordingScreen,
                onRequestLocationPermission = onRequestLocationPermission,
                onStartRide = onStartRide,
                onPauseRide = onPauseRide,
                onResumeRide = onResumeRide,
                onFinishRide = onFinishRide,
                onDiscardRide = onDiscardRide,
                healthConnectHrReady = useHealthConnectData && healthConnectStatus.hasHeartRateRead,
                connectedHealthSnapshot = connectedHealthSnapshot
            )
        }

        item(key = "history_header") {
            Text(
                text = "Recorded Rides (${recordedRides.size})",
                style = MaterialTheme.typography.titleLarge
            )
        }

        if (recordedRides.isEmpty()) {
            item(key = "empty_rides") {
                val emptyText = if (archivedRideCount > 0) {
                    "All $archivedRideCount saved ${if (archivedRideCount == 1) "ride is" else "rides are"} archived. Tap Archived Rides below to view or restore them, or start a new ride above."
                } else {
                    "No rides recorded yet. Hit Start Ride above—or tap Record Ride on any trail—to log distance, route, cadence, and elevation."
                }
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ride_empty_history_card")
                ) {
                    Text(
                        text = emptyText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(items = recordedRides, key = { it.id }) { ride ->
                RecordedRideCard(
                    ride = ride,
                    measurementUnit = measurementUnit,
                    isSyncing = syncingRideId == ride.id,
                    canSyncHealthConnect = healthConnectStatus.permissionsGranted,
                    onOpenDetail = { onOpenRideDetail(ride) },
                    onShareGpx = { onShareRideGpx(ride) },
                    onSync = {
                        if (healthConnectStatus.permissionsGranted) {
                            onSyncRide(ride)
                        } else {
                            onConnectHealthConnect()
                        }
                    },
                    onDelete = { onDeleteRide(ride.id) },
                    onArchive = { onArchiveRide(ride) }
                )
            }
        }

        item(key = "archived_rides_button") {
            OutlinedButton(
                onClick = onOpenArchivedRides,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("open_archived_rides_button")
            ) {
                Icon(
                    imageVector = Icons.Filled.Archive,
                    contentDescription = null
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (archivedRideCount > 0) {
                        "Archived Rides ($archivedRideCount)"
                    } else {
                        "Archived Rides"
                    }
                )
            }
        }

        if (healthConnectStatus.availability == HealthConnectAvailability.AVAILABLE) {
            item(key = "health_connect_import_button") {
                OutlinedButton(
                    onClick = {
                        if (healthConnectStatus.readPermissionsGranted) {
                            onOpenHealthConnectImport()
                        } else {
                            onConnectHealthConnect()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_health_connect_import_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Watch,
                        contentDescription = null
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (healthConnectStatus.readPermissionsGranted) {
                            "Import Rides from Health Connect"
                        } else {
                            "Connect Fitbit / Watch via Health Connect"
                        }
                    )
                }
            }
        }

        item(key = "gpx_track_navigator") {
            GpxTrackNavigatorSection(
                gpxNavigation = gpxNavigation,
                measurementUnit = measurementUnit,
                hasLocationPermission = hasLocationPermission,
                onSelectGpxFile = onSelectGpxFile,
                onStartNavigation = onStartGpxNavigation,
                onStopNavigation = onStopGpxNavigation,
                onReverseTrack = onReverseGpxTrack,
                onClearTrack = onClearGpxTrack,
                onOpenFullScreenMap = onOpenGpxFullScreenMap,
                onToggleFollowLocation = onToggleGpxFollowLocation,
                onDisableFollowLocation = onDisableGpxFollowLocation,
                voiceCuesEnabled = voiceCuesEnabled,
                onToggleVoiceCues = onToggleVoiceCues
            )
        }
    }
}
