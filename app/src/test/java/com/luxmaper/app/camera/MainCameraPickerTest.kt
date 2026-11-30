package com.luxmaper.app.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MainCameraPickerTest {

    @Test
    fun picksMainNotUltrawideOrTele() {
        val chosen = MainCameraPicker.select(
            listOf(
                cam("uw", focal = 1.6f, fov = 118f, pixels = 8_000_000, raw = true),
                cam("main", focal = 5.2f, fov = 78f, pixels = 12_000_000, raw = true),
                cam("tele", focal = 14f, fov = 28f, pixels = 8_000_000, raw = true)
            )
        )
        assertEquals("main", chosen?.id)
    }

    @Test
    fun rejectsUltrawideOnly() {
        val chosen = MainCameraPicker.select(
            listOf(cam("uw", focal = 1.6f, fov = 118f, pixels = 8_000_000, raw = true))
        )
        assertNull(chosen)
    }

    @Test
    fun prefersRawInsideMainGroup() {
        val chosen = MainCameraPicker.select(
            listOf(
                cam("yuv", focal = 5.0f, fov = 80f, pixels = 12_000_000, raw = false),
                cam("raw", focal = 5.4f, fov = 76f, pixels = 8_000_000, raw = true)
            )
        )
        assertEquals("raw", chosen?.id)
    }

    @Test
    fun keepsNonPhysicalMainWhenPhysicalIsOnlyUltrawide() {
        val chosen = MainCameraPicker.select(
            listOf(
                cam("uw", focal = 1.6f, fov = 118f, pixels = 8_000_000, raw = true, physical = true),
                cam("main", focal = 5.2f, fov = 78f, pixels = 12_000_000, raw = true, physical = false)
            )
        )
        assertEquals("main", chosen?.id)
    }

    private fun cam(
        id: String,
        focal: Float,
        fov: Float,
        pixels: Int,
        raw: Boolean,
        physical: Boolean = true
    ) = MainCameraCandidate(
        id = id,
        focalMm = focal,
        fovDeg = fov,
        pixelCount = pixels,
        minAperture = 1.8f,
        hasManual = true,
        hasRaw = raw,
        physical = physical
    )
}
