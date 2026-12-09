package com.example.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DirectionsBike
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.Trail
import com.example.ui.components.DifficultyBadge
import com.example.ui.components.ElevationProfileCard
import com.example.ui.components.FormatUtils
import com.example.ui.components.TrailNavigationHelper
import com.example.ui.components.TrailShapeCanvas
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrailDetailScreen(
    trail: Trail,
    isLoadingGeometry: Boolean,
    isLoadingElevation: Boolean,
    measurementUnit: MeasurementUnit,
    showBackNavigation: Boolean,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onRecordRideOnTrail: (Trail) -> Unit,
    modifier: Modifier = Modifier,
    onExpandOnTopoMap: ((Trail) -> Unit)? = null,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp
) {
    val context = LocalContext.current

    if (showBackNavigation) {
        BackHandler(onBack = onBack)
    }

    Column(
        modifier = modifier.fillMaxSize()
    ) {
        if (showBackNavigation) {
            TopAppBar(
                title = { Text("Trail Briefing") },
                windowInsets = WindowInsets(top = topInset),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("detail_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("detail_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Measurement units settings"
                        )
                    }
                }
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(
                    start = 20.dp,
                    end = 20.dp,
                    top = if (showBackNavigation) 12.dp else 12.dp + topInset,
                    bottom = 24.dp + bottomInset
                ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DifficultyBadge(difficulty = trail.difficulty)
                trail.rawDifficultyTag?.let { raw ->
                    Text(
                        text = raw.uppercase(Locale.US),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (trail.isOfflineCached) {
                    Icon(
                        imageVector = Icons.Filled.OfflinePin,
                        contentDescription = "Offline cached",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Text(
                text = trail.name,
                style = MaterialTheme.typography.headlineMedium
            )

            Text(
                text = trail.difficulty.description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            // Trail Polyline Geometry Map Preview
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
            ) {
                TrailShapeCanvas(
                    points = trail.geometry,
                    segments = trail.routeSegments,
                    emptyText = if (isLoadingGeometry) {
                        "Loading trail geometry…"
                    } else {
                        "Route polyline unavailable for this segment"
                    },
                    modifier = Modifier.fillMaxSize()
                )
                if (isLoadingGeometry) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(14.dp)
                            .size(22.dp),
                        strokeWidth = 2.5.dp
                    )
                }
                if (onExpandOnTopoMap != null) {
                    FilledIconButton(
                        onClick = { onExpandOnTopoMap(trail) },
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.94f),
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        ),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(10.dp)
                            .size(48.dp)
                            .testTag("detail_expand_map_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Fullscreen,
                            contentDescription = "Expand trail route on full-screen topographic map"
                        )
                    }
                }
            }

            // Elevation Profile & Physical Effort Card
            ElevationProfileCard(
                trail = trail,
                isLoadingElevation = isLoadingElevation,
                measurementUnit = measurementUnit
            )

            // 2x2 Telemetry Stats Grid
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatCard(
                    label = "Distance Away",
                    value = "${FormatUtils.formatDistance(trail.distanceFromUserMiles, measurementUnit)} ${trail.bearingCardinal}",
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    label = "Trail Length",
                    value = trail.lengthMiles?.let {
                        FormatUtils.formatDistance(it, measurementUnit, decimals = 2)
                    } ?: "Not tagged",
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                StatCard(
                    label = "Surface",
                    value = trail.surface,
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    label = "Direction / Flow",
                    value = when (trail.oneway?.lowercase(Locale.US)) {
                        "yes", "true", "1" -> "One-Way"
                        "no" -> "Two-Way"
                        else -> "Two-Way / Open"
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            // Primary Ride Action
            Button(
                onClick = { onRecordRideOnTrail(trail) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("record_ride_on_trail_button")
            ) {
                Icon(Icons.AutoMirrored.Filled.DirectionsBike, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Record Ride on This Trail")
            }

            // Directions + Share row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        TrailNavigationHelper.openTrailDirections(context, trail)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("directions_button")
                ) {
                    Icon(Icons.Filled.Directions, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Directions")
                }

                OutlinedButton(
                    onClick = {
                        val shareText = buildString {
                            append("${trail.name} (${trail.difficulty.label})\n")
                            append("Surface: ${trail.surface}\n")
                            trail.lengthMiles?.let {
                                append("Length: ${FormatUtils.formatDistance(it, measurementUnit, decimals = 2)}\n")
                            }
                            (trail.elevationProfile?.elevationGainFeet ?: trail.elevationGainFeet)?.let { gain ->
                                append("Elevation Gain: ${FormatUtils.formatElevation(gain, measurementUnit, prefix = "+")}\n")
                            }
                            append("Directions: ${TrailNavigationHelper.buildShareDirectionsUrl(trail)}")
                        }
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, shareText)
                        }
                        runCatching {
                            context.startActivity(Intent.createChooser(sendIntent, "Share MTB Trail"))
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("share_trail_button")
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null)
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Share")
                }
            }

            // Additional OSM Trail Details
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "Trailhead & Mapping Info",
                        style = MaterialTheme.typography.titleSmall
                    )
                    InfoRow("Coordinates", String.format(Locale.US, "%.5f°, %.5f°", trail.centerLat, trail.centerLon))
                    trail.elevationProfile?.let { profile ->
                        val minStr = FormatUtils.elevationValue(profile.minElevationFeet, measurementUnit)
                        val maxStr = FormatUtils.formatElevation(profile.maxElevationFeet, measurementUnit)
                        InfoRow(
                            "Elevation Range",
                            "$minStr – $maxStr"
                        )
                    }
                    trail.networkName?.takeIf { it.isNotBlank() }?.let {
                        InfoRow("Trail Network", it)
                    }
                    trail.operatorName?.takeIf { it.isNotBlank() }?.let {
                        InfoRow("Managed By", it)
                    }
                    trail.uphillScale?.takeIf { it.isNotBlank() }?.let {
                        InfoRow("Uphill Scale", "STS Uphill $it")
                    }
                    trail.description?.takeIf { it.isNotBlank() }?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}

@Composable
private fun StatCard(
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
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium
        )
    }
}
