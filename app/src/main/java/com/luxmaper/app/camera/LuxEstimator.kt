package com.luxmaper.app.camera

/**
 * Оценка освещённости по яркости кадра и экспозиции.
 *
 * [CALIBRATION] — заглушка. Формула: lux = K * яркость / (выдержка_сек * ISO).
 * Коэффициент нужно сверить с эталонным люксометром.
 */
object LuxEstimator {

    const val CALIBRATION = 2500f

    fun estimate(meanLuma: Float, exposureNs: Long, iso: Int): Float? {
        if (exposureNs <= 0L || iso <= 0) return null
        if (!meanLuma.isFinite() || meanLuma < 0f) return null
        val exposureSec = exposureNs / 1_000_000_000f
        if (exposureSec <= 0f) return null
        val lux = CALIBRATION * meanLuma.coerceAtMost(1f) / (exposureSec * iso)
        if (!lux.isFinite() || lux < 0f) return null
        return lux.coerceAtMost(200_000f)
    }

    fun average(values: List<Float>): Float? {
        if (values.isEmpty()) return null
        return values.sum() / values.size
    }
}
