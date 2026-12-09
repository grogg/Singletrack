package com.example.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import com.example.data.remote.TopoTileLoader
import com.example.data.repository.GeoUtils
import com.example.data.repository.MapCameraState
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
    private val onTrailTapped: (Trail) -> Unit = {}
) : SurfaceCallback {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val darkTileFilter = ColorMatrixColorFilter(
        ColorMatrix().apply { setScale(0.68f, 0.72f, 0.74f, 1f) }
    )
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
    }
    private val trailHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val trailCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val trailCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val markerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val labelPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val reusablePath = Path()
    private val reusableRectF = RectF()
    private val tileDestRect = RectF()
    private val reusableTextBounds = Rect()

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
        mainHandler.removeCallbacks(drawRunnable)
        redrawScheduled = false
    }

    override fun onScroll(distanceX: Float, distanceY: Float) {
        val container = surfaceContainer ?: return
        val baseTilePx = CarMapMath.computeBaseTilePx(container.dpi)
        val z = cameraState.zoom.toDouble()
        val nextTileX = WebMercatorUtils.lonToTileX(cameraState.centerLon, z) + (distanceX / baseTilePx)
        val nextTileY = WebMercatorUtils.latToTileY(cameraState.centerLat, z) + (distanceY / baseTilePx)
        cameraState = cameraState.copy(
            centerLat = WebMercatorUtils.tileYToLat(nextTileY, z),
            centerLon = WebMercatorUtils.tileXToLon(nextTileX, z)
        )
        userAdjustedCamera = true
        scheduleRedraw()
    }

    override fun onFling(velocityX: Float, velocityY: Float) {
        val stepX = (-velocityX * 0.08f).coerceIn(-360f, 360f)
        val stepY = (-velocityY * 0.08f).coerceIn(-240f, 240f)
        onScroll(stepX, stepY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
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

        cameraState = MapCameraState(
            centerLat = WebMercatorUtils.tileYToLat(nextCenterY, nextZoomD),
            centerLon = WebMercatorUtils.tileXToLon(nextCenterX, nextZoomD),
            zoom = newZoom
        )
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
        mainHandler.removeCallbacks(drawRunnable)
        scope.cancel()
        surfaceContainer = null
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

        bgPaint.color = if (isDarkMode) COLOR_BG_DARK else COLOR_BG_LIGHT
        canvas.drawRect(0f, 0f, surfaceWidth.toFloat(), surfaceHeight.toFloat(), bgPaint)
        drawFallbackTopoGrid(canvas, surfaceWidth, surfaceHeight, scale)

        drawTopoTiles(canvas, surfaceWidth, surfaceHeight, pivotX, pivotY, baseTilePx)

        if (isDarkMode) {
            bgPaint.color = COLOR_DARK_SCRIM
            canvas.drawRect(0f, 0f, surfaceWidth.toFloat(), surfaceHeight.toFloat(), bgPaint)
        }

        val z = cameraState.zoom.toDouble()
        val cTileX = WebMercatorUtils.lonToTileX(cameraState.centerLon, z)
        val cTileY = WebMercatorUtils.latToTileY(cameraState.centerLat, z)

        if (CarTemplateHelpers.isValidCoordinate(originLat, originLon)) {
            val ox = CarMapMath.projectLon(originLon, z, cTileX, pivotX, baseTilePx)
            val oy = CarMapMath.projectLat(originLat, z, cTileY, pivotY, baseTilePx)
            drawRangeCircle(canvas, originLat, originLon, 10.0, z, cTileX, cTileY, pivotX, pivotY, baseTilePx, scale)
            if (hasLiveLocation) {
                drawUserLocationDot(canvas, ox, oy, scale)
            }
        }

        val selected = selectedTrail()
        val selectedKey = selected?.osmKey
        var selectedIdx = 1
        trails.forEachIndexed { index, trail ->
            if (trail.osmKey == selectedKey) {
                selectedIdx = index + 1
            } else {
                drawTrailOutline(canvas, trail, index + 1, false, z, cTileX, cTileY, pivotX, pivotY, baseTilePx, scale)
            }
        }

        if (selected != null) {
            drawTrailOutline(canvas, selected, selectedIdx, true, z, cTileX, cTileY, pivotX, pivotY, baseTilePx, scale)
            drawSelectedTrailBadge(canvas, selected, viewport, z, cTileX, cTileY, pivotX, pivotY, baseTilePx, scale)
        }
    }

    private fun drawFallbackTopoGrid(canvas: Canvas, surfaceWidth: Int, surfaceHeight: Int, scale: Float) {
        gridPaint.color = if (isDarkMode) COLOR_GRID_DARK else COLOR_GRID_LIGHT
        gridPaint.strokeWidth = 1.2f * scale
        val spacing = (56f * scale).coerceAtLeast(32f)
        var x = spacing
        while (x < surfaceWidth) {
            canvas.drawLine(x, 0f, x, surfaceHeight.toFloat(), gridPaint)
            x += spacing
        }
        var y = spacing
        while (y < surfaceHeight) {
            canvas.drawLine(0f, y, surfaceWidth.toFloat(), y, gridPaint)
            y += spacing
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

        tilePaint.colorFilter = if (isDarkMode) darkTileFilter else null
        val missingSpecs = ArrayList<Triple<Int, Int, Int>>(MAX_TILES_PER_BATCH)

        for (ty in minY..maxY) {
            for (tx in minX..maxX) {
                val wrappedX = ((tx % nInt) + nInt) % nInt
                val cached = tileLoader.getCachedAndroidBitmap(tileZoom, wrappedX, ty)
                if (cached != null && !cached.isRecycled) {
                    val left = pivotX + ((tx - cTileX) * renderedTilePx).toFloat()
                    val top = pivotY + ((ty - cTileY) * renderedTilePx).toFloat()
                    tileDestRect.set(left, top, left + renderedTilePx + 0.75f, top + renderedTilePx + 0.75f)
                    canvas.drawBitmap(cached, null, tileDestRect, tilePaint)
                } else if (tileLoader.shouldFetch(tileZoom, wrappedX, ty) && missingSpecs.size < MAX_TILES_PER_BATCH) {
                    missingSpecs.add(Triple(tileZoom, wrappedX, ty))
                }
            }
        }

        if (missingSpecs.isNotEmpty() && tileFetchJob?.isActive != true) {
            tileFetchJob = scope.launch {
                val loadedAny = coroutineScope {
                    missingSpecs.map { (tz, tx, ty) ->
                        async { tileLoader.loadTileAndroidBitmap(tz, tx, ty) != null }
                    }.awaitAll().any { it }
                }
                if (loadedAny) scheduleRedraw()
            }
        }
    }

    private fun drawRangeCircle(
        canvas: Canvas,
        centerLat: Double,
        centerLon: Double,
        radiusMiles: Double,
        z: Double,
        cTileX: Double,
        cTileY: Double,
        pivotX: Float,
        pivotY: Float,
        baseTilePx: Float,
        scale: Float
    ) {
        val latRad = Math.toRadians(centerLat)
        val lonRad = Math.toRadians(centerLon)
        val angDist = radiusMiles / GeoUtils.EARTH_RADIUS_MILES
        reusablePath.reset()
        val steps = 48
        for (i in 0..steps) {
            val bearing = 2.0 * Math.PI * i / steps
            val destLat = Math.asin(
                Math.sin(latRad) * Math.cos(angDist) +
                    Math.cos(latRad) * Math.sin(angDist) * Math.cos(bearing)
            )
            val destLon = lonRad + Math.atan2(
                Math.sin(bearing) * Math.sin(angDist) * Math.cos(latRad),
                Math.cos(angDist) - Math.sin(latRad) * Math.sin(destLat)
            )
            val px = CarMapMath.projectLon(Math.toDegrees(destLon), z, cTileX, pivotX, baseTilePx)
            val py = CarMapMath.projectLat(Math.toDegrees(destLat), z, cTileY, pivotY, baseTilePx)
            if (i == 0) reusablePath.moveTo(px, py) else reusablePath.lineTo(px, py)
        }
        ringPaint.color = if (isDarkMode) 0x4480CBC4 else 0x442E7D32
        ringPaint.strokeWidth = 2f * scale
        canvas.drawPath(reusablePath, ringPaint)
    }

    private fun drawUserLocationDot(canvas: Canvas, x: Float, y: Float, scale: Float) {
        markerFillPaint.color = 0x381E88E5
        canvas.drawCircle(x, y, 18f * scale, markerFillPaint)
        markerFillPaint.color = Color.WHITE
        canvas.drawCircle(x, y, 9.5f * scale, markerFillPaint)
        markerFillPaint.color = 0xFF1E88E5.toInt()
        canvas.drawCircle(x, y, 6.5f * scale, markerFillPaint)
    }

    private fun drawTrailOutline(
        canvas: Canvas,
        trail: Trail,
        indexNumber: Int,
        isSelected: Boolean,
        z: Double,
        cTileX: Double,
        cTileY: Double,
        pivotX: Float,
        pivotY: Float,
        baseTilePx: Float,
        scale: Float
    ) {
        val segments = cachedPolylines[trail.osmKey] ?: CarMapMath.trailPolylines(trail)
        val coreColor = if (isSelected) {
            COLOR_SELECTED_ORANGE
        } else {
            CarMapMath.difficultyColor(trail.difficulty, isDarkMode)
        }

        if (segments.isNotEmpty()) {
            reusablePath.reset()
            for (segment in segments) {
                var started = false
                for (pt in segment) {
                    val px = CarMapMath.projectLon(pt.lon, z, cTileX, pivotX, baseTilePx)
                    val py = CarMapMath.projectLat(pt.lat, z, cTileY, pivotY, baseTilePx)
                    if (!started) {
                        reusablePath.moveTo(px, py)
                        started = true
                    } else {
                        reusablePath.lineTo(px, py)
                    }
                }
            }

            if (isSelected) {
                trailHaloPaint.color = COLOR_SELECTED_ORANGE_GLOW
                trailHaloPaint.strokeWidth = 18f * scale
                canvas.drawPath(reusablePath, trailHaloPaint)

                trailCasingPaint.color = if (isDarkMode) 0xFF101513.toInt() else Color.WHITE
                trailCasingPaint.strokeWidth = 10f * scale
                canvas.drawPath(reusablePath, trailCasingPaint)

                trailCorePaint.color = coreColor
                trailCorePaint.strokeWidth = 6f * scale
                canvas.drawPath(reusablePath, trailCorePaint)
            } else {
                trailCasingPaint.color = if (isDarkMode) 0xD9101513.toInt() else 0xE6FFFFFF.toInt()
                trailCasingPaint.strokeWidth = 5.5f * scale
                canvas.drawPath(reusablePath, trailCasingPaint)

                trailCorePaint.color = coreColor
                trailCorePaint.strokeWidth = 3.2f * scale
                canvas.drawPath(reusablePath, trailCorePaint)
            }
        }

        if (CarTemplateHelpers.isValidCoordinate(trail.centerLat, trail.centerLon)) {
            val anchorPt = segments.firstOrNull()?.firstOrNull() ?: GeoPoint(trail.centerLat, trail.centerLon)
            val mx = CarMapMath.projectLon(anchorPt.lon, z, cTileX, pivotX, baseTilePx)
            val my = CarMapMath.projectLat(anchorPt.lat, z, cTileY, pivotY, baseTilePx)

            if (isSelected) {
                markerFillPaint.color = COLOR_SELECTED_ORANGE_GLOW
                canvas.drawCircle(mx, my, 18f * scale, markerFillPaint)
                markerFillPaint.color = coreColor
                canvas.drawCircle(mx, my, 11f * scale, markerFillPaint)
                markerStrokePaint.color = Color.WHITE
                markerStrokePaint.strokeWidth = 2.6f * scale
                canvas.drawCircle(mx, my, 11f * scale, markerStrokePaint)
            } else {
                markerFillPaint.color = coreColor
                canvas.drawCircle(mx, my, 7.5f * scale, markerFillPaint)
                markerStrokePaint.color = Color.WHITE
                markerStrokePaint.strokeWidth = 1.8f * scale
                canvas.drawCircle(mx, my, 7.5f * scale, markerStrokePaint)
            }

            if (isSelected || indexNumber <= 9) {
                labelTextPaint.color = Color.WHITE
                labelTextPaint.textSize = (if (isSelected) 11.5f else 9f) * scale
                labelTextPaint.textAlign = Paint.Align.CENTER
                val numStr = indexNumber.toString()
                labelTextPaint.getTextBounds(numStr, 0, numStr.length, reusableTextBounds)
                canvas.drawText(numStr, mx, my + reusableTextBounds.height() / 2f, labelTextPaint)
            }
        }
    }

    private fun drawSelectedTrailBadge(
        canvas: Canvas,
        trail: Trail,
        viewport: Rect,
        z: Double,
        cTileX: Double,
        cTileY: Double,
        pivotX: Float,
        pivotY: Float,
        baseTilePx: Float,
        scale: Float
    ) {
        val label = trail.name.trim().ifBlank { "MTB Trail" }
        val anchor = CarMapMath.trailCenterPoint(trail, cachedPolylines[trail.osmKey]) ?: return
        val ax = CarMapMath.projectLon(anchor.lon, z, cTileX, pivotX, baseTilePx)
        val ay = CarMapMath.projectLat(anchor.lat, z, cTileY, pivotY, baseTilePx)

        labelTextPaint.textSize = 14f * scale
        labelTextPaint.textAlign = Paint.Align.LEFT
        val padH = 12f * scale
        val padV = 7f * scale
        val textW = labelTextPaint.measureText(label)
        val fm = labelTextPaint.fontMetrics
        val textH = fm.descent - fm.ascent
        val pillW = textW + padH * 2f
        val pillH = textH + padV * 2f

        val minLeft = viewport.left + 8f * scale
        val maxLeft = (viewport.right - pillW - 8f * scale).coerceAtLeast(minLeft)
        val pillLeft = (ax - pillW / 2f).coerceIn(minLeft, maxLeft)
        val minTop = viewport.top + 8f * scale
        val maxTop = (viewport.bottom - pillH - 8f * scale).coerceAtLeast(minTop)
        val preferredTop = ay - pillH - 18f * scale
        val pillTop = if (preferredTop >= minTop) {
            preferredTop.coerceAtMost(maxTop)
        } else {
            (ay + 18f * scale).coerceIn(minTop, maxTop)
        }

        reusableRectF.set(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH)
        val corner = pillH / 2f

        labelPillPaint.color = if (isDarkMode) 0xEB18201E.toInt() else 0xF2FFFFFF.toInt()
        canvas.drawRoundRect(reusableRectF, corner, corner, labelPillPaint)

        labelBorderPaint.color = COLOR_SELECTED_ORANGE
        labelBorderPaint.strokeWidth = 2.2f * scale
        canvas.drawRoundRect(reusableRectF, corner, corner, labelBorderPaint)

        labelTextPaint.color = if (isDarkMode) Color.WHITE else 0xFF1A211E.toInt()
        canvas.drawText(label, pillLeft + padH, pillTop + padV - fm.ascent, labelTextPaint)
    }

    companion object {
        private const val MAX_TILES_PER_BATCH = 8
        private const val COLOR_BG_LIGHT = 0xFFECE8DD.toInt()
        private const val COLOR_BG_DARK = 0xFF141A18.toInt()
        private const val COLOR_GRID_LIGHT = 0xFFD9D3C5.toInt()
        private const val COLOR_GRID_DARK = 0xFF212C28.toInt()
        private const val COLOR_DARK_SCRIM = 0x33000000
        private const val COLOR_SELECTED_ORANGE = 0xFFFF6D00.toInt()
        private const val COLOR_SELECTED_ORANGE_GLOW = 0x59FF6D00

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
