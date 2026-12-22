package com.example.car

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
import android.text.TextPaint
import android.text.TextUtils
import com.example.data.repository.GeoUtils
import com.example.domain.model.GeoPoint
import com.example.domain.model.Trail

/**
 * Reusable Android Canvas paint objects and geometry/label drawing routines for
 * [CarTrailMapSurfaceRenderer] to avoid per-frame allocations.
 */
internal class CarMapSurfacePainter {
    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }
    val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val darkTileFilter = ColorMatrixColorFilter(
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
    private val labelTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val labelPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val labelBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private val reusablePath = Path()
    private val reusableRectF = RectF()
    val tileDestRect = RectF()
    private val reusableTextBounds = Rect()

    private var cachedRingLat: Double = Double.NaN
    private var cachedRingLon: Double = Double.NaN
    private var cachedRingRadiusMiles: Double = Double.NaN
    private var cachedRingPoints: List<GeoPoint> = emptyList()

    fun drawFallbackTopoGrid(
        canvas: Canvas,
        surfaceWidth: Int,
        surfaceHeight: Int,
        scale: Float,
        isDarkMode: Boolean
    ) {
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

    fun drawRangeCircle(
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
        scale: Float,
        isDarkMode: Boolean
    ) {
        if (cachedRingLat != centerLat ||
            cachedRingLon != centerLon ||
            cachedRingRadiusMiles != radiusMiles ||
            cachedRingPoints.isEmpty()
        ) {
            cachedRingPoints = GeoUtils.buildGeodesicCircle(
                centerLat = centerLat,
                centerLon = centerLon,
                radiusMiles = radiusMiles,
                segments = 48
            )
            cachedRingLat = centerLat
            cachedRingLon = centerLon
            cachedRingRadiusMiles = radiusMiles
        }
        if (cachedRingPoints.size < 2) return

        reusablePath.reset()
        cachedRingPoints.forEachIndexed { i, pt ->
            val px = CarMapMath.projectLon(pt.lon, z, cTileX, pivotX, baseTilePx)
            val py = CarMapMath.projectLat(pt.lat, z, cTileY, pivotY, baseTilePx)
            if (i == 0) reusablePath.moveTo(px, py) else reusablePath.lineTo(px, py)
        }
        reusablePath.close()
        ringPaint.color = if (isDarkMode) 0x4480CBC4 else 0x442E7D32
        ringPaint.strokeWidth = 2f * scale
        canvas.drawPath(reusablePath, ringPaint)
    }

    fun drawUserLocationDot(canvas: Canvas, x: Float, y: Float, scale: Float) {
        markerFillPaint.color = 0x381E88E5
        canvas.drawCircle(x, y, 18f * scale, markerFillPaint)
        markerFillPaint.color = Color.WHITE
        canvas.drawCircle(x, y, 9.5f * scale, markerFillPaint)
        markerFillPaint.color = 0xFF1E88E5.toInt()
        canvas.drawCircle(x, y, 6.5f * scale, markerFillPaint)
    }

    fun drawTrailOutline(
        canvas: Canvas,
        trail: Trail,
        segments: List<List<GeoPoint>>,
        indexNumber: Int,
        isSelected: Boolean,
        z: Double,
        cTileX: Double,
        cTileY: Double,
        pivotX: Float,
        pivotY: Float,
        baseTilePx: Float,
        scale: Float,
        isDarkMode: Boolean
    ) {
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

    fun drawSelectedTrailBadge(
        canvas: Canvas,
        trail: Trail,
        cachedSegments: List<List<GeoPoint>>?,
        viewport: Rect,
        z: Double,
        cTileX: Double,
        cTileY: Double,
        pivotX: Float,
        pivotY: Float,
        baseTilePx: Float,
        scale: Float,
        isDarkMode: Boolean
    ) {
        val rawLabel = trail.name.trim().ifBlank { "MTB Trail" }
        val anchor = CarMapMath.trailCenterPoint(trail, cachedSegments) ?: return
        val ax = CarMapMath.projectLon(anchor.lon, z, cTileX, pivotX, baseTilePx)
        val ay = CarMapMath.projectLat(anchor.lat, z, cTileY, pivotY, baseTilePx)

        labelTextPaint.textSize = 14f * scale
        labelTextPaint.textAlign = Paint.Align.LEFT
        val padH = 12f * scale
        val padV = 7f * scale
        val maxTextW = (viewport.width() - (16f * scale) - (padH * 2f)).coerceAtLeast(48f * scale)
        val label = TextUtils.ellipsize(rawLabel, labelTextPaint, maxTextW, TextUtils.TruncateAt.END).toString()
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
        const val COLOR_BG_LIGHT = 0xFFECE8DD.toInt()
        const val COLOR_BG_DARK = 0xFF141A18.toInt()
        const val COLOR_DARK_SCRIM = 0x33000000
        private const val COLOR_GRID_LIGHT = 0xFFD9D3C5.toInt()
        private const val COLOR_GRID_DARK = 0xFF212C28.toInt()
        private const val COLOR_SELECTED_ORANGE = 0xFFFF6D00.toInt()
        private const val COLOR_SELECTED_ORANGE_GLOW = 0x59FF6D00
    }
}
