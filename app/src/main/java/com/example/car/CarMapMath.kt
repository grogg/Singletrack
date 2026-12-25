package com.example.car

import android.graphics.Rect
import com.example.data.repository.MapCameraState
import com.example.data.repository.WebMercatorUtils
import com.example.domain.model.GeoPoint
import com.example.domain.model.Trail
import com.example.domain.model.TrailDifficulty
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Pure projection, viewport, camera-fitting, and hit-testing math helpers
 * for the Android Auto topographic trail map surface.
 */
internal object CarMapMath {

    const val DEFAULT_SURFACE_WIDTH = 1280
    const val DEFAULT_SURFACE_HEIGHT = 720
    const val DEFAULT_SURFACE_DPI = 160
    const val DEFAULT_CENTER_LAT = 38.5733
    const val DEFAULT_CENTER_LON = -109.5498
    const val DEFAULT_SINGLE_POINT_ZOOM = 14.2f
    const val DEFAULT_USER_LOCATION_ZOOM = 13.0f
    const val DEFAULT_AREA_ZOOM = 11.8f
    const val MIN_CAR_ZOOM = 9.0f
    const val MAX_CAR_ZOOM = 17.5f
    const val MAX_AUTO_FIT_ZOOM = 15.8f

    fun densityScale(dpi: Int): Float = dpi.coerceIn(120, 480) / 160f

    fun computeBaseTilePx(dpi: Int): Float = 256f * densityScale(dpi).coerceIn(0.85f, 2.25f)

    /**
     * Determines the unobstructed right-side viewport rectangle to the right of the left
     * trail list card. Honors host-supplied inset rects and reserves the left 42% if the host
     * passes the full surface width.
     */
    fun computeRightSideViewport(
        surfaceWidth: Int,
        surfaceHeight: Int,
        visibleArea: Rect?,
        stableArea: Rect?
    ): Rect {
        val safeW = surfaceWidth.coerceAtLeast(1)
        val safeH = surfaceHeight.coerceAtLeast(1)
        val candidate = listOfNotNull(stableArea, visibleArea)
            .map { rect ->
                Rect(
                    rect.left.coerceIn(0, safeW),
                    rect.top.coerceIn(0, safeH),
                    rect.right.coerceIn(0, safeW),
                    rect.bottom.coerceIn(0, safeH)
                )
            }
            .firstOrNull { !it.isEmpty && it.width() >= 32 && it.height() >= 32 }

        val fallbackLeft = (safeW * 0.42f).roundToInt().coerceIn(0, safeW - 1)
        val fallbackTop = (safeH * 0.12f).roundToInt().coerceIn(0, safeH - 1)
        val fallbackRight = (safeW * 0.97f).roundToInt().coerceIn(fallbackLeft + 1, safeW)
        val fallbackBottom = (safeH * 0.94f).roundToInt().coerceIn(fallbackTop + 1, safeH)

        if (candidate == null) {
            return Rect(fallbackLeft, fallbackTop, fallbackRight, fallbackBottom)
        }

        if (candidate.left <= safeW * 0.10f && candidate.width() >= safeW * 0.85f) {
            return Rect(
                fallbackLeft.coerceAtLeast(candidate.left),
                candidate.top.coerceAtLeast(fallbackTop / 2),
                candidate.right,
                candidate.bottom
            )
        }
        return candidate
    }

    fun trailPolylines(trail: Trail): List<List<GeoPoint>> {
        val validSegments = trail.routeSegments.mapNotNull { seg ->
            val clean = seg.filter { CarTemplateHelpers.isValidCoordinate(it.lat, it.lon) }
            if (clean.size >= 2) clean else null
        }
        if (validSegments.isNotEmpty()) return validSegments
        val cleanGeom = trail.geometry.filter { CarTemplateHelpers.isValidCoordinate(it.lat, it.lon) }
        return if (cleanGeom.size >= 2) listOf(cleanGeom) else emptyList()
    }

    fun trailAllPoints(
        trail: Trail,
        cachedPolylines: List<List<GeoPoint>>? = null
    ): List<GeoPoint> {
        val segments = cachedPolylines ?: trailPolylines(trail)
        if (segments.isNotEmpty()) return segments.flatten()
        val cleanGeom = trail.geometry.filter { CarTemplateHelpers.isValidCoordinate(it.lat, it.lon) }
        if (cleanGeom.isNotEmpty()) return cleanGeom
        return if (CarTemplateHelpers.isValidCoordinate(trail.centerLat, trail.centerLon)) {
            listOf(GeoPoint(trail.centerLat, trail.centerLon))
        } else {
            emptyList()
        }
    }

    fun trailCenterPoint(
        trail: Trail,
        cachedPolylines: List<List<GeoPoint>>? = null
    ): GeoPoint? {
        val points = trailAllPoints(trail, cachedPolylines)
        if (points.isNotEmpty()) return points[points.size / 2]
        return if (CarTemplateHelpers.isValidCoordinate(trail.centerLat, trail.centerLon)) {
            GeoPoint(trail.centerLat, trail.centerLon)
        } else {
            null
        }
    }

    /**
     * Computes a WebMercator camera centered on the trail's bounding midpoint and zoomed so
     * the trail outline fits comfortably inside [rightViewport].
     */
    fun computeCenteredCameraForTrail(
        trail: Trail,
        rightViewport: Rect,
        baseTilePx: Float,
        cachedPolylines: List<List<GeoPoint>>? = null
    ): MapCameraState? {
        val points = trailAllPoints(trail, cachedPolylines)
        if (points.isEmpty()) return null
        if (points.size == 1) {
            return MapCameraState(
                centerLat = points.first().lat,
                centerLon = points.first().lon,
                zoom = DEFAULT_SINGLE_POINT_ZOOM
            )
        }

        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (pt in points) {
            if (pt.lat < minLat) minLat = pt.lat
            if (pt.lat > maxLat) maxLat = pt.lat
            if (pt.lon < minLon) minLon = pt.lon
            if (pt.lon > maxLon) maxLon = pt.lon
        }

        val minTileX0 = WebMercatorUtils.lonToTileX(minLon, 0.0)
        val maxTileX0 = WebMercatorUtils.lonToTileX(maxLon, 0.0)
        val minTileY0 = WebMercatorUtils.latToTileY(maxLat, 0.0)
        val maxTileY0 = WebMercatorUtils.latToTileY(minLat, 0.0)

        val centerTileX0 = (minTileX0 + maxTileX0) / 2.0
        val centerTileY0 = (minTileY0 + maxTileY0) / 2.0
        val centerLon = WebMercatorUtils.tileXToLon(centerTileX0, 0.0)
        val centerLat = WebMercatorUtils.tileYToLat(centerTileY0, 0.0)

        val tileSpanX0 = abs(maxTileX0 - minTileX0)
        val tileSpanY0 = abs(maxTileY0 - minTileY0)
        if (tileSpanX0 < 1e-7 && tileSpanY0 < 1e-7) {
            return MapCameraState(centerLat, centerLon, DEFAULT_SINGLE_POINT_ZOOM)
        }

        val usableW = (rightViewport.width() * 0.72f).coerceAtLeast(64f)
        val usableH = (rightViewport.height() * 0.72f).coerceAtLeast(64f)

        val scaleX = if (tileSpanX0 > 1e-8) usableW / (tileSpanX0 * baseTilePx) else Double.POSITIVE_INFINITY
        val scaleY = if (tileSpanY0 > 1e-8) usableH / (tileSpanY0 * baseTilePx) else Double.POSITIVE_INFINITY
        val fitScale = minOf(scaleX, scaleY).coerceAtLeast(1.0)
        val fitZoom = (ln(fitScale) / ln(2.0)).toFloat().coerceIn(MIN_CAR_ZOOM, MAX_AUTO_FIT_ZOOM)

        return MapCameraState(
            centerLat = centerLat,
            centerLon = centerLon,
            zoom = fitZoom
        )
    }

    fun projectLon(
        lon: Double,
        zoom: Double,
        centerTileX: Double,
        pivotX: Float,
        baseTilePx: Float
    ): Float = pivotX + ((WebMercatorUtils.lonToTileX(lon, zoom) - centerTileX) * baseTilePx).toFloat()

    fun projectLat(
        lat: Double,
        zoom: Double,
        centerTileY: Double,
        pivotY: Float,
        baseTilePx: Float
    ): Float = pivotY + ((WebMercatorUtils.latToTileY(lat, zoom) - centerTileY) * baseTilePx).toFloat()

    fun difficultyColor(difficulty: TrailDifficulty, darkMode: Boolean): Int = when (difficulty) {
        TrailDifficulty.EASY -> if (darkMode) 0xFF4CAF50.toInt() else 0xFF2E7D32.toInt()
        TrailDifficulty.INTERMEDIATE -> if (darkMode) 0xFF42A5F5.toInt() else 0xFF1565C0.toInt()
        TrailDifficulty.ADVANCED -> if (darkMode) 0xFFCFD8DC.toInt() else 0xFF263238.toInt()
        TrailDifficulty.EXPERT -> if (darkMode) 0xFFEF5350.toInt() else 0xFFC62828.toInt()
        TrailDifficulty.UNRATED -> if (darkMode) 0xFF90A4AE.toInt() else 0xFF546E7A.toInt()
    }

    fun computeScaledCamera(
        current: MapCameraState,
        viewport: Rect,
        baseTilePx: Float,
        focusX: Float,
        focusY: Float,
        scaleFactor: Float
    ): MapCameraState? {
        if (!focusX.isFinite() || !focusY.isFinite() || !scaleFactor.isFinite() || scaleFactor <= 0f) return null
        val pivotX = viewport.exactCenterX()
        val pivotY = viewport.exactCenterY()

        val oldZoom = current.zoom.toDouble()
        val zoomDelta = (ln(scaleFactor.toDouble().coerceAtLeast(0.1)) / ln(2.0)).toFloat()
        val newZoom = (current.zoom + zoomDelta).coerceIn(MIN_CAR_ZOOM, MAX_CAR_ZOOM)

        val focalTileX = WebMercatorUtils.lonToTileX(current.centerLon, oldZoom) + ((focusX - pivotX) / baseTilePx)
        val focalTileY = WebMercatorUtils.latToTileY(current.centerLat, oldZoom) + ((focusY - pivotY) / baseTilePx)
        val focalLon = WebMercatorUtils.tileXToLon(focalTileX, oldZoom)
        val focalLat = WebMercatorUtils.tileYToLat(focalTileY, oldZoom)

        val nextZoomD = newZoom.toDouble()
        val nextCenterX = WebMercatorUtils.lonToTileX(focalLon, nextZoomD) - ((focusX - pivotX) / baseTilePx)
        val nextCenterY = WebMercatorUtils.latToTileY(focalLat, nextZoomD) - ((focusY - pivotY) / baseTilePx)
        val nextLat = WebMercatorUtils.tileYToLat(nextCenterY, nextZoomD)
        val nextLon = WebMercatorUtils.tileXToLon(nextCenterX, nextZoomD)
        if (!CarTemplateHelpers.isValidCoordinate(nextLat, nextLon)) return null

        return MapCameraState(centerLat = nextLat, centerLon = nextLon, zoom = newZoom)
    }

    fun findHitTrail(
        trails: List<Trail>,
        cachedPolylines: Map<String, List<List<GeoPoint>>>,
        cameraState: MapCameraState,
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
            val segments = cachedPolylines[trail.osmKey] ?: trailPolylines(trail)
            if (segments.isNotEmpty()) {
                for (segment in segments) {
                    var prevX = 0f
                    var prevY = 0f
                    segment.forEachIndexed { idx, pt ->
                        val px = projectLon(pt.lon, z, cTileX, pivotX, baseTilePx)
                        val py = projectLat(pt.lat, z, cTileY, pivotY, baseTilePx)
                        if (idx > 0) {
                            val d = pointToSegmentDistance(x, y, prevX, prevY, px, py)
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
                val px = projectLon(trail.centerLon, z, cTileX, pivotX, baseTilePx)
                val py = projectLat(trail.centerLat, z, cTileY, pivotY, baseTilePx)
                val d = hypot((x - px).toDouble(), (y - py).toDouble()).toFloat()
                if (d < bestDist) {
                    bestDist = d
                    bestTrail = trail
                }
            }
        }
        return bestTrail
    }

    fun pointToSegmentDistance(
        px: Float,
        py: Float,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ): Float = WebMercatorUtils.pointToSegmentDistance(px, py, x1, y1, x2, y2)
}
