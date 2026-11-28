package com.luxmaper.app.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.luxmaper.app.model.FloorPlan
import com.luxmaper.app.model.MeasurementPoint
import com.luxmaper.app.model.Point2D
import com.luxmaper.app.model.RoomZone
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class LuxSample(
    val x: Float,
    val y: Float,
    val lux: Float
)

data class RoomHeatmapBitmap(
    val roomIndex: Int,
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
    val image: ImageBitmap
)

object LuxHeatmapMath {

    /** Проверка принадлежности точки полигону (ray casting). */
    fun pointInPolygon(p: Point2D, polygon: List<Point2D>): Boolean {
        if (polygon.size < 3) return false
        var inside = false
        var j = polygon.lastIndex
        for (i in polygon.indices) {
            val a = polygon[i]
            val b = polygon[j]
            val intersects = ((a.y > p.y) != (b.y > p.y)) &&
                (p.x < (b.x - a.x) * (p.y - a.y) / ((b.y - a.y) + 1e-12f) + a.x)
            if (intersects) inside = !inside
            j = i
        }
        return inside
    }

    /** Расстояние от точки до полигона: 0 если внутри, иначе до ближайшего ребра. */
    fun distanceToPolygon(p: Point2D, polygon: List<Point2D>): Float {
        if (polygon.size < 3) return Float.POSITIVE_INFINITY
        if (pointInPolygon(p, polygon)) return 0f
        var best = Float.POSITIVE_INFINITY
        var j = polygon.lastIndex
        for (i in polygon.indices) {
            val d = distanceToSegment(p, polygon[j], polygon[i])
            if (d < best) best = d
            j = i
        }
        return best
    }

    private fun distanceToSegment(p: Point2D, a: Point2D, b: Point2D): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-12f) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }

    /**
     * Определяет, к какой комнате относится точка замера.
     * Если из-за небольшой погрешности AR точка оказалась чуть за стеной (в пределах [maxSnapMeters]),
     * привязывает её к ближайшей комнате.
     */
    fun assignRoomIndex(
        p: Point2D,
        rooms: List<RoomZone>,
        maxSnapMeters: Float = 0.65f
    ): Int? {
        for (i in rooms.indices) {
            if (pointInPolygon(p, rooms[i].polygon)) return i
        }
        var bestIdx: Int? = null
        var bestDist = maxSnapMeters
        for (i in rooms.indices) {
            val d = distanceToPolygon(p, rooms[i].polygon)
            if (d <= bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return bestIdx
    }

    /**
     * IDW-интерполяция (1 / d²) по точкам внутри одной комнаты.
     * При 1 точке возвращает её значение на всю комнату.
     */
    fun interpolateIdw(x: Float, y: Float, samples: List<LuxSample>): Float {
        if (samples.isEmpty()) return 0f
        if (samples.size == 1) return samples[0].lux
        var weightedSum = 0.0
        var weightSum = 0.0
        val epsSq = 0.0025 // (5 см)² — сглаживает пик в самой точке замера
        for (s in samples) {
            val dx = (x - s.x).toDouble()
            val dy = (y - s.y).toDouble()
            val w = 1.0 / (dx * dx + dy * dy + epsSq)
            weightedSum += w * s.lux
            weightSum += w
        }
        return if (weightSum > 0.0) (weightedSum / weightSum).toFloat() else samples[0].lux
    }

    /**
     * Билинейная интерполяция по центрам обойдённых ячеек сетки с зажатием (clamp) у стен.
     * В отличие от глобального IDW не создаёт «пятен» внутри квадратов и не перетягивает
     * цвет у стены далёкими яркими ячейками из центра комнаты.
     */
    fun interpolateGridBilinear(wx: Float, wy: Float, state: RoomGridState): Float? {
        val grid = state.grid
        val gx = ((wx - grid.minX) / grid.cellWidth - 0.5f).coerceIn(0f, (grid.cols - 1).toFloat())
        val gy = ((wy - grid.minY) / grid.cellHeight - 0.5f).coerceIn(0f, (grid.rows - 1).toFloat())
        val x0 = floor(gx).toInt().coerceIn(0, grid.cols - 1)
        val y0 = floor(gy).toInt().coerceIn(0, grid.rows - 1)
        val x1 = min(x0 + 1, grid.cols - 1)
        val y1 = min(y0 + 1, grid.rows - 1)
        val tx = gx - x0
        val ty = gy - y0

        var weightedSum = 0f
        var weightSum = 0f

        fun addCorner(col: Int, row: Int, weight: Float) {
            if (weight <= 0f) return
            val lux = state.measurementAt(col, row)?.point?.lux ?: return
            weightedSum += lux * weight
            weightSum += weight
        }

        addCorner(x0, y0, (1f - tx) * (1f - ty))
        if (x1 != x0) addCorner(x1, y0, tx * (1f - ty))
        if (y1 != y0) addCorner(x0, y1, (1f - tx) * ty)
        if (x1 != x0 && y1 != y0) addCorner(x1, y1, tx * ty)

        return if (weightSum > 0f) weightedSum / weightSum else null
    }
}

/**
 * Строит растровую тепловую карту отдельно для каждой комнаты, где есть хотя бы один замер.
 */
fun buildRoomHeatmaps(
    floorPlan: FloorPlan,
    points: List<MeasurementPoint>,
    cellMeters: Float = 0.05f,
    alpha: Int = 195
): Map<Int, RoomHeatmapBitmap> {
    val byRoom = HashMap<Int, MutableList<LuxSample>>()
    for (mp in points) {
        val lux = mp.lux ?: continue
        val roomIdx = LuxHeatmapMath.assignRoomIndex(mp.position, floorPlan.rooms) ?: continue
        byRoom.getOrPut(roomIdx) { ArrayList() }.add(
            LuxSample(mp.position.x, mp.position.y, lux)
        )
    }
    if (byRoom.isEmpty()) return emptyMap()

    val result = HashMap<Int, RoomHeatmapBitmap>(byRoom.size)
    for ((roomIdx, samples) in byRoom) {
        val polygon = floorPlan.rooms[roomIdx].polygon
        if (polygon.size < 3) continue
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (pt in polygon) {
            minX = min(minX, pt.x)
            minY = min(minY, pt.y)
            maxX = max(maxX, pt.x)
            maxY = max(maxY, pt.y)
        }
        val spanX = maxX - minX
        val spanY = maxY - minY
        if (spanX <= 0.05f || spanY <= 0.05f) continue

        val widthPx = max(2, ceil(spanX / cellMeters).toInt().coerceAtMost(240))
        val heightPx = max(2, ceil(spanY / cellMeters).toInt().coerceAtMost(240))
        val pixels = IntArray(widthPx * heightPx)

        val stepX = spanX / widthPx
        val stepY = spanY / heightPx
        var idx = 0
        for (iy in 0 until heightPx) {
            val wy = minY + (iy + 0.5f) * stepY
            for (ix in 0 until widthPx) {
                val wx = minX + (ix + 0.5f) * stepX
                val lux = LuxHeatmapMath.interpolateIdw(wx, wy, samples)
                pixels[idx++] = LuxColorScale.argb(lux, alpha)
            }
        }

        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, widthPx, 0, 0, widthPx, heightPx)
        result[roomIdx] = RoomHeatmapBitmap(
            roomIndex = roomIdx,
            minX = minX,
            minY = minY,
            maxX = maxX,
            maxY = maxY,
            image = bitmap.asImageBitmap()
        )
    }
    return result
}

/**
 * Строит тепловую карту в режиме «По сетке»:
 * - для карты берутся только показания, ближайшие к центрам обойдённых ячеек;
 * - используется билинейная интерполяция по соседним ячейкам (с clamp у стен — без пятен);
 * - пиксели необойдённых ячеек остаются прозрачными, чтобы на плане были видны пробелы.
 */
fun buildGridRoomHeatmaps(
    floorPlan: FloorPlan,
    gridStates: Map<Int, RoomGridState>,
    cellMeters: Float = 0.05f,
    alpha: Int = 195
): Map<Int, RoomHeatmapBitmap> {
    if (gridStates.isEmpty()) return emptyMap()

    val result = HashMap<Int, RoomHeatmapBitmap>(gridStates.size)
    for ((roomIdx, state) in gridStates) {
        if (state.coveredByKey.isEmpty()) continue
        val grid = state.grid
        val spanX = grid.maxX - grid.minX
        val spanY = grid.maxY - grid.minY
        if (spanX <= 0.05f || spanY <= 0.05f) continue

        val widthPx = max(2, ceil(spanX / cellMeters).toInt().coerceAtMost(240))
        val heightPx = max(2, ceil(spanY / cellMeters).toInt().coerceAtMost(240))
        val pixels = IntArray(widthPx * heightPx)

        val stepX = spanX / widthPx
        val stepY = spanY / heightPx
        var idx = 0
        for (iy in 0 until heightPx) {
            val wy = grid.minY + (iy + 0.5f) * stepY
            val row = floor((wy - grid.minY) / grid.cellHeight).toInt().coerceIn(0, grid.rows - 1)
            for (ix in 0 until widthPx) {
                val wx = grid.minX + (ix + 0.5f) * stepX
                val col = floor((wx - grid.minX) / grid.cellWidth).toInt().coerceIn(0, grid.cols - 1)
                pixels[idx++] = if (state.measurementAt(col, row) != null) {
                    val lux = LuxHeatmapMath.interpolateGridBilinear(wx, wy, state)
                    if (lux != null) LuxColorScale.argb(lux, alpha) else 0
                } else {
                    0
                }
            }
        }

        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, widthPx, 0, 0, widthPx, heightPx)
        result[roomIdx] = RoomHeatmapBitmap(
            roomIndex = roomIdx,
            minX = grid.minX,
            minY = grid.minY,
            maxX = grid.maxX,
            maxY = grid.maxY,
            image = bitmap.asImageBitmap()
        )
    }
    return result
}
