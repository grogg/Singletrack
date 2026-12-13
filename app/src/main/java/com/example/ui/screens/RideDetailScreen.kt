package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.ui.components.FormatUtils
import com.example.ui.components.RecordedRideTopoMap
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideDetailScreen(
    ride: RecordedRide,
    measurementUnit: MeasurementUnit,
    isSyncing: Boolean,
    canSyncHealthConnect: Boolean,
    showBackNavigation: Boolean,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onExpandFullScreenMap: () -> Unit,
    onShareGpx: (RecordedRide) -> Unit,
    onSaveGpxFile: (RecordedRide) -> Unit,
    onSyncHealthConnect: (RecordedRide) -> Unit,
    onDeleteRide: (String) -> Unit,
    modifier: Modifier = Modifier,
    topInset: Dp = 0.dp,
    bottomInset: Dp = 0.dp,
    onSetRideArchived: (RecordedRide, Boolean) -> Unit = { _, _ -> },
    isEnrichingHealthData: Boolean = false,
    isHealthConnectAvailable: Boolean = false,
    hasHealthReadPermission: Boolean = false,
    onPullHealthData: (RecordedRide) -> Unit = {}
) {
    if (showBackNavigation) {
        BackHandler(onBack = onBack)
    }

    val elevationSeriesStats = remember(ride.samples) {
        val altitudeMeters = ride.samples.mapNotNull { it.altitudeMeters }
        if (altitudeMeters.size >= 2) {
            var minFeet = Double.POSITIVE_INFINITY
            var maxFeet = Double.NEGATIVE_INFINITY
            val series = List(altitudeMeters.size) { index ->
                val ft = altitudeMeters[index] * 3.28084
                if (ft < minFeet) minFeet = ft
                if (ft > maxFeet) maxFeet = ft
                ft
            }
            Triple(series, minFeet.roundToInt(), maxFeet.roundToInt())
        } else {
            null
        }
    }
    val speedSamplesMph = remember(ride.samples) {
        ride.samples.mapNotNull { it.speedMps?.let { mps -> mps * 2.23694 } }
    }
    val hrSeriesStats = remember(ride.samples, ride.maxHeartRateBpm, ride.avgHeartRateBpm) {
        val hrValues = ride.samples.mapNotNull { it.heartRateBpm?.toDouble() }
        if (hrValues.size >= 2) {
            val minBpm = hrValues.min().roundToInt()
            val maxBpm = ride.maxHeartRateBpm ?: hrValues.max().roundToInt()
            val avgBpm = ride.avgHeartRateBpm ?: hrValues.average().roundToInt()
            Triple(hrValues, minBpm, maxBpm to avgBpm)
        } else {
            null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .testTag("ride_detail_screen")
    ) {
        if (showBackNavigation) {
            TopAppBar(
                title = { Text("Ride Recording") },
                windowInsets = WindowInsets(top = topInset),
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("ride_detail_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_back)
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onShareGpx(ride) },
                        modifier = Modifier.testTag("ride_detail_top_share_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = "Share ride as GPX file"
                        )
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("ride_detail_settings_button")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Settings"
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
            RideDetailHeroHeader(ride = ride)

            RecordedRideTopoMap(
                ride = ride,
                measurementUnit = measurementUnit,
                isFullScreen = false,
                onToggleFullScreen = onExpandFullScreenMap,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(240.dp)
            )

            RideDetailStatsGrid(
                ride = ride,
                measurementUnit = measurementUnit
            )

            if (elevationSeriesStats != null) {
                val (elevSeries, minFt, maxFt) = elevationSeriesStats
                RideTelemetryChartCard(
                    title = "Recorded Elevation Curve",
                    icon = Icons.AutoMirrored.Filled.TrendingUp,
                    values = elevSeries,
                    leftLabel = FormatUtils.formatDistance(0.0, measurementUnit),
                    centerLabel = "Low ${FormatUtils.formatElevation(minFt, measurementUnit)} • Peak ${FormatUtils.formatElevation(maxFt, measurementUnit)}",
                    rightLabel = FormatUtils.formatDistance(ride.distanceMiles, measurementUnit)
                )
            } else if (speedSamplesMph.size >= 2) {
                RideTelemetryChartCard(
                    title = "Recorded Speed Profile",
                    icon = Icons.Filled.Speed,
                    values = speedSamplesMph,
                    leftLabel = FormatUtils.formatDistance(0.0, measurementUnit),
                    centerLabel = "Avg ${FormatUtils.formatSpeed(ride.avgSpeedMph, measurementUnit)} • Peak ${FormatUtils.formatSpeed(ride.maxSpeedMph, measurementUnit)}",
                    rightLabel = FormatUtils.formatDistance(ride.distanceMiles, measurementUnit)
                )
            }

            if (hrSeriesStats != null) {
                val (hrSamples, minBpm, maxAndAvgBpm) = hrSeriesStats
                val (maxBpm, avgBpm) = maxAndAvgBpm
                RideTelemetryChartCard(
                    title = "Recorded Heart Rate",
                    icon = Icons.Filled.Favorite,
                    values = hrSamples,
                    leftLabel = FormatUtils.formatDistance(0.0, measurementUnit),
                    centerLabel = "Min $minBpm bpm • Avg $avgBpm bpm • Peak $maxBpm bpm",
                    rightLabel = FormatUtils.formatDistance(ride.distanceMiles, measurementUnit)
                )
            }

            RideDetailExportSyncActions(
                ride = ride,
                isSyncing = isSyncing,
                canSyncHealthConnect = canSyncHealthConnect,
                onShareGpx = onShareGpx,
                onSaveGpxFile = onSaveGpxFile,
                onSyncHealthConnect = onSyncHealthConnect,
                onSetRideArchived = onSetRideArchived,
                onDeleteRide = onDeleteRide,
                onBack = onBack,
                isEnrichingHealthData = isEnrichingHealthData,
                isHealthConnectAvailable = isHealthConnectAvailable,
                hasHealthReadPermission = hasHealthReadPermission,
                onPullHealthData = onPullHealthData
            )

            Spacer(modifier = Modifier.height(20.dp))
        }
    }
}
