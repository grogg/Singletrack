package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.Terracotta
import com.example.ui.theme.TerracottaBright

@Composable
fun SmoothTelemetryAreaChart(
    normalizedPoints: List<Offset>,
    leftLabel: String,
    centerLabel: String,
    rightLabel: String,
    modifier: Modifier = Modifier,
    chartHeight: Dp = 104.dp,
    strokeWidth: Dp = 2.4.dp,
    verticalPadding: Dp = 8.dp,
    horizontalPadding: Dp = 4.dp,
    fillTopAlpha: Float = 0.30f,
    fillBottomAlpha: Float = 0.02f,
    peakIndex: Int = -1,
    peakColor: Color = MaterialTheme.colorScheme.primary
) {
    val isDark = isSystemInDarkTheme()
    val density = LocalDensity.current
    val lineColor = if (isDark) TerracottaBright else Terracotta
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f) }
    val strokePath = remember { Path() }
    val fillPath = remember { Path() }
    val fillBrushColors = remember(lineColor, fillTopAlpha, fillBottomAlpha) {
        listOf(
            lineColor.copy(alpha = fillTopAlpha),
            lineColor.copy(alpha = fillBottomAlpha)
        )
    }
    val lineStroke = remember(density, strokeWidth) {
        Stroke(
            width = with(density) { strokeWidth.toPx() },
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        )
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (normalizedPoints.size < 2) return@Canvas

                val padV = verticalPadding.toPx()
                val padH = horizontalPadding.toPx()
                val chartWidth = (size.width - padH * 2f).coerceAtLeast(1f)
                val chartH = (size.height - padV * 2f).coerceAtLeast(1f)
                val gridStroke = 1.dp.toPx()

                for (step in 0..2) {
                    val y = padV + chartH * (step / 2f)
                    drawLine(
                        color = gridColor,
                        start = Offset(padH, y),
                        end = Offset(size.width - padH, y),
                        strokeWidth = gridStroke,
                        pathEffect = dashEffect
                    )
                }

                fun xFor(pt: Offset): Float = padH + pt.x.coerceIn(0f, 1f) * chartWidth
                fun yFor(pt: Offset): Float = padV + chartH * (1f - pt.y.coerceIn(0f, 1f))

                strokePath.reset()
                var prevX = xFor(normalizedPoints[0])
                var prevY = yFor(normalizedPoints[0])
                val firstX = prevX
                strokePath.moveTo(prevX, prevY)
                for (i in 1 until normalizedPoints.size) {
                    val currX = xFor(normalizedPoints[i])
                    val currY = yFor(normalizedPoints[i])
                    val midX = (prevX + currX) / 2f
                    strokePath.cubicTo(midX, prevY, midX, currY, currX, currY)
                    prevX = currX
                    prevY = currY
                }

                fillPath.reset()
                fillPath.addPath(strokePath)
                fillPath.lineTo(prevX, padV + chartH)
                fillPath.lineTo(firstX, padV + chartH)
                fillPath.close()

                drawPath(
                    path = fillPath,
                    brush = Brush.verticalGradient(
                        colors = fillBrushColors,
                        startY = padV,
                        endY = padV + chartH
                    )
                )

                drawPath(
                    path = strokePath,
                    color = lineColor,
                    style = lineStroke
                )

                if (peakIndex in normalizedPoints.indices) {
                    val peakPt = normalizedPoints[peakIndex]
                    val peakOffset = Offset(xFor(peakPt), yFor(peakPt))
                    drawCircle(
                        color = Color.White,
                        radius = 5.dp.toPx(),
                        center = peakOffset
                    )
                    drawCircle(
                        color = peakColor,
                        radius = 3.2.dp.toPx(),
                        center = peakOffset
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = leftLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = centerLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = rightLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
