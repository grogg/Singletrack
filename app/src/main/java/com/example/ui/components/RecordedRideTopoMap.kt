package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.data.remote.TopoTileLoader
import com.example.data.repository.MapCameraState
import com.example.data.repository.WebMercatorUtils
import com.example.domain.model.GeoPoint
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.RecordedRide
import com.example.ui.theme.DifficultyEasyColor
import com.example.ui.theme.Terracotta
import com.example.ui.theme.TerracottaBright
import com.example.ui.theme.TopoMapFallbackDark
import com.example.ui.theme.TopoMapFallbackLight

@Composable
fun RecordedRideTopoMap(
    ride: RecordedRide,
    measurementUnit: MeasurementUnit,
    modifier: Modifier = Modifier,
    isFullScreen: Boolean = false,
    onToggleFullScreen: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val tileLoader = remember(context) { TopoTileLoader(context) }
    val textMeasurer = rememberTextMeasurer()

    val routePoints = remember(ride.id, ride.routePoints, ride.samples) {
        when {
            ride.routePoints.isNotEmpty() -> ride.routePoints
            ride.samples.isNotEmpty() -> ride.samples.map { GeoPoint(it.lat, it.lon) }
            else -> emptyList()
        }
    }

    val initialBounds = remember(routePoints) {
        WebMercatorUtils.computeBoundingCamera(routePoints)
    }

    var centerLat by remember(ride.id, initialBounds) { mutableDoubleStateOf(initialBounds.centerLat) }
    var centerLon by remember(ride.id, initialBounds) { mutableDoubleStateOf(initialBounds.centerLon) }
    var zoom by remember(ride.id, initialBounds) { mutableFloatStateOf(initialBounds.zoom) }
    var rotationDegrees by remember(ride.id, initialBounds) { mutableFloatStateOf(0f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val baseTilePx = with(density) { 200.dp.toPx() }
    val isDark = isSystemInDarkTheme()
    val fallbackBg = if (isDark) TopoMapFallbackDark else TopoMapFallbackLight
    val contourColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    val routeAccent = if (isDark) TerracottaBright else Terracotta
    val endpointLabelStyle = MaterialTheme.typography.labelSmall

    val tileOverlayState = rememberTopoTileOverlayState(
        centerLat = centerLat,
        centerLon = centerLon,
        zoom = zoom,
        canvasSize = canvasSize,
        baseTilePx = baseTilePx,
        tileLoader = tileLoader,
        rotationDegrees = rotationDegrees,
        enabled = routePoints.isNotEmpty()
    )

    val reusableRoutePath = remember { Path() }
    val haloStroke = remember { Stroke(width = 16f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val casingStroke = remember { Stroke(width = 10f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val coreStroke = remember { Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val startBadgeLayout = remember(endpointLabelStyle) {
        textMeasurer.measure(text = "START", style = endpointLabelStyle)
    }
    val finishBadgeLayout = remember(endpointLabelStyle) {
        textMeasurer.measure(text = "FINISH", style = endpointLabelStyle)
    }

    val containerShape = if (isFullScreen) RoundedCornerShape(0.dp) else RoundedCornerShape(20.dp)
    val hudPaddingModifier = if (isFullScreen) {
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(containerShape)
            .background(fallbackBg)
            .testTag(if (isFullScreen) "ride_topo_map_fullscreen" else "ride_topo_map")
    ) {
        if (routePoints.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No GPS coordinates recorded for this ride",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(20.dp)
                )
            }
            return@Box
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { canvasSize = it }
                .topoMapTransformGestures(
                    baseTilePx = baseTilePx,
                    currentCamera = { MapCameraState(centerLat, centerLon, zoom, rotationDegrees) },
                    onCameraChanged = { updated, _ ->
                        centerLat = updated.centerLat
                        centerLon = updated.centerLon
                        zoom = updated.zoom
                        rotationDegrees = updated.rotationDegrees
                    }
                )
        ) {
            drawFallbackTopoGrid(contourColor)

            val w = size.width
            val h = size.height
            val projector = TopoMapProjector.create(
                centerLat = centerLat,
                centerLon = centerLon,
                zoom = zoom,
                viewportWidth = w,
                viewportHeight = h,
                baseTilePx = baseTilePx
            )

            rotate(degrees = rotationDegrees, pivot = Offset(w / 2f, h / 2f)) {
                drawTopoTileBackdrop(
                    overlayState = tileOverlayState,
                    centerLat = centerLat,
                    centerLon = centerLon,
                    zoom = zoom,
                    baseTilePx = baseTilePx
                )

                if (routePoints.size >= 2) {
                    reusableRoutePath.reset()
                    val first = projector.toUnrotatedOffset(routePoints.first())
                    reusableRoutePath.moveTo(first.x, first.y)
                    for (i in 1 until routePoints.size) {
                        val pt = projector.toUnrotatedOffset(routePoints[i])
                        reusableRoutePath.lineTo(pt.x, pt.y)
                    }

                    drawCasedPath(
                        path = reusableRoutePath,
                        coreColor = routeAccent,
                        casingStroke = casingStroke,
                        coreStroke = coreStroke,
                        haloColor = routeAccent.copy(alpha = 0.28f),
                        haloStroke = haloStroke
                    )
                }

                drawPinMarker(
                    center = projector.toUnrotatedOffset(routePoints.first()),
                    fillColor = DifficultyEasyColor
                )

                if (routePoints.size >= 2) {
                    drawPinMarker(
                        center = projector.toUnrotatedOffset(routePoints.last()),
                        fillColor = routeAccent
                    )
                }
            }

            if (isDark) {
                drawRect(color = Color.Black.copy(alpha = 0.20f))
            }

            if (isFullScreen || zoom >= 12.5f) {
                val startScreen = mapToScreenOffset(projector.toUnrotatedOffset(routePoints.first()), rotationDegrees)
                drawMapLabelBadge(measured = startBadgeLayout, anchor = startScreen)
                if (routePoints.size >= 2) {
                    val endScreen = mapToScreenOffset(projector.toUnrotatedOffset(routePoints.last()), rotationDegrees)
                    drawMapLabelBadge(measured = finishBadgeLayout, anchor = endScreen)
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(hudPaddingModifier)
        ) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 108.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val label = ride.trailName?.takeIf { it.isNotBlank() } ?: ride.title
                    if (label.isNotBlank()) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val durationStr = FormatUtils.formatDuration(ride.durationSeconds)
                    val distStr = FormatUtils.formatDistance(ride.distanceMiles, measurementUnit, decimals = 2)
                    val speedStr = FormatUtils.formatSpeed(ride.avgSpeedMph, measurementUnit)
                    Text(
                        text = "$durationStr • $distStr • $speedStr",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                MapAttributionBadge(backgroundAlpha = 0.82f)
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top
            ) {
                MapCompassButton(
                    rotationDegrees = rotationDegrees,
                    onResetNorth = { rotationDegrees = 0f },
                    testTag = "ride_map_compass_button"
                )
                MapZoomRecenterControlsColumn(
                    isFullScreen = isFullScreen,
                    onToggleFullScreen = onToggleFullScreen,
                    fullScreenButtonTag = "ride_map_expand_button",
                    exitFullScreenButtonTag = "exit_fullscreen_ride_map",
                    expandContentDescription = "Expand ride route to full screen",
                    exitContentDescription = "Exit full screen ride map",
                    onZoomIn = { zoom = (zoom + 0.8f).coerceAtMost(17.5f) },
                    zoomInTag = "ride_map_zoom_in_button",
                    zoomInContentDescription = "Zoom in ride map",
                    onZoomOut = { zoom = (zoom - 0.8f).coerceAtLeast(8.5f) },
                    zoomOutTag = "ride_map_zoom_out_button",
                    zoomOutContentDescription = "Zoom out ride map",
                    onRecenter = {
                        centerLat = initialBounds.centerLat
                        centerLon = initialBounds.centerLon
                        zoom = initialBounds.zoom
                        rotationDegrees = 0f
                    },
                    recenterTag = "ride_map_recenter_button",
                    recenterContentDescription = "Fit ride route",
                    recenterIcon = Icons.Filled.CenterFocusStrong
                )
            }
        }
    }
}
