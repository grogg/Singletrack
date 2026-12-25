package com.example.ui.components

import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.repository.MapCameraState
import com.example.data.repository.WebMercatorUtils
import com.example.domain.model.GeoPoint
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import com.example.ui.theme.DifficultyAdvancedColor
import com.example.ui.theme.DifficultyEasyColor
import com.example.ui.theme.DifficultyExpertColor
import com.example.ui.theme.DifficultyIntermediateColor
import com.example.ui.theme.DifficultyUnratedColor
import com.example.ui.theme.SelectedTrailOrange
import com.example.ui.theme.TopoMapBadgeScrim
import kotlin.math.hypot

@Composable
internal fun SelectedTrailPreviewCard(
    trail: Trail,
    measurementUnit: MeasurementUnit,
    onOpenTrailDetail: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.testTag("selected_trail_preview_card"),
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.5.dp, SelectedTrailOrange.copy(alpha = 0.72f)),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
            contentColor = MaterialTheme.colorScheme.onSurface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    DifficultyBadge(difficulty = trail.difficulty, showFullLabel = false)
                    Text(
                        text = "${FormatUtils.formatDistance(trail.distanceFromUserMiles, measurementUnit)} ${trail.bearingCardinal}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = trail.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val metaLine = buildString {
                    append(trail.surface)
                    trail.lengthMiles?.let {
                        append(" • ${FormatUtils.formatDistance(it, measurementUnit)} route")
                    }
                }
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Button(
                onClick = onOpenTrailDetail,
                modifier = Modifier.testTag("radar_open_trail_button")
            ) {
                Text("Details")
            }
        }
    }
}

internal fun trailDifficultyColor(difficulty: TrailDifficulty): Color = when (difficulty) {
    TrailDifficulty.EASY -> DifficultyEasyColor
    TrailDifficulty.INTERMEDIATE -> DifficultyIntermediateColor
    TrailDifficulty.ADVANCED -> DifficultyAdvancedColor
    TrailDifficulty.EXPERT -> DifficultyExpertColor
    TrailDifficulty.UNRATED -> DifficultyUnratedColor
}

internal fun computeTrailFocusCamera(trail: Trail): MapCameraState {
    val points = buildList {
        trail.routeSegments.forEach { segment ->
            if (segment.size >= 2) addAll(segment)
        }
        if (isEmpty() && trail.geometry.size >= 2) {
            addAll(trail.geometry)
        }
    }
    return if (points.size >= 2) {
        WebMercatorUtils.computeBoundingCamera(points)
    } else {
        MapCameraState(
            centerLat = trail.centerLat,
            centerLon = trail.centerLon,
            zoom = 13.8f
        )
    }
}

internal fun findNearestTappedTrail(
    trails: List<Trail>,
    unrotatedTap: Offset,
    projector: TopoMapProjector
): Trail? {
    var bestTrail: Trail? = null
    var bestDist = 42f

    for (trail in trails) {
        val pinPos = projector.toUnrotatedOffset(GeoPoint(trail.centerLat, trail.centerLon))
        val pinDist = hypot(unrotatedTap.x - pinPos.x, unrotatedTap.y - pinPos.y)
        if (pinDist < bestDist) {
            bestDist = pinDist
            bestTrail = trail
        }

        if (trail.routeSegments.isNotEmpty()) {
            for (seg in trail.routeSegments) {
                val segDist = minDistanceToSegment(seg, unrotatedTap, projector)
                if (segDist < bestDist) {
                    bestDist = segDist
                    bestTrail = trail
                }
            }
        } else if (trail.geometry.size >= 2) {
            val segDist = minDistanceToSegment(trail.geometry, unrotatedTap, projector)
            if (segDist < bestDist) {
                bestDist = segDist
                bestTrail = trail
            }
        }
    }
    return bestTrail
}

private fun minDistanceToSegment(
    segment: List<GeoPoint>,
    unrotatedTap: Offset,
    projector: TopoMapProjector
): Float {
    var minDist = Float.MAX_VALUE
    for (i in 0 until segment.lastIndex) {
        val a = projector.toUnrotatedOffset(segment[i])
        val b = projector.toUnrotatedOffset(segment[i + 1])
        val segDist = WebMercatorUtils.pointToSegmentDistance(
            px = unrotatedTap.x,
            py = unrotatedTap.y,
            x1 = a.x,
            y1 = a.y,
            x2 = b.x,
            y2 = b.y
        )
        if (segDist < minDist) {
            minDist = segDist
        }
    }
    return minDist
}

internal fun DrawScope.drawTrailLabel(
    trail: Trail,
    projector: TopoMapProjector,
    rotationDegrees: Float,
    labelLayoutCache: LruCache<String, TextLayoutResult>,
    textMeasurer: TextMeasurer,
    routeLabelStyle: TextStyle,
    badgeAlpha: Float,
    borderColor: Color? = null
) {
    val pos = mapToScreenOffset(
        unrotated = projector.toUnrotatedOffset(GeoPoint(trail.centerLat, trail.centerLon)),
        rotationDegrees = rotationDegrees
    )
    val labelText = trail.name.take(26)
    val measured = labelLayoutCache.get(labelText) ?: textMeasurer.measure(
        text = labelText,
        style = routeLabelStyle
    ).also { labelLayoutCache.put(labelText, it) }
    drawMapLabelBadge(
        measured = measured,
        anchor = pos,
        badgeAlpha = badgeAlpha,
        badgeColor = TopoMapBadgeScrim,
        borderColor = borderColor
    )
}

internal fun DrawScope.drawGeodesicRing(
    points: List<GeoPoint>,
    projector: TopoMapProjector,
    reusablePath: Path,
    color: Color,
    stroke: Stroke
) {
    if (points.size < 2) return
    reusablePath.reset()
    val first = projector.toUnrotatedOffset(points.first())
    reusablePath.moveTo(first.x, first.y)
    for (i in 1 until points.size) {
        val pt = projector.toUnrotatedOffset(points[i])
        reusablePath.lineTo(pt.x, pt.y)
    }
    reusablePath.close()
    drawPath(
        path = reusablePath,
        color = color,
        style = stroke
    )
}

internal fun DrawScope.drawTrailOverlay(
    trail: Trail,
    color: Color,
    haloColor: Color,
    isSelected: Boolean,
    reusablePath: Path,
    haloStroke: Stroke,
    casingStroke: Stroke,
    coreStroke: Stroke,
    projector: TopoMapProjector
) {
    if (trail.routeSegments.isNotEmpty()) {
        for (segment in trail.routeSegments) {
            drawTrailSegment(
                segment = segment,
                color = color,
                haloColor = haloColor,
                isSelected = isSelected,
                reusablePath = reusablePath,
                haloStroke = haloStroke,
                casingStroke = casingStroke,
                coreStroke = coreStroke,
                projector = projector
            )
        }
    } else if (trail.geometry.size >= 2) {
        drawTrailSegment(
            segment = trail.geometry,
            color = color,
            haloColor = haloColor,
            isSelected = isSelected,
            reusablePath = reusablePath,
            haloStroke = haloStroke,
            casingStroke = casingStroke,
            coreStroke = coreStroke,
            projector = projector
        )
    }

    val pinOffset = projector.toUnrotatedOffset(GeoPoint(trail.centerLat, trail.centerLon))
    drawPinMarker(
        center = pinOffset,
        fillColor = color,
        outerRadius = if (isSelected) 13f else 7.5f,
        innerRadius = if (isSelected) 9.5f else 5f,
        haloColor = if (isSelected) haloColor.copy(alpha = 0.42f) else null,
        haloRadius = if (isSelected) 24f else 0f
    )
}

private fun DrawScope.drawTrailSegment(
    segment: List<GeoPoint>,
    color: Color,
    haloColor: Color,
    isSelected: Boolean,
    reusablePath: Path,
    haloStroke: Stroke,
    casingStroke: Stroke,
    coreStroke: Stroke,
    projector: TopoMapProjector
) {
    if (segment.size < 2) return
    reusablePath.reset()
    val first = projector.toUnrotatedOffset(segment.first())
    reusablePath.moveTo(first.x, first.y)
    for (i in 1 until segment.size) {
        val pt = projector.toUnrotatedOffset(segment[i])
        reusablePath.lineTo(pt.x, pt.y)
    }

    drawCasedPath(
        path = reusablePath,
        coreColor = color,
        casingStroke = casingStroke,
        coreStroke = coreStroke,
        haloColor = if (isSelected) haloColor.copy(alpha = 0.50f) else null,
        haloStroke = if (isSelected) haloStroke else null,
        casingAlpha = if (isSelected) 0.96f else 0.82f
    )
}
