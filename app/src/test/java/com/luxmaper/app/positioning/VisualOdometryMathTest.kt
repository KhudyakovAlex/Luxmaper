package com.luxmaper.app.positioning

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class VisualOdometryMathTest {

    private val intrinsics90 = CameraIntrinsics(
        width = 160,
        height = 120,
        fx = 90f,
        fy = 90f,
        cx = 80f,
        cy = 60f,
        sensorOrientationDeg = 90
    )

    @Test
    fun pixelToDeviceRay_roundTripExact() {
        val ray = VisualOdometryTracker.pixelToDeviceRay(110f, 40f, intrinsics90)
        val back = VisualOdometryTracker.deviceRayToPixel(ray, intrinsics90)
        assertNotNull(back)
        assertEquals(110f, back!!.first, 0.01f)
        assertEquals(40f, back.second, 0.01f)
    }

    @Test
    fun pureRotation_yieldsZeroFloorDisplacement() {
        // Телефон смотрит вперёд (вертикально: +Y_dev = +Z_world, -Z_dev = +Y_world, +X_dev = +X_world)
        // R1: device upright facing North
        val r1 = floatArrayOf(
            1f, 0f, 0f,
            0f, 0f, -1f,
            0f, 1f, 0f
        )
        // Поворот на 15° вправо вокруг вертикальной оси Z_world
        val a = Math.toRadians(15.0).toFloat()
        val c = cos(a)
        val s = sin(a)
        val r2 = floatArrayOf(
            c, 0f, -s,
            -s, 0f, -c,
            0f, 1f, 0f
        )

        // Точка на полу в нижней части портретного кадра (для sensorOrientation=90: u > cx -> -Y_dev -> вниз!)
        val rayDev1 = VisualOdometryTracker.pixelToDeviceRay(120f, 60f, intrinsics90)
        val rayWorld1 = VisualOdometryTracker.multiplyMat3Vec3(r1, rayDev1)
        val floor1 = VisualOdometryTracker.projectWorldRayToFloor(rayWorld1, 1.15f)
        assertNotNull(floor1)

        // После чистого поворота без шага та же мировая точка попадает в новый пиксель:
        val rayDev2 = VisualOdometryTracker.multiplyMat3TransposeVec3(r2, rayWorld1)
        val px2 = VisualOdometryTracker.deviceRayToPixel(rayDev2, intrinsics90)
        assertNotNull(px2)

        val rayWorld2 = VisualOdometryTracker.multiplyMat3Vec3(
            r2,
            VisualOdometryTracker.pixelToDeviceRay(px2!!.first, px2.second, intrinsics90)
        )
        val floor2 = VisualOdometryTracker.projectWorldRayToFloor(rayWorld2, 1.15f)
        assertNotNull(floor2)

        assertEquals(0f, floor1!!.first - floor2!!.first, 0.001f)
        assertEquals(0f, floor1.second - floor2.second, 0.001f)
    }
}
