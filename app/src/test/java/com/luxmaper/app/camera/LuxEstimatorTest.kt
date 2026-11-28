package com.luxmaper.app.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LuxEstimatorTest {

    @Test
    fun estimate_scalesWithBrightnessAndExposure() {
        val lux = LuxEstimator.estimate(
            meanLuma = 0.5f,
            exposureNs = 10_000_000L,
            iso = 100
        )
        assertEquals(1250f, lux!!, 0.5f)
    }

    @Test
    fun estimate_rejectsMissingExposure() {
        assertNull(LuxEstimator.estimate(0.4f, 0L, 100))
        assertNull(LuxEstimator.estimate(0.4f, 10_000_000L, 0))
    }

    @Test
    fun average_usesAllSamples() {
        assertEquals(30f, LuxEstimator.average(listOf(10f, 20f, 60f))!!, 0.01f)
        assertNull(LuxEstimator.average(emptyList()))
    }
}
