package com.luxophone.app.photometry

import kotlin.math.pow

/**
 * Результат анализа одного кадра с фронтальной камеры.
 */
data class FrameSample(
    val timestampNs: Long,
    val meanY: Double,            // Средняя яркость Y в диапазоне [0..255]
    val meanLinearY: Double,      // Средняя линеаризованная яркость [0..1]
    val exposureTimeNs: Long,     // Выдержка в наносекундах
    val iso: Int,                 // Чувствительность ISO
    val aperture: Float,          // Диафрагма f/N
    val postRawBoost: Int,        // Цифровое усиление (100 = 1.0x)
    val overexposedFraction: Double,
    val underexposedFraction: Double,
    val rawSignal: Double,        // Инвариантный к экспозиции сырой индекс (центр 50%)
    val rawSignal90: Double = rawSignal, // Сырой индекс по 90% площади кадра
    val isManualSensor: Boolean = false,
    val isLinearTonemap: Boolean = false,
    val isFixedAwb: Boolean = false,
    val isFixedFocus: Boolean = false,
    val exposureStepIndex: Int = 0,
    val exposureStepCount: Int = 0,
    val isCieYWeighted: Boolean = false
)

/**
 * Нормированные веса (wR + wG + wB = 1) для расчёта фотометрической яркости CIE Y (кривая V(λ))
 * из линейных каналов R, G, B матрицы сенсора.
 */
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

    /**
     * Ориентировочный коэффициент перевода rawSignal -> люксы без калибровки.
     * Реальное значение зависит от сенсора, объектива и рассеивателя и уточняется калибровкой.
     */
    const val DEFAULT_UNCALIBRATED_FACTOR = 250.0

    /**
     * Сетка выдержек кратно 10 мс (полупериод 50 Гц сети) для диапазона 0..700 лк
     * без мерцания ламп + запасная короткая ступень 2 мс от пересвета на ярком свету.
     */
    private val PREFERRED_EXPOSURE_STEPS_NS = longArrayOf(
        2_000_000L,     // 1/500 с (резерв при >700 лк)
        10_000_000L,    // 10 мс  (1 полупериод 50 Гц)
        20_000_000L,    // 20 мс  (1 период 50 Гц)
        40_000_000L,    // 40 мс  (2 периода 50 Гц)
        100_000_000L,   // 100 мс (5 периодов 50 Гц)
        200_000_000L,   // 200 мс (10 периодов 50 Гц)
        400_000_000L    // 400 мс (20 периодов 50 Гц)
    )

    /**
     * Границы 7 калибровочных секций (8 чисел на стыках) для диапазона 0..700 лк.
     * Секции: [0..10], [10..25], [25..60], [60..140], [140..280], [280..480], [480..700+].
     */
    val CALIBRATION_SECTOR_BOUNDS = intArrayOf(0, 10, 25, 60, 140, 280, 480, 700)

    /**
     * Определяет индекс секции (0..6) по эталонному значению люксов.
     */
    fun sectorIndexForLux(lux: Double): Int {
        for (i in 0 until CALIBRATION_SECTOR_BOUNDS.size - 2) {
            if (lux < CALIBRATION_SECTOR_BOUNDS[i + 1]) {
                return i
            }
        }
        return CALIBRATION_SECTOR_BOUNDS.size - 2
    }

    /**
     * Относительный разброс выборки в процентах: (max - min) / mean * 100%.
     */
    fun computeSpreadPercent(samples: List<Double>): Double {
        if (samples.size < 2) return 0.0
        val mean = samples.average()
        if (mean <= 0.0) return 0.0
        val minV = samples.minOrNull() ?: return 0.0
        val maxV = samples.maxOrNull() ?: return 0.0
        return ((maxV - minV) / mean * 100.0).coerceAtLeast(0.0)
    }

    /**
     * Таблица быстрого перевода sRGB (0..255) в линейную яркость (0..1).
     */
    private val srgbToLinearLut = DoubleArray(256) { i ->
        srgbToLinear(i / 255.0)
    }

    /**
     * Строит набор дискретных ступеней выдержки в пределах аппаратного диапазона сенсора.
     */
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

    /**
     * Обратная гамма-коррекция sRGB (IEC 61966-2-1).
     */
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

    /**
     * Вычисляет сырой фотометрический сигнал, инвариантный к экспозиции камеры:
     *   rawSignal = (meanLinearY * N^2) / (t_sec * ISO * (boost / 100))
     */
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

    /**
     * Запасные веса CIE Y (Rec.709 / sRGB), если заводская матрица Camera2 недоступна.
     */
    val DEFAULT_CIE_Y_WEIGHTS = CieYWeights(
        wR = 0.2126,
        wG = 0.7152,
        wB = 0.0722,
        fromCameraMatrix = false
    )

    /**
     * Вычисляет нормированные веса CIE Y (кривая видности глаза V(λ)) из матриц Camera2/DNG:
     *   RGB_sensor = calibrationTransform * colorTransform * XYZ
     *   => XYZ = (calibrationTransform * colorTransform)^(-1) * RGB_sensor
     * Вторая строка обратной матрицы даёт CIE Y = wR * R + wG * G + wB * B.
     * Веса нормируются так, чтобы wR + wG + wB = 1.0 (масштаб поглощается калибровкой люксметра).
     */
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
        if (!det.isFinite() || kotlin.math.abs(det) < 1e-6) {
            return DEFAULT_CIE_Y_WEIGHTS
        }

        // Строка 1 (CIE Y) обратной матрицы M^(-1)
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

        // Защита от некорректных/повреждённых матриц HAL
        if (wG !in 0.2..1.5 || wR !in -0.5..1.0 || wB !in -0.5..0.8) {
            return DEFAULT_CIE_Y_WEIGHTS
        }
        return CieYWeights(wR = wR, wG = wG, wB = wB, fromCameraMatrix = true)
    }

    /**
     * Переводит 4 нормированных канала ячейки Байера 2x2 (c00, c01, c10, c11) в CIE Y.
     */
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

    /**
     * Форматирование выдержки для отображения в UI (например, "1/100 с" или "0.20 с").
     */
    fun formatExposureTime(exposureTimeNs: Long): String {
        if (exposureTimeNs <= 0L) return "—"
        val sec = exposureTimeNs / 1_000_000_000.0
        return when {
            sec >= 0.5 -> String.format("%.2f с", sec)
            else -> String.format("1/%.0f с", 1.0 / sec)
        }
    }
}
