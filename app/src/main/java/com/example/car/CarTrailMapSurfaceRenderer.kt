package com.example.car

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import com.example.data.remote.TopoTileLoader
import com.example.data.repository.MapCameraState
import com.example.data.repository.MapTileSpec
import com.example.data.repository.WebMercatorUtils
import com.example.domain.model.GeoPoint
import com.example.domain.model.Trail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Renders interactive topographic map tiles, difficulty-colored trail outlines,
 * and user location onto the Android Auto Car App Surface.
 */
class CarTrailMapSurfaceRenderer(
    context: Context,
    private var isDarkMode: Boolean = false,
    private val tileLoader: TopoTileLoader = TopoTileLoader(context),
    private var onTrailTapped: (Trail) -> Unit = {}
) : SurfaceCallback {

    fun setOnTrailTappedListener(listener: (Trail) -> Unit) {
        onTrailTapped = listener
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val painter = CarMapSurfacePainter()

    private var surfaceContainer: SurfaceContainer? = null
    private var visibleArea: Rect? = null
    private var stableArea: Rect? = null

    private var trails: List<Trail> = emptyList()
    private var cachedPolylines: Map<String, List<List<GeoPoint>>> = emptyMap()
    private var selectedTrailKey: String? = null
    private var originLat: Double = Double.NaN
    private var originLon: Double = Double.NaN
    private var hasLiveLocation: Boolean = false

    private var cameraState: MapCameraState = MapCameraState(
        centerLat = CarMapMath.DEFAULT_CENTER_LAT,
        centerLon = CarMapMath.DEFAULT_CENTER_LON,
        zoom = CarMapMath.DEFAULT_SINGLE_POINT_ZOOM
    )
    private var userAdjustedCamera: Boolean = false
    private var redrawScheduled: Boolean = false
    private var tileFetchJob: Job? = null
    private var activeTileFetchSpecs: Set<MapTileSpec> = emptySet()

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        this.surfaceContainer = surfaceContainer
        if (!userAdjustedCamera) recomputeCenteredCamera()
        renderNow()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = Rect(visibleArea)
        if (!userAdjustedCamera) recomputeCenteredCamera()
        scheduleRedraw()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        this.stableArea = Rect(stableArea)
        if (!userAdjustedCamera) recomputeCenteredCamera()
        scheduleRedraw()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        if (this.surfaceContainer?.surface == surfaceContainer.surface) {
            this.surfaceContainer = null
        }
        tileFetchJob?.cancel()
        activeTileFetchSpecs = emptySet()
        mainHandler.removeCallbacks(drawRunnable)
        redrawScheduled = false
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        if (!distanceX.isFinite() || !distanceY.isFinite()) return
        val container = surfaceContainer ?: return
        val baseTilePx = CarMapMath.computeBaseTilePx(container.dpi)
        val z = cameraState.zoom.toDouble()
        val nextTileX = WebMercatorUtils.lonToTileX(cameraState.centerLon, z) + (distanceX / baseTilePx)
        val nextTileY = WebMercatorUtils.latToTileY(cameraState.centerLat, z) + (distanceY / baseTilePx)
        val nextLat = WebMercatorUtils.tileYToLat(nextTileY, z)
        val nextLon = WebMercatorUtils.tileXToLon(nextTileX, z)
        if (!CarTemplateHelpers.isValidCoordinate(nextLat, nextLon)) return
        cameraState = cameraState.copy(centerLat = nextLat, centerLon = nextLon)
        userAdjustedCamera = true
        scheduleRedraw()
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        if (!velocityX.isFinite() || !velocityY.isFinite()) return
        val stepX = (-velocityX * 0.08f).coerceIn(-360f, 360f)
        val stepY = (-velocityY * 0.08f).coerceIn(-240f, 240f)
        onScroll(stepX, stepY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (!focusX.isFinite() || !focusY.isFinite() || !scaleFactor.isFinite() || scaleFactor <= 0f) return
        val container = surfaceContainer ?: return
        val w = container.width.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_WIDTH
        val h = container.height.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_HEIGHT
        val dpi = container.dpi.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_DPI
        val baseTilePx = CarMapMath.computeBaseTilePx(dpi)
        val viewport = currentRightViewport(w, h)
        val pivotX = viewport.exactCenterX()
        val pivotY = viewport.exactCenterY()

        val oldZoom = cameraState.zoom.toDouble()
        val zoomDelta = (ln(scaleFactor.toDouble().coerceAtLeast(0.1)) / ln(2.0)).toFloat()
        val newZoom = (cameraState.zoom + zoomDelta).coerceIn(CarMapMath.MIN_CAR_ZOOM, CarMapMath.MAX_CAR_ZOOM)

        val focalTileX = WebMercatorUtils.lonToTileX(cameraState.centerLon, oldZoom) + ((focusX - pivotX) / baseTilePx)
        val focalTileY = WebMercatorUtils.latToTileY(cameraState.centerLat, oldZoom) + ((focusY - pivotY) / baseTilePx)
        val focalLon = WebMercatorUtils.tileXToLon(focalTileX, oldZoom)
        val focalLat = WebMercatorUtils.tileYToLat(focalTileY, oldZoom)

        val nextZoomD = newZoom.toDouble()
        val nextCenterX = WebMercatorUtils.lonToTileX(focalLon, nextZoomD) - ((focusX - pivotX) / baseTilePx)
        val nextCenterY = WebMercatorUtils.latToTileY(focalLat, nextZoomD) - ((focusY - pivotY) / baseTilePx)
        val nextLat = WebMercatorUtils.tileYToLat(nextCenterY, nextZoomD)
        val nextLon = WebMercatorUtils.tileXToLon(nextCenterX, nextZoomD)
        if (!CarTemplateHelpers.isValidCoordinate(nextLat, nextLon)) return

        cameraState = MapCameraState(centerLat = nextLat, centerLon = nextLon, zoom = newZoom)
        userAdjustedCamera = true
        scheduleRedraw()
    }

    override fun onClick(x: Float, y: Float) {
        val container = surfaceContainer ?: return
        val w = container.width.takeIf { it > 0 } ?: return
        val h = container.height.takeIf { it > 0 } ?: return
        val dpi = container.dpi.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_DPI
        val viewport = currentRightViewport(w, h)
        val baseTilePx = CarMapMath.computeBaseTilePx(dpi)
        val hitThresholdPx = 28f * CarMapMath.densityScale(dpi)

        val hitTrail = findHitTrail(x, y, viewport, baseTilePx, hitThresholdPx) ?: return
        selectedTrailKey = hitTrail.osmKey
        userAdjustedCamera = false
        recomputeCenteredCamera()
        scheduleRedraw()
        onTrailTapped(hitTrail)
    }

    fun updateDarkMode(darkMode: Boolean) {
        if (this.isDarkMode == darkMode) return
        this.isDarkMode = darkMode
        scheduleRedraw()
    }

    fun updateMapState(
        trails: List<Trail>,
        selectedTrailKey: String?,
        originLat: Double,
        originLon: Double,
        hasLiveLocation: Boolean,
        recenterCamera: Boolean
    ) {
        val selectionChanged = this.selectedTrailKey != selectedTrailKey
        this.trails = trails
        this.cachedPolylines = trails.associate { it.osmKey to CarMapMath.trailPolylines(it) }
        this.selectedTrailKey = selectedTrailKey
        this.originLat = originLat
        this.originLon = originLon
        this.hasLiveLocation = hasLiveLocation

        if (recenterCamera || selectionChanged || !userAdjustedCamera) {
            userAdjustedCamera = false
            recomputeCenteredCamera()
        }
        scheduleRedraw()
    }

    fun zoomBy(deltaZoom: Float) {
        val nextZoom = (cameraState.zoom + deltaZoom).coerceIn(CarMapMath.MIN_CAR_ZOOM, CarMapMath.MAX_CAR_ZOOM)
        if (nextZoom == cameraState.zoom) return
        cameraState = cameraState.copy(zoom = nextZoom)
        userAdjustedCamera = true
        scheduleRedraw()
    }

    fun recenterOnSelectedTrail() {
        userAdjustedCamera = false
        recomputeCenteredCamera()
        scheduleRedraw()
    }

    fun currentCameraState(): MapCameraState = cameraState

    fun currentRightViewport(
        surfaceWidth: Int = surfaceContainer?.width?.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_WIDTH,
        surfaceHeight: Int = surfaceContainer?.height?.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_HEIGHT
    ): Rect = CarMapMath.computeRightSideViewport(surfaceWidth, surfaceHeight, visibleArea, stableArea)

    fun findHitTrail(
        x: Float,
        y: Float,
        viewport: Rect,
        baseTilePx: Float,
        hitThresholdPx: Float
    ): Trail? {
        val z = cameraState.zoom.toDouble()
        val cTileX = WebMercatorUtils.lonToTileX(cameraState.centerLon, z)
        val cTileY = WebMercatorUtils.latToTileY(cameraState.centerLat, z)
        val pivotX = viewport.exactCenterX()
        val pivotY = viewport.exactCenterY()

        var bestTrail: Trail? = null
        var bestDist = hitThresholdPx
        for (trail in trails) {
            val segments = cachedPolylines[trail.osmKey] ?: CarMapMath.trailPolylines(trail)
            if (segments.isNotEmpty()) {
                for (segment in segments) {
                    var prevX = 0f
                    var prevY = 0f
                    segment.forEachIndexed { idx, pt ->
                        val px = CarMapMath.projectLon(pt.lon, z, cTileX, pivotX, baseTilePx)
                        val py = CarMapMath.projectLat(pt.lat, z, cTileY, pivotY, baseTilePx)
                        if (idx > 0) {
                            val d = CarMapMath.pointToSegmentDistance(x, y, prevX, prevY, px, py)
                            if (d < bestDist) {
                                bestDist = d
                                bestTrail = trail
                            }
                        }
                        prevX = px
                        prevY = py
                    }
                }
            } else if (CarTemplateHelpers.isValidCoordinate(trail.centerLat, trail.centerLon)) {
                val px = CarMapMath.projectLon(trail.centerLon, z, cTileX, pivotX, baseTilePx)
                val py = CarMapMath.projectLat(trail.centerLat, z, cTileY, pivotY, baseTilePx)
                val d = hypot((x - px).toDouble(), (y - py).toDouble()).toFloat()
                if (d < bestDist) {
                    bestDist = d
                    bestTrail = trail
                }
            }
        }
        return bestTrail
    }

    fun release() {
        tileFetchJob?.cancel()
        activeTileFetchSpecs = emptySet()
        mainHandler.removeCallbacks(drawRunnable)
        redrawScheduled = false
        scope.cancel()
        surfaceContainer = null
        onTrailTapped = {}
    }

    private fun selectedTrail(): Trail? {
        val key = selectedTrailKey ?: return trails.firstOrNull()
        return trails.firstOrNull { it.osmKey == key } ?: trails.firstOrNull()
    }

    private fun recomputeCenteredCamera() {
        val w = surfaceContainer?.width?.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_WIDTH
        val h = surfaceContainer?.height?.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_HEIGHT
        val dpi = surfaceContainer?.dpi?.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_DPI
        val viewport = currentRightViewport(w, h)
        val baseTilePx = CarMapMath.computeBaseTilePx(dpi)

        val selected = selectedTrail()
        if (selected != null) {
            CarMapMath.computeCenteredCameraForTrail(
                trail = selected,
                rightViewport = viewport,
                baseTilePx = baseTilePx,
                cachedPolylines = cachedPolylines[selected.osmKey]
            )?.let {
                cameraState = it
                return
            }
        }

        if (CarTemplateHelpers.isValidCoordinate(originLat, originLon)) {
            cameraState = MapCameraState(
                centerLat = originLat,
                centerLon = originLon,
                zoom = CarMapMath.DEFAULT_AREA_ZOOM
            )
        }
    }

    private val drawRunnable = Runnable {
        redrawScheduled = false
        renderNow()
    }

    private fun scheduleRedraw() {
        if (redrawScheduled || surfaceContainer == null) return
        redrawScheduled = true
        mainHandler.post(drawRunnable)
    }

    private fun renderNow() {
        val container = surfaceContainer ?: return
        val surface = container.surface ?: return
        if (!surface.isValid) return
        val w = container.width
        val h = container.height
        if (w <= 0 || h <= 0) return
        val dpi = container.dpi.takeIf { it > 0 } ?: CarMapMath.DEFAULT_SURFACE_DPI

        val canvas = runCatching { surface.lockCanvas(null) }.getOrNull() ?: return
        try {
            drawFrame(canvas, w, h, dpi)
        } catch (_: Throwable) {
            // Avoid propagating transient host surface or bitmap draw errors to the main looper.
        } finally {
            runCatching { surface.unlockCanvasAndPost(canvas) }
        }
    }

    internal fun drawFrame(
        canvas: Canvas,
        surfaceWidth: Int,
        surfaceHeight: Int,
        dpi: Int = CarMapMath.DEFAULT_SURFACE_DPI
    ) {
        val viewport = currentRightViewport(surfaceWidth, surfaceHeight)
        val pivotX = viewport.exactCenterX()
        val pivotY = viewport.exactCenterY()
        val baseTilePx = CarMapMath.computeBaseTilePx(dpi)
        val scale = CarMapMath.densityScale(dpi)

        painter.bgPaint.color = if (isDarkMode) CarMapSurfacePainter.COLOR_BG_DARK else CarMapSurfacePainter.COLOR_BG_LIGHT
        canvas.drawRect(0f, 0f, surfaceWidth.toFloat(), surfaceHeight.toFloat(), painter.bgPaint)
        painter.drawFallbackTopoGrid(canvas, surfaceWidth, surfaceHeight, scale, isDarkMode)

        drawTopoTiles(canvas, surfaceWidth, surfaceHeight, pivotX, pivotY, baseTilePx)

        if (isDarkMode) {
            painter.bgPaint.color = CarMapSurfacePainter.COLOR_DARK_SCRIM
            canvas.drawRect(0f, 0f, surfaceWidth.toFloat(), surfaceHeight.toFloat(), painter.bgPaint)
        }

        val z = cameraState.zoom.toDouble()
        val cTileX = WebMercatorUtils.lonToTileX(cameraState.centerLon, z)
        val cTileY = WebMercatorUtils.latToTileY(cameraState.centerLat, z)

        if (CarTemplateHelpers.isValidCoordinate(originLat, originLon)) {
            val ox = CarMapMath.projectLon(originLon, z, cTileX, pivotX, baseTilePx)
            val oy = CarMapMath.projectLat(originLat, z, cTileY, pivotY, baseTilePx)
            painter.drawRangeCircle(canvas, originLat, originLon, 10.0, z, cTileX, cTileY, pivotX, pivotY, baseTilePx, scale, isDarkMode)
            if (hasLiveLocation) {
                painter.drawUserLocationDot(canvas, ox, oy, scale)
            }
        }

        val selected = selectedTrail()
        val selectedKey = selected?.osmKey
        var selectedIdx = 1
        trails.forEachIndexed { index, trail ->
            if (trail.osmKey == selectedKey) {
                selectedIdx = index + 1
            } else {
                val segs = cachedPolylines[trail.osmKey] ?: CarMapMath.trailPolylines(trail)
                painter.drawTrailOutline(canvas, trail, segs, index + 1, false, z, cTileX, cTileY, pivotX, pivotY, baseTilePx, scale, isDarkMode)
            }
        }

        if (selected != null) {
            val segs = cachedPolylines[selected.osmKey] ?: CarMapMath.trailPolylines(selected)
            painter.drawTrailOutline(canvas, selected, segs, selectedIdx, true, z, cTileX, cTileY, pivotX, pivotY, baseTilePx, scale, isDarkMode)
            painter.drawSelectedTrailBadge(canvas, selected, segs, viewport, z, cTileX, cTileY, pivotX, pivotY, baseTilePx, scale, isDarkMode)
        }
    }

    private fun drawTopoTiles(
        canvas: Canvas,
        surfaceWidth: Int,
        surfaceHeight: Int,
        pivotX: Float,
        pivotY: Float,
        baseTilePx: Float
    ) {
        val tileZoom = cameraState.zoom.roundToInt().coerceIn(9, 16)
        val nInt = 1 shl tileZoom
        val scaleFactor = 2.0.pow((cameraState.zoom - tileZoom).toDouble()).toFloat()
        val renderedTilePx = baseTilePx * scaleFactor
        if (renderedTilePx <= 8f) return

        val cTileX = WebMercatorUtils.lonToTileX(cameraState.centerLon, tileZoom.toDouble())
        val cTileY = WebMercatorUtils.latToTileY(cameraState.centerLat, tileZoom.toDouble())

        val minX = floor(cTileX - pivotX / renderedTilePx).toInt()
        val maxX = ceil(cTileX + (surfaceWidth - pivotX) / renderedTilePx).toInt()
        val minY = floor(cTileY - pivotY / renderedTilePx).toInt().coerceAtLeast(0)
        val maxY = ceil(cTileY + (surfaceHeight - pivotY) / renderedTilePx).toInt().coerceAtMost(nInt - 1)

        painter.tilePaint.colorFilter = if (isDarkMode) painter.darkTileFilter else null
        val missingSpecs = ArrayList<MapTileSpec>(MAX_TILES_PER_BATCH)

        for (ty in minY..maxY) {
            for (tx in minX..maxX) {
                val wrappedX = ((tx % nInt) + nInt) % nInt
                val cached = tileLoader.getCachedAndroidBitmap(tileZoom, wrappedX, ty)
                if (cached != null && !cached.isRecycled && cached.config != Bitmap.Config.HARDWARE) {
                    val left = pivotX + ((tx - cTileX) * renderedTilePx).toFloat()
                    val top = pivotY + ((ty - cTileY) * renderedTilePx).toFloat()
                    painter.tileDestRect.set(left, top, left + renderedTilePx + 0.75f, top + renderedTilePx + 0.75f)
                    canvas.drawBitmap(cached, null, painter.tileDestRect, painter.tilePaint)
                } else if (tileLoader.shouldFetch(tileZoom, wrappedX, ty) && missingSpecs.size < MAX_TILES_PER_BATCH) {
                    missingSpecs.add(MapTileSpec(tileZoom, wrappedX, ty))
                }
            }
        }

        if (missingSpecs.isNotEmpty()) {
            val nextSet = missingSpecs.toSet()
            if (tileFetchJob?.isActive != true || activeTileFetchSpecs != nextSet) {
                tileFetchJob?.cancel()
                activeTileFetchSpecs = nextSet
                tileFetchJob = scope.launch {
                    val loadedAny = coroutineScope {
                        missingSpecs.map { spec ->
                            async { tileLoader.loadTileAndroidBitmap(spec.z, spec.x, spec.y) != null }
                        }.awaitAll().any { it }
                    }
                    activeTileFetchSpecs = emptySet()
                    if (loadedAny) scheduleRedraw()
                }
            }
        }
    }

    companion object {
        private const val MAX_TILES_PER_BATCH = 8

        internal fun computeRightSideViewport(
            surfaceWidth: Int,
            surfaceHeight: Int,
            visibleArea: Rect?,
            stableArea: Rect?
        ): Rect = CarMapMath.computeRightSideViewport(surfaceWidth, surfaceHeight, visibleArea, stableArea)

        internal fun projectLon(
            lon: Double,
            zoom: Double,
            centerTileX: Double,
            pivotX: Float,
            baseTilePx: Float
        ): Float = CarMapMath.projectLon(lon, zoom, centerTileX, pivotX, baseTilePx)

        internal fun projectLat(
            lat: Double,
            zoom: Double,
            centerTileY: Double,
            pivotY: Float,
            baseTilePx: Float
        ): Float = CarMapMath.projectLat(lat, zoom, centerTileY, pivotY, baseTilePx)
    }
}
