package com.luxmaper.app.positioning

import com.luxmaper.app.model.ArPose2D
import com.luxmaper.app.model.SampleFloorPlans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DoorAnchoringTest {

    private val plan = SampleFloorPlans.userSketchPlan()

    // AR (x, z) совпадает с планом (x, y)
    private val identity = CoordinateTransform(0f, 0f, 0f, 0f, rotationRad = 0f)

    @Test
    fun crossingBesideDoor_isPulledIntoDoorway() {
        val da = DoorAnchoring(plan)
        // Трек идёт в Комнату 1 на Y=2.95 — ниже проёма (Y=1.9..2.7) на 25 см
        assertNull(da.update(identity, ArPose2D(3.9f, 2.95f, 0f), 0L))
        val corr = da.update(identity, ArPose2D(3.2f, 2.95f, 0f), 33L)

        assertNotNull(corr)
        corr!!
        assertEquals(3.55f, corr.corrected.x, 0.001f)
        // Центр 2.30, допуск ±0.20, у узкой двери подтяжка к центру 50% → 2.40
        assertEquals(2.40f, corr.corrected.y, 0.001f)
        assertEquals(identity.rotationRad, corr.transform.rotationRad, 0f)
        assertEquals(identity.scale, corr.transform.scale, 0f)

        // Весь трек сдвигается на одну и ту же поправку
        val after = corr.transform.arToPlan(ArPose2D(3.2f, 2.95f, 0f))
        assertEquals(3.2f, after.x, 0.001f)
        assertEquals(2.40f, after.y, 0.001f)
    }

    @Test
    fun crossingThroughDoorCenter_keepsPosition() {
        val da = DoorAnchoring(plan)
        da.update(identity, ArPose2D(3.9f, 2.3f, 0f), 0L)
        val corr = da.update(identity, ArPose2D(3.2f, 2.3f, 0f), 33L)!!
        assertEquals(0f, corr.shiftMeters, 0.001f)
    }

    @Test
    fun room3Doorway_pulledTowardCenter() {
        val da = DoorAnchoring(plan)
        // Проём Комнаты 3: Y=5.35..6.15 (центр 5.75); проход на Y=5.25 → допуск ±0.20, подтяжка 50% → 5.65
        da.update(identity, ArPose2D(5.4f, 5.25f, 0f), 0L)
        val corr = da.update(identity, ArPose2D(4.5f, 5.25f, 0f), 33L)!!
        assertEquals(4.95f, corr.corrected.x, 0.001f)
        assertEquals(5.65f, corr.corrected.y, 0.001f)
    }

    @Test
    fun farFromDoor_noCorrection() {
        val da = DoorAnchoring(plan)
        // Пересечение линии X=3.55 на Y=0.8 — дальше 60 см от проёма
        da.update(identity, ArPose2D(3.9f, 0.8f, 0f), 0L)
        assertNull(da.update(identity, ArPose2D(3.2f, 0.8f, 0f), 33L))
    }

    @Test
    fun sameDoorWithinCooldown_ignored() {
        val da = DoorAnchoring(plan)
        da.update(identity, ArPose2D(3.9f, 2.3f, 0f), 0L)
        val first = da.update(identity, ArPose2D(3.2f, 2.3f, 0f), 33L)!!
        assertNull(da.update(first.transform, ArPose2D(3.9f, 2.3f, 0f), 500L))
    }

    @Test
    fun enteringRoom4_notHijackedByRoom3Door() {
        val da = DoorAnchoring(plan)
        // Вход в Комнату 4 на Y=6.72 пересекает линию X=4.95 ниже проёма Комнаты 3 (Y=5.35..6.15) на 57 см
        assertNull(da.update(identity, ArPose2D(5.15f, 6.72f, 0f), 0L))
        assertNull(da.update(identity, ArPose2D(4.85f, 6.72f, 0f), 33L))
    }
}
