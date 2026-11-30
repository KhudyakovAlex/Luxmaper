package com.luxmaper.app.ui

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.luxmaper.app.model.FloorPlan
import com.luxmaper.app.model.MeasurementPoint
import com.luxmaper.app.model.PlanPose2D
import com.luxmaper.app.model.Point2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
fun FloorPlanCanvas(
    floorPlan: FloorPlan,
    isStarted: Boolean,
    currentPose: PlanPose2D?,
    trajectory: List<Point2D>,
    measurementPoints: List<MeasurementPoint>,
    gridModeEnabled: Boolean = false,
    gridStates: Map<Int, RoomGridState> = emptyMap(),
    modifier: Modifier = Modifier
) {
    var userZoom by remember { mutableFloatStateOf(1f) }
    var userPan by remember { mutableStateOf(Offset.Zero) }

    val marginMeters = 1.0f

    fun computeBaseTransform(size: IntSize): Triple<Float, Float, Float> {
        if (size.width <= 0 || size.height <= 0) return Triple(1f, 0f, 0f)
        val totalW = floorPlan.widthMeters + marginMeters * 2f
        val totalH = floorPlan.heightMeters + marginMeters * 2f
        val baseScale = min(size.width / totalW, size.height / totalH)
        val scale = baseScale * userZoom
        val originX = (size.width - floorPlan.widthMeters * scale) / 2f + userPan.x
        val originY = (size.height - floorPlan.heightMeters * scale) / 2f + userPan.y
        return Triple(scale, originX, originY)
    }

    val roomNamePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#334155")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val dimPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#64748B")
            textAlign = Paint.Align.CENTER
        }
    }
    val startLabelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.parseColor("#15803D")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }
    val pointBadgePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
    }

    val luxPointsKey = measurementPoints.map { Triple(it.id, it.position, it.lux) }
    val roomHeatmaps = remember(floorPlan, luxPointsKey, gridModeEnabled, gridStates) {
        if (gridModeEnabled) {
            buildGridRoomHeatmaps(floorPlan, gridStates)
        } else {
            buildRoomHeatmaps(floorPlan, measurementPoints)
        }
    }
    val selectedGridPointIds = remember(gridModeEnabled, gridStates) {
        if (!gridModeEnabled) {
            emptySet()
        } else {
            gridStates.values
                .flatMap { it.coveredByKey.values }
                .map { it.point.id }
                .toSet()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFFF8FAFC))
            .pointerInput(floorPlan) {
                detectTransformGestures { _, pan, zoom, _ ->
                    userZoom = (userZoom * zoom).coerceIn(0.6f, 4.0f)
                    userPan += pan
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val (scale, originX, originY) = computeBaseTransform(
                IntSize(size.width.toInt(), size.height.toInt())
            )
            if (scale <= 0f) return@Canvas

            fun toScreen(p: Point2D): Offset = Offset(
                x = originX + p.x * scale,
                y = originY + p.y * scale
            )

            // 1. Метровая сетка
            drawMetricGrid(floorPlan, scale, originX, originY)

            // 2. Заливка комнат и тепловая карта освещённости внутри каждой комнаты
            floorPlan.rooms.forEachIndexed { index, room ->
                val fillColor = if (room.name == "Коридор") {
                    Color(0xFFE2E8F0).copy(alpha = 0.55f)
                } else {
                    val palette = listOf(
                        Color(0xFFDBEAFE),
                        Color(0xFFDCFCE7),
                        Color(0xFFFEF3C7),
                        Color(0xFFF3E8FF)
                    )
                    palette[index % palette.size].copy(alpha = 0.55f)
                }
                val path = Path().apply {
                    room.polygon.forEachIndexed { i, pt ->
                        val s = toScreen(pt)
                        if (i == 0) moveTo(s.x, s.y) else lineTo(s.x, s.y)
                    }
                    close()
                }
                val heatmap = roomHeatmaps[index]
                if (heatmap != null) {
                    drawPath(
                        path = path,
                        color = if (gridModeEnabled) fillColor else Color.White.copy(alpha = 0.85f)
                    )
                    val topLeft = toScreen(Point2D(heatmap.minX, heatmap.minY))
                    val bottomRight = toScreen(Point2D(heatmap.maxX, heatmap.maxY))
                    val dstW = (bottomRight.x - topLeft.x).roundToInt().coerceAtLeast(1)
                    val dstH = (bottomRight.y - topLeft.y).roundToInt().coerceAtLeast(1)
                    clipPath(path) {
                        drawImage(
                            image = heatmap.image,
                            dstOffset = IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()),
                            dstSize = IntSize(dstW, dstH),
                            filterQuality = if (gridModeEnabled) FilterQuality.Low else FilterQuality.Medium
                        )
                    }
                } else {
                    drawPath(path = path, color = fillColor)
                }

                if (gridModeEnabled) {
                    val roomGridState = gridStates[index]
                    if (roomGridState != null) {
                        clipPath(path) {
                            val targetRadius = (scale * 0.075f).coerceIn(4f, 8f)
                            for (cell in roomGridState.grid.cells) {
                                val tl = toScreen(Point2D(cell.minX, cell.minY))
                                val br = toScreen(Point2D(cell.maxX, cell.maxY))
                                val rectSize = Size(br.x - tl.x, br.y - tl.y)
                                val covered = roomGridState.isCovered(cell)
                                if (covered) {
                                    drawRect(
                                        color = Color(0xFF0F172A).copy(alpha = 0.16f),
                                        topLeft = tl,
                                        size = rectSize,
                                        style = Stroke(width = 1.2f)
                                    )
                                } else {
                                    drawRect(
                                        color = Color(0xFF475569).copy(alpha = 0.45f),
                                        topLeft = tl,
                                        size = rectSize,
                                        style = Stroke(width = 1.6f)
                                    )
                                    val c = toScreen(Point2D(cell.centerX, cell.centerY))
                                    drawCircle(
                                        color = Color.White.copy(alpha = 0.85f),
                                        radius = targetRadius,
                                        center = c
                                    )
                                    drawCircle(
                                        color = Color(0xFF475569).copy(alpha = 0.75f),
                                        radius = targetRadius,
                                        center = c,
                                        style = Stroke(width = 1.8f)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 3. Дверные проёмы
            val doorDash = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
            floorPlan.doors.forEach { door ->
                drawLine(
                    color = Color(0xFF0EA5E9),
                    start = toScreen(door.start),
                    end = toScreen(door.end),
                    strokeWidth = (scale * 0.14f).coerceIn(5f, 12f),
                    pathEffect = doorDash
                )
            }

            // 4. Стены
            val wallStroke = (scale * 0.10f).coerceIn(4f, 12f)
            floorPlan.walls.forEach { wall ->
                drawLine(
                    color = Color(0xFF0F172A),
                    start = toScreen(wall.start),
                    end = toScreen(wall.end),
                    strokeWidth = wallStroke,
                    cap = StrokeCap.Square
                )
            }

            // 5. Подписи комнат и размеров
            roomNamePaint.textSize = (scale * 0.34f).coerceIn(22f, 44f)
            dimPaint.textSize = (scale * 0.25f).coerceIn(18f, 34f)
            startLabelPaint.textSize = (scale * 0.24f).coerceIn(18f, 30f)

            floorPlan.rooms.forEach { room ->
                val pos = toScreen(room.labelPos)
                drawContext.canvas.nativeCanvas.drawText(
                    room.name,
                    pos.x,
                    pos.y,
                    roomNamePaint
                )
                if (room.sizeHint.isNotEmpty()) {
                    drawContext.canvas.nativeCanvas.drawText(
                        room.sizeHint,
                        pos.x,
                        pos.y + dimPaint.textSize * 1.25f,
                        dimPaint
                    )
                }
            }

            floorPlan.dimensions.forEach { dim ->
                val midX = (dim.start.x + dim.end.x) / 2f
                val midY = (dim.start.y + dim.end.y) / 2f
                val isHorizontal = abs(dim.end.x - dim.start.x) >= abs(dim.end.y - dim.start.y)
                val labelPt = if (isHorizontal) {
                    Point2D(midX, midY + dim.offsetMeters)
                } else {
                    Point2D(midX + dim.offsetMeters, midY)
                }
                val screenPt = toScreen(labelPt)
                drawContext.canvas.nativeCanvas.drawText(
                    dim.text,
                    screenPt.x,
                    screenPt.y,
                    dimPaint
                )
            }

            // 6. Фиксированная точка старта (60 см от входной двери)
            val startCenter = toScreen(floorPlan.suggestedStartPoint)
            if (!isStarted) {
                val rad = Math.toRadians(floorPlan.suggestedStartHeadingDeg.toDouble()).toFloat()
                val arrowLen = scale * 0.85f
                val tip = Offset(
                    x = startCenter.x + sin(rad) * arrowLen,
                    y = startCenter.y - cos(rad) * arrowLen
                )
                drawLine(
                    color = Color(0xFF16A34A),
                    start = startCenter,
                    end = tip,
                    strokeWidth = 7f,
                    cap = StrokeCap.Round
                )
                drawCircle(color = Color(0xFF16A34A), radius = 15f, center = startCenter)
                drawCircle(color = Color.White, radius = 6f, center = startCenter)
                drawContext.canvas.nativeCanvas.drawText(
                    "Старт (60 см)",
                    startCenter.x,
                    tip.y - 12f,
                    startLabelPaint
                )
            } else {
                drawCircle(color = Color(0xFF16A34A), radius = 9f, center = startCenter)
                drawCircle(color = Color.White, radius = 4f, center = startCenter)
            }

            // 7. Траектория движения
            if (trajectory.size >= 2) {
                val trackPath = Path().apply {
                    trajectory.forEachIndexed { idx, pt ->
                        val s = toScreen(pt)
                        if (idx == 0) moveTo(s.x, s.y) else lineTo(s.x, s.y)
                    }
                }
                drawPath(
                    path = trackPath,
                    color = Color(0xFF2563EB),
                    style = Stroke(
                        width = (scale * 0.09f).coerceIn(5f, 11f),
                        cap = StrokeCap.Round,
                        join = StrokeJoin.Round
                    )
                )
            }

            // 8. Места замеров (компактные точки, чтобы не перекрывать тепловую карту)
            measurementPoints.forEach { mp ->
                val center = toScreen(mp.position)
                val lux = mp.lux
                if (lux != null) {
                    val isSelected = !gridModeEnabled || mp.id in selectedGridPointIds
                    val dotRadius = (scale * 0.085f).coerceIn(5.5f, 9f)
                    if (isSelected) {
                        drawCircle(color = Color.White, radius = dotRadius + 2.5f, center = center)
                        drawCircle(color = luxCircleColor(lux), radius = dotRadius, center = center)
                    } else {
                        drawCircle(
                            color = Color(0xFF475569).copy(alpha = 0.30f),
                            radius = (dotRadius * 0.45f).coerceAtLeast(2.5f),
                            center = center
                        )
                    }
                } else {
                    val radius = (scale * 0.16f).coerceIn(10f, 18f)
                    drawCircle(color = Color.White, radius = radius + 2.5f, center = center)
                    drawCircle(color = Color(0xFFF97316), radius = radius, center = center)
                    pointBadgePaint.color = android.graphics.Color.WHITE
                    pointBadgePaint.textSize = (scale * 0.22f).coerceIn(16f, 26f)
                    drawContext.canvas.nativeCanvas.drawText(
                        mp.id.toString(),
                        center.x,
                        center.y + pointBadgePaint.textSize * 0.35f,
                        pointBadgePaint
                    )
                }
            }

            // 9. Текущая позиция и направление взгляда оператора
            if (isStarted && currentPose != null) {
                val center = toScreen(Point2D(currentPose.x, currentPose.y))
                val coneRadius = (scale * 0.95f).coerceIn(38f, 92f)
                val halfFov = (PI / 6.0).toFloat()

                val leftAngle = currentPose.headingRad - halfFov
                val rightAngle = currentPose.headingRad + halfFov
                val conePath = Path().apply {
                    moveTo(center.x, center.y)
                    lineTo(
                        center.x + sin(leftAngle) * coneRadius,
                        center.y - cos(leftAngle) * coneRadius
                    )
                    lineTo(
                        center.x + sin(rightAngle) * coneRadius,
                        center.y - cos(rightAngle) * coneRadius
                    )
                    close()
                }
                drawPath(path = conePath, color = Color(0xFF2563EB).copy(alpha = 0.28f))

                drawCircle(color = Color.White, radius = 19f, center = center)
                drawCircle(color = Color(0xFF2563EB), radius = 14f, center = center)
            }
        }

        LuxLegendBar(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun LuxLegendBar(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(Color.White.copy(alpha = 0.90f))
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(
                    Brush.horizontalGradient(
                        colors = LuxColorScale.stops.map { it.second }
                    )
                )
        )
        Spacer(modifier = Modifier.height(3.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            listOf("0", "50", "100", "250", "500+ лк").forEach { label ->
                Text(
                    text = label,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF334155)
                )
            }
        }
    }
}

private fun DrawScope.drawMetricGrid(
    floorPlan: FloorPlan,
    scale: Float,
    originX: Float,
    originY: Float
) {
    val step = 2
    val maxX = floorPlan.widthMeters.toInt() + step
    val maxY = floorPlan.heightMeters.toInt() + step

    for (x in 0..maxX step step) {
        val sx = originX + x * scale
        drawLine(
            color = Color(0xFFE2E8F0),
            start = Offset(sx, originY),
            end = Offset(sx, originY + maxY * scale),
            strokeWidth = 1.5f
        )
    }
    for (y in 0..maxY step step) {
        val sy = originY + y * scale
        drawLine(
            color = Color(0xFFE2E8F0),
            start = Offset(originX, sy),
            end = Offset(originX + maxX * scale, sy),
            strokeWidth = 1.5f
        )
    }
}
