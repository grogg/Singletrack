package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.data.health.ConnectedHealthSnapshot
import com.example.data.health.HealthConnectAvailability
import com.example.data.health.HealthConnectStatus
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.DiscoveredBleSensor
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.OfflineRegion

@Composable
fun UnitSettingsDialog(
    currentUnit: MeasurementUnit,
    onSelectUnit: (MeasurementUnit) -> Unit,
    loadOfflineByDefault: Boolean = false,
    offlineRegions: List<OfflineRegion> = emptyList(),
    defaultOfflineRegionId: String? = null,
    onToggleLoadOfflineByDefault: (Boolean) -> Unit = {},
    onSelectDefaultOfflineRegion: (OfflineRegion) -> Unit = {},
    openRecordingScreenOnStart: Boolean = false,
    onToggleOpenRecordingScreenOnStart: (Boolean) -> Unit = {},
    voiceCuesEnabled: Boolean = true,
    onToggleVoiceCues: (Boolean) -> Unit = {},
    gpxFullVoiceNavigationEnabled: Boolean = false,
    onToggleGpxFullVoiceNavigation: (Boolean) -> Unit = {},
    bleSensorState: BleSensorUiState = BleSensorUiState(),
    onRequestBleScan: () -> Unit = {},
    onStopBleScan: () -> Unit = {},
    onPairBleSensor: (DiscoveredBleSensor) -> Unit = {},
    onConnectPairedBle: () -> Unit = {},
    onForgetBleSensor: () -> Unit = {},
    onSelectWheelCircumference: (Int) -> Unit = {},
    onRequestBleHrScan: () -> Unit = {},
    onStopBleHrScan: () -> Unit = {},
    onPairBleHrSensor: (DiscoveredBleSensor) -> Unit = {},
    onConnectPairedBleHr: () -> Unit = {},
    onForgetBleHrSensor: () -> Unit = {},
    healthConnectStatus: HealthConnectStatus = HealthConnectStatus(
        availability = HealthConnectAvailability.UNAVAILABLE,
        permissionsGranted = false
    ),
    autoSyncEnabled: Boolean = false,
    useHealthConnectData: Boolean = true,
    connectedHealthSnapshot: ConnectedHealthSnapshot = ConnectedHealthSnapshot(),
    isLoadingHealthData: Boolean = false,
    onConnectHealthConnect: () -> Unit = {},
    onInstallHealthConnect: () -> Unit = {},
    onOpenHealthConnectSettings: () -> Unit = {},
    onOpenGoogleFit: () -> Unit = {},
    onToggleAutoSync: (Boolean) -> Unit = {},
    onToggleUseHealthConnectData: (Boolean) -> Unit = {},
    onRefreshHealthSnapshot: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val hasGoogleFitInstalled = remember(context) {
        context.packageManager.getLaunchIntentForPackage("com.google.android.apps.fitness") != null
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .safeDrawingPadding()
                .testTag("unit_settings_dialog")
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Settings & Sensors",
                        style = MaterialTheme.typography.headlineSmall
                    )
                }

                Column(
                    modifier = Modifier
                        .weight(weight = 1f, fill = false)
                        .heightIn(max = 600.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    MeasurementUnitSection(currentUnit = currentUnit, onSelectUnit = onSelectUnit)

                    HorizontalDivider()

                    SettingsOfflineStartupSection(
                        loadOfflineByDefault = loadOfflineByDefault,
                        offlineRegions = offlineRegions,
                        defaultOfflineRegionId = defaultOfflineRegionId,
                        onToggleLoadOfflineByDefault = onToggleLoadOfflineByDefault,
                        onSelectDefaultOfflineRegion = onSelectDefaultOfflineRegion
                    )

                    HorizontalDivider()

                    SettingsCockpitStartupSection(
                        openRecordingScreenOnStart = openRecordingScreenOnStart,
                        onToggleOpenRecordingScreenOnStart = onToggleOpenRecordingScreenOnStart
                    )

                    HorizontalDivider()

                    SettingsAudioCuesSection(
                        voiceCuesEnabled = voiceCuesEnabled,
                        gpxFullVoiceNavigationEnabled = gpxFullVoiceNavigationEnabled,
                        onToggleVoiceCues = onToggleVoiceCues,
                        onToggleGpxFullVoiceNavigation = onToggleGpxFullVoiceNavigation
                    )

                    HorizontalDivider()

                    BluetoothSpeedCadenceSection(
                        currentUnit = currentUnit,
                        bleSensorState = bleSensorState,
                        onRequestBleScan = onRequestBleScan,
                        onStopBleScan = onStopBleScan,
                        onPairBleSensor = onPairBleSensor,
                        onConnectPairedBle = onConnectPairedBle,
                        onForgetBleSensor = onForgetBleSensor,
                        onSelectWheelCircumference = onSelectWheelCircumference
                    )

                    HorizontalDivider()

                    BluetoothHeartRateSection(
                        bleSensorState = bleSensorState,
                        onRequestBleHrScan = onRequestBleHrScan,
                        onStopBleHrScan = onStopBleHrScan,
                        onPairBleHrSensor = onPairBleHrSensor,
                        onConnectPairedBleHr = onConnectPairedBleHr,
                        onForgetBleHrSensor = onForgetBleHrSensor
                    )

                    HorizontalDivider()

                    GoogleFitSyncSection(
                        healthConnectStatus = healthConnectStatus,
                        autoSyncEnabled = autoSyncEnabled,
                        hasGoogleFitInstalled = hasGoogleFitInstalled,
                        useHealthConnectData = useHealthConnectData,
                        connectedHealthSnapshot = connectedHealthSnapshot,
                        isLoadingHealthData = isLoadingHealthData,
                        onConnectHealthConnect = onConnectHealthConnect,
                        onInstallHealthConnect = onInstallHealthConnect,
                        onOpenHealthConnectSettings = onOpenHealthConnectSettings,
                        onOpenGoogleFit = onOpenGoogleFit,
                        onToggleAutoSync = onToggleAutoSync,
                        onToggleUseHealthConnectData = onToggleUseHealthConnectData,
                        onRefreshHealthSnapshot = onRefreshHealthSnapshot
                    )

                    HorizontalDivider()

                    SettingsAboutSection()
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("unit_settings_done_button")
                    ) {
                        Text("Done")
                    }
                }
            }
        }
    }
}

@Composable
private fun MeasurementUnitSection(
    currentUnit: MeasurementUnit,
    onSelectUnit: (MeasurementUnit) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Measurement Units",
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            text = "Choose how trail distances, ride speeds, and elevation profiles are displayed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        MeasurementUnit.entries.forEach { unit ->
            val selected = unit == currentUnit
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .selectable(
                        selected = selected,
                        onClick = { onSelectUnit(unit) },
                        role = Role.RadioButton
                    )
                    .testTag("unit_option_${unit.name.lowercase()}")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    RadioButton(
                        selected = selected,
                        onClick = null,
                        modifier = Modifier.size(24.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = unit.label,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = unit.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
