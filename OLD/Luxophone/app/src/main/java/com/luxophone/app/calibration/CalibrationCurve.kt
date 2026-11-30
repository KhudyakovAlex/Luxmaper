package com.luxophone.app.calibration

import com.luxophone.app.photometry.PhotometryMath
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Одна калибровочная точка: измеренный камерой rawSignal и показание эталонного люксметра.
 */
data class CalibrationPoint(
    val id: Long,
    val rawSignal: Double,
    val referenceLux: Double,
    val timestampMs: Long = System.currentTimeMillis()
)

enum class CalibrationStatus {
    UNCALIBRATED,
    SINGLE_POINT,
    CALIBRATED,
    EXTRAPOLATED_LOW,
    EXTRAPOLATED_HIGH
}

data class CalibrationEvaluation(
    val lux: Double,
    val status: CalibrationStatus
)

/**
 * Многоточечная калибровочная кривая в логарифмических (log-log) координатах.
 *
 * Между соседними точками (r_i, L_i) и (r_{i+1}, L_{i+1}) применяется кусочно-степенная
 * интерполяция:
 *   ln(L) = ln(L_i) + k * (ln(r) - ln(r_i)),  где k = ln(L_{i+1}/L_i) / ln(r_{i+1}/r_i).
 *
 * Вне диапазона калибровки выполняется экстраполяция с ограничением наклона k in [0.5, 2.0],
 * чтобы защитить показания от численного разгона при шуме крайних точек.
 */
class CalibrationCurve(points: List<CalibrationPoint>) {

    val sortedPoints: List<CalibrationPoint> = points
        .filter { it.rawSignal > 0.0 && it.referenceLux > 0.0 }
        .sortedBy { it.rawSignal }

    fun evaluate(rawSignal: Double): CalibrationEvaluation {
        if (rawSignal <= 0.0) {
            val status = if (sortedPoints.isEmpty()) {
                CalibrationStatus.UNCALIBRATED
            } else {
                CalibrationStatus.EXTRAPOLATED_LOW
            }
            return CalibrationEvaluation(0.0, status)
        }

        if (sortedPoints.isEmpty()) {
            return CalibrationEvaluation(
                lux = rawSignal * PhotometryMath.DEFAULT_UNCALIBRATED_FACTOR,
                status = CalibrationStatus.UNCALIBRATED
            )
        }

        if (sortedPoints.size == 1) {
            val p = sortedPoints[0]
            val factor = p.referenceLux / p.rawSignal
            return CalibrationEvaluation(
                lux = rawSignal * factor,
                status = CalibrationStatus.SINGLE_POINT
            )
        }

        // Ниже минимальной точки -> экстраполяция по первому сегменту
        val first = sortedPoints.first()
        if (rawSignal < first.rawSignal) {
            val lux = interpolateLogLog(first, sortedPoints[1], rawSignal, clampSlope = true)
            return CalibrationEvaluation(lux, CalibrationStatus.EXTRAPOLATED_LOW)
        }

        // Выше максимальной точки -> экстраполяция по последнему сегменту
        val last = sortedPoints.last()
        if (rawSignal > last.rawSignal) {
            val prev = sortedPoints[sortedPoints.size - 2]
            val lux = interpolateLogLog(prev, last, rawSignal, clampSlope = true)
            return CalibrationEvaluation(lux, CalibrationStatus.EXTRAPOLATED_HIGH)
        }

        // Внутри диапазона -> кусочно-степенная интерполяция
        for (i in 0 until sortedPoints.size - 1) {
            val p0 = sortedPoints[i]
            val p1 = sortedPoints[i + 1]
            if (rawSignal <= p1.rawSignal) {
                val lux = interpolateLogLog(p0, p1, rawSignal, clampSlope = false)
                return CalibrationEvaluation(lux, CalibrationStatus.CALIBRATED)
            }
        }

        return CalibrationEvaluation(last.referenceLux, CalibrationStatus.CALIBRATED)
    }

    /**
     * Строго линейная модель lux = k * rawSignal.
     * Коэффициент k вычисляется как среднее геометрическое (referenceLux / rawSignal) по всем точкам,
     * что минимизирует относительную погрешность (%) равномерно от малых до больших люксов.
     */
    fun evaluateLinear(rawSignal: Double): CalibrationEvaluation {
        if (rawSignal <= 0.0) {
            val status = if (sortedPoints.isEmpty()) {
                CalibrationStatus.UNCALIBRATED
            } else {
                CalibrationStatus.CALIBRATED
            }
            return CalibrationEvaluation(0.0, status)
        }
        if (sortedPoints.isEmpty()) {
            return CalibrationEvaluation(
                lux = rawSignal * PhotometryMath.DEFAULT_UNCALIBRATED_FACTOR,
                status = CalibrationStatus.UNCALIBRATED
            )
        }
        val k = linearSlope()
        return CalibrationEvaluation(
            lux = (rawSignal * k).coerceAtLeast(0.0),
            status = if (sortedPoints.size == 1) CalibrationStatus.SINGLE_POINT else CalibrationStatus.CALIBRATED
        )
    }

    fun linearSlope(): Double {
        if (sortedPoints.isEmpty()) return PhotometryMath.DEFAULT_UNCALIBRATED_FACTOR
        val meanLnRatio = sortedPoints.map { ln(it.referenceLux / it.rawSignal) }.average()
        return exp(meanLnRatio)
    }

    private fun interpolateLogLog(
        p0: CalibrationPoint,
        p1: CalibrationPoint,
        rawSignal: Double,
        clampSlope: Boolean
    ): Double {
        val lnR0 = ln(p0.rawSignal)
        val lnR1 = ln(p1.rawSignal)
        val lnL0 = ln(p0.referenceLux)
        val lnL1 = ln(p1.referenceLux)

        val dLnR = lnR1 - lnR0
        if (abs(dLnR) < 1e-9) {
            // Защита от совпадающих rawSignal
            val avgLux = (p0.referenceLux + p1.referenceLux) * 0.5
            return avgLux * (rawSignal / p0.rawSignal)
        }

        var slope = (lnL1 - lnL0) / dLnR
        if (clampSlope) {
            slope = slope.coerceIn(MIN_EXTRAPOLATION_SLOPE, MAX_EXTRAPOLATION_SLOPE)
        }

        val lnLux = lnL0 + slope * (ln(rawSignal) - lnR0)
        return exp(lnLux).coerceAtLeast(0.0)
    }

    companion object {
        private const val MIN_EXTRAPOLATION_SLOPE = 0.5
        private const val MAX_EXTRAPOLATION_SLOPE = 2.0

        /**
         * Простой формат сериализации без внешних зависимостей (по одной точке на строку: id;raw;lux;ts).
         */
        fun serialize(points: List<CalibrationPoint>): String {
            return points.joinToString("\n") { p ->
                "${p.id};${p.rawSignal};${p.referenceLux};${p.timestampMs}"
            }
        }

        fun deserialize(data: String): List<CalibrationPoint> {
            if (data.isBlank()) return emptyList()
            return data.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { line ->
                    val parts = line.split(';')
                    if (parts.size < 3) return@mapNotNull null
                    val id = parts[0].toLongOrNull() ?: return@mapNotNull null
                    val raw = parts[1].toDoubleOrNull() ?: return@mapNotNull null
                    val lux = parts[2].toDoubleOrNull() ?: return@mapNotNull null
                    val ts = parts.getOrNull(3)?.toLongOrNull() ?: 0L
                    if (raw > 0.0 && lux > 0.0) {
                        CalibrationPoint(id, raw, lux, ts)
                    } else {
                        null
                    }
                }
                .toList()
        }
    }
}
