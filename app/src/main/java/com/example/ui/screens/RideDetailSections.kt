package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Watch
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.ui.components.FormatUtils
import com.example.ui.components.SmoothTelemetryAreaChart

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RideDetailHeroHeader(ride: RecordedRide) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = ride.title,
            style = MaterialTheme.typography.headlineMedium
        )
        Text(
            text = FormatUtils.formatDateTimeRange(ride.startTimeMillis, ride.endTimeMillis),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ride.trailName?.takeIf { it.isNotBlank() }?.let { trail ->
                RideMetadataPill(
                    icon = Icons.Filled.Route,
                    text = trail,
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                    iconTint = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }

            ride.sensorName?.takeIf { it.isNotBlank() }?.let { sensor ->
                RideMetadataPill(
                    icon = Icons.Filled.Bluetooth,
                    text = sensor,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    iconTint = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }

            ride.hrSensorName?.takeIf { it.isNotBlank() }?.let { hrSensor ->
                RideMetadataPill(
                    icon = Icons.Filled.Favorite,
                    text = hrSensor,
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.7f),
                    iconTint = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                )
            }

            ride.healthDataSourceLabel?.takeIf { it.isNotBlank() }?.let { sourceLabel ->
                RideMetadataPill(
                    icon = Icons.Filled.Watch,
                    text = "Source: $sourceLabel",
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
                    iconTint = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.testTag("ride_detail_health_source_pill")
                )
            }

            if (ride.isArchived) {
                RideMetadataPill(
                    icon = Icons.Filled.Archive,
                    text = "Archived",
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    iconTint = MaterialTheme.colorScheme.onSurfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("ride_detail_archived_pill")
                )
            }
        }
    }
}

@Composable
private fun RideMetadataPill(
    icon: ImageVector,
    text: String,
    containerColor: Color,
    iconTint: Color,
    contentColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = containerColor,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = iconTint
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun RideDetailStatsGrid(
    ride: RecordedRide,
    measurementUnit: MeasurementUnit
) {
    val statPairs = remember(ride, measurementUnit) {
        buildList {
            add("Start Time" to FormatUtils.formatTimeOnly(ride.startTimeMillis))
            add("End Time" to FormatUtils.formatTimeOnly(ride.endTimeMillis))
            add("Duration" to FormatUtils.formatDuration(ride.durationSeconds))
            add("Distance" to FormatUtils.formatDistance(ride.distanceMiles, measurementUnit, decimals = 2))
            add("Avg Speed" to FormatUtils.formatSpeed(ride.avgSpeedMph, measurementUnit))
            add("Max Speed" to FormatUtils.formatSpeed(ride.maxSpeedMph, measurementUnit))
            add("Elevation Gain" to FormatUtils.formatElevation(ride.elevationGainFeet, measurementUnit, prefix = "+"))
            ride.avgCadenceRpm?.let { cad ->
                val peak = ride.maxCadenceRpm?.let { " (max $it)" } ?: ""
                add("Avg Cadence" to "$cad rpm$peak")
            }
            ride.avgHeartRateBpm?.let { hr ->
                val peak = ride.maxHeartRateBpm?.let { " (max $it)" } ?: ""
                add("Avg Heart Rate" to "$hr bpm$peak")
            }
            ride.activeCaloriesKcal?.let { kcal ->
                add("Active Calories" to "$kcal kcal")
            }
            ride.avgPowerWatts?.let { watts ->
                val peak = ride.maxPowerWatts?.let { " (max $it W)" } ?: ""
                add("Avg Power" to "$watts W$peak")
            }
            add("GPS Trackpoints" to "${maxOf(ride.samples.size, ride.routePoints.size)} pts")
        }.chunked(2)
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        statPairs.forEach { rowStats ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowStats.forEach { (label, value) ->
                    RideDetailStatCard(
                        label = label,
                        value = value,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (rowStats.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun RideDetailStatCard(
    label: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium
            )
        }
    }
}

@Composable
internal fun RideTelemetryChartCard(
    title: String,
    icon: ImageVector,
    values: List<Double>,
    leftLabel: String,
    centerLabel: String,
    rightLabel: String
) {
    val normalizedPoints = remember(values) {
        val maxSamples = 180
        val sampled = if (values.size <= maxSamples) {
            values
        } else {
            val lastIdx = values.lastIndex
            List(maxSamples) { i ->
                val srcIndex = ((i.toLong() * lastIdx) / (maxSamples - 1)).toInt()
                values[srcIndex]
            }
        }
        var minV = Double.POSITIVE_INFINITY
        var maxV = Double.NEGATIVE_INFINITY
        for (v in sampled) {
            if (v < minV) minV = v
            if (v > maxV) maxV = v
        }
        val span = (maxV - minV).coerceAtLeast(10.0)
        val lastIdx = (sampled.size - 1).coerceAtLeast(1)
        List(sampled.size) { i ->
            Offset(
                x = i.toFloat() / lastIdx,
                y = ((sampled[i] - minV) / span).toFloat().coerceIn(0f, 1f)
            )
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium
                )
            }

            SmoothTelemetryAreaChart(
                normalizedPoints = normalizedPoints,
                leftLabel = leftLabel,
                centerLabel = centerLabel,
                rightLabel = rightLabel,
                chartHeight = 104.dp,
                strokeWidth = 2.4.dp,
                verticalPadding = 8.dp,
                horizontalPadding = 4.dp,
                fillTopAlpha = 0.30f,
                fillBottomAlpha = 0.02f
            )
        }
    }
}

@Composable
internal fun RideDetailExportSyncActions(
    ride: RecordedRide,
    isSyncing: Boolean,
    canSyncHealthConnect: Boolean,
    onShareGpx: (RecordedRide) -> Unit,
    onSaveGpxFile: (RecordedRide) -> Unit,
    onSyncHealthConnect: (RecordedRide) -> Unit,
    onSetRideArchived: (RecordedRide, Boolean) -> Unit,
    onDeleteRide: (String) -> Unit,
    onBack: () -> Unit,
    isEnrichingHealthData: Boolean = false,
    isHealthConnectAvailable: Boolean = false,
    hasHealthReadPermission: Boolean = false,
    onPullHealthData: (RecordedRide) -> Unit = {}
) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Export & Share GPX Track",
                    style = MaterialTheme.typography.titleMedium
                )
                val extraFields = listOfNotNull(
                    "cadence".takeIf { ride.avgCadenceRpm != null },
                    "heart rate".takeIf { ride.avgHeartRateBpm != null }
                )
                val gpxDescSuffix = if (extraFields.isNotEmpty()) {
                    ", and ${extraFields.joinToString(" & ")} data."
                } else {
                    "."
                }
                Text(
                    text = "Export standard GPX 1.1 XML with GPS coordinates, elevation, timestamps$gpxDescSuffix",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onShareGpx(ride) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("share_gpx_button")
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Share GPX")
                    }
                    FilledTonalButton(
                        onClick = { onSaveGpxFile(ride) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("save_gpx_button")
                    ) {
                        Icon(Icons.Filled.FileDownload, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save .GPX")
                    }
                }
            }
        }

        if (ride.syncedToHealthConnect) {
            val isImported = ride.id.startsWith("hc_") && !ride.healthDataSourceLabel.isNullOrBlank()
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = if (isImported) {
                            "Imported from ${ride.healthDataSourceLabel}"
                        } else {
                            "Synced to Health Connect (Google Fit)"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        } else {
            FilledTonalButton(
                onClick = { onSyncHealthConnect(ride) },
                enabled = !isSyncing,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("detail_sync_ride_button")
            ) {
                if (isSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(Icons.Filled.Sync, contentDescription = null)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    if (canSyncHealthConnect) "Sync to Google Fit" else "Connect Health Connect & Sync"
                )
            }
        }

        if (isHealthConnectAvailable) {
            OutlinedButton(
                onClick = { onPullHealthData(ride) },
                enabled = !isEnrichingHealthData,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pull_health_data_button")
            ) {
                if (isEnrichingHealthData) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(Icons.Filled.Watch, contentDescription = null)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    when {
                        isEnrichingHealthData -> "Importing Device Health Data…"
                        hasHealthReadPermission -> "Pull HR & Device Health Data"
                        else -> "Connect Fitbit / Watch Health Data"
                    }
                )
            }
        }

        OutlinedButton(
            onClick = { onSetRideArchived(ride, !ride.isArchived) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("archive_ride_detail_button")
        ) {
            Icon(
                imageVector = if (ride.isArchived) Icons.Filled.Unarchive else Icons.Filled.Archive,
                contentDescription = null
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                if (ride.isArchived) "Restore to Ride Tab" else "Archive Ride (Keep in Logs)"
            )
        }

        OutlinedButton(
            onClick = {
                onDeleteRide(ride.id)
                onBack()
            },
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = MaterialTheme.colorScheme.error
            ),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("delete_ride_detail_button")
        ) {
            Icon(Icons.Filled.DeleteOutline, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Delete Ride Recording")
        }
    }
}
