package com.luxmaper.app.positioning

import com.luxmaper.app.model.Point2D
import com.luxmaper.app.model.SampleFloorPlans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloorPlanCollisionTest {

    private val plan = SampleFloorPlans.userSketchPlan()

    @Test
    fun stepThroughOpenDoorway_isAllowed() {
        // Проход из коридора (5.2, 4.8) в Комнату 3 (4.4, 4.8) через проём 160 см (Y=4.0..5.6)
        val from = Point2D(5.2f, 4.8f)
        val to = Point2D(4.4f, 4.8f)
        assertFalse(FloorPlanCollision.crossesAnyWall(plan, from, to))
        assertEquals(to, FloorPlanCollision.resolveStep(plan, from, to))
    }

    @Test
    fun stepThroughSolidWall_slidesAlongWall() {
        // Шаг по диагонали вправо-вверх из коридора (5.8, 5.0) сквозь правую стену коридора (X=6.2)
        val from = Point2D(5.8f, 5.0f)
        val to = Point2D(6.5f, 4.4f)
        assertTrue(FloorPlanCollision.crossesAnyWall(plan, from, to))

        val resolved = FloorPlanCollision.resolveStep(plan, from, to)
        // Не должен пересечь X=6.2, но должен продвинуться вверх до Y=4.4
        assertEquals(5.8f, resolved.x, 0.001f)
        assertEquals(4.4f, resolved.y, 0.001f)
    }

    @Test
    fun stepSlightlyOffDoorway_funnelsIntoRoom() {
        // Пользователь идёт влево из коридора (3.8, 2.7) в Комнату 1, чуть зацепив косяк у проёма (Y=1.8..2.6)
        val from = Point2D(3.8f, 2.7f)
        val to = Point2D(3.0f, 2.7f)
        val resolved = FloorPlanCollision.resolveStep(plan, from, to)
        // Воронка должна завести внутрь Комнаты 1 (x = 3.0) через середину проёма (y = 2.2)
        assertEquals(3.0f, resolved.x, 0.001f)
        assertEquals(2.2f, resolved.y, 0.001f)
    }
}
