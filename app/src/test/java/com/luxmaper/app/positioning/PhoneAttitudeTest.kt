package com.luxmaper.app.positioning

import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneAttitudeTest {

    @Test
    fun cameraUp_screenDown_pointsAtCeiling() {
        val r = FloatArray(9)
        r[8] = -1f
        assertEquals(1f, PhoneAttitude.cameraUpComponent(r), 0.001f)
    }

    @Test
    fun cameraUp_screenUp_pointsAtFloor() {
        val r = FloatArray(9)
        r[8] = 1f
        assertEquals(-1f, PhoneAttitude.cameraUpComponent(r), 0.001f)
    }

    @Test
    fun headingRad_verticalAndFlatFacingNorthAndEast() {
        // Вертикально, камера на Север (+Y), верх экрана вверх (+Z):
        // +Y_dev = (0,0,1), +Z_dev = (0,-1,0) -> fwd = (0, 1) -> 0 rad
        val verticalNorth = floatArrayOf(
            1f, 0f, 0f,
            0f, 0f, -1f,
            0f, 1f, 0f
        )
        assertEquals(0f, PhoneAttitude.headingRad(verticalNorth), 0.001f)

        // Горизонтально экраном вверх, верх экрана на Восток (+X):
        // +Y_dev = (1,0,0), +Z_dev = (0,0,1) -> fwd = (1, 0) -> +pi/2
        val flatEast = floatArrayOf(
            0f, 1f, 0f,
            -1f, 0f, 0f,
            0f, 0f, 1f
        )
        assertEquals((Math.PI / 2.0).toFloat(), PhoneAttitude.headingRad(flatEast), 0.001f)
    }
}
