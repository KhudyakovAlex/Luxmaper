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
}
