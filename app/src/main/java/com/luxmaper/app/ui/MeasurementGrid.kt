package com.luxmaper.app.ui

import com.luxmaper.app.model.FloorPlan
import com.luxmaper.app.model.MeasurementPoint
import com.luxmaper.app.model.Point2D
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class GridCell(
    val roomIndex: Int,
    val col: Int,
    val row: Int,
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float
) {
    val centerX: Float get() = (minX + maxX) * 0.5f
    val centerY: Float get() = (minY + maxY) * 0.5f
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
}

data class RoomGrid(
    val roomIndex: Int,
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float,
    val cols: Int,
    val rows: Int,
    val cellWidth: Float,
    val cellHeight: Float,
    val cells: List<GridCell>
) {
    private val cellByKey: Map<Long, GridCell> = cells.associateBy { cellKey(it.col, it.row) }

    fun cellAt(col: Int, row: Int): GridCell? = cellByKey[cellKey(col, row)]
}

data class GridCellMeasurement(
    val cell: GridCell,
    val point: MeasurementPoint,
    val distanceToCenter: Float
)

data class RoomGridState(
    val grid: RoomGrid,
    val coveredByKey: Map<Long, GridCellMeasurement>
) {
    fun measurementAt(col: Int, row: Int): GridCellMeasurement? =
        coveredByKey[cellKey(col, row)]

    fun isCovered(cell: GridCell): Boolean =
        coveredByKey.containsKey(cellKey(cell.col, cell.row))

    val coveredCount: Int get() = coveredByKey.size
    val totalCount: Int get() = grid.cells.size
}

internal fun cellKey(col: Int, row: Int): Long =
    (row.toLong() shl 32) or (col.toLong() and 0xFFFFFFFFL)

object MeasurementGridMath {

    const val DEFAULT_MAX_CELL_METERS = 1.0f

    /**
     * Делит каждое помещение на равномерную сетку ячеек размером <= [maxCellMeters].
     * Для непрямоугольных помещений (например, коридор) включаются ячейки,
     * центр которых лежит внутри полигона комнаты.
     */
    fun buildRoomGrids(
        floorPlan: FloorPlan,
        maxCellMeters: Float = DEFAULT_MAX_CELL_METERS
    ): Map<Int, RoomGrid> {
        val result = LinkedHashMap<Int, RoomGrid>(floorPlan.rooms.size)
        for ((roomIdx, room) in floorPlan.rooms.withIndex()) {
            val polygon = room.polygon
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

            val cols = max(1, ceil(spanX / maxCellMeters).toInt())
            val rows = max(1, ceil(spanY / maxCellMeters).toInt())
            val cellW = spanX / cols
            val cellH = spanY / rows

            val cells = ArrayList<GridCell>(cols * rows)
            for (row in 0 until rows) {
                val y0 = minY + row * cellH
                val y1 = if (row == rows - 1) maxY else y0 + cellH
                val cy = (y0 + y1) * 0.5f
                for (col in 0 until cols) {
                    val x0 = minX + col * cellW
                    val x1 = if (col == cols - 1) maxX else x0 + cellW
                    val cx = (x0 + x1) * 0.5f
                    if (LuxHeatmapMath.pointInPolygon(Point2D(cx, cy), polygon)) {
                        cells.add(
                            GridCell(
                                roomIndex = roomIdx,
                                col = col,
                                row = row,
                                minX = x0,
                                minY = y0,
                                maxX = x1,
                                maxY = y1
                            )
                        )
                    }
                }
            }
            if (cells.isNotEmpty()) {
                result[roomIdx] = RoomGrid(
                    roomIndex = roomIdx,
                    minX = minX,
                    minY = minY,
                    maxX = maxX,
                    maxY = maxY,
                    cols = cols,
                    rows = rows,
                    cellWidth = cellW,
                    cellHeight = cellH,
                    cells = cells
                )
            }
        }
        return result
    }

    /**
     * Распределяет замеры по ячейкам сетки.
     * В каждой ячейке сохраняется только одно показание — ближайшее к её центру.
     */
    fun assignMeasurements(
        grids: Map<Int, RoomGrid>,
        floorPlan: FloorPlan,
        points: List<MeasurementPoint>
    ): Map<Int, RoomGridState> {
        val coveredPerRoom = HashMap<Int, HashMap<Long, GridCellMeasurement>>()
        for (mp in points) {
            if (mp.lux == null) continue
            val roomIdx = LuxHeatmapMath.assignRoomIndex(mp.position, floorPlan.rooms) ?: continue
            val grid = grids[roomIdx] ?: continue
            val cell = findCellForPoint(grid, mp.position) ?: continue
            val dist = hypot(mp.position.x - cell.centerX, mp.position.y - cell.centerY)
            val map = coveredPerRoom.getOrPut(roomIdx) { HashMap() }
            val key = cellKey(cell.col, cell.row)
            val prev = map[key]
            if (prev == null || dist <= prev.distanceToCenter) {
                map[key] = GridCellMeasurement(cell, mp, dist)
            }
        }
        val states = LinkedHashMap<Int, RoomGridState>(grids.size)
        for ((roomIdx, grid) in grids) {
            states[roomIdx] = RoomGridState(
                grid = grid,
                coveredByKey = coveredPerRoom[roomIdx].orEmpty()
            )
        }
        return states
    }

    private fun findCellForPoint(grid: RoomGrid, p: Point2D): GridCell? {
        val col = floor((p.x - grid.minX) / grid.cellWidth).toInt().coerceIn(0, grid.cols - 1)
        val row = floor((p.y - grid.minY) / grid.cellHeight).toInt().coerceIn(0, grid.rows - 1)
        grid.cellAt(col, row)?.let { return it }

        // Для невыпуклых комнат (например, вырез у коридора), если точка чуть смещена — ближайшая ячейка
        var best: GridCell? = null
        var bestDist = Float.POSITIVE_INFINITY
        for (cell in grid.cells) {
            val dx = when {
                p.x < cell.minX -> cell.minX - p.x
                p.x > cell.maxX -> p.x - cell.maxX
                else -> 0f
            }
            val dy = when {
                p.y < cell.minY -> cell.minY - p.y
                p.y > cell.maxY -> p.y - cell.maxY
                else -> 0f
            }
            val d = hypot(dx, dy)
            if (d < bestDist) {
                bestDist = d
                best = cell
            }
        }
        return if (bestDist <= 0.65f) best else null
    }
}
