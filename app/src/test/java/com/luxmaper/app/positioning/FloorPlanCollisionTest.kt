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
        // Проход из коридора (5.4, 5.75) в Комнату 3 (4.5, 5.75) через проём 80 см (Y=5.35..6.15)
        val from = Point2D(5.4f, 5.75f)
        val to = Point2D(4.5f, 5.75f)
        assertFalse(FloorPlanCollision.crossesAnyWall(plan, from, to))
        assertEquals(to, FloorPlanCollision.resolveStep(plan, from, to))
    }

    @Test
    fun stepThroughSolidWall_slidesAlongWall() {
        // Шаг по диагонали вправо-вверх из коридора (5.9, 5.1) сквозь правую стену коридора (X=6.45)
        val from = Point2D(5.9f, 5.1f)
        val to = Point2D(6.6f, 4.5f)
        assertTrue(FloorPlanCollision.crossesAnyWall(plan, from, to))

        val resolved = FloorPlanCollision.resolveStep(plan, from, to)
        // Не должен пересечь X=6.45, но должен продвинуться вверх до Y=4.5
        assertEquals(5.9f, resolved.x, 0.001f)
        assertEquals(4.5f, resolved.y, 0.001f)
    }

    @Test
    fun stepSlightlyOffDoorway_funnelsIntoRoom() {
        // Пользователь идёт влево из коридора (3.9, 2.8) в Комнату 1, чуть зацепив косяк у проёма (Y=1.9..2.7)
        val from = Point2D(3.9f, 2.8f)
        val to = Point2D(3.1f, 2.8f)
        val resolved = FloorPlanCollision.resolveStep(plan, from, to)
        // Воронка должна завести внутрь Комнаты 1 (x = 3.1) через середину проёма (y = 2.3)
        assertEquals(3.1f, resolved.x, 0.001f)
        assertEquals(2.3f, resolved.y, 0.001f)
    }
}
