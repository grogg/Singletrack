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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.GpsNotFixed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.data.remote.TopoTileLoader
import com.example.data.repository.MapCameraState
import com.example.data.repository.WebMercatorUtils
import com.example.domain.model.GeoPoint
import com.example.domain.model.GpxNavigationState
import com.example.domain.model.GpxRouteStatus
import com.example.domain.model.GpxTrack
import com.example.domain.model.MeasurementUnit
import com.example.ui.theme.DifficultyEasyColor
import com.example.ui.theme.GpxCompletedDarkColor
import com.example.ui.theme.RiderBeaconBlue
import com.example.ui.theme.Terracotta
import com.example.ui.theme.TerracottaBright
import com.example.ui.theme.TopoMapFallbackDark
import com.example.ui.theme.TopoMapFallbackLight
import com.example.ui.theme.WaypointAmber
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun GpxNavigatorTopoMap(
    track: GpxTrack,
    navigationState: GpxNavigationState,
    measurementUnit: MeasurementUnit,
    onToggleFollowLocation: () -> Unit,
    onDisableFollowLocation: () -> Unit,
    modifier: Modifier = Modifier,
    isFullScreen: Boolean = false,
    onToggleFullScreen: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val tileLoader = remember(context) { TopoTileLoader(context) }
    val textMeasurer = rememberTextMeasurer()
    val latestDisableFollow by rememberUpdatedState(onDisableFollowLocation)

    val routeGeoPoints = remember(track.id, track.isReversed, track.points.size) {
        track.geoPoints
    }
    val initialCamera = remember(routeGeoPoints) {
        WebMercatorUtils.computeBoundingCamera(routeGeoPoints)
    }

    var centerLat by remember(track.id, initialCamera) { mutableDoubleStateOf(initialCamera.centerLat) }
    var centerLon by remember(track.id, initialCamera) { mutableDoubleStateOf(initialCamera.centerLon) }
    var zoom by remember(track.id, initialCamera) { mutableFloatStateOf(initialCamera.zoom) }
    var rotationDegrees by remember(track.id, initialCamera) { mutableFloatStateOf(0f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(
        navigationState.userLocation,
        navigationState.followUserLocation,
        navigationState.isNavigating
    ) {
        val loc = navigationState.userLocation
        if (navigationState.isNavigating && navigationState.followUserLocation && loc != null) {
            centerLat = loc.lat
            centerLon = loc.lon
            if (zoom < 14.5f) {
                zoom = 15.2f
            }
        }
    }

    val baseTilePx = with(density) { 200.dp.toPx() }
    val isDark = isSystemInDarkTheme()
    val fallbackBg = if (isDark) TopoMapFallbackDark else TopoMapFallbackLight
    val contourColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    val routeAccent = if (isDark) TerracottaBright else Terracotta
    val completedAccent = if (isDark) GpxCompletedDarkColor else DifficultyEasyColor
    val labelStyle = MaterialTheme.typography.labelSmall

    val tileOverlayState = rememberTopoTileOverlayState(
        centerLat = centerLat,
        centerLon = centerLon,
        zoom = zoom,
        canvasSize = canvasSize,
        baseTilePx = baseTilePx,
        tileLoader = tileLoader,
        rotationDegrees = rotationDegrees,
        enabled = routeGeoPoints.isNotEmpty()
    )

    val reusableRemainingPath = remember { Path() }
    val reusableCompletedPath = remember { Path() }
    val reusableHeadingConePath = remember { Path() }
    val haloStroke = remember { Stroke(width = 16f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val casingStroke = remember { Stroke(width = 10f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val coreStroke = remember { Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val dashedTargetEffect = remember { PathEffect.dashPathEffect(floatArrayOf(14f, 10f), 0f) }

    val startBadgeLayout = remember(labelStyle) { textMeasurer.measure("START", labelStyle) }
    val finishBadgeLayout = remember(labelStyle) { textMeasurer.measure("FINISH", labelStyle) }
    val waypointLayouts = remember(track.waypoints, labelStyle) {
        track.waypoints.take(10).map { wpt ->
            GeoPoint(wpt.lat, wpt.lon) to textMeasurer.measure(wpt.name.take(18), labelStyle)
        }
    }

    val containerShape = if (isFullScreen) RoundedCornerShape(0.dp) else RoundedCornerShape(18.dp)
    val hudPaddingModifier = if (isFullScreen) {
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(containerShape)
            .background(fallbackBg)
            .testTag(if (isFullScreen) "gpx_navigator_map_fullscreen" else "gpx_navigator_map")
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { canvasSize = it }
                .topoMapTransformGestures(
                    baseTilePx = baseTilePx,
                    currentCamera = { MapCameraState(centerLat, centerLon, zoom, rotationDegrees) },
                    onCameraChanged = { updated, pan ->
                        if (pan != Offset.Zero) {
                            latestDisableFollow()
                        }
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
            val userLoc = navigationState.userLocation

            rotate(degrees = rotationDegrees, pivot = Offset(w / 2f, h / 2f)) {
                drawTopoTileBackdrop(
                    overlayState = tileOverlayState,
                    centerLat = centerLat,
                    centerLon = centerLon,
                    zoom = zoom,
                    baseTilePx = baseTilePx
                )

                if (routeGeoPoints.isNotEmpty()) {
                    val splitIdx = navigationState.nearestSegmentIndex.coerceIn(
                        0,
                        (routeGeoPoints.lastIndex - 1).coerceAtLeast(0)
                    )
                    val splitAnchor = navigationState.nearestPointOnTrack

                    if (routeGeoPoints.size >= 2) {
                        val anchor = if (navigationState.isNavigating) splitAnchor else null
                        val startIdx = if (anchor != null) splitIdx + 1 else 1
                        if (anchor == null || startIdx < routeGeoPoints.size) {
                            reusableRemainingPath.reset()
                            val firstPt = projector.toUnrotatedOffset(anchor ?: routeGeoPoints[0])
                            reusableRemainingPath.moveTo(firstPt.x, firstPt.y)
                            for (i in startIdx until routeGeoPoints.size) {
                                val nextPt = projector.toUnrotatedOffset(routeGeoPoints[i])
                                reusableRemainingPath.lineTo(nextPt.x, nextPt.y)
                            }
                            drawCasedPath(
                                path = reusableRemainingPath,
                                coreColor = routeAccent,
                                casingStroke = casingStroke,
                                coreStroke = coreStroke,
                                haloColor = routeAccent.copy(alpha = 0.30f),
                                haloStroke = haloStroke
                            )
                        }

                        if (navigationState.isNavigating && (splitIdx > 0 || splitAnchor != null)) {
                            reusableCompletedPath.reset()
                            val firstDone = projector.toUnrotatedOffset(routeGeoPoints[0])
                            reusableCompletedPath.moveTo(firstDone.x, firstDone.y)
                            val clampedSplit = splitIdx.coerceAtMost(routeGeoPoints.lastIndex)
                            for (i in 1..clampedSplit) {
                                val pt = projector.toUnrotatedOffset(routeGeoPoints[i])
                                reusableCompletedPath.lineTo(pt.x, pt.y)
                            }
                            if (splitAnchor != null) {
                                val anchorPt = projector.toUnrotatedOffset(splitAnchor)
                                reusableCompletedPath.lineTo(anchorPt.x, anchorPt.y)
                            }
                            drawCasedPath(
                                path = reusableCompletedPath,
                                coreColor = completedAccent,
                                casingStroke = casingStroke,
                                coreStroke = coreStroke,
                                casingAlpha = 0.95f
                            )
                        }
                    }

                    val targetLoc = navigationState.targetPoint
                    if (navigationState.isNavigating && userLoc != null && targetLoc != null &&
                        (navigationState.routeStatus == GpxRouteStatus.OFF_ROUTE ||
                            navigationState.routeStatus == GpxRouteStatus.APPROACHING_START)
                    ) {
                        drawLine(
                            color = RiderBeaconBlue,
                            start = projector.toUnrotatedOffset(userLoc),
                            end = projector.toUnrotatedOffset(targetLoc),
                            strokeWidth = 5f,
                            pathEffect = dashedTargetEffect
                        )
                    }

                    for (i in waypointLayouts.indices) {
                        val (wptGeo, _) = waypointLayouts[i]
                        drawPinMarker(
                            center = projector.toUnrotatedOffset(wptGeo),
                            fillColor = WaypointAmber,
                            outerRadius = 10f,
                            innerRadius = 6.5f
                        )
                    }

                    drawPinMarker(
                        center = projector.toUnrotatedOffset(routeGeoPoints.first()),
                        fillColor = DifficultyEasyColor
                    )
                    if (routeGeoPoints.size >= 2) {
                        drawPinMarker(
                            center = projector.toUnrotatedOffset(routeGeoPoints.last()),
                            fillColor = routeAccent
                        )
                    }

                    if (userLoc != null) {
                        val userPt = projector.toUnrotatedOffset(userLoc)
                        val riderHeading = navigationState.userHeadingDegrees
                            ?: navigationState.bearingToTargetDegrees?.toFloat()
                        if (riderHeading != null) {
                            drawRiderHeadingCone(
                                userPt = userPt,
                                headingDeg = riderHeading,
                                coneRadius = 46f,
                                path = reusableHeadingConePath
                            )
                        }
                        drawPinMarker(
                            center = userPt,
                            fillColor = RiderBeaconBlue,
                            outerRadius = 13f,
                            innerRadius = 9f,
                            haloColor = RiderBeaconBlue.copy(alpha = 0.24f),
                            haloRadius = 26f
                        )
                    }
                }
            }

            if (isDark) {
                drawRect(color = Color.Black.copy(alpha = 0.20f))
            }

            if (routeGeoPoints.isNotEmpty()) {
                if (isFullScreen || zoom >= 13.0f) {
                    for (i in waypointLayouts.indices) {
                        val (wptGeo, measured) = waypointLayouts[i]
                        val pt = mapToScreenOffset(projector.toUnrotatedOffset(wptGeo), rotationDegrees)
                        drawMapLabelBadge(measured = measured, anchor = pt, badgeAlpha = 0.86f)
                    }
                }

                if (isFullScreen || zoom >= 12.2f) {
                    val startScreen = mapToScreenOffset(projector.toUnrotatedOffset(routeGeoPoints.first()), rotationDegrees)
                    drawMapLabelBadge(measured = startBadgeLayout, anchor = startScreen)
                    if (routeGeoPoints.size >= 2) {
                        val endScreen = mapToScreenOffset(projector.toUnrotatedOffset(routeGeoPoints.last()), rotationDegrees)
                        drawMapLabelBadge(measured = finishBadgeLayout, anchor = endScreen)
                    }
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
                    .padding(
                        start = 10.dp,
                        top = 10.dp,
                        bottom = 10.dp,
                        end = if (isFullScreen && navigationState.isNavigating) 118.dp else 10.dp
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isFullScreen && navigationState.isNavigating) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        shadowElevation = 4.dp
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Explore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Column {
                                Text(
                                    text = navigationState.turnInstruction,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "Left: ${
                                        FormatUtils.formatDistance(
                                            navigationState.distanceRemainingMiles,
                                            measurementUnit,
                                            decimals = 2
                                        )
                                    } • ${navigationState.routeStatus.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                MapAttributionBadge(backgroundAlpha = 0.84f)
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    MapCompassButton(
                        rotationDegrees = rotationDegrees,
                        onResetNorth = { rotationDegrees = 0f },
                        testTag = "gpx_compass_button"
                    )

                    if (navigationState.isNavigating) {
                        MapHudIconButton(
                            onClick = onToggleFollowLocation,
                            icon = if (navigationState.followUserLocation) Icons.Filled.GpsFixed else Icons.Filled.GpsNotFixed,
                            contentDescription = if (navigationState.followUserLocation) "Disable GPS follow lock" else "Follow GPS position",
                            testTag = "gpx_toggle_follow_button",
                            containerColor = if (navigationState.followUserLocation) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)
                            },
                            contentColor = if (navigationState.followUserLocation) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }

                MapZoomRecenterControlsColumn(
                    isFullScreen = isFullScreen,
                    onToggleFullScreen = onToggleFullScreen,
                    fullScreenButtonTag = "gpx_expand_map_button",
                    exitFullScreenButtonTag = "gpx_exit_fullscreen_button",
                    expandContentDescription = "Expand GPX map to full screen",
                    exitContentDescription = "Exit full screen GPX map",
                    onZoomIn = { zoom = (zoom + 0.8f).coerceAtMost(17.5f) },
                    zoomInTag = "gpx_zoom_in_button",
                    zoomInContentDescription = "Zoom in GPX map",
                    onZoomOut = { zoom = (zoom - 0.8f).coerceAtLeast(8.5f) },
                    zoomOutTag = "gpx_zoom_out_button",
                    zoomOutContentDescription = "Zoom out GPX map",
                    onRecenter = {
                        onDisableFollowLocation()
                        centerLat = initialCamera.centerLat
                        centerLon = initialCamera.centerLon
                        zoom = initialCamera.zoom
                        rotationDegrees = 0f
                    },
                    recenterTag = "gpx_recenter_map_button",
                    recenterContentDescription = "Fit GPX route to screen",
                    recenterIcon = Icons.Filled.CenterFocusStrong
                )
            }
        }
    }
}

private fun DrawScope.drawRiderHeadingCone(
    userPt: Offset,
    headingDeg: Float,
    coneRadius: Float,
    path: Path
) {
    val leftRad = Math.toRadians((headingDeg - 26f).toDouble())
    val rightRad = Math.toRadians((headingDeg + 26f).toDouble())
    val midRad = Math.toRadians(headingDeg.toDouble())
    path.reset()
    path.moveTo(userPt.x, userPt.y)
    path.lineTo(
        userPt.x + (sin(leftRad) * coneRadius).toFloat(),
        userPt.y - (cos(leftRad) * coneRadius).toFloat()
    )
    path.lineTo(
        userPt.x + (sin(midRad) * (coneRadius * 1.12f)).toFloat(),
        userPt.y - (cos(midRad) * (coneRadius * 1.12f)).toFloat()
    )
    path.lineTo(
        userPt.x + (sin(rightRad) * coneRadius).toFloat(),
        userPt.y - (cos(rightRad) * coneRadius).toFloat()
    )
    path.close()
    drawPath(
        path = path,
        color = RiderBeaconBlue.copy(alpha = 0.24f)
    )
}
