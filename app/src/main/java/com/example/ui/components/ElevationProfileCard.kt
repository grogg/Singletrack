package com.example.ui.components

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.ElevationPoint
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.PhysicalEffortRating
import com.example.domain.model.Trail
import com.example.ui.theme.DifficultyEasyColor
import com.example.ui.theme.DifficultyExpertColor
import com.example.ui.theme.DifficultyIntermediateColor
import com.example.ui.theme.Terracotta
import com.example.ui.theme.TerracottaBright

@Composable
fun ElevationProfileCard(
    trail: Trail,
    isLoadingElevation: Boolean,
    modifier: Modifier = Modifier,
    measurementUnit: MeasurementUnit = MeasurementUnit.IMPERIAL
) {
    val profile = trail.elevationProfile
    val gainFeet = profile?.elevationGainFeet ?: trail.elevationGainFeet

    Card(
        modifier = modifier
            .fillMaxWidth()
            .testTag("elevation_profile_card"),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.TrendingUp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "Elevation & Effort",
                        style = MaterialTheme.typography.titleMedium
                    )
                }

                if (profile != null) {
                    PhysicalEffortBadge(effort = profile.effortRating)
                }
            }

            when {
                isLoadingElevation && profile == null -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.5.dp
                        )
                        Text(
                            text = if (gainFeet != null) {
                                "Mapped climb ${FormatUtils.formatElevation(gainFeet, measurementUnit, prefix = "+")} • Loading elevation curve…"
                            } else {
                                "Calculating elevation profile along trail…"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                profile != null -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        ElevationMetricItem(
                            label = "Climb",
                            value = FormatUtils.formatElevation(
                                profile.elevationGainFeet,
                                measurementUnit,
                                prefix = "+"
                            ),
                            valueColor = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("elevation_gain_value")
                        )
                        ElevationMetricItem(
                            label = "Descent",
                            value = FormatUtils.formatElevation(
                                profile.elevationLossFeet,
                                measurementUnit,
                                prefix = "-"
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        ElevationMetricItem(
                            label = "Peak",
                            value = FormatUtils.formatElevation(profile.maxElevationFeet, measurementUnit),
                            modifier = Modifier.weight(1f)
                        )
                        ElevationMetricItem(
                            label = "Max Grade",
                            value = "${profile.maxGradePercent}%",
                            modifier = Modifier.weight(1f)
                        )
                    }

                    ElevationChartCanvas(
                        points = profile.points,
                        minElevFeet = profile.minElevationFeet,
                        maxElevFeet = profile.maxElevationFeet,
                        measurementUnit = measurementUnit
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val lowVal = FormatUtils.elevationValue(profile.minElevationFeet, measurementUnit)
                        val highLabel = FormatUtils.formatElevation(profile.maxElevationFeet, measurementUnit)
                        Text(
                            text = "Range: $lowVal–$highLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = profile.sourceLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                gainFeet != null -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "Total Elevation Gain",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = FormatUtils.formatElevation(gainFeet, measurementUnit, prefix = "+"),
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.secondary,
                                modifier = Modifier.testTag("elevation_gain_value")
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = "OSM Tagged Ascent",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            )
                        }
                    }
                }

                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Terrain,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = if (trail.isOfflineCached && trail.geometry.size < 2) {
                                "Elevation profile unavailable offline for summary-only cached trails."
                            } else {
                                "Elevation profile unavailable right now (requires network DEM lookup or tagged OSM ascent)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PhysicalEffortBadge(effort: PhysicalEffortRating) {
    val isDark = isSystemInDarkTheme()
    val accent = when (effort) {
        PhysicalEffortRating.GENTLE -> DifficultyEasyColor
        PhysicalEffortRating.MODERATE -> DifficultyIntermediateColor
        PhysicalEffortRating.STRENUOUS -> if (isDark) TerracottaBright else Terracotta
        PhysicalEffortRating.GRUELING -> DifficultyExpertColor
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.14f),
        modifier = Modifier.testTag("elevation_effort_badge")
    ) {
        Text(
            text = "${effort.label} Effort",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = accent,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun ElevationMetricItem(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = valueColor
        )
    }
}

@Immutable
private data class NormalizedElevationSeries(
    val totalMiles: Double,
    val normalizedPoints: List<Offset>,
    val peakIndex: Int
)

@Composable
private fun ElevationChartCanvas(
    points: List<ElevationPoint>,
    minElevFeet: Int,
    maxElevFeet: Int,
    measurementUnit: MeasurementUnit
) {
    val series = remember(points) {
        val totalMiles = (points.lastOrNull()?.distanceMiles ?: 0.0).coerceAtLeast(0.05)
        var minVal = Double.POSITIVE_INFINITY
        var maxVal = Double.NEGATIVE_INFINITY
        var peakIndex = -1
        for (i in points.indices) {
            val elev = points[i].elevationFeet
            if (elev < minVal) minVal = elev
            if (elev > maxVal) {
                maxVal = elev
                peakIndex = i
            }
        }
        val span = (maxVal - minVal).coerceAtLeast(25.0)
        val normalized = points.map { pt ->
            Offset(
                x = (pt.distanceMiles / totalMiles).toFloat().coerceIn(0f, 1f),
                y = ((pt.elevationFeet - minVal) / span).toFloat().coerceIn(0f, 1f)
            )
        }
        NormalizedElevationSeries(
            totalMiles = totalMiles,
            normalizedPoints = normalized,
            peakIndex = peakIndex
        )
    }

    SmoothTelemetryAreaChart(
        normalizedPoints = series.normalizedPoints,
        leftLabel = FormatUtils.formatDistance(0.0, measurementUnit),
        centerLabel = "Low ${FormatUtils.formatElevation(minElevFeet, measurementUnit)} • Peak ${FormatUtils.formatElevation(maxElevFeet, measurementUnit)}",
        rightLabel = FormatUtils.formatDistance(series.totalMiles, measurementUnit),
        chartHeight = 118.dp,
        strokeWidth = 2.6.dp,
        verticalPadding = 10.dp,
        horizontalPadding = 6.dp,
        fillTopAlpha = 0.34f,
        fillBottomAlpha = 0.03f,
        peakIndex = series.peakIndex,
        peakColor = MaterialTheme.colorScheme.primary,
        modifier = Modifier.testTag("elevation_chart_canvas")
    )
}
