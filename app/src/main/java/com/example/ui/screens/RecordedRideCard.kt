package com.example.ui.screens

import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.ui.components.FormatUtils
import com.example.ui.components.TrailShapeCanvas

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordedRideCard(
    ride: RecordedRide,
    measurementUnit: MeasurementUnit,
    isSyncing: Boolean,
    canSyncHealthConnect: Boolean,
    onOpenDetail: () -> Unit,
    onShareGpx: () -> Unit,
    onSync: () -> Unit,
    onDelete: () -> Unit,
    onArchive: () -> Unit = {}
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail)
            .testTag("ride_card_${ride.id}")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = ride.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = FormatUtils.formatDateTimeRange(ride.startTimeMillis, ride.endTimeMillis),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onArchive,
                        modifier = Modifier.testTag(
                            if (ride.isArchived) {
                                "unarchive_ride_card_${ride.id}"
                            } else {
                                "archive_ride_card_${ride.id}"
                            }
                        )
                    ) {
                        Icon(
                            imageVector = if (ride.isArchived) {
                                Icons.Filled.Unarchive
                            } else {
                                Icons.Filled.Archive
                            },
                            contentDescription = if (ride.isArchived) {
                                "Restore ride to Ride tab"
                            } else {
                                "Archive ride"
                            }
                        )
                    }
                    IconButton(
                        onClick = onShareGpx,
                        modifier = Modifier.testTag("share_gpx_card_${ride.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = "Share ride as GPX file"
                        )
                    }
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = Icons.Filled.DeleteOutline,
                            contentDescription = "Delete ride"
                        )
                    }
                }
            }

            val trailLabel = ride.trailName?.trim()?.takeIf { it.isNotEmpty() }
            val hasCscSensor = !ride.sensorName.isNullOrBlank()
            val hasHrSensor = !ride.hrSensorName.isNullOrBlank()
            if (trailLabel != null || hasCscSensor || hasHrSensor) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    trailLabel?.let { trail ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.testTag("ride_card_trail_${ride.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Route,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Trail: $trail",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    ride.sensorName?.takeIf { it.isNotBlank() }?.let { sensor ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Bluetooth,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.secondary
                            )
                            Text(
                                text = "Sensor: $sensor",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    }
                    ride.hrSensorName?.takeIf { it.isNotBlank() }?.let { hrSensor ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Favorite,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "HR: $hrSensor",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            if (ride.routePoints.size >= 2) {
                TrailShapeCanvas(
                    points = ride.routePoints,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RideMetricCell("Duration", FormatUtils.formatDuration(ride.durationSeconds))
                RideMetricCell(
                    "Distance",
                    FormatUtils.formatDistance(ride.distanceMiles, measurementUnit, decimals = 2)
                )
                RideMetricCell(
                    "Avg Speed",
                    FormatUtils.formatSpeed(ride.avgSpeedMph, measurementUnit)
                )
                RideMetricCell(
                    "Elev",
                    FormatUtils.formatElevation(ride.elevationGainFeet, measurementUnit)
                )
                if (ride.avgCadenceRpm != null) {
                    RideMetricCell("Cadence", "${ride.avgCadenceRpm} rpm")
                }
                if (ride.avgHeartRateBpm != null) {
                    RideMetricCell("Avg HR", "${ride.avgHeartRateBpm} bpm")
                }
                if (ride.activeCaloriesKcal != null) {
                    RideMetricCell("Calories", "${ride.activeCaloriesKcal} kcal")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onOpenDetail,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("view_ride_route_${ride.id}")
                ) {
                    Icon(Icons.Filled.Map, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("View Route & GPX")
                    Spacer(modifier = Modifier.width(2.dp))
                    Icon(Icons.Filled.ChevronRight, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }

            if (ride.syncedToHealthConnect) {
                val isImported = ride.id.startsWith("hc_") && !ride.healthDataSourceLabel.isNullOrBlank()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (isImported) {
                            "Imported from ${ride.healthDataSourceLabel}"
                        } else {
                            "Synced to Health Connect (Google Fit)"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else {
                FilledTonalButton(
                    onClick = onSync,
                    enabled = !isSyncing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sync_ride_${ride.id}")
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
                        if (canSyncHealthConnect) {
                            "Sync to Google Fit"
                        } else {
                            "Connect Health Connect & Sync"
                        }
                    )
                }
            }
        }
    }
}
