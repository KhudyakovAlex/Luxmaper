package com.luxmaper.app.photometry

import com.luxmaper.app.calibration.CalibrationCurve
import com.luxmaper.app.calibration.CalibrationPoint
import com.luxmaper.app.calibration.CalibrationStatus
import com.luxmaper.app.calibration.Main90Calibration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotometryAndCalibrationTest {

    @Test
    fun rawSignalIsInvariantToAutoExposure() {
        val s1 = PhotometryMath.computeRawSignal(
            meanLinearY = 0.25,
            exposureTimeNs = 20_000_000L,
            iso = 100,
            aperture = 2.0f
        )
        val s2 = PhotometryMath.computeRawSignal(
            meanLinearY = 0.25,
            exposureTimeNs = 10_000_000L,
            iso = 200,
            aperture = 2.0f
        )
        assertEquals(s1, s2, 1e-9)

        val sBright = PhotometryMath.computeRawSignal(
            meanLinearY = 0.25,
            exposureTimeNs = 10_000_000L,
            iso = 100,
            aperture = 2.0f
        )
        assertEquals(s1 * 2.0, sBright, 1e-9)
    }

    @Test
    fun srgbLinearizationEndpointsAndMidpoint() {
        assertEquals(0.0, PhotometryMath.srgbToLinear(0.0), 1e-9)
        assertEquals(1.0, PhotometryMath.srgbToLinear(1.0), 1e-9)
        val mid = PhotometryMath.srgbToLinear(0.5)
        assertTrue(mid in 0.21..0.22)
    }

    @Test
    fun multiPointLogLogInterpolationMatchesExactAndIntermediate() {
        val points = listOf(
            CalibrationPoint(1, rawSignal = 0.1, referenceLux = 10.0),
            CalibrationPoint(2, rawSignal = 1.0, referenceLux = 100.0),
            CalibrationPoint(3, rawSignal = 10.0, referenceLux = 1000.0)
        )
        val curve = CalibrationCurve(points)

        val at1 = curve.evaluate(1.0)
        assertEquals(CalibrationStatus.CALIBRATED, at1.status)
        assertEquals(100.0, at1.lux, 1e-6)

        val mid = curve.evaluate(0.316227766)
        assertEquals(CalibrationStatus.CALIBRATED, mid.status)
        assertEquals(31.6227766, mid.lux, 1e-3)

        val high = curve.evaluate(20.0)
        assertEquals(CalibrationStatus.EXTRAPOLATED_HIGH, high.status)
        assertEquals(2000.0, high.lux, 1e-3)

        val low = curve.evaluate(0.05)
        assertEquals(CalibrationStatus.EXTRAPOLATED_LOW, low.status)
        assertEquals(5.0, low.lux, 1e-3)
    }

    @Test
    fun serializationRoundTrip() {
        val original = listOf(
            CalibrationPoint(10L, 0.25, 42.5, 1000L),
            CalibrationPoint(20L, 4.5, 980.0, 2000L)
        )
        val encoded = CalibrationCurve.serialize(original)
        val decoded = CalibrationCurve.deserialize(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun exposureStepsCoverHalfPeriodsOf50Hz() {
        val steps = PhotometryMath.buildExposureSteps(41_868L, 342_781_075L)
        assertTrue(steps.size >= 5)
        assertTrue(steps.first() >= 41_868L)
        assertTrue(steps.last() <= 342_781_075L)
        for (i in 0 until steps.size - 1) {
            assertTrue(steps[i] < steps[i + 1])
        }
        val backSteps = PhotometryMath.buildExposureSteps(38_476L, 33_536_611_620L)
        assertEquals(400_000_000L, backSteps.last())
        assertTrue(backSteps.contains(10_000_000L))
        assertTrue(backSteps.contains(20_000_000L))
        assertEquals(0, PhotometryMath.sectorIndexForLux(5.0))
        assertEquals(3, PhotometryMath.sectorIndexForLux(100.0))
        assertEquals(6, PhotometryMath.sectorIndexForLux(700.0))
        assertEquals(10.0, PhotometryMath.computeSpreadPercent(listOf(95.0, 105.0)), 1e-6)
        assertEquals(128.0 / 255.0, PhotometryMath.byteYToLinear(128, alreadyLinear = true), 1e-9)
    }

    @Test
    fun linearEvaluationProducesStrictLineThroughOrigin() {
        val curve = CalibrationCurve(
            listOf(
                CalibrationPoint(1, 0.001, 10.0),
                CalibrationPoint(2, 0.01, 100.0),
                CalibrationPoint(3, 0.1, 1000.0)
            )
        )
        assertEquals(10_000.0, curve.linearSlope(), 1e-3)
        assertEquals(250.0, curve.evaluateLinear(0.025).lux, 1e-3)
    }

    @Test
    fun main90BackupScalesThe650PointTo6500() {
        val points = Main90Calibration.points()
        assertEquals(9, points.size)
        val bright = points.first { it.id == Main90Calibration.X10_POINT_ID }
        assertEquals(6500.0, bright.referenceLux, 1e-6)
        val curve = CalibrationCurve(points)
        val raw = 0.010937831684626632
        val lux = curve.evaluateLinear(raw).lux
        assertEquals(CalibrationStatus.CALIBRATED, curve.evaluateLinear(raw).status)
        assertTrue(lux > raw * PhotometryMath.DEFAULT_UNCALIBRATED_FACTOR * 10)
    }

    @Test
    fun emptyCurveUsesUncalibratedFactor() {
        val curve = CalibrationCurve(emptyList())
        val linear = curve.evaluateLinear(2.0)
        assertEquals(CalibrationStatus.UNCALIBRATED, linear.status)
        assertEquals(500.0, linear.lux, 1e-9)
    }

    @Test
    fun cieYWeightsMatchRec709FromSrgbXyzMatrix() {
        val xyzToSrgb = doubleArrayOf(
            3.2404542, -1.5371385, -0.4985314,
            -0.9692660, 1.8760108, 0.0415560,
            0.0556434, -0.2040259, 1.0572252
        )
        val w = PhotometryMath.computeCieYWeights(xyzToSrgb)
        assertTrue(w.fromCameraMatrix)
        assertEquals(0.2126, w.wR, 1e-3)
        assertEquals(0.7152, w.wG, 1e-3)
        assertEquals(0.0722, w.wB, 1e-3)
        assertEquals(1.0, w.wR + w.wG + w.wB, 1e-9)

        val cal = doubleArrayOf(
            2.0, 0.0, 0.0,
            0.0, 1.0, 0.0,
            0.0, 0.0, 1.0
        )
        val wCal = PhotometryMath.computeCieYWeights(xyzToSrgb, cal)
        assertTrue(wCal.fromCameraMatrix)
        assertEquals(1.0, wCal.wR + wCal.wG + wCal.wB, 1e-9)
        assertEquals((0.2126 / 2.0) / 0.7152, wCal.wR / wCal.wG, 1e-3)

        val fallback = PhotometryMath.computeCieYWeights(DoubleArray(9) { 0.0 })
        assertFalse(fallback.fromCameraMatrix)
        assertEquals(PhotometryMath.DEFAULT_CIE_Y_WEIGHTS, fallback)
    }

    @Test
    fun bayerMeansToCieYHandlesAllCfaPatterns() {
        val w = PhotometryMath.DEFAULT_CIE_Y_WEIGHTS
        val r = 0.8
        val g = 0.5
        val b = 0.2
        val expected = w.wR * r + w.wG * g + w.wB * b

        assertEquals(expected, PhotometryMath.bayerMeansToCieY(r, g, g, b, BayerPattern.RGGB, w), 1e-9)
        assertEquals(expected, PhotometryMath.bayerMeansToCieY(g, r, b, g, BayerPattern.GRBG, w), 1e-9)
        assertEquals(expected, PhotometryMath.bayerMeansToCieY(g, b, r, g, BayerPattern.GBRG, w), 1e-9)
        assertEquals(expected, PhotometryMath.bayerMeansToCieY(b, g, g, r, BayerPattern.BGGR, w), 1e-9)
    }
}
