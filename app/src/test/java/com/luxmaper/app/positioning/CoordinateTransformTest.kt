package com.luxmaper.app.positioning

import com.luxmaper.app.model.ArPose2D
import com.luxmaper.app.model.Point2D
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.math.PI

class CoordinateTransformTest {

    @Test
    fun onePointCalibration_walkForwardMatchesHeading() {
        // Пользователь стоит в (5.40, 6.80) и смотрит вправо (90° по плану),
        // при этом в ARCore он смотрит вдоль -Z (heading = 0).
        val startAr = ArPose2D(x = 0f, z = 0f, headingRad = 0f)
        val transform = CoordinateTransform.fromOnePointAndHeading(
            arPose = startAr,
            planPoint = Point2D(5.40f, 6.80f),
            planHeadingDeg = 90f
        )

        // Прошёл 2 метра вперёд по ARCore (z = -2.0)
        val movedAr = ArPose2D(x = 0f, z = -2.0f, headingRad = 0f)
        val mapped = transform.arToPlan(movedAr)

        // Должен сместиться на +2.0 м вправо по плану (X = 7.40, Y = 6.80)
        assertEquals(7.40f, mapped.x, 0.001f)
        assertEquals(6.80f, mapped.y, 0.001f)
        assertEquals((PI / 2.0).toFloat(), mapped.headingRad, 0.001f)
    }

    @Test
    fun twoPointCalibration_alignsRotationAndPosition() {
        // В ARCore пользователь прошёл от (1, 1) до (1, -2) (3 м вдоль -Z)
        // На плане это соответствует пути от (5.4, 6.8) до (5.4, 3.8) (3 м вверх)
        val ar1 = ArPose2D(1f, 1f, 0f)
        val ar2 = ArPose2D(1f, -2f, 0f)
        val plan1 = Point2D(5.4f, 6.8f)
        val plan2 = Point2D(5.4f, 3.8f)

        val result = CoordinateTransform.fromTwoPoints(ar1, ar2, plan1, plan2)
        assertNotNull(result)
        val (transform, error) = result!!
        assertEquals(0f, error, 0.001f)

        // Шаг на 1 метр вправо в ARCore (x = 2, z = -2) -> (6.4, 3.8) на плане
        val mapped = transform.arToPlan(ArPose2D(2f, -2f, 0f))
        assertEquals(6.4f, mapped.x, 0.001f)
        assertEquals(3.8f, mapped.y, 0.001f)
    }

    @Test
    fun headingFromCameraAxes_consistentWhenFlatOrVertical() {
        // Вертикально, смотрим вдоль -Z: yAxis=(0,1,0), zAxis=(0,0,1) -> 0°
        assertEquals(0f, CoordinateTransform.headingFromCameraAxes(0f, 0f, 0f, 1f), 0.001f)
        // Горизонтально экраном вверх, верх экрана вдоль -Z: yAxis=(0,0,-1), zAxis=(0,1,0) -> 0°
        assertEquals(0f, CoordinateTransform.headingFromCameraAxes(0f, -1f, 0f, 0f), 0.001f)
        // Горизонтально экраном вверх, поворот на 90° вправо (+X): yAxis=(1,0,0), zAxis=(0,1,0) -> +pi/2
        assertEquals(
            (PI / 2.0).toFloat(),
            CoordinateTransform.headingFromCameraAxes(1f, 0f, 0f, 0f),
            0.001f
        )
    }
}
