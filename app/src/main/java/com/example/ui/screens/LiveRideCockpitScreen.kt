package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.health.ConnectedHealthSnapshot
import com.example.domain.model.ActiveRideMetrics
import com.example.domain.model.BleConnectionStatus
import com.example.domain.model.BleSensorUiState
import com.example.domain.model.GpxNavigationState
import com.example.domain.model.GpxRouteStatus
import com.example.domain.model.MeasurementUnit
import com.example.ui.components.FormatUtils
import com.example.ui.theme.TerracottaBright
import kotlin.math.roundToInt

@Composable
fun LiveRideCockpitScreen(
    activeRide: ActiveRideMetrics,
    measurementUnit: MeasurementUnit,
    bleSensorState: BleSensorUiState,
    hasLocationPermission: Boolean,
    onClose: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestLocationPermission: () -> Unit,
    onStartRide: () -> Unit,
    onPauseRide: () -> Unit,
    onResumeRide: () -> Unit,
    onFinishRide: () -> Unit,
    onDiscardRide: () -> Unit,
    modifier: Modifier = Modifier,
    gpxNavigation: GpxNavigationState = GpxNavigationState(),
    voiceCuesEnabled: Boolean = true,
    onToggleVoiceCues: (Boolean) -> Unit = {},
    healthConnectHrReady: Boolean = false,
    connectedHealthSnapshot: ConnectedHealthSnapshot = ConnectedHealthSnapshot()
) {
    BackHandler(onBack = onClose)

    val isBleHrConnected = bleSensorState.hrConnectionStatus == BleConnectionStatus.CONNECTED &&
        bleSensorState.liveHeartRateBpm != null
    val hasActiveRideBleHr = activeRide.currentHeartRateBpm != null &&
        bleSensorState.hrConnectionStatus == BleConnectionStatus.CONNECTED
    val connectedHealthHr = if (healthConnectHrReady) {
        connectedHealthSnapshot.latestHeartRateBpm
    } else {
        null
    }
    val liveHr = when {
        isBleHrConnected -> activeRide.currentHeartRateBpm ?: bleSensorState.liveHeartRateBpm
        activeRide.currentHeartRateBpm != null -> activeRide.currentHeartRateBpm
        bleSensorState.liveHeartRateBpm != null -> bleSensorState.liveHeartRateBpm
        else -> connectedHealthHr
    }
    val isHealthConnectLiveHr = healthConnectHrReady &&
        !isBleHrConnected &&
        !hasActiveRideBleHr &&
        liveHr != null
    val liveCadence = activeRide.currentCadenceRpm ?: bleSensorState.liveCadenceRpm
    val isBleSpeedActive = bleSensorState.connectionStatus == BleConnectionStatus.CONNECTED &&
        bleSensorState.hasWheelCapability

    Scaffold(
        modifier = modifier
            .fillMaxSize()
            .testTag("live_ride_cockpit_screen"),
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            CockpitBottomActionBar(
                status = activeRide.status,
                hasLocationPermission = hasLocationPermission,
                onRequestLocationPermission = onRequestLocationPermission,
                onStartRide = onStartRide,
                onPauseRide = onPauseRide,
                onResumeRide = onResumeRide,
                onFinishRide = onFinishRide,
                onDiscardRide = onDiscardRide
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(bottom = innerPadding.calculateBottomPadding())
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CockpitHeroBanner(
                activeRide = activeRide,
                voiceCuesEnabled = voiceCuesEnabled,
                onClose = onClose,
                onToggleVoiceCues = onToggleVoiceCues,
                onOpenSettings = onOpenSettings
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                val activeGpxTrack = gpxNavigation.track
                if (gpxNavigation.isNavigating && activeGpxTrack != null) {
                    CockpitGpxGuidanceBanner(
                        gpxNavigation = gpxNavigation,
                        trackName = activeGpxTrack.name,
                        measurementUnit = measurementUnit
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CockpitMetricCard(
                        icon = Icons.Filled.Speed,
                        iconTint = MaterialTheme.colorScheme.primary,
                        label = if (isBleSpeedActive) "Speed (BLE)" else "Speed",
                        value = FormatUtils.formatSpeed(activeRide.currentSpeedMph, measurementUnit),
                        subtitle = "Max: ${FormatUtils.formatSpeed(activeRide.maxSpeedMph, measurementUnit)}",
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cockpit_speed_card")
                    )

                    CockpitMetricCard(
                        icon = Icons.Filled.Route,
                        iconTint = MaterialTheme.colorScheme.primary,
                        label = "Distance Traveled",
                        value = FormatUtils.formatDistance(
                            activeRide.distanceMiles,
                            measurementUnit,
                            decimals = 2
                        ),
                        subtitle = "${activeRide.points.size} GPS pts",
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cockpit_distance_card")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val healthSourceName = activeRide.hrSensorSourceLabel
                        ?: connectedHealthSnapshot.latestHeartRateSource
                        ?: connectedHealthSnapshot.connectedSources.firstOrNull()
                    val hrLabel = when {
                        isBleHrConnected || hasActiveRideBleHr -> "Heart Rate (BLE)"
                        isHealthConnectLiveHr -> "Heart Rate (HC)"
                        else -> "Heart Rate"
                    }
                    val hrSubtitle = when {
                        activeRide.avgHeartRateBpm != null || activeRide.maxHeartRateBpm != null -> {
                            val stats = "Avg ${activeRide.avgHeartRateBpm ?: "--"} • Max ${activeRide.maxHeartRateBpm ?: "--"}"
                            if (isHealthConnectLiveHr && !healthSourceName.isNullOrBlank()) {
                                "$stats • $healthSourceName"
                            } else {
                                stats
                            }
                        }
                        bleSensorState.hrConnectionStatus == BleConnectionStatus.CONNECTED ->
                            bleSensorState.pairedHrSensor?.name ?: "HR connected"
                        isHealthConnectLiveHr ->
                            healthSourceName?.let { "Live • $it" } ?: "Live • Health Connect"
                        bleSensorState.pairedHrSensor != null ->
                            "HR disconnected • Tap to manage"
                        healthConnectHrReady ->
                            "Health Connect ready (Fitbit / Watch)"
                        else -> "No HR paired • Tap to pair"
                    }
                    CockpitMetricCard(
                        icon = Icons.Filled.Favorite,
                        iconTint = TerracottaBright,
                        label = hrLabel,
                        value = liveHr?.let { "$it bpm" } ?: "-- bpm",
                        subtitle = hrSubtitle,
                        onClick = if (bleSensorState.pairedHrSensor == null ||
                            bleSensorState.hrConnectionStatus != BleConnectionStatus.CONNECTED
                        ) {
                            onOpenSettings
                        } else {
                            null
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cockpit_hr_card")
                    )

                    val cadenceSubtitle = when {
                        activeRide.avgCadenceRpm != null || activeRide.maxCadenceRpm != null ->
                            "Avg ${activeRide.avgCadenceRpm ?: "--"} • Max ${activeRide.maxCadenceRpm ?: "--"}"
                        bleSensorState.connectionStatus == BleConnectionStatus.CONNECTED ->
                            bleSensorState.pairedSensor?.name ?: "CSC connected"
                        bleSensorState.pairedSensor != null ->
                            "Sensor disconnected • Tap"
                        else -> "No CSC paired • Tap to pair"
                    }
                    CockpitMetricCard(
                        icon = Icons.Filled.Autorenew,
                        iconTint = MaterialTheme.colorScheme.primary,
                        label = "Cadence",
                        value = liveCadence?.let { "$it rpm" } ?: "-- rpm",
                        subtitle = cadenceSubtitle,
                        onClick = if (bleSensorState.pairedSensor == null ||
                            bleSensorState.connectionStatus != BleConnectionStatus.CONNECTED
                        ) {
                            onOpenSettings
                        } else {
                            null
                        },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("cockpit_cadence_card")
                    )
                }

                CockpitElevationCard(
                    elevationGainFeet = activeRide.elevationGainFeet,
                    currentAltitudeFeet = activeRide.currentAltitudeFeet,
                    measurementUnit = measurementUnit
                )
            }
        }
    }
}

@Composable
private fun CockpitGpxGuidanceBanner(
    gpxNavigation: GpxNavigationState,
    trackName: String,
    measurementUnit: MeasurementUnit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (gpxNavigation.routeStatus == GpxRouteStatus.OFF_ROUTE) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
        },
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cockpit_gpx_guidance_banner")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = if (gpxNavigation.routeStatus == GpxRouteStatus.OFF_ROUTE) {
                    Icons.Filled.WarningAmber
                } else {
                    Icons.Filled.Navigation
                },
                contentDescription = null,
                tint = if (gpxNavigation.routeStatus == GpxRouteStatus.OFF_ROUTE) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                }
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = gpxNavigation.turnInstruction,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val offText = gpxNavigation.offRouteFeet?.let { ft ->
                    if (measurementUnit == MeasurementUnit.METRIC) {
                        "${(ft * FormatUtils.FEET_TO_METERS).roundToInt()} m off"
                    } else {
                        "${ft.roundToInt()} ft off"
                    }
                } ?: gpxNavigation.routeStatus.label
                Text(
                    text = "$trackName • Left ${
                        FormatUtils.formatDistance(
                            gpxNavigation.distanceRemainingMiles,
                            measurementUnit,
                            decimals = 2
                        )
                    } • $offText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun CockpitElevationCard(
    elevationGainFeet: Double,
    currentAltitudeFeet: Double?,
    measurementUnit: MeasurementUnit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("cockpit_elevation_card")
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Terrain,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = "Elevation",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        text = "Elevation Gain",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = FormatUtils.formatElevation(
                            elevationGainFeet,
                            measurementUnit,
                            prefix = "+"
                        ),
                        style = CockpitMetricHeadlineTextStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                VerticalDivider(
                    modifier = Modifier
                        .height(48.dp)
                        .padding(horizontal = 12.dp)
                )

                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.Start
                ) {
                    Text(
                        text = "Current Altitude",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = currentAltitudeFeet?.let {
                            FormatUtils.formatElevation(it, measurementUnit)
                        } ?: "--",
                        style = CockpitMetricHeadlineTextStyle,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}
