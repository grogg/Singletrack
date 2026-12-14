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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.example.domain.model.RideRecordingStatus
import com.example.ui.components.FormatUtils
import com.example.ui.theme.TerracottaBright
import kotlinx.coroutines.delay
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

    var nowMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(
        activeRide.elapsedSeconds,
        activeRide.lastHeartRateSampleMillis,
        connectedHealthSnapshot.lastSyncedMillis,
        connectedHealthSnapshot.latestHeartRateTimeMillis
    ) {
        nowMillis = System.currentTimeMillis()
    }
    LaunchedEffect(healthConnectHrReady, connectedHealthSnapshot.latestHeartRateTimeMillis) {
        if (healthConnectHrReady && connectedHealthSnapshot.latestHeartRateTimeMillis != null) {
            while (true) {
                delay(15_000L)
                nowMillis = System.currentTimeMillis()
            }
        }
    }

    val hrUi = resolveCockpitHeartRateUi(
        activeRide = activeRide,
        bleSensorState = bleSensorState,
        healthConnectHrReady = healthConnectHrReady,
        connectedHealthSnapshot = connectedHealthSnapshot,
        nowMillis = nowMillis
    )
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
                    CockpitMetricCard(
                        icon = Icons.Filled.Favorite,
                        iconTint = TerracottaBright,
                        label = hrUi.label,
                        value = hrUi.valueText,
                        subtitle = hrUi.subtitle,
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

internal data class CockpitHeartRateUi(
    val label: String,
    val valueText: String,
    val subtitle: String
)

internal fun resolveCockpitHeartRateUi(
    activeRide: ActiveRideMetrics,
    bleSensorState: BleSensorUiState,
    healthConnectHrReady: Boolean,
    connectedHealthSnapshot: ConnectedHealthSnapshot,
    nowMillis: Long
): CockpitHeartRateUi {
    val bleConnected = bleSensorState.hrConnectionStatus == BleConnectionStatus.CONNECTED
    val avgMax = if (activeRide.avgHeartRateBpm != null || activeRide.maxHeartRateBpm != null) {
        "Avg ${activeRide.avgHeartRateBpm ?: "--"} • Max ${activeRide.maxHeartRateBpm ?: "--"}"
    } else null

    if (bleConnected && (bleSensorState.liveHeartRateBpm != null || activeRide.currentHeartRateBpm != null)) {
        val bleBpm = activeRide.currentHeartRateBpm ?: bleSensorState.liveHeartRateBpm
        val sub = avgMax ?: bleSensorState.pairedHrSensor?.name ?: "HR connected"
        return CockpitHeartRateUi("Heart Rate (BLE)", bleBpm?.let { "$it bpm" } ?: "-- bpm", sub)
    }

    val healthSrc = activeRide.hrSensorSourceLabel
        ?: connectedHealthSnapshot.latestHeartRateSource
        ?: connectedHealthSnapshot.connectedSources.firstOrNull()
    val isRecording = activeRide.status == RideRecordingStatus.RECORDING
    val rideHr = activeRide.currentHeartRateBpm
    if (isRecording && rideHr != null) {
        val ageMs = activeRide.lastHeartRateSampleMillis?.let { (nowMillis - it).coerceAtLeast(0L) }
        val label = if (healthConnectHrReady) "Heart Rate (HC)" else "Heart Rate"
        if (ageMs == null || ageMs <= COCKPIT_HR_LIVE_FRESH_MS) {
            val sub = when {
                avgMax != null && !healthSrc.isNullOrBlank() -> "$avgMax • $healthSrc"
                avgMax != null -> avgMax
                else -> healthSrc?.let { "Live • $it" } ?: "Live • Health Connect"
            }
            return CockpitHeartRateUi(label, "$rideHr bpm", sub)
        }
        val sub = avgMax?.let { "$it • Waiting sync" } ?: "Waiting sync (last $rideHr bpm ${formatHrAgeShort(ageMs)} ago)"
        return CockpitHeartRateUi(label, "-- bpm", sub)
    }

    if (healthConnectHrReady && connectedHealthSnapshot.latestHeartRateBpm != null) {
        val hcBpm = connectedHealthSnapshot.latestHeartRateBpm
        val ageMs = connectedHealthSnapshot.latestHeartRateTimeMillis?.let { (nowMillis - it).coerceAtLeast(0L) }
        val src = healthSrc ?: "Health Connect"
        return when {
            ageMs == null || ageMs <= COCKPIT_HR_LIVE_FRESH_MS -> CockpitHeartRateUi(
                "Heart Rate (HC)", "$hcBpm bpm", avgMax?.let { "$it • $src" } ?: "Live • $src"
            )
            !isRecording && ageMs <= COCKPIT_HR_IDLE_MAX_AGE_MS -> CockpitHeartRateUi(
                "Heart Rate (HC)", "$hcBpm bpm",
                avgMax?.let { "$it • ${formatHrAgeShort(ageMs)} ago" } ?: "${formatHrAgeShort(ageMs)} ago • $src"
            )
            else -> CockpitHeartRateUi(
                "Heart Rate (HC)", "-- bpm",
                avgMax?.let { "$it • Waiting sync" } ?: "Last: $hcBpm bpm (${formatHrAgeShort(ageMs)} ago) • $src"
            )
        }
    }

    bleSensorState.liveHeartRateBpm?.let { return CockpitHeartRateUi("Heart Rate", "$it bpm", avgMax ?: "HR sensor") }
    val emptySub = when {
        avgMax != null -> avgMax
        bleConnected -> bleSensorState.pairedHrSensor?.name ?: "HR connected"
        bleSensorState.pairedHrSensor != null -> "HR disconnected • Tap to manage"
        healthConnectHrReady -> "Health Connect ready (Fitbit / Watch)"
        else -> "No HR paired • Tap to pair"
    }
    return CockpitHeartRateUi("Heart Rate", "-- bpm", emptySub)
}

private fun formatHrAgeShort(ageMs: Long): String {
    val minutes = ageMs / 60_000L
    return when {
        ageMs < 60_000L -> "${(ageMs / 1000L).coerceAtLeast(1L)}s"
        minutes < 60L -> "${minutes}m"
        else -> "${minutes / 60L}h"
    }
}

private const val COCKPIT_HR_LIVE_FRESH_MS = 3 * 60_000L
private const val COCKPIT_HR_IDLE_MAX_AGE_MS = 15 * 60_000L
