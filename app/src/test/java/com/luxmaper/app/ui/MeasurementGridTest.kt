package com.luxmaper.app.ui

import com.luxmaper.app.model.MeasurementPoint
import com.luxmaper.app.model.Point2D
import com.luxmaper.app.model.SampleFloorPlans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeasurementGridTest {

    @Test
    fun buildRoomGrids_dividesRoomsUniformlyUpTo1m() {
        val plan = SampleFloorPlans.userSketchPlan()
        val grids = MeasurementGridMath.buildRoomGrids(plan, maxCellMeters = 1.0f)

        // Комната 1: 3.40 × 2.80 м → 4 × 3 = 12 равных ячеек (0.85 × 0.933 м)
        val room1 = grids[0]!!
        assertEquals(4, room1.cols)
        assertEquals(3, room1.rows)
        assertEquals(12, room1.cells.size)
        assertTrue(room1.cellWidth <= 1.0f + 1e-4f)
        assertTrue(room1.cellHeight <= 1.0f + 1e-4f)

        // Все ячейки всех комнат <= 1.0 м и центры внутри полигонов
        for ((roomIdx, grid) in grids) {
            val poly = plan.rooms[roomIdx].polygon
            assertTrue(grid.cellWidth <= 1.0f + 1e-4f)
            assertTrue(grid.cellHeight <= 1.0f + 1e-4f)
            for (cell in grid.cells) {
                assertTrue(LuxHeatmapMath.pointInPolygon(Point2D(cell.centerX, cell.centerY), poly))
            }
        }
    }

    @Test
    fun assignMeasurements_picksClosestToCellCenter() {
        val plan = SampleFloorPlans.userSketchPlan()
        val grids = MeasurementGridMath.buildRoomGrids(plan, maxCellMeters = 1.0f)
        val room1 = grids[0]!!
        val targetCell = room1.cellAt(0, 0)!!

        // Два замера в одной ячейке: второй ближе к центру
        val farPoint = MeasurementPoint(
            id = 1,
            position = Point2D(targetCell.minX + 0.05f, targetCell.minY + 0.05f),
            timestampMs = 1000L,
            lux = 50f
        )
        val nearPoint = MeasurementPoint(
            id = 2,
            position = Point2D(targetCell.centerX + 0.02f, targetCell.centerY - 0.01f),
            timestampMs = 2000L,
            lux = 220f
        )
        // И третий замер, дальше второго
        val midPoint = MeasurementPoint(
            id = 3,
            position = Point2D(targetCell.centerX + 0.25f, targetCell.centerY),
            timestampMs = 3000L,
            lux = 90f
        )

        val states = MeasurementGridMath.assignMeasurements(
            grids = grids,
            floorPlan = plan,
            points = listOf(farPoint, nearPoint, midPoint)
        )
        val room1State = states[0]!!
        assertEquals(1, room1State.coveredCount)
        assertEquals(12, room1State.totalCount)

        val chosen = room1State.measurementAt(0, 0)
        assertNotNull(chosen)
        assertEquals(2, chosen!!.point.id)
        assertEquals(220f, chosen.point.lux!!, 0.001f)

        // Соседняя ячейка остаётся необойдённой
        assertFalse(room1State.isCovered(room1.cellAt(1, 0)!!))
    }

    @Test
    fun interpolateGridBilinear_cornerWallMatchesCornerCellWithoutBullseye() {
        val plan = SampleFloorPlans.userSketchPlan()
        val grids = MeasurementGridMath.buildRoomGrids(plan, maxCellMeters = 1.0f)
        val room2 = grids[1]!! // 4 x 3

        // В центре комнаты ярко (300 лк), в правом верхнем углу темно (30 лк)
        val points = listOf(
            MeasurementPoint(1, Point2D(room2.cellAt(1, 1)!!.centerX, room2.cellAt(1, 1)!!.centerY), 1L, 300f),
            MeasurementPoint(2, Point2D(room2.cellAt(2, 1)!!.centerX, room2.cellAt(2, 1)!!.centerY), 2L, 300f),
            MeasurementPoint(3, Point2D(room2.cellAt(3, 0)!!.centerX, room2.cellAt(3, 0)!!.centerY), 3L, 30f),
            MeasurementPoint(4, Point2D(room2.cellAt(2, 0)!!.centerX, room2.cellAt(2, 0)!!.centerY), 4L, 150f),
            MeasurementPoint(5, Point2D(room2.cellAt(3, 1)!!.centerX, room2.cellAt(3, 1)!!.centerY), 5L, 50f)
        )
        val state = MeasurementGridMath.assignMeasurements(grids, plan, points)[1]!!
        val corner = room2.cellAt(3, 0)!!

        // У внешней стены правого верхнего угла цвет остаётся ровно 30 лк (не перетягивается центром)
        val atOuterCorner = LuxHeatmapMath.interpolateGridBilinear(corner.maxX - 0.01f, corner.minY + 0.01f, state)!!
        assertEquals(30f, atOuterCorner, 0.01f)

        // Ровно посередине между (2,0)=150 и (3,0)=30 — среднее 90 лк
        val midTop = LuxHeatmapMath.interpolateGridBilinear(
            (room2.cellAt(2, 0)!!.centerX + corner.centerX) * 0.5f,
            corner.centerY,
            state
        )!!
        assertEquals(90f, midTop, 0.01f)
    }
}
