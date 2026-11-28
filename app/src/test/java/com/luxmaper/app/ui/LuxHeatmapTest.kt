package com.luxmaper.app.ui

import com.luxmaper.app.model.Point2D
import com.luxmaper.app.model.SampleFloorPlans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LuxHeatmapTest {

    @Test
    fun assignRoomIndex_insideAndNearWall() {
        val plan = SampleFloorPlans.userSketchPlan()
        // Центр Комнаты 1
        assertEquals(0, LuxHeatmapMath.assignRoomIndex(Point2D(1.5f, 1.5f), plan.rooms))
        // Чуть выше северной стены Комнаты 2 (погрешность AR ~20 см) -> привязывается к Комнате 2
        assertEquals(1, LuxHeatmapMath.assignRoomIndex(Point2D(9.0f, -0.15f), plan.rooms))
        // Далеко за пределами квартиры -> null
        assertNull(LuxHeatmapMath.assignRoomIndex(Point2D(20f, 20f), plan.rooms))
    }

    @Test
    fun pointInPolygon_handlesNonConvexCorridor() {
        val corridor = SampleFloorPlans.userSketchPlan().rooms.first { it.name == "Коридор" }.polygon
        assertTrue(LuxHeatmapMath.pointInPolygon(Point2D(5.7f, 5.0f), corridor))
        assertTrue(LuxHeatmapMath.pointInPolygon(Point2D(4.2f, 2.3f), corridor))
        // Вырез в углу (Комната 3) не принадлежит коридору
        assertFalse(LuxHeatmapMath.pointInPolygon(Point2D(3.0f, 5.0f), corridor))
    }

    @Test
    fun interpolateIdw_singleAndTwoPoints() {
        val single = listOf(LuxSample(1f, 1f, 120f))
        assertEquals(120f, LuxHeatmapMath.interpolateIdw(3f, 2f, single), 0.01f)

        val pair = listOf(
            LuxSample(0f, 0f, 100f),
            LuxSample(2f, 0f, 300f)
        )
        // Ровно посередине — среднее
        assertEquals(200f, LuxHeatmapMath.interpolateIdw(1f, 0f, pair), 0.01f)
        // В самой точке 1 — почти 100
        assertEquals(100f, LuxHeatmapMath.interpolateIdw(0f, 0f, pair), 1.0f)
    }

    @Test
    fun luxColorScale_keyStopsMatchSpec() {
        assertEquals(0xFF1D4ED8.toInt(), LuxColorScale.argb(0f, 255))
        assertEquals(0xFF16A34A.toInt(), LuxColorScale.argb(50f, 255))
        assertEquals(0xFFFACC15.toInt(), LuxColorScale.argb(100f, 255))
        assertEquals(0xFFF97316.toInt(), LuxColorScale.argb(250f, 255))
        assertEquals(0xFFDC2626.toInt(), LuxColorScale.argb(500f, 255))
        assertEquals(0xFFDC2626.toInt(), LuxColorScale.argb(900f, 255))
    }
}
