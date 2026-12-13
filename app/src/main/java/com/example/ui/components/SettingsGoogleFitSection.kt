package com.example.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.health.ConnectedHealthSnapshot
import com.example.data.health.HealthConnectAvailability
import com.example.data.health.HealthConnectStatus

@Composable
internal fun GoogleFitSyncSection(
    healthConnectStatus: HealthConnectStatus,
    autoSyncEnabled: Boolean,
    hasGoogleFitInstalled: Boolean,
    useHealthConnectData: Boolean = true,
    connectedHealthSnapshot: ConnectedHealthSnapshot = ConnectedHealthSnapshot(),
    isLoadingHealthData: Boolean = false,
    onConnectHealthConnect: () -> Unit,
    onInstallHealthConnect: () -> Unit,
    onOpenHealthConnectSettings: () -> Unit,
    onOpenGoogleFit: () -> Unit,
    onToggleAutoSync: (Boolean) -> Unit,
    onToggleUseHealthConnectData: (Boolean) -> Unit = {},
    onRefreshHealthSnapshot: () -> Unit = {},
    onOpenHealthConnectImport: () -> Unit = {}
) {
    val isConnectedAny = healthConnectStatus.permissionsGranted || healthConnectStatus.readPermissionsGranted

    Column(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.testTag("settings_google_fit_section")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isConnectedAny) Icons.Filled.CheckCircle else Icons.Filled.Sync,
                contentDescription = null,
                tint = if (isConnectedAny) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = when {
                    healthConnectStatus.permissionsGranted && healthConnectStatus.readPermissionsGranted ->
                        "Health Connect (Sync & Connected Devices)"
                    healthConnectStatus.permissionsGranted ->
                        "Health Connect (Write Active)"
                    healthConnectStatus.readPermissionsGranted ->
                        "Health Connect (Device Read Active)"
                    healthConnectStatus.availability == HealthConnectAvailability.UPDATE_REQUIRED ->
                        "Health Connect (Update Required)"
                    healthConnectStatus.availability == HealthConnectAvailability.UNAVAILABLE ->
                        "Health Connect (Unavailable)"
                    else -> "Health Connect (Fitbit, Wear OS & Fit)"
                },
                style = MaterialTheme.typography.titleMedium
            )
        }

        Text(
            text = when {
                healthConnectStatus.availability == HealthConnectAvailability.UPDATE_REQUIRED ->
                    "Install or update Health Connect from Google Play to sync rides and read heart rate or fitness metrics from Fitbit and watches."
                healthConnectStatus.availability == HealthConnectAvailability.UNAVAILABLE ->
                    "Health Connect is unavailable on this device. Rides are saved locally and can be exported to GPX anytime."
                isConnectedAny ->
                    "Sync finished rides to Health Connect and read heart rate, resting HR, calories, cadence, power, and workouts from connected devices like Fitbit and Wear OS."
                else ->
                    "Connect Health Connect to sync rides out and pull heart rate, calories, steps, and workouts from Fitbit, Google Fit, and Wear OS devices."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        when {
            healthConnectStatus.availability == HealthConnectAvailability.AVAILABLE -> {
                if (healthConnectStatus.permissionsGranted) {
                    SettingsToggleCard(
                        title = "Auto-sync finished rides",
                        subtitle = "Automatically send completed rides to Health Connect.",
                        checked = autoSyncEnabled,
                        onCheckedChange = onToggleAutoSync,
                        containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        switchTestTag = "auto_sync_switch"
                    )
                }

                if (healthConnectStatus.readPermissionsGranted) {
                    SettingsToggleCard(
                        title = "Use connected device HR & metrics",
                        subtitle = "Read live fallback HR, calories, cadence, and power from Fitbit or watch data in Health Connect.",
                        checked = useHealthConnectData,
                        onCheckedChange = onToggleUseHealthConnectData,
                        containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
                        switchTestTag = "use_health_connect_data_switch"
                    )

                    if (useHealthConnectData) {
                        ConnectedHealthSnapshotCard(
                            snapshot = connectedHealthSnapshot,
                            isLoading = isLoadingHealthData,
                            onRefresh = onRefreshHealthSnapshot,
                            onImportRides = onOpenHealthConnectImport
                        )
                    }
                } else {
                    Button(
                        onClick = onConnectHealthConnect,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("connect_health_connect_button")
                    ) {
                        Icon(Icons.Filled.Sync, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            if (healthConnectStatus.permissionsGranted) {
                                "Grant Device Data Access (Fitbit / Watch)"
                            } else {
                                "Connect Health Connect (Fitbit & Fit)"
                            }
                        )
                    }
                }

                if (isConnectedAny) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onOpenHealthConnectSettings,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("health_connect_settings_button")
                        ) {
                            Text("Health Connect")
                        }
                        if (hasGoogleFitInstalled) {
                            FilledTonalButton(
                                onClick = onOpenGoogleFit,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("open_google_fit_button")
                            ) {
                                Text("Open Google Fit")
                            }
                        }
                    }
                }
            }

            healthConnectStatus.availability == HealthConnectAvailability.UPDATE_REQUIRED -> {
                Button(
                    onClick = onInstallHealthConnect,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("install_health_connect_button")
                ) {
                    Text("Install / Update Health Connect")
                }
            }
        }
    }
}

@Composable
private fun SettingsToggleCard(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    containerColor: androidx.compose.ui.graphics.Color,
    switchTestTag: String
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onCheckedChange(!checked) }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                modifier = Modifier.testTag(switchTestTag)
            )
        }
    }
}

@Composable
private fun ConnectedHealthSnapshotCard(
    snapshot: ConnectedHealthSnapshot,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onImportRides: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("connected_health_snapshot_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Favorite,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Connected Device Snapshot",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                }
            }

            if (snapshot.hasAnyData) {
                val sourcesText = snapshot.connectedSources
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString(", ")
                if (sourcesText != null) {
                    Text(
                        text = "Sources: $sourcesText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    snapshot.latestHeartRateBpm?.let { hr ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Latest HR", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = "$hr bpm",
                                style = MaterialTheme.typography.titleSmall
                            )
                            snapshot.latestHeartRateSource?.let { src ->
                                Text(
                                    text = src,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    snapshot.restingHeartRateBpm?.let { rhr ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Resting HR", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("$rhr bpm", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    snapshot.todayActiveCaloriesKcal?.let { kcal ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Today Active", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("$kcal kcal", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                    snapshot.todaySteps?.let { steps ->
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Today Steps", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("$steps", style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            } else {
                Text(
                    text = "No external Fitbit or wearable records synced in the last 24 hours yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !isLoading,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("refresh_health_snapshot_button")
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Refresh")
                }
                FilledTonalButton(
                    onClick = onImportRides,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("settings_import_health_rides_button")
                ) {
                    Icon(Icons.Filled.Watch, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Import Rides")
                }
            }
        }
    }
}
