package com.luxmaper.app.photometry

import kotlin.math.abs
import kotlin.math.pow

/**
 * Кадр основной камеры: сырой сигнал по центру 50% и по 90% площади.
 */
data class FrameSample(
    val timestampNs: Long,
    val meanY: Double,
    val meanLinearY: Double,
    val exposureTimeNs: Long,
    val iso: Int,
    val aperture: Float,
    val postRawBoost: Int,
    val overexposedFraction: Double,
    val underexposedFraction: Double,
    val rawSignal: Double,
    val rawSignal90: Double = rawSignal,
    val isManualSensor: Boolean = false,
    val isLinearTonemap: Boolean = false,
    val isFixedAwb: Boolean = false,
    val isFixedFocus: Boolean = false,
    val exposureStepIndex: Int = 0,
    val exposureStepCount: Int = 0,
    val isCieYWeighted: Boolean = false
)

data class CieYWeights(
    val wR: Double,
    val wG: Double,
    val wB: Double,
    val fromCameraMatrix: Boolean
)

enum class BayerPattern {
    RGGB, GRBG, GBRG, BGGR
}

object PhotometryMath {

    const val DEFAULT_UNCALIBRATED_FACTOR = 250.0

    private val PREFERRED_EXPOSURE_STEPS_NS = longArrayOf(
        2_000_000L,
        10_000_000L,
        20_000_000L,
        40_000_000L,
        100_000_000L,
        200_000_000L,
        400_000_000L
    )

    val CALIBRATION_SECTOR_BOUNDS = intArrayOf(0, 10, 25, 60, 140, 280, 480, 700)

    fun sectorIndexForLux(lux: Double): Int {
        for (i in 0 until CALIBRATION_SECTOR_BOUNDS.size - 2) {
            if (lux < CALIBRATION_SECTOR_BOUNDS[i + 1]) {
                return i
            }
        }
        return CALIBRATION_SECTOR_BOUNDS.size - 2
    }

    fun computeSpreadPercent(samples: List<Double>): Double {
        if (samples.size < 2) return 0.0
        val mean = samples.average()
        if (mean <= 0.0) return 0.0
        val minV = samples.minOrNull() ?: return 0.0
        val maxV = samples.maxOrNull() ?: return 0.0
        return ((maxV - minV) / mean * 100.0).coerceAtLeast(0.0)
    }

    private val srgbToLinearLut = DoubleArray(256) { i ->
        srgbToLinear(i / 255.0)
    }

    fun buildExposureSteps(minExposureNs: Long, maxExposureNs: Long): List<Long> {
        if (minExposureNs <= 0L || maxExposureNs <= minExposureNs) {
            return listOf(10_000_000L)
        }
        val cappedMax = maxExposureNs.coerceAtMost(400_000_000L)
        val steps = mutableListOf<Long>()
        for (preferred in PREFERRED_EXPOSURE_STEPS_NS) {
            if (preferred in minExposureNs..cappedMax) {
                steps.add(preferred)
            }
        }
        if (steps.isEmpty()) {
            var v = minExposureNs
            while (v <= cappedMax && steps.size < 8) {
                steps.add(v)
                v *= 2L
            }
        }
        return steps.distinct().sorted()
    }

    fun srgbToLinear(v: Double): Double {
        val c = v.coerceIn(0.0, 1.0)
        return if (c <= 0.04045) {
            c / 12.92
        } else {
            ((c + 0.055) / 1.055).pow(2.4)
        }
    }

    fun byteYToLinear(yByte: Int, alreadyLinear: Boolean = false): Double {
        val clamped = yByte.coerceIn(0, 255)
        return if (alreadyLinear) clamped / 255.0 else srgbToLinearLut[clamped]
    }

    fun computeRawSignal(
        meanLinearY: Double,
        exposureTimeNs: Long,
        iso: Int,
        aperture: Float,
        postRawBoost: Int = 100
    ): Double {
        if (meanLinearY <= 0.0 || exposureTimeNs <= 0L || iso <= 0 || aperture <= 0f) {
            return 0.0
        }
        val exposureSec = exposureTimeNs.toDouble() / 1_000_000_000.0
        val boostFactor = (postRawBoost.coerceAtLeast(100)).toDouble() / 100.0
        val denom = exposureSec * iso.toDouble() * boostFactor
        if (denom <= 0.0) return 0.0
        return (meanLinearY * aperture.toDouble() * aperture.toDouble()) / denom
    }

    val DEFAULT_CIE_Y_WEIGHTS = CieYWeights(
        wR = 0.2126,
        wG = 0.7152,
        wB = 0.0722,
        fromCameraMatrix = false
    )

    fun computeCieYWeights(
        colorTransform: DoubleArray?,
        calibrationTransform: DoubleArray? = null
    ): CieYWeights {
        if (colorTransform == null || colorTransform.size != 9) {
            return DEFAULT_CIE_Y_WEIGHTS
        }
        val m = if (calibrationTransform != null && calibrationTransform.size == 9) {
            multiply3x3(calibrationTransform, colorTransform)
        } else {
            colorTransform
        }
        if (m.any { !it.isFinite() }) return DEFAULT_CIE_Y_WEIGHTS

        val det = m[0] * (m[4] * m[8] - m[5] * m[7]) -
            m[1] * (m[3] * m[8] - m[5] * m[6]) +
            m[2] * (m[3] * m[7] - m[4] * m[6])
        if (!det.isFinite() || abs(det) < 1e-6) {
            return DEFAULT_CIE_Y_WEIGHTS
        }

        val rawWR = (m[5] * m[6] - m[3] * m[8]) / det
        val rawWG = (m[0] * m[8] - m[2] * m[6]) / det
        val rawWB = (m[2] * m[3] - m[0] * m[5]) / det

        val sum = rawWR + rawWG + rawWB
        if (!sum.isFinite() || sum <= 0.05 || rawWG <= 0.0) {
            return DEFAULT_CIE_Y_WEIGHTS
        }

        val wR = rawWR / sum
        val wG = rawWG / sum
        val wB = rawWB / sum

        if (wG !in 0.2..1.5 || wR !in -0.5..1.0 || wB !in -0.5..0.8) {
            return DEFAULT_CIE_Y_WEIGHTS
        }
        return CieYWeights(wR = wR, wG = wG, wB = wB, fromCameraMatrix = true)
    }

    fun bayerMeansToCieY(
        c00: Double,
        c01: Double,
        c10: Double,
        c11: Double,
        pattern: BayerPattern,
        weights: CieYWeights
    ): Double {
        val r: Double
        val g: Double
        val b: Double
        when (pattern) {
            BayerPattern.RGGB -> {
                r = c00
                g = (c01 + c10) * 0.5
                b = c11
            }
            BayerPattern.GRBG -> {
                r = c01
                g = (c00 + c11) * 0.5
                b = c10
            }
            BayerPattern.GBRG -> {
                r = c10
                g = (c00 + c11) * 0.5
                b = c01
            }
            BayerPattern.BGGR -> {
                r = c11
                g = (c01 + c10) * 0.5
                b = c00
            }
        }
        return (weights.wR * r + weights.wG * g + weights.wB * b).coerceAtLeast(0.0)
    }

    private fun multiply3x3(a: DoubleArray, b: DoubleArray): DoubleArray {
        val out = DoubleArray(9)
        for (row in 0..2) {
            for (col in 0..2) {
                out[row * 3 + col] =
                    a[row * 3] * b[col] +
                    a[row * 3 + 1] * b[3 + col] +
                    a[row * 3 + 2] * b[6 + col]
            }
        }
        return out
    }
}
