package com.example.ui.components

import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.data.remote.TopoTileLoader
import com.example.data.repository.GeoUtils
import com.example.data.repository.MapCameraState
import com.example.data.repository.WebMercatorUtils
import com.example.domain.model.GeoPoint
import com.example.domain.model.LocationPlace
import com.example.domain.model.MeasurementUnit
import com.example.domain.model.Trail
import com.example.ui.theme.PineDeep
import com.example.ui.theme.RiderBeaconBlue
import com.example.ui.theme.SelectedTrailOrange
import com.example.ui.theme.SelectedTrailOrangeGlow
import com.example.ui.theme.Terracotta
import com.example.ui.theme.TopoMapFallbackDark
import com.example.ui.theme.TopoMapFallbackLight
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
fun TrailRadarMap(
    trails: List<Trail>,
    origin: LocationPlace,
    onOpenTrailDetail: (Trail) -> Unit,
    modifier: Modifier = Modifier,
    isFullScreen: Boolean = false,
    onToggleFullScreen: (() -> Unit)? = null,
    initialSelectedTrail: Trail? = null,
    measurementUnit: MeasurementUnit = MeasurementUnit.IMPERIAL,
    userLocation: GeoPoint? = null,
    onResolveUserLocation: (suspend () -> GeoPoint?)? = null
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val coroutineScope = rememberCoroutineScope()
    val tileLoader = remember(context) { TopoTileLoader(context) }
    val textMeasurer = rememberTextMeasurer()

    val startLat = initialSelectedTrail?.centerLat ?: origin.lat
    val startLon = initialSelectedTrail?.centerLon ?: origin.lon
    val startZoom = if (initialSelectedTrail != null) 13.4f else 10.8f

    var centerLat by remember(origin, initialSelectedTrail?.osmKey) { mutableDoubleStateOf(startLat) }
    var centerLon by remember(origin, initialSelectedTrail?.osmKey) { mutableDoubleStateOf(startLon) }
    var zoom by remember(origin, initialSelectedTrail?.osmKey) { mutableFloatStateOf(startZoom) }
    var rotationDegrees by remember(origin, initialSelectedTrail?.osmKey) { mutableFloatStateOf(0f) }
    var selectedPinOsmKey by remember(origin, initialSelectedTrail?.osmKey) {
        mutableStateOf(initialSelectedTrail?.osmKey ?: trails.firstOrNull()?.osmKey)
    }
    val selectedPin = remember(trails, initialSelectedTrail, selectedPinOsmKey) {
        trails.firstOrNull { it.osmKey == selectedPinOsmKey }
            ?: initialSelectedTrail?.takeIf { selectedPinOsmKey == null || selectedPinOsmKey == it.osmKey }
            ?: trails.firstOrNull()
    }

    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var resolvedUserLocation by remember { mutableStateOf<GeoPoint?>(null) }
    var resolveLocationJob by remember { mutableStateOf<Job?>(null) }
    val effectiveUserLocation = when {
        origin.isCurrentGps -> GeoPoint(origin.lat, origin.lon)
        userLocation != null -> userLocation
        else -> resolvedUserLocation
    }
    val latestTrails by rememberUpdatedState(trails)
    val latestOrigin by rememberUpdatedState(origin)
    val latestUserLocation by rememberUpdatedState(userLocation)
    val latestOnResolveUserLocation by rememberUpdatedState(onResolveUserLocation)
    val baseTilePx = with(density) { 200.dp.toPx() }
    val isDark = isSystemInDarkTheme()
    val fallbackBg = if (isDark) TopoMapFallbackDark else TopoMapFallbackLight
    val contourColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.28f)
    val routeLabelStyle = MaterialTheme.typography.labelSmall

    val outerRing20Mi = remember(origin) {
        GeoUtils.buildGeodesicCircle(origin.lat, origin.lon, GeoUtils.RADIUS_TWENTY_MILES)
    }
    val innerRing10Mi = remember(origin) {
        GeoUtils.buildGeodesicCircle(origin.lat, origin.lon, 10.0)
    }

    val tileOverlayState = rememberTopoTileOverlayState(
        centerLat = centerLat,
        centerLon = centerLon,
        zoom = zoom,
        canvasSize = canvasSize,
        baseTilePx = baseTilePx,
        tileLoader = tileLoader,
        rotationDegrees = rotationDegrees
    )

    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(12f, 10f), 0f) }
    val ring10Stroke = remember(dashEffect) { Stroke(width = 2.5f, pathEffect = dashEffect) }
    val ring20Stroke = remember(dashEffect) { Stroke(width = 4f, pathEffect = dashEffect) }
    val selectedHaloStroke = remember { Stroke(width = 22f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val selectedCasingStroke = remember { Stroke(width = 11.5f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val selectedCoreStroke = remember { Stroke(width = 7.5f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val unselectedCasingStroke = remember { Stroke(width = 6.5f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val unselectedCoreStroke = remember { Stroke(width = 3.8f, cap = StrokeCap.Round, join = StrokeJoin.Round) }
    val reusablePath = remember { Path() }
    val unselectedTrails = remember(trails, selectedPin?.osmKey) {
        trails.filter { it.osmKey != selectedPin?.osmKey }
    }
    val labelLayoutCache = remember(routeLabelStyle) {
        LruCache<String, TextLayoutResult>(64)
    }

    val containerShape = if (isFullScreen) RoundedCornerShape(0.dp) else RoundedCornerShape(22.dp)
    val hudPaddingModifier = if (isFullScreen) {
        Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .clip(containerShape)
            .background(fallbackBg)
            .testTag(if (isFullScreen) "topo_map_fullscreen" else "trail_radar_map")
    ) {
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
                .pointerInput(baseTilePx) {
                    detectTapGestures { tapOffset ->
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val mappedTap = WebMercatorUtils.screenToUnrotatedMapOffset(
                            screenX = tapOffset.x,
                            screenY = tapOffset.y,
                            viewportWidth = w,
                            viewportHeight = h,
                            rotationDegrees = rotationDegrees
                        )
                        val unrotatedTap = Offset(mappedTap.x, mappedTap.y)
                        val projector = TopoMapProjector.create(
                            centerLat = centerLat,
                            centerLon = centerLon,
                            zoom = zoom,
                            viewportWidth = w,
                            viewportHeight = h,
                            baseTilePx = baseTilePx
                        )
                        findNearestTappedTrail(
                            trails = latestTrails,
                            unrotatedTap = unrotatedTap,
                            projector = projector
                        )?.let { hitTrail ->
                            selectedPinOsmKey = hitTrail.osmKey
                            val focus = computeTrailFocusCamera(hitTrail)
                            centerLat = focus.centerLat
                            centerLon = focus.centerLon
                            zoom = focus.zoom
                        }
                    }
                }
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

                drawGeodesicRing(
                    points = innerRing10Mi,
                    projector = projector,
                    reusablePath = reusablePath,
                    color = PineDeep.copy(alpha = 0.55f),
                    stroke = ring10Stroke
                )
                drawGeodesicRing(
                    points = outerRing20Mi,
                    projector = projector,
                    reusablePath = reusablePath,
                    color = Terracotta.copy(alpha = 0.90f),
                    stroke = ring20Stroke
                )

                for (trail in unselectedTrails) {
                    drawTrailOverlay(
                        trail = trail,
                        color = trailDifficultyColor(trail.difficulty),
                        haloColor = SelectedTrailOrangeGlow,
                        isSelected = false,
                        reusablePath = reusablePath,
                        haloStroke = selectedHaloStroke,
                        casingStroke = unselectedCasingStroke,
                        coreStroke = unselectedCoreStroke,
                        projector = projector
                    )
                }
                selectedPin?.let { selected ->
                    drawTrailOverlay(
                        trail = selected,
                        color = SelectedTrailOrange,
                        haloColor = SelectedTrailOrangeGlow,
                        isSelected = true,
                        reusablePath = reusablePath,
                        haloStroke = selectedHaloStroke,
                        casingStroke = selectedCasingStroke,
                        coreStroke = selectedCoreStroke,
                        projector = projector
                    )
                }

                if (origin.isCurrentGps) {
                    val userOffset = projector.toUnrotatedOffset(GeoPoint(origin.lat, origin.lon))
                    drawPinMarker(
                        center = userOffset,
                        fillColor = RiderBeaconBlue,
                        outerRadius = 12f,
                        innerRadius = 8f,
                        haloColor = RiderBeaconBlue.copy(alpha = 0.24f),
                        haloRadius = 26f
                    )
                } else {
                    val originOffset = projector.toUnrotatedOffset(GeoPoint(origin.lat, origin.lon))
                    drawPinMarker(
                        center = originOffset,
                        fillColor = Terracotta,
                        outerRadius = 12f,
                        innerRadius = 8f,
                        haloColor = Terracotta.copy(alpha = 0.24f),
                        haloRadius = 24f
                    )
                    effectiveUserLocation?.let { loc ->
                        val userOffset = projector.toUnrotatedOffset(loc)
                        drawPinMarker(
                            center = userOffset,
                            fillColor = RiderBeaconBlue,
                            outerRadius = 11f,
                            innerRadius = 7.5f,
                            haloColor = RiderBeaconBlue.copy(alpha = 0.24f),
                            haloRadius = 24f
                        )
                    }
                }
            }

            if (isDark) {
                drawRect(color = Color.Black.copy(alpha = 0.20f))
            }

            if (isFullScreen || zoom >= 12.0f) {
                selectedPin?.let {
                    drawTrailLabel(
                        trail = it,
                        projector = projector,
                        rotationDegrees = rotationDegrees,
                        labelLayoutCache = labelLayoutCache,
                        textMeasurer = textMeasurer,
                        routeLabelStyle = routeLabelStyle,
                        badgeAlpha = 0.96f,
                        borderColor = SelectedTrailOrange
                    )
                }
                if (zoom >= 12.2f) {
                    val maxUnselectedLabels = minOf(14, unselectedTrails.size)
                    for (i in 0 until maxUnselectedLabels) {
                        drawTrailLabel(
                            trail = unselectedTrails[i],
                            projector = projector,
                            rotationDegrees = rotationDegrees,
                            labelLayoutCache = labelLayoutCache,
                            textMeasurer = textMeasurer,
                            routeLabelStyle = routeLabelStyle,
                            badgeAlpha = 0.76f
                        )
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
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.92f))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${trails.size} trails • ${FormatUtils.formatRadiusShort(GeoUtils.RADIUS_TWENTY_MILES, measurementUnit)} Topo",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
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
                    testTag = "map_compass_button"
                )
                MapZoomRecenterControlsColumn(
                    isFullScreen = isFullScreen,
                    onToggleFullScreen = onToggleFullScreen,
                    fullScreenButtonTag = "expand_fullscreen_map_button",
                    exitFullScreenButtonTag = "exit_fullscreen_map_button",
                    expandContentDescription = "Expand map to full screen",
                    exitContentDescription = "Exit full screen map",
                    onZoomIn = { zoom = (zoom + 0.8f).coerceAtMost(17.5f) },
                    zoomInTag = "map_zoom_in_button",
                    zoomInContentDescription = "Zoom in map",
                    onZoomOut = { zoom = (zoom - 0.8f).coerceAtLeast(8.5f) },
                    zoomOutTag = "map_zoom_out_button",
                    zoomOutContentDescription = "Zoom out map",
                    onRecenter = {
                        rotationDegrees = 0f
                        val currentLoc = when {
                            latestOrigin.isCurrentGps -> GeoPoint(latestOrigin.lat, latestOrigin.lon)
                            latestUserLocation != null -> latestUserLocation
                            else -> resolvedUserLocation
                        }
                        if (currentLoc != null) {
                            centerLat = currentLoc.lat
                            centerLon = currentLoc.lon
                            zoom = maxOf(zoom, 13.0f)
                        } else {
                            resolveLocationJob?.cancel()
                            val resolver = latestOnResolveUserLocation
                            if (resolver != null) {
                                resolveLocationJob = coroutineScope.launch {
                                    val found = resolver()
                                    if (found != null) {
                                        resolvedUserLocation = found
                                        centerLat = found.lat
                                        centerLon = found.lon
                                        zoom = maxOf(zoom, 13.0f)
                                    } else {
                                        centerLat = latestOrigin.lat
                                        centerLon = latestOrigin.lon
                                        zoom = 10.8f
                                    }
                                }
                            } else {
                                centerLat = latestOrigin.lat
                                centerLon = latestOrigin.lon
                                zoom = 10.8f
                            }
                        }
                    },
                    recenterTag = "map_recenter_button",
                    recenterContentDescription = "Center on my location"
                )
            }

            selectedPin?.let { trail ->
                SelectedTrailPreviewCard(
                    trail = trail,
                    measurementUnit = measurementUnit,
                    onOpenTrailDetail = { onOpenTrailDetail(trail) },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(12.dp)
                )
            }
        }
    }
}
